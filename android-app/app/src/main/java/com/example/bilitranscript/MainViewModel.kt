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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLDecoder

/**
 * 首页及全局协调 ViewModel（v3.2）：
 *  - 状态按更新频率分流，保障 Compose 高刷流畅
 *  - 支持可取消的视频链接提取 & 本地音视频文件离线转文字
 *  - 模型下载默认走 ModelDownloadService 前台保活服务（切后台/锁屏不中断）
 *  - 集成自由模型/引擎仓库导入、智能搭配顾问矩阵、近 3 个月前沿 ASR 实时抓取雷达与后台保活引导
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application
    private val pipeline = AppGraph.pipeline(app)
    private val historyRepo = AppGraph.history(app)
    private val settingsRepo = AppGraph.settings(app)
    private val modelManager = AppGraph.models(app)
    private val engineRegistry = AppGraph.engines(app)
    private val benchmarkStore = AppGraph.benchmarks(app)
    private val radarFetcher = AppGraph.radar(app)

    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val history: StateFlow<List<HistoryRecord>> = historyRepo.records
    val modelStatuses: StateFlow<List<ModelStatus>> = modelManager.statuses
    val inferenceEngines: StateFlow<List<InferenceEngineSpec>> = engineRegistry.engines
    val radarSnapshot: StateFlow<RadarSnapshot> = radarFetcher.snapshot
    val radarFetching: StateFlow<Boolean> = radarFetcher.fetching

    private val deviceProfile: DeviceProfile by lazy { DeviceProfiler.probe(app) }

    private val _pairingReport = MutableStateFlow(
        PairingAdvisor.evaluate(
            installedModels = listOf(ModelManager.BUNDLED_SENSEVOICE),
            engines = InferenceEngineRegistry.BUILT_IN_ENGINES,
            device = deviceProfile
        )
    )
    val pairingReport: StateFlow<PairingAdvisorReport> = _pairingReport

    private val _keepAliveStatus = MutableStateFlow(BackgroundKeepAliveHelper.inspect(app))
    val keepAliveStatus: StateFlow<BackgroundKeepAliveStatus> = _keepAliveStatus

    private val _engineDownloadProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val engineDownloadProgress: StateFlow<Map<String, Float>> = _engineDownloadProgress

    private val _auxDownloading = MutableStateFlow(false)
    val auxDownloading: StateFlow<Boolean> = _auxDownloading

    private val _videoUrl = MutableStateFlow("")
    val videoUrl: StateFlow<String> = _videoUrl

    private val _progressUi = MutableStateFlow(ProgressUi())
    val progressUi: StateFlow<ProgressUi> = _progressUi

    private val _sessionItems = MutableStateFlow<List<ResultUi>>(emptyList())
    val sessionItems: StateFlow<List<ResultUi>> = _sessionItems

    private val _resultUi = MutableStateFlow<ResultUi?>(null)
    val resultUi: StateFlow<ResultUi?> = _resultUi

    private val _summaryProgress = MutableStateFlow(SummaryProgressUi())
    val summaryProgress: StateFlow<SummaryProgressUi> = _summaryProgress

    private val _toastUi = MutableStateFlow(ToastUi())
    val toastUi: StateFlow<ToastUi> = _toastUi

    private val _updateUi = MutableStateFlow(UpdateUi())
    val updateUi: StateFlow<UpdateUi> = _updateUi

    var lastOutcome: TranscriptOutcome? = null
        private set

    private var extractJob: Job? = null
    private var summaryJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var entrySeq = 0L

    init {
        // 监听已安装模型 × 已拥有引擎变化，实时刷新右侧栏「智能搭配顾问」矩阵
        viewModelScope.launch(Dispatchers.Default) {
            combine(modelStatuses, inferenceEngines) { statuses, engines ->
                val installed = statuses.filter { it.installed }.map { it.spec }
                    .ifEmpty { listOf(ModelManager.BUNDLED_SENSEVOICE) }
                PairingAdvisor.evaluate(
                    installedModels = installed,
                    engines = engines,
                    device = deviceProfile,
                    measuredRtfs = benchmarkStore.snapshotAll()
                )
            }.collect { report ->
                _pairingReport.value = report
            }
        }

        // 当后台下载服务把选中模型更新后，自动同步顶部状态栏引擎名
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.settings.collect { cur ->
                val rec = AppGraph.recognizer(app)
                val ready = rec.ensureReady(cur)
                _progressUi.value = _progressUi.value.copy(
                    engineReady = ready,
                    engineName = rec.getEngineName(),
                    providerLabel = rec.getProviderLabel()
                )
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            historyRepo.load()
            TranscriptionPipeline.sweepCache(app)
            modelManager.refresh()
            refreshKeepAliveStatus()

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
            if (cur.radarAutoRefresh && radarFetcher.isRefreshDue(cur.radarRefreshIntervalHours)) {
                radarFetcher.fetchLive(cur.radarWindowDays)
            }
        }
    }

    fun deviceProfile(): DeviceProfile = deviceProfile

    fun refreshKeepAliveStatus() {
        _keepAliveStatus.value = BackgroundKeepAliveHelper.inspect(app)
    }

    fun recomputePairingReport() {
        viewModelScope.launch(Dispatchers.Default) {
            val installed = modelStatuses.value.filter { it.installed }.map { it.spec }
                .ifEmpty { listOf(ModelManager.BUNDLED_SENSEVOICE) }
            _pairingReport.value = PairingAdvisor.evaluate(
                installedModels = installed,
                engines = inferenceEngines.value,
                device = deviceProfile,
                measuredRtfs = benchmarkStore.snapshotAll()
            )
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

            try {
                val outcome = pipeline.extract(url) { fraction, phase ->
                    _progressUi.value = _progressUi.value.copy(
                        progress = fraction.coerceIn(0f, 1f),
                        phase = phase
                    )
                }
                _videoUrl.value = ""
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
        recomputePairingReport()
        val label = outcome.displaySourceLabel + if (outcome.usedVocalSeparation) " · 去BGM" else ""
        val nextId = "item_${++entrySeq}_${System.currentTimeMillis()}"
        val newItem = ResultUi(
            entryId = nextId,
            title = outcome.title,
            transcript = outcome.text,
            segments = outcome.segments,
            wordCount = outcome.wordCount,
            durationSec = outcome.durationSec,
            sourceLabel = label,
            platform = outcome.platform,
            elapsedMs = outcome.elapsedMs,
            bvid = outcome.bvid
        )
        _sessionItems.value = _sessionItems.value + newItem
        _resultUi.value = newItem
        _progressUi.value = _progressUi.value.copy(
            isLoading = false,
            progress = 1f,
            phase = "完成",
            startedAtMs = 0L,
            statusText = "提取完成 · $label"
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
                    source = outcome.displaySourceLabel,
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

    /**
     * 文案总结排序：
     * 将本次对话从第 1 条到最后一条所有已提取文案按顺序聚合压缩为一条完整编号文案（1. xxx / 2. xxx / 3. xxx），
     * 期间在对话底部展示橙色神经元伸缩跳动「压缩中…」动效。
     */
    fun compileOrderedSummary() {
        if (_summaryProgress.value.isCompressing) return
        val sources = _sessionItems.value.filter { !it.isSummary && it.transcript.isNotBlank() }
        if (sources.isEmpty()) {
            toast("当前对话还没有可整理的文案，请先提取视频")
            return
        }

        summaryJob?.cancel()
        summaryJob = viewModelScope.launch {
            val total = sources.size
            _summaryProgress.value = SummaryProgressUi(
                isCompressing = true,
                stage = "压缩中…",
                detail = "正在汇集本次对话第 1 ~ $total 条文案"
            )
            kotlinx.coroutines.delay(480)
            _summaryProgress.value = SummaryProgressUi(
                isCompressing = true,
                stage = "压缩中…",
                detail = "正在按时间顺序整理并编号（1. 2. 3.）"
            )
            val orderedText = withContext(Dispatchers.Default) {
                formatOrderedTranscripts(sources)
            }
            kotlinx.coroutines.delay(520)

            val totalWords = orderedText.count { !it.isWhitespace() }
            val title = "文案总结排序（共 ${total} 条）"
            val summaryItem = ResultUi(
                entryId = "summary_${++entrySeq}_${System.currentTimeMillis()}",
                title = title,
                transcript = orderedText,
                segments = emptyList(),
                wordCount = totalWords,
                durationSec = sources.sumOf { it.durationSec },
                sourceLabel = "汇总排序 · ${total}条",
                platform = "",
                elapsedMs = 0L,
                bvid = "summary_${System.currentTimeMillis()}",
                isSummary = true,
                summaryCount = total
            )
            _summaryProgress.value = SummaryProgressUi()
            _sessionItems.value = _sessionItems.value + summaryItem
            _resultUi.value = summaryItem

            if (settingsRepo.settings.value.saveHistory) {
                historyRepo.add(
                    HistoryRecord(
                        id = historyRepo.newId(),
                        bvid = summaryItem.bvid,
                        title = title,
                        text = orderedText,
                        wordCount = totalWords,
                        durationSec = summaryItem.durationSec,
                        source = "文案总结排序",
                        createdAt = System.currentTimeMillis(),
                        segments = emptyList()
                    )
                )
            }

            if (settingsRepo.settings.value.autoCopy) {
                copyText(orderedText, "已整理 $total 条文案并自动复制")
            } else {
                toast("已整理合并 $total 条文案（1 ~ $total）")
            }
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

    fun shareTranscript(target: ResultUi? = null) {
        val r = target ?: _resultUi.value ?: return
        val shareText = if (r.isSummary) r.transcript else "【${r.title}】\n\n${r.transcript}"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        app.startActivity(Intent.createChooser(intent, "分享文案").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun removeSessionItem(entryId: String) {
        val next = _sessionItems.value.filterNot { it.entryId == entryId }
        _sessionItems.value = next
        _resultUi.value = next.lastOrNull()
    }

    fun newSession() {
        summaryJob?.cancel()
        _summaryProgress.value = SummaryProgressUi()
        lastOutcome = null
        _sessionItems.value = emptyList()
        _resultUi.value = null
        _videoUrl.value = ""
        _progressUi.value = _progressUi.value.copy(
            statusText = "",
            progress = 0f,
            phase = "",
            error = null
        )
    }

    fun openHistory(record: HistoryRecord) {
        summaryJob?.cancel()
        _summaryProgress.value = SummaryProgressUi()
        val isSummaryRecord = record.bvid.startsWith("summary_") || record.source == "文案总结排序"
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
            platform = platform,
            engineDisplayName = record.source
        )
        val item = ResultUi(
            entryId = "hist_${record.id}_${++entrySeq}",
            title = record.title,
            transcript = record.text,
            segments = record.segments,
            wordCount = record.wordCount,
            durationSec = record.durationSec,
            sourceLabel = record.source,
            platform = platform,
            elapsedMs = 0L,
            bvid = record.bvid,
            isSummary = isSummaryRecord
        )
        _sessionItems.value = listOf(item)
        _resultUi.value = item
        _progressUi.value = _progressUi.value.copy(statusText = "来自历史记录", error = null)
    }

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

    // ---- 设置与辅助模型开关（人声分离 / VAD 自动补齐）----
    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            val current = settingsRepo.settings.value
            val next = transform(current)
            settingsRepo.update { next }

            val engineChanged = current.selectedModelId != next.selectedModelId ||
                current.selectedEngineId != next.selectedEngineId ||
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

    /** 开启人声分离时自动检查并 1 秒拉取 523KB GT-CRN，确保开关永远真实生效。 */
    fun toggleVocalSeparation(enable: Boolean, onModelStateChanged: () -> Unit = {}) {
        if (!enable) {
            updateSettings { it.copy(vocalSeparation = false) }
            return
        }
        viewModelScope.launch {
            val sep = AppGraph.separator(app)
            if (sep.isAvailable()) {
                updateSettings { it.copy(vocalSeparation = true) }
                toast("已开启 GT-CRN 人声分离")
            } else {
                _auxDownloading.value = true
                toast("正在补齐 GT-CRN 人声分离模型 (523 KB)…")
                val ok = withContext(Dispatchers.IO) { sep.ensureModelAvailable() }
                _auxDownloading.value = false
                if (ok) {
                    updateSettings { it.copy(vocalSeparation = true) }
                    onModelStateChanged()
                    toast("GT-CRN 模型就绪，人声分离已开启")
                } else {
                    toast("下载 GT-CRN 失败，请检查网络后重试")
                }
            }
        }
    }

    /** 开启 VAD 时自动检查并 1 秒拉取 629KB Silero VAD。 */
    fun toggleVadSegment(enable: Boolean, onModelStateChanged: () -> Unit = {}) {
        if (!enable) {
            updateSettings { it.copy(vadSegment = false) }
            return
        }
        viewModelScope.launch {
            val vad = AppGraph.vad(app)
            if (vad.isAvailable()) {
                updateSettings { it.copy(vadSegment = true) }
            } else {
                _auxDownloading.value = true
                toast("正在补齐 Silero VAD 模型 (629 KB)…")
                val ok = withContext(Dispatchers.IO) { vad.ensureModelAvailable() }
                _auxDownloading.value = false
                if (ok) {
                    updateSettings { it.copy(vadSegment = true) }
                    onModelStateChanged()
                    toast("Silero VAD 模型就绪，智能切句已开启")
                } else {
                    toast("下载 Silero VAD 失败，请检查网络后重试")
                }
            }
        }
    }

    // ---- 模型仓库（走前台保活服务高速下载 + 自由仓库导入）----
    fun selectModel(id: String) {
        val spec = modelManager.specById(id)
        if (spec?.engine == AsrEngine.EXTERNAL) {
            val currentEngine = engineRegistry.findById(settingsRepo.settings.value.selectedEngineId)
            if (currentEngine?.kind != EngineKind.LOCAL_OR_LAN_HTTP) {
                toast("该模型为 ${spec.format.label} 格式，请先在「推理引擎」接入支持它的本地服务")
                return
            }
        }
        updateSettings { it.copy(selectedModelId = id, useCloudModel = false) }
        toast("已切换模型：${spec?.name ?: id}")
    }

    /** 通过 ModelDownloadService 前台服务高速下载（切后台/锁屏不中断）。 */
    fun downloadModel(spec: AsrModelSpec) {
        refreshKeepAliveStatus()
        runCatching {
            ModelDownloadService.enqueue(app, spec.id, autoSelect = spec.engine != AsrEngine.EXTERNAL)
            val status = _keepAliveStatus.value
            if (!status.isAllReady) {
                toast("已启动 8 路后台下载；建议开启「忽略电池优化」防切后台断流")
            } else {
                toast("已启动后台高速下载：${spec.name}")
            }
        }.onFailure {
            // 极端系统限制前台服务启动时，平滑降级为协程内下载
            viewModelScope.launch {
                val ok = modelManager.download(spec)
                if (ok) {
                    toast("${spec.name} 下载完成并已启用")
                    if (spec.engine != AsrEngine.EXTERNAL) selectModel(spec.id)
                } else {
                    val reason = modelManager.lastErrorOf(spec.id)
                    toast(if (!reason.isNullOrBlank()) "${spec.name}：$reason" else "${spec.name} 下载失败")
                }
            }
        }
    }

    fun cancelModelDownload(specId: String) {
        ModelDownloadService.cancel(app, specId)
        modelManager.cancelDownload(specId)
        toast("已暂停下载（已保留断点分段）")
    }

    fun importModel(spec: AsrModelSpec, uri: Uri) = viewModelScope.launch {
        try {
            val ok = modelManager.importFromArchive(spec, uri)
            if (ok) {
                toast("${spec.name} 导入成功并已启用")
                if (spec.engine != AsrEngine.EXTERNAL) selectModel(spec.id)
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

    /** 解析任意粘贴的模型仓库链接（HuggingFace / ModelScope / GitHub / 直链）。 */
    suspend fun inspectCustomModelRepo(url: String, customName: String = ""): ModelRepoInspectResult =
        RepoImporter.inspectModelUrl(url, customName)

    /** 确认将解析出的自定义模型加入模型库（并可选立即拉起后台高速下载）。 */
    fun addCustomModel(spec: AsrModelSpec, startDownload: Boolean = true) {
        modelManager.addCustomModel(spec)
        if (startDownload && spec.files.isNotEmpty()) {
            downloadModel(spec)
        } else {
            toast("已加入模型库：${spec.name}")
        }
    }

    // ---- 推理引擎自由导入与管理 ----
    suspend fun inspectCustomEngine(
        url: String,
        customName: String = "",
        apiKey: String = "",
        defaultModel: String = ""
    ): EngineInspectResult = engineRegistry.inspectEngineUrl(url, customName, apiKey, defaultModel)

    fun addCustomEngine(spec: InferenceEngineSpec) {
        engineRegistry.addOrUpdate(spec)
        toast("已登记推理引擎：${spec.name}")
        if (spec.isDirectlyExecutable) {
            selectEngine(spec.id)
        }
    }

    fun selectEngine(engineId: String) {
        val eng = engineRegistry.findById(engineId) ?: return
        if (!eng.isDirectlyExecutable) {
            toast("「${eng.name}」为归档仓库包，需搭配本地 HTTP 服务或内置 ORT 运行")
            return
        }
        updateSettings {
            it.copy(
                selectedEngineId = eng.id,
                inferenceProvider = eng.builtInProvider?.code ?: it.inferenceProvider,
                useCloudModel = false
            )
        }
        toast("已切换推理引擎：${eng.name}")
    }

    fun removeCustomEngine(engineId: String) {
        val target = engineRegistry.findById(engineId) ?: return
        engineRegistry.remove(engineId)
        if (settingsRepo.settings.value.selectedEngineId == engineId) {
            updateSettings {
                it.copy(
                    selectedEngineId = InferenceProvider.CPU.engineId,
                    inferenceProvider = InferenceProvider.CPU.code
                )
            }
        }
        toast("已移除引擎：${target.name}")
    }

    fun pingCustomEngine(spec: InferenceEngineSpec) = viewModelScope.launch {
        toast("正在测速 ${spec.name}…")
        val ms = engineRegistry.pingEngine(spec)
        if (ms >= 0) toast("${spec.name} 连通正常（延迟 ${ms}ms）")
        else toast("${spec.name} 连接失败，请确认服务已启动")
    }

    fun downloadEngineAsset(spec: InferenceEngineSpec) = viewModelScope.launch {
        if (_engineDownloadProgress.value.containsKey(spec.id)) return@launch
        _engineDownloadProgress.value = _engineDownloadProgress.value + (spec.id to 0.02f)
        val ok = engineRegistry.downloadEngineAsset(spec) { p ->
            _engineDownloadProgress.value = _engineDownloadProgress.value + (spec.id to p)
        }
        _engineDownloadProgress.value = _engineDownloadProgress.value - spec.id
        if (ok) toast("${spec.name} 引擎包已下载到本地")
        else toast("${spec.name} 下载失败，请检查网络或直链有效性")
    }

    // ---- 右侧栏「智能搭配顾问」一键应用 ----
    fun applyPairing(eval: PairingEvaluation) {
        if (!eval.canApplyDirectly) {
            toast("当前组合暂不可直接运行：${eval.headline}")
            return
        }
        updateSettings {
            it.copy(
                selectedModelId = eval.model.id,
                selectedEngineId = eval.engine.id,
                inferenceProvider = eval.engine.builtInProvider?.code ?: it.inferenceProvider,
                numThreads = eval.recommendedThreads,
                vadSegment = eval.recommendedVad,
                vocalSeparation = eval.recommendedVocalSep,
                cohereCleanMode = eval.recommendedCohereClean,
                useCloudModel = false
            )
        }
        toast("已一键应用：${eval.model.name} + ${eval.engine.name}（${eval.recommendedThreads}核）")
    }

    // ---- 近 3 个月前沿 ASR 实时抓取雷达 ----
    fun refreshRadar(manual: Boolean = true) = viewModelScope.launch {
        val days = settingsRepo.settings.value.radarWindowDays
        val snap = radarFetcher.fetchLive(days)
        if (manual) {
            if (snap.items.isNotEmpty()) {
                toast("实时抓取完成：近 ${days} 天共发现 ${snap.items.size} 条前沿模型/引擎")
            } else {
                toast(snap.lastError ?: "未抓取到新模型，请稍后重试")
            }
        }
    }

    /** 从雷达卡片一键导入并拉起下载（模型进模型库、推理引擎进引擎库）。 */
    fun importFromRadar(item: RadarModelItem) = viewModelScope.launch {
        try {
            if (item.itemType == "ENGINE") {
                toast("正在解析推理引擎仓库 ${item.title}…")
                val res = engineRegistry.inspectEngineUrl(item.repoUrl, item.title)
                engineRegistry.addOrUpdate(res.spec)
                toast("已导入引擎：${res.spec.name}")
            } else {
                toast("正在解析模型仓库 ${item.title}…")
                val targetUrl = item.downloadChannels.firstOrNull {
                    it.contains("huggingface.co") || it.contains("hf-mirror.com") || it.contains("modelscope.cn") || it.endsWith(".tar.bz2", true)
                } ?: item.repoUrl
                val res = RepoImporter.inspectModelUrl(targetUrl, item.title)
                addCustomModel(res.spec, startDownload = res.spec.files.isNotEmpty())
            }
        } catch (e: Exception) {
            toast("导入失败：${e.message}")
        }
    }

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

    companion object {
        /**
         * 将本次对话从第 1 条到最后一条所有文案整理成标准编号汇总文本：
         * 1. 第一条完整文案
         *
         * 2. 第二条完整文案
         *
         * 3. 第三条完整文案
         */
        internal fun formatOrderedTranscripts(items: List<ResultUi>): String {
            return items
                .filter { !it.isSummary && it.transcript.isNotBlank() }
                .mapIndexed { idx, item ->
                    val cleaned = item.transcript
                        .lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                    "${idx + 1}. $cleaned"
                }
                .joinToString("\n\n")
        }
    }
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

data class SummaryProgressUi(
    val isCompressing: Boolean = false,
    val stage: String = "",
    val detail: String = ""
)

data class ResultUi(
    val entryId: String = "",
    val title: String,
    val transcript: String,
    val segments: List<TranscriptSegment>,
    val wordCount: Int,
    val durationSec: Int,
    val sourceLabel: String?,
    val platform: String,
    val elapsedMs: Long,
    val bvid: String,
    val isSummary: Boolean = false,
    val summaryCount: Int = 0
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
