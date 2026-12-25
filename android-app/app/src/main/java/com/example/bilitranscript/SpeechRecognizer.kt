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
 * 语音识别引擎 - sherpa-onnx 2.0.4+ (ONNX Runtime 1.32 + ARM KleidiAI) 离线识别与云端 API ASR。
 *
 * 支持模型：
 *  - 内置（bundled）：SenseVoice Small，从 APK assets 加载
 *  - 旗舰推荐：Cohere Transcribe 2.0 Nano (450M int8)，原生支持 Clean（去口水词）/ Verbatim 模式与自动语种
 *  - 中文方言强项：FireRedASR2 CTC (int8)，普通话 + 20+ 方言/口音 + 歌声识别
 *  - 轻/中/重档：Fun-ASR-Nano / Paraformer 三语 / Qwen3-ASR 0.6B / Whisper（兼容老用户）
 *
 * 选中的模型若未安装，自动回落到内置 SenseVoice，绝不崩溃。
 * 硬件推理后端（XNNPACK / NNAPI）在当前设备不兼容时自动降级到 CPU (ARM KleidiAI)，保障成功率。
 */
class SpeechRecognizer(
    private val context: Context,
    private val modelManager: ModelManager
) {

    companion object {
        private const val TAG = "SpeechRecognizer"
        private const val SAMPLE_RATE = 16000

        /** 自回归大模型（Qwen3 / Cohere 2 Nano）单次最大窗口：30 秒（Cohere 官方上限约 35 秒）。 */
        private const val AUTOREGRESSIVE_WINDOW_SAMPLES = 30 * SAMPLE_RATE

        /** VAD 分段识别的并行路数（轻量非自回归引擎）。 */
        private const val VAD_PARALLEL_WORKERS = 2

        /** 高内存设备（≥8GB）上自回归引擎的 VAD 并行路数。 */
        private const val HEAVY_PARALLEL_WORKERS_HIGH_RAM = 2

        /** Cohere Transcribe 2.0 Nano 原生支持的语言代码集合。 */
        private val COHERE_SUPPORTED_LANGS = setOf(
            "auto", "ar", "de", "el", "en", "es", "fr", "it",
            "ja", "ko", "nl", "pl", "pt", "vi", "zh"
        )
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
    private var configSignature: String? = null
    private var lastSettings: AppSettings? = null

    /** VAD 切句器（silero 模型内置 assets，懒加载、每次识别独立实例）。 */
    private val vadSegmenter = VadSegmenter(context)

    /**
     * 总 RAM ≥ 8GB 视为高内存设备：
     * 允许 Qwen3-ASR / Cohere 2 Nano 双路并行分段识别。
     */
    private val highRamDevice: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val info = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.totalMem >= 8L * 1024 * 1024 * 1024
        } catch (_: Exception) {
            false
        }
    }

    private fun isHighRamDevice(): Boolean = highRamDevice

    fun getEngineName(): String = activeName
    fun getProviderLabel(): String = activeProviderLabel
    fun currentSource(): TranscriptSource = activeSource
    fun isReady(): Boolean = recognizer != null || lastSettings?.useCloudModel == true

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
            configSignature = signature
            Log.i(TAG, "云端 ASR 引擎就绪: $signature")
            return true
        }

        val spec = modelManager.resolveUsable(settings.selectedModelId)
        val baseThreads = when (spec.engine) {
            AsrEngine.WHISPER -> settings.numThreads.coerceIn(1, 2)
            AsrEngine.QWEN3 -> settings.numThreads.coerceIn(1, 4)
            AsrEngine.COHERE -> settings.numThreads.coerceIn(2, 6)
            else -> settings.numThreads.coerceIn(1, 8)
        }
        val isHeavy = spec.engine == AsrEngine.QWEN3 || spec.engine == AsrEngine.COHERE
        val threads = when {
            !settings.vadSegment -> baseThreads
            isHeavy ->
                if (isHighRamDevice()) ((baseThreads + HEAVY_PARALLEL_WORKERS_HIGH_RAM - 1) / HEAVY_PARALLEL_WORKERS_HIGH_RAM).coerceAtLeast(2)
                else baseThreads
            else -> ((baseThreads + VAD_PARALLEL_WORKERS - 1) / VAD_PARALLEL_WORKERS).coerceAtLeast(2)
        }

        val requestedProvider = settings.resolvedProvider
        val signature = "${spec.id}|${settings.language}|$threads|${requestedProvider.code}|${settings.vadSegment}"

        if (recognizer != null && signature == configSignature) return true

        return try {
            release()
            val (built, actualProvider) = buildWithProviderFallback(spec, settings.language, threads, requestedProvider)
            recognizer = built
            activeSource = sourceOf(spec.engine)
            activeName = spec.name
            activeProviderLabel = actualProvider.label
            configSignature = signature
            Log.i(TAG, "引擎就绪: $signature (实际后端=${actualProvider.code})")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "模型 ${spec.id} 初始化失败（内存不足或文件异常）: ${t.message}，自动回落到内置 SenseVoice", t)
            release()
            try {
                val fallbackSpec = ModelManager.BUNDLED_SENSEVOICE
                recognizer = build(fallbackSpec, settings.language, 2, InferenceProvider.CPU.code)
                activeSource = TranscriptSource.SENSEVOICE
                activeName = "${fallbackSpec.name} (已安全降级)"
                activeProviderLabel = InferenceProvider.CPU.label
                configSignature = "fallback|${fallbackSpec.id}"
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

    /** 优先使用所选后端；若 XNNPACK / NNAPI 在当前设备初始化抛错，自动回落 CPU (ARM KleidiAI) 重试。 */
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
            return SpeechRecognition(recognizePcmCloud(samples, settings, onProgress))
        }

        val rec = recognizer ?: throw IllegalStateException("语音识别引擎未初始化")

        // ---- VAD 智能切句（默认开）：跳过纯音乐/静音段，按语义段识别并产出时间轴 ----
        if (settings.vadSegment && vadSegmenter.isAvailable()) {
            onDetail?.invoke("VAD 智能切分语音段…")
            val chunks = vadSegmenter.segment(samples)
            if (!chunks.isNullOrEmpty()) {
                return recognizeVadChunks(rec, samples, chunks, settings, onProgress, onDetail)
            }
            Log.i(TAG, "VAD 未切出语音段（或失败），回落整段识别")
        }

        // Qwen3-ASR & Cohere Transcribe 2 Nano：超过 30 秒必须分段（Cohere 上限 ~35s，Qwen3 防 KV cache OOM）
        val needsWindowChunking = activeSource == TranscriptSource.QWEN3 || activeSource == TranscriptSource.COHERE
        if (needsWindowChunking && samples.size > AUTOREGRESSIVE_WINDOW_SAMPLES) {
            return recognizePcmChunked(rec, samples, settings, onProgress, onDetail)
        }

        onProgress?.invoke(0.15f)
        onDetail?.invoke("AI 离线听写中…")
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

    /** 按引擎为单个 stream 注入动态选项（如 Cohere Transcribe 2.0 Nano 的 clean/verbatim 模式）。 */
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

    /**
     * VAD 分段识别：逐段 decode、段间换行拼接、产出逐句时间轴。
     */
    private suspend fun recognizeVadChunks(
        rec: OfflineRecognizer,
        samples: FloatArray,
        chunks: List<VadSegmenter.VadChunk>,
        settings: AppSettings,
        onProgress: ((Float) -> Unit)?,
        onDetail: ((String) -> Unit)?
    ): SpeechRecognition = coroutineScope {
        val isHeavy = activeSource == TranscriptSource.QWEN3 || activeSource == TranscriptSource.COHERE
        val maxWorkers = when {
            !isHeavy -> VAD_PARALLEL_WORKERS
            isHighRamDevice() -> HEAVY_PARALLEL_WORKERS_HIGH_RAM
            else -> 1
        }
        Log.i(TAG, "VAD 分段识别: ${chunks.size} 段 / 并行路数=$maxWorkers / 引擎=$activeName / 高内存=$highRamDevice")
        onDetail?.invoke("共切分 ${chunks.size} 段语音，开始识别…")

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

    /** 自回归大模型专用（无 VAD 时的回落）：30s 硬窗分段识别 + 文本顺序拼接 + 粗粒度时间轴。 */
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

    private fun recognizePcmCloud(samples: FloatArray, settings: AppSettings, onProgress: ((Float) -> Unit)?): String {
        if (settings.cloudApiUrl.isBlank()) throw IllegalArgumentException("请先在设置中填写云端 API URL")
        onProgress?.invoke(0.1f)
        val wavBytes = encodeWav(samples)
        onProgress?.invoke(0.3f)

        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", settings.cloudModelName.ifBlank { "whisper-1" })
            .addFormDataPart(
                "file",
                "audio.wav",
                wavBytes.toRequestBody("audio/wav".toMediaTypeOrNull())
            )
        if (settings.language != "auto" && settings.language != "yue") {
            bodyBuilder.addFormDataPart("language", settings.language)
        }

        val requestBuilder = Request.Builder()
            .url(settings.cloudApiUrl.trim())
            .post(bodyBuilder.build())
        if (settings.cloudApiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${settings.cloudApiKey.trim()}")
        }

        cloudClient.newCall(requestBuilder.build()).execute().use { response ->
            onProgress?.invoke(0.85f)
            val responseBody = response.body?.string() ?: throw Exception("云端 ASR 响应为空")
            if (!response.isSuccessful) {
                throw Exception("云端 ASR 请求失败: HTTP ${response.code} ${responseBody.take(180)}")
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
        configSignature = null
    }

    // ============ 私有：按模型来源构建 ============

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
            }
        }
    }

    /**
     * Cohere Transcribe 2.0 Nano (450M int8)：
     * 支持官方 cohere-encoder.int8.onnx / cohere-decoder.int8.onnx 与社区 encoder.onnx / decoder.onnx。
     * 语种支持 14 国语言 + auto（粤语自动回落为中文 zh）。
     */
    private fun buildCohereFromFiles(files: List<File>, language: String, threads: Int, provider: String): OfflineRecognizer {
        val encoder = (files.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".int8.onnx") }
            ?: files.first { it.name.contains("encoder") && it.name.endsWith(".onnx") }).absolutePath
        val decoder = (files.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".int8.onnx") }
            ?: files.first { it.name.contains("decoder") && it.name.endsWith(".onnx") }).absolutePath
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

    /** FireRedASR2 CTC（中英 + 20+ 方言/口音 + 歌声）：model.int8.onnx + tokens.txt。 */
    private fun buildFireRedCtcFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val model = (files.firstOrNull { it.name.endsWith(".int8.onnx") }
            ?: files.first { it.name.endsWith(".onnx") }).absolutePath
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            fireRedAsrCtc = OfflineFireRedAsrCtcModelConfig().apply {
                this.model = model
            }
            this.tokens = tokens
            numThreads = threads
            debug = false
            this.provider = provider
        }
        return OfflineRecognizer(config = recognizerConfig(modelConfig))
    }

    /** FireRedASR2 AED（编码器+解码器版）：encoder + decoder + tokens.txt。 */
    private fun buildFireRedAedFromFiles(files: List<File>, threads: Int, provider: String): OfflineRecognizer {
        val encoder = (files.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".int8.onnx") }
            ?: files.first { it.name.contains("encoder") && it.name.endsWith(".onnx") }).absolutePath
        val decoder = (files.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".int8.onnx") }
            ?: files.first { it.name.contains("decoder") && it.name.endsWith(".onnx") }).absolutePath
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
        val encoder = files.first { it.name.contains("encoder") && it.name.endsWith(".onnx") }.absolutePath
        val decoder = files.first { it.name.contains("decoder") && it.name.endsWith(".onnx") }.absolutePath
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
        val model = files.first { it.name.endsWith(".onnx") }.absolutePath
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
        val model = (files.firstOrNull { it.name.endsWith(".int8.onnx") }
            ?: files.first { it.name.endsWith(".onnx") }).absolutePath
        val tokens = files.first { it.name.endsWith("tokens.txt") }.absolutePath
        val modelConfig = OfflineModelConfig().apply {
            paraformer = OfflineParaformerModelConfig().apply {
                this.model = model
            }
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
        val decoder = files.first { it.name.contains("decoder") && it.name.endsWith(".onnx") }.absolutePath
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
