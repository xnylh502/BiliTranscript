package com.example.bilitranscript

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * 共享提取管线：
 *  - 在线链接：解析链接 → 获取视频信息 → [字幕优先] → 下载音频 → 解码 PCM → [人声分离] → VAD+AI 离线听写
 *  - 本地文件：Content Uri → 解码 PCM → [人声分离] → VAD+AI 离线听写
 *
 * v3 修复与升级：
 *  - 修复 sweepCache 未清扫 `media_audio_*` 残留文件的漏洞
 *  - 真实接入 SpeechRecognizer 分段进度回调（VAD 实时显示已识别 X/Y 段）
 *  - 取消协程时立即中断下载/解码/分离/识别并自动清理临时缓存
 *  - 支持本地音视频文件一键离线转文字
 */
class TranscriptionPipeline(
    private val context: Context,
    private val downloader: BiliDownloader,
    private val recognizer: SpeechRecognizer,
    private val separator: VocalSeparator,
    private val settingsRepo: SettingsRepository
) {
    private val audioDecoder = AudioDecoder()

    /** 从视频分享链接提取文案。 */
    suspend fun extract(rawUrl: String, onProgress: ProgressCallback): TranscriptOutcome =
        withContext(Dispatchers.IO) {
            val startedAt = System.currentTimeMillis()
            val settings = settingsRepo.settings.value
            val platform = BiliDownloader.detectPlatform(rawUrl).ifEmpty { "视频" }

            onProgress(0.05f, "解析链接")
            val bvid = downloader.extractBvid(rawUrl)
                ?: throw Exception("无法从链接中识别媒体 ID，请检查链接格式（支持 B站 / 抖音 / 小红书 / 快手）")

            coroutineContext.ensureActive()
            onProgress(0.12f, "获取视频信息")
            val videoInfo = downloader.getVideoInfo(bvid)

            // ---- 字幕优先：有官方/AI字幕直接秒出，100% 准确 ----
            if (settings.subtitleFirst && !bvid.startsWith("dy_") && !bvid.startsWith("xhs_") && !bvid.startsWith("ks_")) {
                coroutineContext.ensureActive()
                onProgress(0.24f, "查找官方字幕")
                val sub = downloader.fetchSubtitle(videoInfo, settings.sessdata)
                if (sub != null && sub.text.isNotBlank()) {
                    onProgress(1f, "已获取官方字幕")
                    return@withContext TranscriptOutcome(
                        title = videoInfo.title,
                        bvid = videoInfo.bvid,
                        durationSec = videoInfo.duration,
                        text = sub.text,
                        segments = sub.segments,
                        source = TranscriptSource.SUBTITLE,
                        usedVocalSeparation = false,
                        elapsedMs = System.currentTimeMillis() - startedAt,
                        platform = platform
                    )
                }
            }

            // ---- 降级：下载音频 + 本地/云端语音识别 ----
            val audioFile = File(context.cacheDir, "media_audio_${System.currentTimeMillis()}_${videoInfo.bvid.hashCode()}.m4a")
            try {
                coroutineContext.ensureActive()
                onProgress(0.20f, "下载音频")
                val ok = downloader.downloadAudio(
                    videoInfo = videoInfo,
                    outputFile = audioFile,
                    lowBitrate = settings.lowBitrateAudio,
                    sessdata = settings.sessdata
                ) { done, total ->
                    if (total > 0) {
                        val frac = (done.toFloat() / total).coerceIn(0f, 1f)
                        val p = 0.20f + frac * 0.28f
                        onProgress(p, "下载音频 ${(frac * 100).toInt()}%")
                    }
                }
                if (!ok) throw Exception("视频音频流下载失败，请检查网络或尝试设置 Cookie")

                coroutineContext.ensureActive()
                onProgress(0.50f, "解码音频")
                val samples = audioDecoder.decodeToPcm(
                    audioFile = audioFile,
                    isCancelled = { !isActive }
                ) { p ->
                    onProgress(0.50f + p * 0.14f, "解码音频 ${(p * 100).toInt()}%")
                } ?: throw Exception("音轨解码失败，格式可能不支持")

                runRecognitionStage(
                    samples = samples,
                    title = videoInfo.title,
                    bvid = videoInfo.bvid,
                    durationSec = if (videoInfo.duration > 0) videoInfo.duration else samples.size / 16000,
                    platform = platform,
                    settings = settings,
                    startedAt = startedAt,
                    baseProgress = 0.65f,
                    onProgress = onProgress
                )
            } finally {
                if (audioFile.exists() && !audioFile.delete()) {
                    Log.w(TAG, "缓存音频删除失败: ${audioFile.absolutePath}")
                }
            }
        }

    /** 从本机选择的音频/视频文件（MP3 / M4A / WAV / MP4 / MOV 等）直接离线转文字。 */
    suspend fun extractFromLocalUri(
        uri: Uri,
        displayName: String,
        approxSizeBytes: Long = -1L,
        onProgress: ProgressCallback
    ): TranscriptOutcome = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val settings = settingsRepo.settings.value
        val cleanTitle = displayName.substringBeforeLast('.').ifBlank { "本地音视频" }

        coroutineContext.ensureActive()
        onProgress(0.08f, "解码本地音视频")
        val samples = audioDecoder.decodeUriToPcm(
            context = context,
            uri = uri,
            approxSizeBytes = approxSizeBytes,
            isCancelled = { !isActive }
        ) { p ->
            onProgress(0.08f + p * 0.24f, "解码音轨 ${(p * 100).toInt()}%")
        } ?: throw Exception("无法解码所选音视频文件，请确认文件包含有效音轨")

        runRecognitionStage(
            samples = samples,
            title = cleanTitle,
            bvid = "local_${uri.toString().hashCode()}",
            durationSec = samples.size / 16000,
            platform = "本地文件",
            settings = settings,
            startedAt = startedAt,
            baseProgress = 0.34f,
            onProgress = onProgress
        )
    }

    private suspend fun runRecognitionStage(
        samples: FloatArray,
        title: String,
        bvid: String,
        durationSec: Int,
        platform: String,
        settings: AppSettings,
        startedAt: Long,
        baseProgress: Float,
        onProgress: ProgressCallback
    ): TranscriptOutcome {
        var pcm = samples
        var curBase = baseProgress

        // ---- 可选人声分离（GT-CRN 剥离 BGM / 背景噪声）----
        if (settings.vocalSeparation && separator.isAvailable()) {
            coroutineContext.ensureActive()
            onProgress(curBase, "人声分离（去 BGM）")
            pcm = separator.separate(pcm) { p ->
                onProgress(curBase + p * 0.12f, "人声分离 ${(p * 100).toInt()}%")
            }
            curBase += 0.12f
        }

        coroutineContext.ensureActive()
        onProgress(curBase, "加载识别引擎")
        if (!recognizer.ensureReady(settings)) {
            throw Exception("识别引擎初始化失败，请检查模型文件是否完整")
        }

        val asrStart = (curBase + 0.03f).coerceAtMost(0.85f)
        val asrSpan = (0.99f - asrStart).coerceAtLeast(0.10f)
        val detailRef = AtomicReference("AI 听写中")
        var lastRealProgress = 0f

        // 仅在无真实分段回报时提供平滑呼吸推进；收到真实 VAD 分段进度后以真实进度为准
        val recognition = kotlinx.coroutines.coroutineScope {
            val tickerJob = launch(Dispatchers.Default) {
                var smooth = 0f
                while (isActive) {
                    kotlinx.coroutines.delay(250)
                    val target = maxOf(lastRealProgress, smooth + (0.95f - smooth) * 0.04f)
                    smooth = target.coerceIn(0f, 0.96f)
                    val mapped = (asrStart + smooth * asrSpan).coerceIn(asrStart, 0.98f)
                    onProgress(mapped, detailRef.get())
                }
            }
            try {
                recognizer.recognizePcm(
                    samples = pcm,
                    onProgress = { p ->
                        lastRealProgress = p.coerceIn(0f, 1f)
                        val mapped = (asrStart + lastRealProgress * asrSpan).coerceIn(asrStart, 0.99f)
                        onProgress(mapped, detailRef.get())
                    },
                    onDetail = { detail ->
                        detailRef.set(detail)
                    }
                )
            } finally {
                tickerJob.cancel()
            }
        }

        onProgress(1f, "完成")
        return TranscriptOutcome(
            title = title,
            bvid = bvid,
            durationSec = durationSec,
            text = recognition.text,
            segments = recognition.segments,
            source = recognizer.currentSource(),
            usedVocalSeparation = settings.vocalSeparation && separator.isAvailable(),
            elapsedMs = System.currentTimeMillis() - startedAt,
            platform = platform
        )
    }

    companion object {
        private const val TAG = "TranscriptionPipeline"

        private val CACHE_PREFIXES = listOf(
            "bili_audio_",
            "float_audio_",
            "media_audio_",
            "local_import_",
            "ocr_video_"
        )

        /** 启动时或用户手动清扫历史遗留的临时缓存音视频文件。 */
        fun sweepCache(context: Context): Long {
            var freed = 0L
            try {
                context.cacheDir.listFiles()?.forEach { f ->
                    if (f.isFile && CACHE_PREFIXES.any { f.name.startsWith(it) }) {
                        val len = f.length()
                        if (f.delete()) freed += len
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "清扫缓存失败: ${e.message}")
            }
            return freed
        }
    }
}
