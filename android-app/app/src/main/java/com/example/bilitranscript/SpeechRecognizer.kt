package com.example.bilitranscript

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * 语音识别引擎 - sherpa-onnx 2.0.4+ (ONNX Runtime 1.32 + ARM KleidiAI) 全架构离线识别、
 * 自定义本地/局域网 HTTP 推理引擎与云端 API ASR。
 *
 * v3.2 升级：
 *  - 修复 CPU 线程数在开启 VAD 时 1~4 核失效的 Bug：严格按用户预算分配 `workers × threadsPerWorker`，每档真实生效
 *  - 扩展原生离线架构支持：新增 Zipformer/Parakeet-TDT (Transducer)、NeMo CTC、Moonshine、Dolphin，
 *    导入的 HuggingFace / ModelScope / GitHub 新模型可直接离线运行
 *  - 支持用户在引擎栏导入的本地/局域网 HTTP 推理服务（如 Termux whisper.cpp-server / faster-whisper）
 *  - VAD 缺失内置文件时自动补齐 629 KB silero_vad.onnx
 */
class SpeechRecognizer(
    private val context: Context,
    private val modelManager: ModelManager,
    private val engineRegistry: InferenceEngineRegistry = AppGraph.engines(context)
) {

    /** 精确线程与分段并发规划。 */
    data class ThreadPlan(val workers: Int, val threadsPerWorker: Int) {
        val totalThreads: Int get() = workers * threadsPerWorker
    }

    companion object {
        private const val TAG = "SpeechRecognizer"
        private const val SAMPLE_RATE = 16000

        /** 自回归大模型（Qwen3 / Cohere 2 Nano / Whisper / Moonshine）单次最大窗口：30 秒。 */
        private const val AUTOREGRESSIVE_WINDOW_SAMPLES = 30 * SAMPLE_RATE

        /** Cohere Transcribe 2.0 Nano 原生支持的语言代码集合。 */
        private val COHERE_SUPPORTED_LANGS = setOf(
            "auto", "ar", "de", "el", "en", "es", "fr", "it",
            "ja", "ko", "nl", "pl", "pt", "vi", "zh"
        )

        /**
         * 将用户的 CPU 线程预算（1..8）精确映射为「并行分段路数 × 每路推理线程数」。
         * 保证：
         *  1. 1 核就是 1×1（绝不超发到 4 核）；
         *  2. 1..8 每一档都有明确差异且总核数不超过用户预算；
         *  3. 低内存设备上自回归大模型强制单路防 OOM，但仍充分利用用户线程数。
         */
        internal fun planThreadAllocation(
            engine: AsrEngine,
            userThreads: Int,
            vadEnabled: Boolean,
            highRam: Boolean
        ): ThreadPlan {
            val budget = userThreads.coerceIn(1, 8)
            val isHeavy = engine == AsrEngine.QWEN3 || engine == AsrEngine.COHERE || engine == AsrEngine.FIRERED_AED
            val singleCap = when (engine) {
                AsrEngine.WHISPER -> 4
                AsrEngine.QWEN3, AsrEngine.COHERE -> 6
                else -> 8
            }

            if (!vadEnabled || budget <= 3 || (isHeavy && !highRam)) {
                return ThreadPlan(workers = 1, threadsPerWorker = budget.coerceAtMost(singleCap))
            }

            // budget >= 4 且开启 VAD 且允许并行
            val workers = 2
            val perWorker = (budget / workers).coerceIn(2, if (engine == AsrEngine.WHISPER) 2 else 4)
            return ThreadPlan(workers = workers, threadsPerWorker = perWorker)
        }

        /** 给设置页展示当前实际生效的线程调度方案。 */
        fun describeThreadPlan(engine: AsrEngine, userThreads: Int, vadEnabled: Boolean, highRam: Boolean): String {
            val asr = planThreadAllocation(engine, userThreads, vadEnabled, highRam)
            val sep = VocalSeparator.planWorkersAndThreads(userThreads)
            val asrText = if (asr.workers > 1) "${asr.workers}路×${asr.threadsPerWorker}核" else "${asr.threadsPerWorker}核单路"
            val sepText = if (sep.workers > 1) "${sep.workers}路×${sep.threadsPerWorker}核" else "${sep.threadsPerWorker}核"
            return "听写生效：$asrText · 人声分离：$sepText"
        }
    }

    @Serializable
    private data class CloudAsrResponse(
        val text: String = ""
    )

    private val cloudJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cloudClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(45, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private var recognizer: OfflineRecognizer? = null
    private var activeSource: TranscriptSource = TranscriptSource.SENSEVOICE
    private var activeName: String = "SenseVoice"
    private var activeProviderLabel: String = InferenceProvider.CPU.label
    private var activeThreadPlan: ThreadPlan = ThreadPlan(1, 4)
    private var activeCustomHttpEngine: InferenceEngineSpec? = null
    private var configSignature: String? = null
    private var lastSettings: AppSettings? = null

    /** VAD 切句器（支持内置 assets 与自动补齐 filesDir）。 */
    private val vadSegmenter = VadSegmenter(context)

    private val highRamDevice: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val info = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.totalMem >= 7_500L * 1024 * 1024
        } catch (_: Exception) {
            false
        }
    }

    fun isHighRamDevice(): Boolean = highRamDevice
    fun getEngineName(): String = activeName
    fun getProviderLabel(): String = activeProviderLabel
    fun currentSource(): TranscriptSource = activeSource
    fun currentThreadPlan(): ThreadPlan = activeThreadPlan
    fun isReady(): Boolean = recognizer != null || activeCustomHttpEngine != null || lastSettings?.useCloudModel == true

    fun initEngine(): Boolean = ensureReady(AppSettings())

    @Synchronized
    fun ensureReady(settings: AppSettings): Boolean {
        lastSettings = settings
        if (settings.useCloudModel) {
            val signature = "cloud|${settings.cloudApiUrl}|${settings.cloudModelName}"
            if (signature == configSignature) return true
            release()
            activeSource = TranscriptSource.CLOUD
            activeName = "云端 API (${settings.cloudModelName})"
            activeProviderLabel = "Cloud"
            activeCustomHttpEngine = null
            configSignature = signature
            Log.i(TAG, "云端 ASR 引擎就绪: $signature")
            return true
        }

        // 检查是否选中了用户自定义的本地/局域网 HTTP 推理引擎
        val selectedEngine = engineRegistry.findById(settings.selectedEngineId)
        if (selectedEngine != null && selectedEngine.kind == EngineKind.LOCAL_OR_LAN_HTTP && selectedEngine.endpointUrl.isNotBlank()) {
            val spec = modelManager.specById(settings.selectedModelId)
            val modelLabel = spec?.name ?: selectedEngine.defaultModelName.ifBlank { "default" }
            val signature = "http|${selectedEngine.id}|${selectedEngine.endpointUrl}|$modelLabel"
            if (signature == configSignature && activeCustomHttpEngine != null) return true
            release()
            activeCustomHttpEngine = selectedEngine
            activeSource = TranscriptSource.CUSTOM_ENGINE
            activeName = "${selectedEngine.name} · $modelLabel"
            activeProviderLabel = "HTTP 服务"
            configSignature = signature
            Log.i(TAG, "自定义推理服务就绪: $signature")
            return true
        }
        activeCustomHttpEngine = null

        val spec = modelManager.resolveUsable(settings.selectedModelId)
        val plan = planThreadAllocation(
            engine = spec.engine,
            userThreads = settings.numThreads,
            vadEnabled = settings.vadSegment,
            highRam = isHighRamDevice()
        )
        val requestedProvider = selectedEngine?.builtInProvider ?: settings.resolvedProvider
        val signature = "${spec.id}|${settings.language}|${plan.workers}x${plan.threadsPerWorker}|${requestedProvider.code}|${settings.vadSegment}"

        if (recognizer != null && signature == configSignature) return true

        return try {
            release()
            val (built, actualProvider) = buildWithProviderFallback(spec, settings.language, plan.threadsPerWorker, requestedProvider)
            recognizer = built
            activeSource = sourceOf(spec.engine)
            activeName = spec.name
            activeProviderLabel = actualProvider.label
            activeThreadPlan = plan
            configSignature = signature
            Log.i(TAG, "引擎就绪: $signature (实际后端=${actualProvider.code}, 调度=${plan.workers}×${plan.threadsPerWorker}核)")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "模型 ${spec.id} 初始化失败: ${t.message}，自动回落到内置 SenseVoice", t)
            release()
            try {
                val fallbackSpec = ModelManager.BUNDLED_SENSEVOICE
                val fbPlan = planThreadAllocation(AsrEngine.SENSEVOICE, settings.numThreads, settings.vadSegment, isHighRamDevice())
                recognizer = build(fallbackSpec, settings.language, fbPlan.threadsPerWorker, InferenceProvider.CPU.code)
                activeSource = TranscriptSource.SENSEVOICE
                activeName = "${fallbackSpec.name} (已安全降级)"
                activeProviderLabel = InferenceProvider.CPU.label
                activeThreadPlan = fbPlan
                configSignature = "fallback|${fallbackSpec.id}|${fbPlan.workers}x${fbPlan.threadsPerWorker}"
                Log.i(TAG, "已安全降级到内置 SenseVoice 引擎")
                true
            } catch (fallbackErr: Throwable) {
                Log.e(TAG, "降级内置引擎也失败: ${fallbackErr.message}", fallbackErr)
                recognizer = null
                configSignature = null
                false
            }
        }
    }

    private fun buildWithProviderFallback(
        spec: AsrModelSpec,
        language: String,
        threads: Int,
        requested: InferenceProvider
    ): Pair<OfflineRecognizer, InferenceProvider> {
        if (requested == InferenceProvider.CPU) {
            return build(spec, language, threads, InferenceProvider.CPU.code) to InferenceProvider.CPU
        }
        return try {
            build(spec, language, threads, requested.code) to requested
        } catch (t: Throwable) {
            Log.w(TAG, "后端 ${requested.code} 初始化失败(${t.message})，自动降级至 CPU · KleidiAI")
            build(spec, language, threads, InferenceProvider.CPU.code) to InferenceProvider.CPU
        }
    }

    private fun sourceOf(engine: AsrEngine): TranscriptSource = when (engine) {
        AsrEngine.COHERE -> TranscriptSource.COHERE
        AsrEngine.FIRERED_CTC, AsrEngine.FIRERED_AED -> TranscriptSource.FIRERED
        AsrEngine.WHISPER -> TranscriptSource.WHISPER
        AsrEngine.QWEN3 -> TranscriptSource.QWEN3
        AsrEngine.PARAFORMER -> TranscriptSource.PARAFORMER
        AsrEngine.TRANSDUCER -> TranscriptSource.TRANSDUCER
        AsrEngine.NEMO_CTC -> TranscriptSource.NEMO_CTC
        AsrEngine.MOONSHINE -> TranscriptSource.MOONSHINE
        AsrEngine.DOLPHIN -> TranscriptSource.DOLPHIN
        AsrEngine.EXTERNAL -> TranscriptSource.CUSTOM_ENGINE
        AsrEngine.SENSEVOICE -> TranscriptSource.SENSEVOICE
    }

    /** 识别一段已解码的 16kHz 单声道 PCM。支持协程取消与实时进度回调。 */
    suspend fun recognizePcm(
        samples: FloatArray,
        onProgress: ((Float) -> Unit)? = null,
        onDetail: ((String) -> Unit)? = null
    ): SpeechRecognition {
        val settings = lastSettings ?: AppSettings()
        if (samples.isEmpty()) return SpeechRecognition("（未能识别到语音内容）")
        coroutineContext.ensureActive()

        if (settings.useCloudModel) {
            onDetail?.invoke("上传音频至云端 API…")
            return SpeechRecognition(
                recognizePcmHttp(
                    samples = samples,
                    endpointUrl = settings.cloudApiUrl,
                    apiKey = settings.cloudApiKey,
                    modelName = settings.cloudModelName.ifBlank { "whisper-1" },
                    language = settings.language,
                    onProgress = onProgress
                )
            )
        }

        val httpEngine = activeCustomHttpEngine
        if (httpEngine != null) {
            onDetail?.invoke("发送音频至 ${httpEngine.name}…")
            val modelName = httpEngine.defaultModelName.ifBlank { settings.selectedModelId }
            return SpeechRecognition(
                recognizePcmHttp(
                    samples = samples,
                    endpointUrl = httpEngine.endpointUrl,
                    apiKey = httpEngine.apiKey,
                    modelName = modelName,
                    language = settings.language,
                    onProgress = onProgress
                )
            )
        }

        val rec = recognizer ?: throw IllegalStateException("语音识别引擎未初始化")

        // ---- VAD 智能切句（默认开）：缺失模型时自动 1 秒拉取 629 KB ----
        if (settings.vadSegment) {
            if (!vadSegmenter.isAvailable()) {
                onDetail?.invoke("自动补齐 VAD 切句模型 (629 KB)…")
                vadSegmenter.ensureModelAvailable()
            }
            if (vadSegmenter.isAvailable()) {
                onDetail?.invoke("VAD 智能切分语音段…")
                val chunks = vadSegmenter.segment(samples)
                if (!chunks.isNullOrEmpty()) {
                    return recognizeVadChunks(rec, samples, chunks, settings, onProgress, onDetail)
                }
                Log.i(TAG, "VAD 未切出语音段（或失败），回落整段识别")
            }
        }

        val needsWindowChunking = activeSource == TranscriptSource.QWEN3 ||
            activeSource == TranscriptSource.COHERE ||
            activeSource == TranscriptSource.MOONSHINE
        if (needsWindowChunking && samples.size > AUTOREGRESSIVE_WINDOW_SAMPLES) {
            return recognizePcmChunked(rec, samples, settings, onProgress, onDetail)
        }

        onProgress?.invoke(0.15f)
        onDetail?.invoke("AI 离线听写中 (${activeThreadPlan.threadsPerWorker}核)…")
        val stream = rec.createStream()
        val text = try {
            applyStreamOptions(stream, settings)
            stream.acceptWaveform(samples, SAMPLE_RATE)
            onProgress?.invoke(0.35f)
            coroutineContext.ensureActive()
            rec.decode(stream)
            onProgress?.invoke(0.92f)
            rec.getResult(stream).text
        } finally {
            stream.release()
        }
        onProgress?.invoke(1f)
        return SpeechRecognition(text.ifBlank { "（未能识别到语音内容）" })
    }

    private fun applyStreamOptions(stream: OfflineStream, settings: AppSettings) {
        if (activeSource == TranscriptSource.COHERE) {
            val mode = if (settings.cohereCleanMode) "clean" else "verbatim"
            try {
                stream.setOption("transcript_mode", mode)
            } catch (e: Throwable) {
                Log.w(TAG, "设置 Cohere transcript_mode=$mode 失败，使用默认: ${e.message}")
            }
        }
    }

    private suspend fun recognizeVadChunks(
        rec: OfflineRecognizer,
        samples: FloatArray,
        chunks: List<VadSegmenter.VadChunk>,
        settings: AppSettings,
        onProgress: ((Float) -> Unit)?,
        onDetail: ((String) -> Unit)?
    ): SpeechRecognition = coroutineScope {
        val maxWorkers = activeThreadPlan.workers.coerceAtLeast(1)
        Log.i(TAG, "VAD 分段识别: ${chunks.size} 段 / 并行=$maxWorkers × 每路=${activeThreadPlan.threadsPerWorker}核 / 引擎=$activeName")
        onDetail?.invoke("共 ${chunks.size} 段（${maxWorkers}×${activeThreadPlan.threadsPerWorker}核）…")

        val texts = arrayOfNulls<String>(chunks.size)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val gate = Semaphore(maxWorkers)
        val jobs = chunks.mapIndexed { idx, chunk ->
            async(Dispatchers.Default) {
                gate.withPermit {
                    coroutineContext.ensureActive()
                    val stream = rec.createStream()
                    try {
                        applyStreamOptions(stream, settings)
                        stream.acceptWaveform(samples.copyOfRange(chunk.start, chunk.end), SAMPLE_RATE)
                        rec.decode(stream)
                        texts[idx] = rec.getResult(stream).text.trim()
                    } finally {
                        stream.release()
                    }
                    val n = done.incrementAndGet()
                    onProgress?.invoke(n.toFloat() / chunks.size)
                    onDetail?.invoke("已识别 $n / ${chunks.size} 段")
                }
            }
        }
        jobs.awaitAll()

        val segments = mutableListOf<TranscriptSegment>()
        val sb = StringBuilder()
        chunks.forEachIndexed { idx, chunk ->
            val t = texts[idx].orEmpty()
            if (t.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(t)
                segments += TranscriptSegment(
                    startMs = chunk.start * 1000L / SAMPLE_RATE,
                    endMs = chunk.end * 1000L / SAMPLE_RATE,
                    text = t
                )
            }
        }
        SpeechRecognition(sb.toString().ifBlank { "（未能识别到语音内容）" }, segments)
    }

    private suspend fun recognizePcmChunked(
        rec: OfflineRecognizer,
        samples: FloatArray,
        settings: AppSettings,
        onProgress: ((Float) -> Unit)?,
        onDetail: ((String) -> Unit)?
    ): SpeechRecognition {
        val totalChunks = (samples.size + AUTOREGRESSIVE_WINDOW_SAMPLES - 1) / AUTOREGRESSIVE_WINDOW_SAMPLES
        Log.i(TAG, "$activeName 长音频分段识别: ${samples.size / SAMPLE_RATE}s → $totalChunks 段 × 30s")
        val sb = StringBuilder()
        val segments = mutableListOf<TranscriptSegment>()
        for (i in 0 until totalChunks) {
            coroutineContext.ensureActive()
            val start = i * AUTOREGRESSIVE_WINDOW_SAMPLES
            val end = minOf(start + AUTOREGRESSIVE_WINDOW_SAMPLES, samples.size)
            val stream = rec.createStream()
            val piece = try {
                applyStreamOptions(stream, settings)
                stream.acceptWaveform(samples.copyOfRange(start, end), SAMPLE_RATE)
                rec.decode(stream)
                rec.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
            if (piece.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(piece)
                segments += TranscriptSegment(
                    startMs = start * 1000L / SAMPLE_RATE,
                    endMs = end * 1000L / SAMPLE_RATE,
                    text = piece
                )
            }
            onProgress?.invoke((i + 1).toFloat() / totalChunks)
            onDetail?.invoke("分段识别 ${i + 1} / $totalChunks")
        }
        return SpeechRecognition(sb.toString().ifBlank { "（未能识别到语音内容）" }, segments)
    }

    private fun recognizePcmHttp(
        samples: FloatArray,
        endpointUrl: String,
        apiKey: String,
        modelName: String,
        language: String,
        onProgress: ((Float) -> Unit)?
    ): String {
        if (endpointUrl.isBlank()) throw IllegalArgumentException("请先填写推理服务 API URL")
        onProgress?.invoke(0.1f)
        val wavBytes = encodeWav(samples)
        onProgress?.invoke(0.3f)

        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", modelName.ifBlank { "whisper-1" })
            .addFormDataPart("response_format", "json")
            .addFormDataPart(
                "file",
                "audio.wav",
                wavBytes.toRequestBody("audio/wav".toMediaTypeOrNull())
            )
        if (language != "auto" && language != "yue") {
            bodyBuilder.addFormDataPart("language", language)
        }

        val requestBuilder = Request.Builder()
            .url(endpointUrl.trim())
            .post(bodyBuilder.build())
        if (apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }

        cloudClient.newCall(requestBuilder.build()).execute().use { response ->
            onProgress?.invoke(0.85f)
            val responseBody = response.body?.string() ?: throw Exception("推理服务响应为空")
            if (!response.isSuccessful) {
                throw Exception("推理服务请求失败: HTTP ${response.code} ${responseBody.take(180)}")
            }
            val parsed = runCatching {
                cloudJson.decodeFromString<CloudAsrResponse>(responseBody).text
            }.getOrNull()
            val text = if (!parsed.isNullOrBlank()) parsed else responseBody.trim()
            onProgress?.invoke(1.0f)
            return text.ifBlank { "（未能识别到语音内容）" }
        }
    }

    private fun encodeWav(samples: FloatArray): ByteArray {
        val sampleRate = 16000
        val bitsPerSample = 16
        val channels = 1
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val subChunk2Size = samples.size * 2
        val chunkSize = 36 + subChunk2Size

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(chunkSize)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1.toShort())
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray())
        header.putInt(subChunk2Size)

        val wavBytes = ByteArray(44 + subChunk2Size)
        System.arraycopy(header.array(), 0, wavBytes, 0, 44)

        var offset = 44
        for (sample in samples) {
            val s = (sample.coerceIn(-1.0f, 1.0f) * 32767.0f).toInt().toShort()
            wavBytes[offset] = (s.toInt() and 0xFF).toByte()
            wavBytes[offset + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
            offset += 2
        }
        return wavBytes
    }

    @Synchronized
    fun release() {
        recognizer?.release()
        recognizer = null
        activeCustomHttpEngine = null
        configSignature = null
    }

    // ============ 私有：按模型架构构建 sherpa-onnx 离线识别器 ============

    private fun build(spec: AsrModelSpec, language: String, threads: Int, provider: String): OfflineRecognizer {
        return if (spec.bundled) {
            when (spec.engine) {
                AsrEngine.SENSEVOICE -> buildBundledSenseVoice(language, threads, provider)
                AsrEngine.WHISPER -> buildBundledWhisper(spec.id, language, threads, provider)
                else -> throw IllegalStateException("${spec.engine} 引擎无内置版本")
            }
        } else {
            val dir = modelManager.modelDir(spec)
            val allFiles = dir.walkTopDown().filter { it.isFile && !it.name.contains(".part") && !it.name.endsWith(".tmp") }.toList()
            require(allFiles.isNotEmpty()) { "模型目录为空: ${dir.absolutePath}" }
            when (spec.engine) {
                AsrEngine.COHERE -> buildCohereFromFiles(allFiles, language, threads, provider)
                AsrEngine.FIRERED_CTC -> buildFireRedCtcFromFiles(allFiles, threads, provider)
                AsrEngine.FIRERED_AED -> buildFireRedAedFromFiles(allFiles, threads, provider)
                AsrEngine.WHISPER -> buildWhisperFromFiles(allFiles, language, threads, provider)
                AsrEngine.SENSEVOICE -> buildSenseVoiceFromFiles(allFiles, language, threads, provider)
                AsrEngine.PARAFORMER -> buildParaformerFromFiles(allFiles, threads, provider)
                AsrEngine.QWEN3 -> buildQwen3FromFiles(dir, allFiles, threads, provider)
                AsrEngine.TRANSDUCER -> buildTransducerFromFiles(allFiles, threads, provider)
                AsrEngine.NEMO_CTC -> buildNemoCtcFromFiles(allFiles, threads, provider)
                AsrEngine.MOONSHINE -> buildMoonshineFromFiles(allFiles, threads, provider)
                AsrEngine.DOLPHIN -> buildDolphinFromFiles(allFiles, threads, provider)
                AsrEngine.EXTERNAL -> throw IllegalStateException("该模型为外部格式（${spec.format.label}），请切换为对应的自定义推理引擎运行")
            }
        }
    }

    private fun pickOnnx(files: List<File>, keyword: String? = null): String {
        val scoped = if (keyword != null) files.filter { it.name.contains(keyword, true) } else files
        return (scoped.firstOrNull { it.name.endsWith(".int8.onnx", true) }
            ?: scoped.firstOrNull { it.name.endsWith(".onnx", true) }
            ?: throw IllegalStateException("缺少模型文件 (${keyword ?: "*.onnx"})")).absolutePath
    }

    private fun buildCohereFromFiles(files: List<File>, language: String, threads: Int, provider: String): OfflineRecognizer {
        val encoder = pickOnnx(files, "encoder")
        val decoder = pickOnnx(files, "decoder")
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath

        val safeLang = when {
            language.lowercase() in COHERE_SUPPORTED_LANGS -> language.lowercase()
            language.equals("yue", ignoreCase = true) -> "zh"
            else -> "auto"
        }

        val modelConfig = OfflineModelConfig().apply {
            cohereTranscribe = OfflineCohereTranscribeModelConfig().apply {
                this.encoder = encoder
                this.decoder = decoder
                this.language = safeLang
                usePunct = true
                useItn = true
            }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildFireRedCtcFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val model = pickOnnx(files)
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            fireRedAsrCtc = OfflineFireRedAsrCtcModelConfig().apply { this.model = model }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildFireRedAedFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val encoder = pickOnnx(files, "encoder")
        val decoder = pickOnnx(files, "decoder")
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            fireRedAsr = OfflineFireRedAsrModelConfig().apply {
                this.encoder = encoder
                this.decoder = decoder
            }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildTransducerFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val encoder = pickOnnx(files, "encoder")
        val decoder = pickOnnx(files, "decoder")
        val joiner = pickOnnx(files, "joiner")
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            transducer = OfflineTransducerModelConfig().apply {
                this.encoder = encoder
                this.decoder = decoder
                this.joiner = joiner
            }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
            if (encoder.contains("parakeet", true) || encoder.contains("nemo", true)) {
                modelType = "nemo_transducer"
            }
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildNemoCtcFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val model = pickOnnx(files)
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            nemo = OfflineNemoEncDecCtcModelConfig().apply { this.model = model }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildMoonshineFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val preprocess = files.firstOrNull { it.name.contains("preprocess", true) && it.name.endsWith(".onnx", true) }?.absolutePath.orEmpty()
        val encoder = pickOnnx(files, "encoder")
        val uncached = files.firstOrNull { it.name.contains("uncached", true) && it.name.endsWith(".onnx", true) }?.absolutePath.orEmpty()
        val cached = files.firstOrNull { it.name.contains("cached", true) && !it.name.contains("uncached", true) && it.name.endsWith(".onnx", true) }?.absolutePath.orEmpty()
        val merged = files.firstOrNull { it.name.contains("merged", true) && it.name.endsWith(".onnx", true) }?.absolutePath
            ?: files.firstOrNull { it.name.contains("decoder", true) && it.name.endsWith(".onnx", true) }?.absolutePath.orEmpty()
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            moonshine = OfflineMoonshineModelConfig().apply {
                this.preprocessor = preprocess
                this.encoder = encoder
                this.uncachedDecoder = uncached
                this.cachedDecoder = cached
                if (uncached.isBlank() && cached.isBlank()) this.mergedDecoder = merged
            }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildDolphinFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val model = pickOnnx(files)
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            dolphin = OfflineDolphinModelConfig().apply { this.model = model }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildBundledSenseVoice(language: String, threads: Int, provider: String): OfflineRecognizer {
        val names = context.assets.list("models")?.toSet() ?: emptySet()
        require(names.contains("model.onnx") && names.contains("tokens.txt")) {
            "内置 SenseVoice 模型缺失（assets/models/model.onnx）"
        }
        val modelConfig = OfflineModelConfig().apply {
            senseVoice = OfflineSenseVoiceModelConfig().apply {
                model = "models/model.onnx"
                this.language = language
                useInverseTextNormalization = true
            }
            tokens = "models/tokens.txt"
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(context.assets, recognizerConfig(modelConfig))
    }

    private fun buildBundledWhisper(specId: String, language: String, threads: Int, provider: String): OfflineRecognizer {
        val dir = "models/$specId"
        val names = context.assets.list(dir)?.toSet()
            ?: throw IllegalStateException("内置 Whisper 资源目录缺失: $dir")
        val encoder = names.first { it.contains("encoder") && it.endsWith(".onnx") }
        val decoder = names.first { it.contains("decoder") && it.endsWith(".onnx") }
        val tokens = names.first { it.endsWith("tokens.txt") }
        val modelConfig = OfflineModelConfig().apply {
            whisper = OfflineWhisperModelConfig().apply {
                this.encoder = "$dir/$encoder"
                this.decoder = "$dir/$decoder"
                this.language = if (language == "auto") "" else language
                task = "transcribe"
            }
            this.tokens = "$dir/$tokens"
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(context.assets, recognizerConfig(modelConfig))
    }

    private fun buildWhisperFromFiles(files: List<File>, language: String, threads: Int, provider: String): OfflineRecognizer {
        val encoder = pickOnnx(files, "encoder")
        val decoder = pickOnnx(files, "decoder")
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            whisper = OfflineWhisperModelConfig().apply {
                this.encoder = encoder
                this.decoder = decoder
                this.language = if (language == "auto") "" else language
                task = "transcribe"
            }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildSenseVoiceFromFiles(files: List<File>, language: String, threads: Int, provider: String): OfflineRecognizer {
        val model = pickOnnx(files)
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            senseVoice = OfflineSenseVoiceModelConfig().apply {
                this.model = model
                this.language = language
                useInverseTextNormalization = true
            }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildParaformerFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val model = pickOnnx(files)
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            paraformer = OfflineParaformerModelConfig().apply { this.model = model }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun buildQwen3FromFiles(modelDir: File, files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val conv = files.first { it.name == "conv_frontend.onnx" }.absolutePath
        val encoder = files.first {
            it.name.contains("encoder") && !it.name.contains("conv") && it.name.endsWith(".onnx")
        }.absolutePath
        val decoder = pickOnnx(files, "decoder")
        val tokenizerDir = File(modelDir, "tokenizer")
        require(tokenizerDir.isDirectory) { "Qwen3 tokenizer 目录缺失: ${tokenizerDir.absolutePath}" }
        val modelConfig = OfflineModelConfig().apply {
            qwen3Asr = OfflineQwen3AsrModelConfig().apply {
                convFrontend = conv
                this.encoder = encoder
                this.decoder = decoder
                tokenizer = tokenizerDir.absolutePath
            }
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    private fun recognizerConfig(modelConfig: OfflineModelConfig): OfflineRecognizerConfig {
        val featConfig = FeatureConfig().apply {
            sampleRate = SAMPLE_RATE
            featureDim = 80
        }
        return OfflineRecognizerConfig().apply {
            this.featConfig = featConfig
            this.modelConfig = modelConfig
            decodingMethod = "greedy_search"
            maxActivePaths = 4
        }
    }
}
