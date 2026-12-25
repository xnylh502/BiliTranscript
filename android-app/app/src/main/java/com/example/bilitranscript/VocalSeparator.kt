package com.example.bilitranscript

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * 人声分离 / 语音增强（剥离背景音乐 BGM 与稳态噪声）。
 *
 * 实现：sherpa-onnx 自带的 **GT-CRN** 离线语音增强（`OfflineSpeechDenoiser`）。
 *
 * v3 修复点：
 *  - 使用 Semaphore(MAX_WORKERS) 严格限制并发推理路数，避免长视频一次性拉起几十路导致 OOM。
 *  - 修复 mergeChunksWithCrossfade 中的严重漂移 Bug：按 `chunk.start` 精准定位重叠区间，
 *    不再跳过首块 sample 0，不再产生每块 0.5 秒的时间轴漂移与末尾截断。
 */
class VocalSeparator(private val context: Context) {

    internal companion object {
        const val TAG = "VocalSeparator"
        const val SEPARATION_DIR = "models/separation"
        const val MODEL_ASSET = "$SEPARATION_DIR/gtcrn_simple.onnx"
        const val SAMPLE_RATE = 16_000

        /** 单块最大样本数（约 30 秒 @16kHz） */
        const val CHUNK_SAMPLES = SAMPLE_RATE * 30

        /** 块间重叠样本数（约 0.5 秒） */
        const val OVERLAP_SAMPLES = SAMPLE_RATE / 2

        /** 引擎内部并行线程数 */
        const val NUM_THREADS = 2

        /** 进度节流间隔（毫秒） */
        const val PROGRESS_INTERVAL_MS = 200L

        /** 并行推理 worker 上限（按可用 CPU 核数缩放） */
        val MAX_WORKERS: Int = max(2, min(4, Runtime.getRuntime().availableProcessors() / 2))

        internal data class ChunkPlan(
            val index: Int,
            val start: Int,
            val length: Int
        ) {
            val end: Int get() = start + length
        }

        internal fun planChunks(
            totalSamples: Int,
            chunkSamples: Int = CHUNK_SAMPLES,
            overlapSamples: Int = OVERLAP_SAMPLES
        ): List<ChunkPlan> {
            if (totalSamples <= 0) return emptyList()
            val step = (chunkSamples - overlapSamples).coerceAtLeast(1)
            val out = mutableListOf<ChunkPlan>()
            var pos = 0
            var idx = 0
            while (pos < totalSamples) {
                val end = min(pos + chunkSamples, totalSamples)
                out += ChunkPlan(idx, pos, end - pos)
                if (end >= totalSamples) break
                pos += step
                idx++
            }
            return out
        }

        /**
         * 将分块推理结果按 chunk.start 精准对齐合并，重叠段使用线性 crossfade 平滑过渡。
         * 纯函数实现，便于单元测试验证零漂移与零丢样本。
         */
        internal fun mergeChunksWithCrossfade(
            totalSamples: Int,
            chunks: List<ChunkPlan>,
            results: Map<Int, FloatArray>,
            overlapSamples: Int = OVERLAP_SAMPLES,
            onMergeProgress: ((Float) -> Unit)? = null
        ): FloatArray {
            val out = FloatArray(totalSamples)
            var outPos = 0

            for ((i, chunk) in chunks.withIndex()) {
                val enhanced = results[chunk.index] ?: continue
                val pos = chunk.start
                val overlapEnd = min(pos + overlapSamples, outPos)
                val overlapLen = (overlapEnd - pos).coerceAtLeast(0)

                if (overlapLen > 1) {
                    for (k in 0 until overlapLen) {
                        if (k >= enhanced.size) break
                        val w = k.toFloat() / (overlapLen - 1)
                        val oi = pos + k
                        if (oi < totalSamples) {
                            out[oi] = out[oi] * (1f - w) + enhanced[k] * w
                        }
                    }
                } else if (overlapLen == 1 && enhanced.isNotEmpty() && pos < totalSamples) {
                    out[pos] = enhanced[0]
                }

                // 非重叠段从 overlapLen 开始无缝写入（首块 overlapLen == 0，从 sample 0 开始写入）
                var src = overlapLen
                var dst = pos + overlapLen
                val limitDst = min(chunk.end, totalSamples)
                while (src < enhanced.size && dst < limitDst) {
                    out[dst++] = enhanced[src++]
                }
                if (dst > outPos) outPos = dst
                onMergeProgress?.invoke((i + 1).toFloat() / chunks.size)
            }
            return out
        }
    }

    @Volatile private var denoiser: OfflineSpeechDenoiser? = null

    fun isModelPresent(): Boolean = try {
        context.assets.list(SEPARATION_DIR)?.any { it.endsWith(".onnx") } == true
    } catch (_: Exception) {
        false
    }

    fun isAvailable(): Boolean = isModelPresent()

    suspend fun separate(
        samples: FloatArray,
        onProgress: ((Float) -> Unit)? = null
    ): FloatArray = withContext(Dispatchers.Default) {
        if (!isAvailable()) {
            Log.d(TAG, "人声分离未启用（模型缺失），透传原音频")
            onProgress?.invoke(1f)
            return@withContext samples
        }
        if (samples.isEmpty()) {
            onProgress?.invoke(1f)
            return@withContext samples
        }

        val engine = try {
            ensureEngine()
        } catch (e: Exception) {
            Log.e(TAG, "GT-CRN 引擎初始化失败，透传原音频: ${e.message}", e)
            onProgress?.invoke(1f)
            return@withContext samples
        }
        if (engine == null) {
            onProgress?.invoke(1f)
            return@withContext samples
        }

        try {
            if (samples.size <= CHUNK_SAMPLES) {
                onProgress?.invoke(0.3f)
                coroutineContext.ensureActive()
                val out = engine.run(samples, SAMPLE_RATE).samples
                onProgress?.invoke(1f)
                return@withContext out
            }
            separateParallel(engine, samples, onProgress)
        } catch (e: kotlinx.coroutines.CancellationException) {
            Log.i(TAG, "人声分离被取消")
            throw e
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "GT-CRN 推理 OOM，透传原音频: ${e.message}", e)
            onProgress?.invoke(1f)
            samples
        } catch (e: Exception) {
            Log.e(TAG, "GT-CRN 推理失败，透传原音频: ${e.message}", e)
            onProgress?.invoke(1f)
            samples
        }
    }

    @Synchronized
    fun release() {
        try {
            denoiser?.release()
        } catch (e: Exception) {
            Log.w(TAG, "释放 GT-CRN 引擎异常: ${e.message}")
        }
        denoiser = null
    }

    private suspend fun separateParallel(
        engine: OfflineSpeechDenoiser,
        samples: FloatArray,
        onProgress: ((Float) -> Unit)?
    ): FloatArray {
        val chunks = planChunks(samples.size)
        Log.i(TAG, "人声分离：${chunks.size} 块；MAX_WORKERS=$MAX_WORKERS × NUM_THREADS=$NUM_THREADS")

        val results = ConcurrentHashMap<Int, FloatArray>()
        val wallStart = System.currentTimeMillis()
        val completed = AtomicLong(0L)
        val ticker = ProgressTicker(onProgress)
        val gate = Semaphore(MAX_WORKERS)

        coroutineScope {
            chunks.map { chunk ->
                async(Dispatchers.Default) {
                    gate.withPermit {
                        coroutineContext.ensureActive()
                        val enhanced = engine.run(
                            samples.copyOfRange(chunk.start, chunk.end),
                            SAMPLE_RATE
                        ).samples
                        results[chunk.index] = enhanced

                        val n = completed.incrementAndGet()
                        val inflightFrac = n.toFloat() / chunks.size
                        ticker.tick(0.05f + 0.65f * inflightFrac)
                    }
                }
            }.awaitAll()
        }
        ticker.flush(0.70f)

        val out = mergeChunksWithCrossfade(samples.size, chunks, results) { p ->
            ticker.tick(0.70f + 0.30f * p, force = true)
        }

        val elapsed = System.currentTimeMillis() - wallStart
        val audioSec = samples.size.toDouble() / SAMPLE_RATE
        val realtime = audioSec / (elapsed.coerceAtLeast(1) / 1000.0)
        Log.i(TAG, "分离完成：${chunks.size} 块 / 音频 ${audioSec.toInt()}s / 墙钟 ${elapsed}ms / 相对速度 ${"%.2f".format(realtime)}x")
        ticker.finish(1f)
        return out
    }

    @Synchronized
    private fun ensureEngine(): OfflineSpeechDenoiser? {
        denoiser?.let { return it }
        return try {
            val gtcrn = OfflineSpeechDenoiserGtcrnModelConfig().apply {
                model = MODEL_ASSET
            }
            val modelCfg = OfflineSpeechDenoiserModelConfig().apply {
                this.gtcrn = gtcrn
                numThreads = NUM_THREADS
                debug = false
                provider = "cpu"
            }
            val cfg = OfflineSpeechDenoiserConfig().apply {
                model = modelCfg
            }
            val d = OfflineSpeechDenoiser(context.assets, cfg)
            denoiser = d
            Log.i(TAG, "GT-CRN 语音增强引擎就绪（并发 $MAX_WORKERS × 引擎 ${NUM_THREADS} 线程）")
            d
        } catch (e: Exception) {
            Log.e(TAG, "构建 GT-CRN 引擎失败: ${e.message}", e)
            null
        }
    }

    private class ProgressTicker(private val onProgress: ((Float) -> Unit)?) {
        @Volatile private var lastTickAt = 0L

        fun tick(progress: Float, force: Boolean = false) {
            if (onProgress == null) return
            val now = System.currentTimeMillis()
            if (!force && now - lastTickAt < PROGRESS_INTERVAL_MS) return
            lastTickAt = now
            onProgress(progress.coerceIn(0f, 1f))
        }

        fun flush(target: Float) = tick(target, force = true)
        fun finish(progress: Float) { onProgress?.invoke(progress) }
    }
}
