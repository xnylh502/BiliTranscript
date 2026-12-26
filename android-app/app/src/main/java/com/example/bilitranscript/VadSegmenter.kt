package com.example.bilitranscript

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * VAD 语音活动切句（Silero VAD，629 KB）。
 *
 * v3.1 升级：
 *  - 同时支持 APK 内置 `assets/models/vad/silero_vad.onnx` 与自动下载的 `filesDir/models/vad/silero_vad.onnx`，
 *    精简版 APK 首次使用时自动 1 秒拉取，永不失效。
 *  - 适配 sherpa-onnx 2.0+ 的 `SpeechSegment.start: Long`。
 */
class VadSegmenter(private val context: Context) {

    companion object {
        private const val TAG = "VadSegmenter"
        private const val VAD_DIR = "models/vad"
        private const val VAD_FILENAME = "silero_vad.onnx"
        private const val VAD_ASSET = "$VAD_DIR/$VAD_FILENAME"
        private const val MIN_VALID_BYTES = 200_000L
        private const val SAMPLE_RATE = 16_000

        /** 相邻语音段间隔小于该值时合并（减少碎片）。 */
        private const val MERGE_GAP_SAMPLES = (0.4f * SAMPLE_RATE).toInt()

        /** 单段超长时硬切上限（对齐 Cohere / Qwen3 30s 识别窗口）。 */
        private const val MAX_CHUNK_SAMPLES = 30 * SAMPLE_RATE

        /** VAD 分块喂入的块长（0.5s）：一次性灌入长音频会导致 sherpa VAD 段产出失效。 */
        private const val FEED_BLOCK_SAMPLES = SAMPLE_RATE / 2

        private const val VAD_GITHUB_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

        val DOWNLOAD_MIRRORS = listOf(
            "https://gh-proxy.com/$VAD_GITHUB_URL",
            "https://ghfast.top/$VAD_GITHUB_URL",
            "https://ghproxy.net/$VAD_GITHUB_URL",
            VAD_GITHUB_URL
        )
    }

    /** 一段语音的范围（采样点索引，[start, end)）。 */
    data class VadChunk(val start: Int, val end: Int) {
        val length: Int get() = end - start
    }

    private val downloadClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun downloadedModelFile(): File = File(File(context.filesDir, VAD_DIR), VAD_FILENAME)

    private fun hasBundledAsset(): Boolean = try {
        context.assets.list(VAD_DIR)?.any { it.endsWith(".onnx") } == true
    } catch (_: Exception) {
        false
    }

    private fun hasDownloadedFile(): Boolean {
        val f = downloadedModelFile()
        return f.isFile && f.length() >= MIN_VALID_BYTES
    }

    fun isAvailable(): Boolean = hasBundledAsset() || hasDownloadedFile()

    fun statusSummary(): String = when {
        hasBundledAsset() -> "已内置 Silero VAD (629 KB)"
        hasDownloadedFile() -> "已就绪 Silero VAD (629 KB)"
        else -> "未下载（开启时将自动拉取 629 KB 模型）"
    }

    /** 若本地无 VAD 模型，自动拉取 629 KB silero_vad.onnx 到 filesDir。 */
    suspend fun ensureModelAvailable(): Boolean = withContext(Dispatchers.IO) {
        if (isAvailable()) return@withContext true
        val target = downloadedModelFile()
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "$VAD_FILENAME.tmp")
        for (url in DOWNLOAD_MIRRORS) {
            try {
                coroutineContext.ensureActive()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 BiliTranscript/3")
                    .build()
                downloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("empty body")
                    tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
                }
                if (tmp.length() >= MIN_VALID_BYTES) {
                    if (target.exists()) target.delete()
                    if (tmp.renameTo(target)) {
                        Log.i(TAG, "Silero VAD 自动补齐成功 (${target.length()} bytes) via $url")
                        return@withContext true
                    }
                } else {
                    tmp.delete()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                tmp.delete()
                throw e
            } catch (e: Exception) {
                tmp.delete()
                Log.w(TAG, "Silero VAD 下载尝试失败 ($url): ${e.message}")
            }
        }
        false
    }

    /**
     * 对整段 PCM 做 VAD 切句。
     * @return 合并/截断后的语音段列表；无语音或失败返回 null。
     */
    fun segment(samples: FloatArray): List<VadChunk>? {
        if (!isAvailable() || samples.isEmpty()) return null
        return try {
            val raw = runVad(samples) ?: return null
            val merged = mergeChunks(raw)
            val clipped = clipLongChunks(merged)
            if (clipped.isEmpty()) null else {
                val speechSec = clipped.sumOf { it.length } / SAMPLE_RATE
                Log.i(TAG, "VAD 切句: 音频 ${samples.size / SAMPLE_RATE}s → ${clipped.size} 段 / 有效语音 ${speechSec}s")
                clipped
            }
        } catch (e: Exception) {
            Log.e(TAG, "VAD 切句失败，回落整段识别: ${e.message}", e)
            null
        }
    }

    /** 调 silero VAD 提取原始语音段（每次新建实例，无状态残留）。 */
    private fun runVad(samples: FloatArray): List<VadChunk>? {
        val useAsset = hasBundledAsset()
        val modelPath = if (useAsset) VAD_ASSET else downloadedModelFile().absolutePath
        val silero = SileroVadModelConfig().apply {
            model = modelPath
            threshold = 0.5f
            minSpeechDuration = 0.25f
            minSilenceDuration = 0.5f
            maxSpeechDuration = 20f
            windowSize = 512
        }
        val config = VadModelConfig().apply {
            sileroVadModelConfig = silero
            sampleRate = SAMPLE_RATE
            numThreads = 1
            provider = "cpu"
            debug = false
        }
        val vad = try {
            if (useAsset) Vad(context.assets, config) else Vad(null, config)
        } catch (e: Exception) {
            Log.e(TAG, "VAD 引擎初始化失败: ${e.message}", e)
            return null
        }
        try {
            val out = mutableListOf<VadChunk>()
            var pos = 0
            while (pos < samples.size) {
                val end = minOf(pos + FEED_BLOCK_SAMPLES, samples.size)
                vad.acceptWaveform(samples.copyOfRange(pos, end))
                while (!vad.empty()) {
                    val seg = vad.front()
                    val start = seg.start.coerceIn(0L, samples.size.toLong()).toInt()
                    val segEnd = (start + seg.samples.size).coerceAtMost(samples.size)
                    if (segEnd > start) out += VadChunk(start, segEnd)
                    vad.pop()
                }
                pos = end
            }
            vad.flush()
            while (!vad.empty()) {
                val seg = vad.front()
                val start = seg.start.coerceIn(0L, samples.size.toLong()).toInt()
                val segEnd = (start + seg.samples.size).coerceAtMost(samples.size)
                if (segEnd > start) out += VadChunk(start, segEnd)
                vad.pop()
            }
            return out
        } finally {
            try { vad.release() } catch (e: Exception) { Log.w(TAG, "VAD 释放异常: ${e.message}") }
        }
    }

    /** 合并间隔过近的相邻段。 */
    private fun mergeChunks(chunks: List<VadChunk>): List<VadChunk> {
        if (chunks.isEmpty()) return chunks
        val out = mutableListOf(chunks.first())
        for (i in 1 until chunks.size) {
            val last = out.last()
            val cur = chunks[i]
            if (cur.start - last.end < MERGE_GAP_SAMPLES) {
                out[out.lastIndex] = VadChunk(last.start, maxOf(last.end, cur.end))
            } else {
                out += cur
            }
        }
        return out
    }

    /** 超长段按 30s 硬切（保护自回归引擎内存峰值）。 */
    private fun clipLongChunks(chunks: List<VadChunk>): List<VadChunk> {
        val out = mutableListOf<VadChunk>()
        for (c in chunks) {
            var pos = c.start
            while (pos < c.end) {
                val end = minOf(pos + MAX_CHUNK_SAMPLES, c.end)
                out += VadChunk(pos, end)
                pos = end
            }
        }
        return out
    }
}
