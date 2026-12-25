package com.example.bilitranscript

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLDecoder

/**
 * 首页及全局协调 ViewModel（v3）：
 *  - 状态按更新频率分流，保障 Compose 高刷流畅
 *  - 支持可取消的视频链接提取 & 本地音视频文件离线转文字
 *  - 集成静默 GitHub Release 更新检测与 APK 安装
 *  - 统一底部悬浮胶囊 Toast 通知
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application
    private val pipeline = AppGraph.pipeline(app)
    private val historyRepo = AppGraph.history(app)
    private val settingsRepo = AppGraph.settings(app)
    private val modelManager = AppGraph.models(app)

    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val history: StateFlow<List<HistoryRecord>> = historyRepo.records
    val modelStatuses: StateFlow<List<ModelStatus>> = modelManager.statuses

    private val _videoUrl = MutableStateFlow("")
    val videoUrl: StateFlow<String> = _videoUrl

    private val _progressUi = MutableStateFlow(ProgressUi())
    val progressUi: StateFlow<ProgressUi> = _progressUi

    private val _resultUi = MutableStateFlow<ResultUi?>(null)
    val resultUi: StateFlow<ResultUi?> = _resultUi

    private val _toastUi = MutableStateFlow(ToastUi())
    val toastUi: StateFlow<ToastUi> = _toastUi

    private val _updateUi = MutableStateFlow(UpdateUi())
    val updateUi: StateFlow<UpdateUi> = _updateUi

    var lastOutcome: TranscriptOutcome? = null
        private set

    private var extractJob: Job? = null
    private var updateDownloadJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            historyRepo.load()
            TranscriptionPipeline.sweepCache(app)
            modelManager.refresh()
            val cur = settingsRepo.settings.value
            val rec = AppGraph.recognizer(app)
            val ready = rec.ensureReady(cur)
            val engineName = rec.getEngineName()
            if (engineName.contains("已安全降级")) {
                settingsRepo.update { it.copy(selectedModelId = ModelManager.BUNDLED_SENSEVOICE.id) }
            }
            _progressUi.value = _progressUi.value.copy(
                engineReady = ready,
                engineName = engineName,
                providerLabel = rec.getProviderLabel(),
                statusText = if (ready) "引擎已就绪" else "引擎初始化失败"
            )
            if (cur.checkUpdateOnLaunch) {
                checkForUpdates(manual = false)
            }
        }
    }

    fun toast(message: String) {
        if (message.isBlank()) return
        val nextSeq = _toastUi.value.seq + 1
        _toastUi.value = ToastUi(message = message, seq = nextSeq)
    }

    fun onUrlChange(url: String) {
        _videoUrl.value = url
        if (_progressUi.value.error != null) {
            _progressUi.value = _progressUi.value.copy(error = null)
        }
    }

    fun prefill(url: String, autoStart: Boolean) {
        _videoUrl.value = url
        if (_progressUi.value.error != null) {
            _progressUi.value = _progressUi.value.copy(error = null)
        }
        if (autoStart && url.isNotBlank()) extractTranscript(url)
    }

    /** 发起链接提取任务（可随时通过 [cancelExtraction] 中断）。 */
    fun extractTranscript(overrideUrl: String? = null) {
        val url = (overrideUrl ?: _videoUrl.value).trim()
        if (url.isBlank()) {
            toast("请先粘贴视频链接")
            return
        }
        if (overrideUrl != null) _videoUrl.value = url
        if (_progressUi.value.isLoading) return

        val started = System.currentTimeMillis()
        extractJob = viewModelScope.launch {
            _progressUi.value = _progressUi.value.copy(
                isLoading = true,
                statusText = "正在解析链接…",
                progress = 0.03f,
                phase = "解析链接",
                startedAtMs = started,
                error = null
            )
            _resultUi.value = null

            try {
                val outcome = pipeline.extract(url) { fraction, phase ->
                    _progressUi.value = _progressUi.value.copy(
                        progress = fraction.coerceIn(0f, 1f),
                        phase = phase
                    )
                }
                handleOutcome(outcome)
            } catch (_: CancellationException) {
                _progressUi.value = _progressUi.value.copy(
                    isLoading = false,
                    progress = 0f,
                    phase = "",
                    startedAtMs = 0L,
                    statusText = "已取消提取"
                )
            } catch (e: Exception) {
                _progressUi.value = _progressUi.value.copy(
                    isLoading = false,
                    statusText = "",
                    progress = 0f,
                    phase = "",
                    startedAtMs = 0L,
                    error = e.message ?: "提取失败，请稍后重试"
                )
            }
        }
    }

    /** 直接从本地音频 / 视频文件（MP3 / M4A / WAV / MP4 / MOV 等）离线转文字。 */
    fun extractLocalFile(uri: Uri) {
        if (_progressUi.value.isLoading) {
            toast("当前已有提取任务正在进行")
            return
        }
        val (displayName, sizeBytes) = queryUriMeta(uri)
        val started = System.currentTimeMillis()
        extractJob = viewModelScope.launch {
            _progressUi.value = _progressUi.value.copy(
                isLoading = true,
                statusText = "正在解码本地音视频…",
                progress = 0.04f,
                phase = "读取本地文件",
                startedAtMs = started,
                error = null
            )
            _resultUi.value = null

            try {
                val outcome = pipeline.extractFromLocalUri(uri, displayName, sizeBytes) { fraction, phase ->
                    _progressUi.value = _progressUi.value.copy(
                        progress = fraction.coerceIn(0f, 1f),
                        phase = phase
                    )
                }
                handleOutcome(outcome)
            } catch (_: CancellationException) {
                _progressUi.value = _progressUi.value.copy(
                    isLoading = false,
                    progress = 0f,
                    phase = "",
                    startedAtMs = 0L,
                    statusText = "已取消提取"
                )
            } catch (e: Exception) {
                _progressUi.value = _progressUi.value.copy(
                    isLoading = false,
                    statusText = "",
                    progress = 0f,
                    phase = "",
                    startedAtMs = 0L,
                    error = e.message ?: "本地文件转写失败"
                )
            }
        }
    }

    private suspend fun handleOutcome(outcome: TranscriptOutcome) {
        lastOutcome = outcome
        _resultUi.value = ResultUi(
            title = outcome.title,
            transcript = outcome.text,
            segments = outcome.segments,
            wordCount = outcome.wordCount,
            durationSec = outcome.durationSec,
            sourceLabel = outcome.source.label,
            platform = outcome.platform,
            elapsedMs = outcome.elapsedMs,
            bvid = outcome.bvid
        )
        _progressUi.value = _progressUi.value.copy(
            isLoading = false,
            progress = 1f,
            phase = "完成",
            startedAtMs = 0L,
            statusText = "提取完成 · ${outcome.source.label}"
        )

        if (settingsRepo.settings.value.saveHistory) {
            historyRepo.add(
                HistoryRecord(
                    id = historyRepo.newId(),
                    bvid = outcome.bvid,
                    title = outcome.title,
                    text = outcome.text,
                    wordCount = outcome.wordCount,
                    durationSec = outcome.durationSec,
                    source = outcome.source.label,
                    createdAt = System.currentTimeMillis(),
                    segments = outcome.segments
                )
            )
        }

        if (settingsRepo.settings.value.autoCopy) {
            copyText(outcome.text, "提取完成，已自动复制到剪贴板")
        } else {
            toast("提取完成 · 共 ${outcome.wordCount} 字")
        }
    }

    /** 立即取消正在运行的提取任务。 */
    fun cancelExtraction() {
        if (extractJob?.isActive == true) {
            extractJob?.cancel()
            extractJob = null
            toast("已取消提取")
        }
    }

    fun copyToClipboard() {
        val text = _resultUi.value?.transcript ?: return
        copyText(text, "已复制全文到剪贴板")
    }

    fun copyText(text: String, toastMsg: String = "已复制到剪贴板") {
        if (text.isBlank()) return
        clipboard().setPrimaryClip(ClipData.newPlainText("文案", text))
        toast(toastMsg)
    }

    fun shareTranscript() {
        val r = _resultUi.value ?: return
        val shareText = "【${r.title}】\n\n${r.transcript}"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        app.startActivity(Intent.createChooser(intent, "分享文案").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun newSession() {
        lastOutcome = null
        _resultUi.value = null
        _videoUrl.value = ""
        _progressUi.value = _progressUi.value.copy(
            statusText = "",
            progress = 0f,
            phase = "",
            error = null
        )
    }

    /** 从历史打开一条记录（保留持久化的时间轴与 SRT/MD 导出能力）。 */
    fun openHistory(record: HistoryRecord) {
        val platform = when {
            record.bvid.startsWith("dy_") -> "抖音"
            record.bvid.startsWith("xhs_") -> "小红书"
            record.bvid.startsWith("ks_") -> "快手"
            record.bvid.startsWith("local_") -> "本地文件"
            record.bvid.startsWith("BV") -> "B站"
            else -> ""
        }
        lastOutcome = TranscriptOutcome(
            title = record.title,
            bvid = record.bvid,
            durationSec = record.durationSec,
            text = record.text,
            segments = record.segments,
            source = TranscriptSource.entries.firstOrNull { it.label == record.source } ?: TranscriptSource.SENSEVOICE,
            usedVocalSeparation = false,
            platform = platform
        )
        _resultUi.value = ResultUi(
            title = record.title,
            transcript = record.text,
            segments = record.segments,
            wordCount = record.wordCount,
            durationSec = record.durationSec,
            sourceLabel = record.source,
            platform = platform,
            elapsedMs = 0L,
            bvid = record.bvid
        )
        _progressUi.value = _progressUi.value.copy(statusText = "来自历史记录", error = null)
    }

    /** 用当前所选的新引擎（如 Cohere 2 Nano）重新提取一条历史视频。 */
    fun reExtractFromHistory(record: HistoryRecord): Boolean {
        val url = when {
            record.bvid.startsWith("dy_") -> runCatching { URLDecoder.decode(record.bvid.substring(3), "UTF-8") }.getOrNull()
            record.bvid.startsWith("xhs_") -> runCatching { URLDecoder.decode(record.bvid.substring(4), "UTF-8") }.getOrNull()
            record.bvid.startsWith("ks_") -> runCatching { URLDecoder.decode(record.bvid.substring(3), "UTF-8") }.getOrNull()
            record.bvid.startsWith("BV") -> "https://www.bilibili.com/video/${record.bvid}"
            else -> null
        }
        if (url.isNullOrBlank()) {
            toast("本地文件记录无法重新拉取，请重新选择文件")
            return false
        }
        prefill(url, autoStart = true)
        return true
    }

    // ---- 设置 ----
    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            val current = settingsRepo.settings.value
            val next = transform(current)
            settingsRepo.update { next }

            val engineChanged = current.selectedModelId != next.selectedModelId ||
                current.language != next.language ||
                current.numThreads != next.numThreads ||
                current.inferenceProvider != next.inferenceProvider ||
                current.vadSegment != next.vadSegment ||
                current.useCloudModel != next.useCloudModel ||
                current.cloudApiUrl != next.cloudApiUrl ||
                current.cloudModelName != next.cloudModelName
            if (!engineChanged) return@launch

            _progressUi.value = _progressUi.value.copy(engineReady = false)
            val rec = AppGraph.recognizer(app)
            val ready = withContext(Dispatchers.IO) { rec.ensureReady(next) }
            val engineName = rec.getEngineName()
            if (engineName.contains("已安全降级")) {
                settingsRepo.update { next.copy(selectedModelId = ModelManager.BUNDLED_SENSEVOICE.id) }
            }
            _progressUi.value = _progressUi.value.copy(
                engineReady = ready,
                engineName = engineName,
                providerLabel = rec.getProviderLabel()
            )
        }
    }

    // ---- 模型仓库 ----
    fun selectModel(id: String) {
        updateSettings { it.copy(selectedModelId = id, useCloudModel = false) }
        val name = modelManager.specById(id)?.name ?: id
        toast("已切换模型：$name")
    }

    fun downloadModel(spec: AsrModelSpec) = viewModelScope.launch {
        try {
            val ok = modelManager.download(spec)
            if (ok) {
                toast("${spec.name} 下载完成并已启用")
                selectModel(spec.id)
            } else {
                val reason = modelManager.lastErrorOf(spec.id)
                toast(
                    if (!reason.isNullOrBlank()) "${spec.name}：$reason"
                    else "${spec.name} 下载失败，可重试或导入压缩包"
                )
            }
        } catch (_: CancellationException) {
            toast("已取消 ${spec.name} 下载/解压")
        }
    }

    fun cancelModelDownload(specId: String) {
        modelManager.cancelDownload(specId)
        toast("已取消下载/解压")
    }

    fun importModel(spec: AsrModelSpec, uri: Uri) = viewModelScope.launch {
        try {
            val ok = modelManager.importFromArchive(spec, uri)
            if (ok) {
                toast("${spec.name} 导入成功并已启用")
                selectModel(spec.id)
            } else {
                val reason = modelManager.lastErrorOf(spec.id)
                toast(
                    if (!reason.isNullOrBlank()) "${spec.name} $reason"
                    else "${spec.name} 导入失败，请检查压缩包内容"
                )
            }
        } catch (_: CancellationException) {
            toast("已取消导入 ${spec.name}")
        }
    }

    fun deleteModel(spec: AsrModelSpec) = viewModelScope.launch {
        modelManager.delete(spec)
        toast("已删除 ${spec.name}")
        if (settingsRepo.settings.value.selectedModelId == spec.id) {
            updateSettings { it.copy(selectedModelId = ModelManager.BUNDLED_SENSEVOICE.id) }
        }
    }

    fun modelInstalledBytes(spec: AsrModelSpec): Long = modelManager.installedSizeBytes(spec)

    // ---- 应用内更新 ----
    fun checkForUpdates(manual: Boolean = false) = viewModelScope.launch {
        if (manual) _updateUi.value = _updateUi.value.copy(checking = true, error = null)
        val rel = AppUpdater.checkLatest()
        if (rel != null) {
            _updateUi.value = _updateUi.value.copy(
                release = rel,
                checking = false,
                bannerDismissed = false,
                showDialog = manual,
                error = null
            )
        } else {
            _updateUi.value = _updateUi.value.copy(checking = false)
            if (manual) toast("当前已是最新版本 v${BuildConfig.VERSION_NAME}")
        }
    }

    fun dismissUpdateBanner() {
        _updateUi.value = _updateUi.value.copy(bannerDismissed = true)
    }

    fun openUpdateDialog() {
        _updateUi.value = _updateUi.value.copy(showDialog = true, error = null)
    }

    fun closeUpdateDialog() {
        _updateUi.value = _updateUi.value.copy(showDialog = false)
    }

    fun downloadAndInstallUpdate() {
        val rel = _updateUi.value.release ?: return
        if (!rel.canDirectDownload) {
            AppUpdater.openReleasePage(app, rel.pageUrl)
            return
        }
        if (updateDownloadJob?.isActive == true) return
        updateDownloadJob = viewModelScope.launch {
            _updateUi.value = _updateUi.value.copy(downloading = true, downloadProgress = 0f, error = null)
            try {
                val apk = AppUpdater.downloadApk(app, rel) { p ->
                    _updateUi.value = _updateUi.value.copy(downloadProgress = p)
                }
                _updateUi.value = _updateUi.value.copy(downloading = false, downloadProgress = 1f, showDialog = false)
                AppUpdater.installApk(app, apk)
            } catch (_: CancellationException) {
                _updateUi.value = _updateUi.value.copy(downloading = false, downloadProgress = 0f)
            } catch (e: Exception) {
                _updateUi.value = _updateUi.value.copy(
                    downloading = false,
                    error = "下载失败：${e.message}，可点击前往浏览器下载"
                )
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        _updateUi.value = _updateUi.value.copy(downloading = false, downloadProgress = 0f)
    }

    // ---- 历史 ----
    fun deleteHistory(id: String) = viewModelScope.launch {
        historyRepo.delete(id)
        toast("已删除记录")
    }

    fun toggleFavorite(id: String) = viewModelScope.launch {
        historyRepo.toggleFavorite(id)
    }

    fun clearHistory() = viewModelScope.launch {
        historyRepo.clearAll()
        toast("已清空历史记录")
    }

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = "本地音视频"
        var size = -1L
        runCatching {
            app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst()) {
                    if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = c.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun clipboard(): ClipboardManager =
        app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
}

data class ProgressUi(
    val isLoading: Boolean = false,
    val progress: Float = 0f,
    val phase: String = "",
    val startedAtMs: Long = 0L,
    val statusText: String = "正在初始化…",
    val engineReady: Boolean = false,
    val engineName: String = "SenseVoice",
    val providerLabel: String = InferenceProvider.CPU.label,
    val error: String? = null
)

data class ResultUi(
    val title: String,
    val transcript: String,
    val segments: List<TranscriptSegment>,
    val wordCount: Int,
    val durationSec: Int,
    val sourceLabel: String?,
    val platform: String,
    val elapsedMs: Long,
    val bvid: String
) {
    val hasTimeline: Boolean get() = segments.isNotEmpty()
    val estReadMinutes: Int get() = ((wordCount + 349) / 350).coerceAtLeast(1)
}

data class ToastUi(
    val message: String = "",
    val seq: Int = 0
)

data class UpdateUi(
    val release: AppReleaseInfo? = null,
    val bannerDismissed: Boolean = false,
    val showDialog: Boolean = false,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val error: String? = null
) {
    val showBanner: Boolean get() = release != null && !bannerDismissed
}
