package com.example.bilitranscript

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.bilitranscript.data.db.LogSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlin.math.min

/** 段文件后缀：`<basename><PART_SUFFIX><index>`，例：`model.onnx.part0`。 */
private const val PART_SUFFIX = ".part"

/** 模型文件（下载用）：单文件可对应多个镜像源，逐个尝试直到成功。 */
@Serializable
data class ModelFileSpec(val filename: String, val urls: List<String>, val sizeBytes: Long) {
    /** 单 URL 的兼容构造。 */
    constructor(filename: String, url: String, sizeBytes: Long) : this(filename, listOf(url), sizeBytes)
}

/** 模型档位：用于下拉分组与详情展示。 */
enum class ModelTier(val label: String) {
    BUNDLED("内置"),
    LIGHT("轻档"),
    MID("中档"),
    HEAVY("重档")
}

/** 一个可选识别模型的元信息 */
data class AsrModelSpec(
    val id: String,
    val name: String,
    val engine: AsrEngine,
    /** true = 内置在 APK assets 里（免下载）；false = 需下载到手机存储 */
    val bundled: Boolean,
    val approxSizeMb: Int,
    val description: String,
    val files: List<ModelFileSpec> = emptyList(),
    /** 档位（轻/中/重/内置）。 */
    val tier: ModelTier = ModelTier.MID,
    /** 约 50 字的完整介绍（长按详情弹窗显示）。 */
    val longDescription: String = "",
    /**
     * 安装成功率评估（0-100）：衡量「从镜像源把模型拉下来」的难度，
     * 依据镜像数量、国内可达性、实测速度、是否需要解压等静态评估；与识别准确率无关。
     */
    val downloadReliability: Int = 0,
    /** 成功率依据的一句话说明（如「双 ModelScope 国内镜像互备」）。 */
    val reliabilityNote: String = "",
    /** true = files 里唯一文件是 tar.bz2 整包（k2-fsa 官方发布格式），下载完成后自动解压。 */
    val extractTarBz2: Boolean = false,
    /** 可选的 tar.bz2 整包回退源（当免解压直链源全部不可达时自动回退到此整包并解压）。 */
    val archiveFallbackFiles: List<ModelFileSpec> = emptyList(),
    /** 整包解压后的预估字节数（仅用于磁盘空间校验；0 表示按压缩包 2.1x 估算）。 */
    val unpackedSizeBytes: Long = 0L,
    /** true = 用户通过粘贴仓库链接自由导入的模型 */
    val custom: Boolean = false,
    /** 自定义模型的原始仓库/下载地址 */
    val sourceUrl: String = "",
    /** 底层模型格式（用于智能搭配顾问校验引擎兼容性） */
    val format: ModelFormat = ModelFormat.ONNX_SHERPA
)

@Serializable
private data class PersistedCustomModel(
    val id: String,
    val name: String,
    val engine: String,
    val approxSizeMb: Int,
    val description: String,
    val files: List<ModelFileSpec> = emptyList(),
    val tier: String = ModelTier.MID.name,
    val longDescription: String = "",
    val downloadReliability: Int = 88,
    val reliabilityNote: String = "",
    val extractTarBz2: Boolean = false,
    val sourceUrl: String = "",
    val format: String = ModelFormat.ONNX_SHERPA.name
) {
    fun toSpec(): AsrModelSpec = AsrModelSpec(
        id = id,
        name = name,
        engine = runCatching { AsrEngine.valueOf(engine) }.getOrDefault(AsrEngine.SENSEVOICE),
        bundled = false,
        approxSizeMb = approxSizeMb,
        description = description,
        files = files,
        tier = runCatching { ModelTier.valueOf(tier) }.getOrDefault(ModelTier.MID),
        longDescription = longDescription,
        downloadReliability = downloadReliability,
        reliabilityNote = reliabilityNote,
        extractTarBz2 = extractTarBz2,
        custom = true,
        sourceUrl = sourceUrl,
        format = runCatching { ModelFormat.valueOf(format) }.getOrDefault(ModelFormat.ONNX_SHERPA)
    )

    companion object {
        fun from(s: AsrModelSpec): PersistedCustomModel = PersistedCustomModel(
            id = s.id,
            name = s.name,
            engine = s.engine.name,
            approxSizeMb = s.approxSizeMb,
            description = s.description,
            files = s.files,
            tier = s.tier.name,
            longDescription = s.longDescription,
            downloadReliability = s.downloadReliability,
            reliabilityNote = s.reliabilityNote,
            extractTarBz2 = s.extractTarBz2,
            sourceUrl = s.sourceUrl,
            format = s.format.name
        )
    }
}

/** 实时下载/解压统计（用于 UI 显示）。 */
data class DownloadStats(
    /** 当前阶段（如「下载中」「解压中」）。 */
    val phase: String = "",
    /** true = 当前处于本地压缩包解压阶段。 */
    val isExtracting: Boolean = false,
    /** 当前下载/解压速度（字节/秒），滑动窗口实时速率。0 表示未知/启动期。 */
    val bytesPerSec: Long = 0L,
    /** 预计剩余秒数。-1 表示未知。 */
    val etaSec: Long = -1L,
    /** 当前正在使用的镜像域名或状态说明。 */
    val mirror: String = "",
    /** 完整文件总字节数（解压阶段为压缩包字节数）。 */
    val totalBytes: Long = 0L,
    /** 已完成字节数（解压阶段为已读压缩字节数）。 */
    val doneBytes: Long = 0L,
    /** 解压阶段已写出的解压后字节数。 */
    val outputBytes: Long = 0L
)

/** 模型在本机的状态 */
data class ModelStatus(
    val spec: AsrModelSpec,
    val installed: Boolean,
    val downloading: Boolean,
    val progress: Float,
    /** 当前下载/解压的实时统计；未在下载时为 null。 */
    val stats: DownloadStats? = null,
    /** 最近一次下载/解压/导入失败的具体原因（成功或开始重试时清空）。 */
    val lastError: String? = null
)

// =============================================================================
// ModelManager
// =============================================================================

/**
 * 模型仓库：模型**不打进 APK**，而是下载/推送到手机存储 (`filesDir/models/<id>/`)，
 * 支持官方内置目录 + 用户自由复制仓库链接导入自定义模型；
 * 采用 8 路并发 Range 分段 + OkHttp 高并发 Dispatcher(32/16) + 256KB 缓冲 + 后台前台服务保活，拉满手机带宽。
 */
class ModelManager(private val context: Context) {

    private val maxChunksPerFile = MAX_CHUNKS_PER_FILE
    private val minChunkBytes = MIN_CHUNK_BYTES
    private val maxRetriesPerChunk = MAX_RETRIES_PER_CHUNK

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val customJson = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    private val activeDownloads = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    @Volatile private var customSpecs: List<AsrModelSpec> = loadCustomSpecs()

    private val highSpeedDispatcher = Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 16
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(highSpeedDispatcher)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .connectionPool(
            ConnectionPool(
                maxIdleConnections = 24,
                keepAliveDuration = 45,
                timeUnit = TimeUnit.SECONDS
            )
        )
        .retryOnConnectionFailure(true)
        .pingInterval(15, TimeUnit.SECONDS) // HTTP/2 PING：保持长连接，防后台 NAT 杀链
        .build()

    private val probeClient: OkHttpClient = client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    // 初始状态不含重文件 IO；真实安装状态由首次 refresh() 填充。
    private val _statuses = MutableStateFlow(allSpecs().map {
        ModelStatus(spec = it, installed = false, downloading = false, progress = 0f)
    })
    val statuses: StateFlow<List<ModelStatus>> = _statuses

    private fun customStoreFile(): File = File(modelsRoot(), "custom_models.json")

    private fun loadCustomSpecs(): List<AsrModelSpec> = runCatching {
        val f = customStoreFile()
        if (!f.isFile) emptyList()
        else customJson.decodeFromString<List<PersistedCustomModel>>(f.readText()).map { it.toSpec() }
    }.getOrDefault(emptyList())

    private fun saveCustomSpecs(list: List<AsrModelSpec>) {
        runCatching {
            val f = customStoreFile()
            f.parentFile?.mkdirs()
            f.writeText(customJson.encodeToString(list.map { PersistedCustomModel.from(it) }))
        }.onFailure {
            Log.e(TAG, "保存自定义模型列表失败: ${it.message}", it)
        }
    }

    private fun allSpecs(): List<AsrModelSpec> = CATALOG + customSpecs

    // === 公开 API ===

    fun catalog(): List<AsrModelSpec> = allSpecs()

    fun specById(id: String): AsrModelSpec? = allSpecs().firstOrNull { it.id == id }

    /** 添加或更新用户通过仓库链接导入的自定义模型。 */
    @Synchronized
    fun addCustomModel(spec: AsrModelSpec) {
        val normalized = spec.copy(custom = true, bundled = false)
        customSpecs = customSpecs.filterNot { it.id == normalized.id } + normalized
        saveCustomSpecs(customSpecs)
        val existing = _statuses.value.associateBy { it.spec.id }
        _statuses.value = allSpecs().map { s ->
            existing[s.id]?.copy(spec = s, installed = isInstalled(s))
                ?: ModelStatus(spec = s, installed = isInstalled(s), downloading = false, progress = 0f)
        }
    }

    /** 移除自定义导入的模型（连带清理本地文件）。 */
    @Synchronized
    fun removeCustomModel(specId: String) {
        val target = customSpecs.firstOrNull { it.id == specId } ?: return
        cancelDownload(specId)
        modelDir(target).deleteRecursively()
        customSpecs = customSpecs.filterNot { it.id == specId }
        saveCustomSpecs(customSpecs)
        _statuses.value = _statuses.value.filterNot { it.spec.id == specId }
    }

    fun lastErrorOf(specId: String): String? = _statuses.value.firstOrNull { it.spec.id == specId }?.lastError

    /** 选中的模型若未安装或不可直接本地运行，回落到内置 SenseVoice。 */
    fun resolveUsable(selectedId: String): AsrModelSpec {
        val spec = specById(selectedId) ?: BUNDLED_SENSEVOICE
        return if (spec.engine != AsrEngine.EXTERNAL && isInstalled(spec)) spec else BUNDLED_SENSEVOICE
    }

    fun modelsRoot(): File = File(context.filesDir, "models")

    fun modelDir(spec: AsrModelSpec): File = File(modelsRoot(), spec.id)

    /** 取消正在进行的模型下载或解压（下载阶段保留 .part* 分段以便断点续传）。 */
    fun cancelDownload(specId: String) {
        activeDownloads.remove(specId)?.cancel()
        setDownloading(specId, false, 0f, null, clearError = true)
    }

    /** 计算模型目录当前占用的磁盘字节数（不含内置模型）。 */
    fun installedSizeBytes(spec: AsrModelSpec): Long {
        if (spec.bundled) return 0L
        val dir = modelDir(spec)
        if (!dir.isDirectory) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** 辅助：获取某 onnx 文件及其可选外部权重 .onnx.data 的总字节数。 */
    private fun onnxEffectiveSize(file: File): Long {
        val data = File(file.parentFile, "${file.name}.data")
        return file.length() + if (data.isFile) data.length() else 0L
    }

    /** 按「文件类型」及「合法文件大小」判断是否真实装好（防止把几 KB 的 LFS/错误网页误认为已装好）。 */
    fun isInstalled(spec: AsrModelSpec): Boolean {
        if (spec.bundled) return true
        val dir = modelDir(spec)
        if (!dir.isDirectory) return false
        val allFiles = dir.walkTopDown().filter { it.isFile && !it.name.contains(PART_SUFFIX) && !it.name.endsWith(".tmp") }.toList()
        if (allFiles.isEmpty()) return false
        val minOnnx = if (spec.custom) 5_000_000L else 50_000_000L
        return when (spec.engine) {
            AsrEngine.WHISPER -> {
                val encoder = allFiles.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                val decoder = allFiles.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                encoder != null && onnxEffectiveSize(encoder) > minOnnx &&
                        decoder != null && onnxEffectiveSize(decoder) > (if (spec.custom) 5_000_000L else 50_000_000L) &&
                        tokens != null && tokens.length() > 1_000L
            }
            AsrEngine.COHERE -> {
                val encoder = allFiles.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                val decoder = allFiles.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                encoder != null && onnxEffectiveSize(encoder) > minOnnx &&
                        decoder != null && onnxEffectiveSize(decoder) > 20_000_000L &&
                        tokens != null && tokens.length() > 10_000L
            }
            AsrEngine.FIRERED_CTC -> {
                val model = allFiles.firstOrNull { it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                model != null && onnxEffectiveSize(model) > minOnnx &&
                        tokens != null && tokens.length() > 10_000L
            }
            AsrEngine.FIRERED_AED -> {
                val encoder = allFiles.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                val decoder = allFiles.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                encoder != null && onnxEffectiveSize(encoder) > minOnnx &&
                        decoder != null && onnxEffectiveSize(decoder) > 20_000_000L &&
                        tokens != null && tokens.length() > 10_000L
            }
            AsrEngine.SENSEVOICE -> {
                val model = allFiles.firstOrNull { it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                model != null && onnxEffectiveSize(model) > minOnnx &&
                        tokens != null && tokens.length() > 1_000L
            }
            AsrEngine.PARAFORMER -> {
                val model = allFiles.firstOrNull { it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                model != null && onnxEffectiveSize(model) > minOnnx &&
                        tokens != null && tokens.length() > 1_000L
            }
            AsrEngine.TRANSDUCER -> {
                val encoder = allFiles.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                val decoder = allFiles.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
                val joiner = allFiles.firstOrNull { it.name.contains("joiner") && it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                encoder != null && onnxEffectiveSize(encoder) > 5_000_000L &&
                        decoder != null && joiner != null && tokens != null && tokens.length() > 500L
            }
            AsrEngine.NEMO_CTC, AsrEngine.DOLPHIN -> {
                val model = allFiles.firstOrNull { it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                model != null && onnxEffectiveSize(model) > 5_000_000L &&
                        tokens != null && tokens.length() > 500L
            }
            AsrEngine.MOONSHINE -> {
                val encoder = allFiles.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
                encoder != null && onnxEffectiveSize(encoder) > 5_000_000L && tokens != null
            }
            AsrEngine.QWEN3 -> {
                val conv = allFiles.firstOrNull { it.name == "conv_frontend.onnx" && it.length() > 1_000_000L }
                val encoder = allFiles.firstOrNull {
                    it.name.contains("encoder") && it.name.endsWith(".onnx") && it.length() > 10_000_000L
                }
                val decoder = allFiles.firstOrNull {
                    it.name.contains("decoder") && it.name.endsWith(".onnx") && it.length() > 50_000_000L
                }
                val merges = File(dir, "tokenizer/merges.txt")
                val vocab = File(dir, "tokenizer/vocab.json")
                conv != null && encoder != null && decoder != null &&
                        merges.length() > 100_000L && vocab.length() > 100_000L
            }
            AsrEngine.EXTERNAL -> {
                // 外部格式模型（GGUF/MNN/PTE 等）：存在 > 5MB 的权重文件即视为已下载
                allFiles.any { f ->
                    val l = f.name.lowercase()
                    (l.endsWith(".gguf") || l.endsWith(".bin") || l.endsWith(".mnn") ||
                        l.endsWith(".pte") || l.endsWith(".onnx") || l.endsWith(".safetensors")) &&
                        f.length() > 5_000_000L
                }
            }
        }
    }

    fun refresh() {
        val currentMap = _statuses.value.associateBy { it.spec.id }
        _statuses.value = allSpecs().map { s ->
            val old = currentMap[s.id]
            if (old != null) old.copy(spec = s, installed = isInstalled(s))
            else ModelStatus(spec = s, installed = isInstalled(s), downloading = false, progress = 0f)
        }
    }

    fun delete(spec: AsrModelSpec) {
        if (spec.bundled) return
        if (spec.custom) {
            removeCustomModel(spec.id)
            return
        }
        cancelDownload(spec.id)
        modelDir(spec).deleteRecursively()
        refresh()
    }

    /**
     * App 内下载模型。逐文件并行 + 单文件多段并行（带单流降级兜底），支持取消与断点续传。
     * @return 成功 true
     */
    suspend fun download(spec: AsrModelSpec): Boolean = withContext(Dispatchers.IO) {
        if (spec.bundled || (spec.files.isEmpty() && spec.archiveFallbackFiles.isEmpty())) return@withContext true
        if (activeDownloads[spec.id]?.isActive == true) {
            Log.w(TAG, "${spec.id} 已在下载或解压中，忽略重复请求")
            return@withContext false
        }
        val myJob = coroutineContext[kotlinx.coroutines.Job]
        if (myJob != null) activeDownloads[spec.id] = myJob
        val dir = modelDir(spec).apply { mkdirs() }
        setDownloading(spec.id, true, 0f, DownloadStats(phase = "准备中"), clearError = true)

        try {
            // 若用户从旧版升级且本地已有字节完全一致的备用 tar.bz2 整包，直接走带进度的解压；损坏则删除并重新拉取。
            val existingFallbackArchive = spec.archiveFallbackFiles.firstOrNull()?.let { fs ->
                val f = File(dir, fs.filename)
                if (f.isFile && fs.sizeBytes > 0 && f.length() == fs.sizeBytes) fs to f else null
            }
            if (existingFallbackArchive != null && !isInstalled(spec)) {
                val (fs, archive) = existingFallbackArchive
                Log.i(TAG, "检测到完整本地整包 ${fs.filename}，直接解压（支持进度与取消）")
                val extractedOk = tryExtractLocalArchive(spec, archive, dir, deleteOnFailure = true)
                if (extractedOk) {
                    refresh()
                    return@withContext true
                }
            }

            // 主通道：直接下载 spec.files（免解压直链，或显式整包）
            val primaryOk = try {
                downloadFileSet(spec, spec.files, dir, isTarBz2Archive = spec.extractTarBz2)
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (spec.archiveFallbackFiles.isEmpty()) throw e
                Log.w(TAG, "${spec.id} 主通道下载失败（${e.message}），自动回退到备用整包源…")
                setDownloading(
                    spec.id,
                    true,
                    0f,
                    DownloadStats(phase = "切换备用整包", mirror = "回退 gh-proxy…")
                )
                false
            }

            if (!primaryOk) {
                // 备用通道：gh-proxy / GitHub tar.bz2 整包 + 带真实进度的可取消解压
                downloadFileSet(spec, spec.archiveFallbackFiles, dir, isTarBz2Archive = true)
            } else if (!spec.extractTarBz2 && spec.archiveFallbackFiles.isNotEmpty()) {
                // 直链安装成功后清理旧版遗留的 tar.bz2 / .part*，避免多占 500MB
                cleanupStaleArchiveFiles(dir, spec.archiveFallbackFiles)
            }

            if (!isInstalled(spec)) {
                throw RuntimeException("模型文件校验不完整，请重试或手动导入压缩包")
            }
            refresh()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            Log.i(TAG, "模型下载/解压已取消: ${spec.id}")
            refresh()
            throw e
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
            Log.e(TAG, "下载/解压失败: $msg", e)
            LogSink.logError(
                bvid = null,
                stage = "download",
                message = "${spec.id}: $msg",
                throwable = e
            )
            modelDir(spec).listFiles()?.forEach { f ->
                // 清理半成品 tmp 文件；保留完整/续传用的 .part* 分段
                if (!f.name.contains(PART_SUFFIX) && f.name.endsWith(".tmp")) f.delete()
            }
            setError(spec.id, msg)
            refresh()
            false
        } finally {
            activeDownloads.remove(spec.id)
            setDownloading(spec.id, false, 0f, null, clearError = false)
        }
    }

    /** 拉取一组模型文件；若为 tar.bz2 整包则在拉取完后自动带进度解压并校验证实安装。 */
    private suspend fun downloadFileSet(
        spec: AsrModelSpec,
        files: List<ModelFileSpec>,
        dir: File,
        isTarBz2Archive: Boolean
    ) {
        if (files.isEmpty()) throw RuntimeException("未配置可用下载地址")
        val total = files.sumOf { it.sizeBytes }.coerceAtLeast(1L)
        val estimatedUnpacked = if (isTarBz2Archive) {
            spec.unpackedSizeBytes.takeIf { it > 0 } ?: (total * 21L / 10L)
        } else 0L
        val alreadyOnDisk = files.sumOf { fs ->
            val f = File(dir, fs.filename)
            val finalLen = if (f.isFile) f.length() else 0L
            val partLen = dir.listFiles()?.filter { it.isFile && it.name.startsWith("${fs.filename}$PART_SUFFIX") }
                ?.sumOf { it.length() } ?: 0L
            (finalLen + partLen).coerceAtMost(fs.sizeBytes.coerceAtLeast(0L))
        }
        val neededBytes = (total - alreadyOnDisk).coerceAtLeast(0L) + estimatedUnpacked + DISK_SAFETY_MARGIN_BYTES
        ensureEnoughDiskSpace(dir, neededBytes)

        val ticker = DownloadTicker(spec.id, total)
        val resolvedSizes = HashMap<String, Long>()

        for (fs in files) {
            currentCoroutineContext().ensureActive()
            val fastFail = !isTarBz2Archive && spec.archiveFallbackFiles.isNotEmpty()
            val (resolvedUrls, actualSize, anyReachable) = probeMirrorsAndResolve(fs.urls, fs.sizeBytes)
            if (fastFail && !anyReachable) {
                throw RuntimeException("直链镜像不可达，准备切换备用整包")
            }
            val mirror = resolvedUrls.firstOrNull()?.let { hostOf(it) } ?: ""
            resolvedSizes[fs.filename] = actualSize
            updateStats(spec.id) { it.copy(phase = "下载中", isExtracting = false, totalBytes = total, mirror = mirror) }
            if (actualSize > 0 && actualSize != fs.sizeBytes) {
                ticker.adjustTotal(actualSize - fs.sizeBytes)
            }

            // 全部镜像探测均失败时快速报错（免解压直链可立即切换备用整包）
            val finalFile = File(dir, fs.filename)
            val alreadyComplete = finalFile.exists() && isDownloadedSizeValid(finalFile.length(), fs.sizeBytes, actualSize)
            var ok = if (alreadyComplete) {
                Log.i(TAG, "${fs.filename} 已存在且大小完整，跳过")
                ticker.add(finalFile.length())
                ticker.maybeTick(force = true) { done, speed, eta ->
                    pushDownloadProgressFromValues(spec.id, ticker.totalBytes, done, speed, eta)
                }
                true
            } else {
                downloadFileParallel(
                    spec = spec,
                    fs = fs,
                    dir = dir,
                    urls = resolvedUrls,
                    actualSize = actualSize,
                    total = total,
                    ticker = ticker
                )
            }
            if (!ok) {
                Log.w(TAG, "${fs.filename} 多段 Range 下载失败，尝试单流连续下载兜底...")
                ok = downloadSingleStream(spec, fs, dir, resolvedUrls, actualSize, ticker)
            }
            if (!ok) {
                throw RuntimeException("下载文件 ${fs.filename} 失败（所有镜像均不可达或连接中断）")
            }
            LogSink.logDownload(
                modelId = spec.id,
                fileName = fs.filename,
                mirror = mirror,
                bytesTotal = actualSize.takeIf { it > 0 } ?: fs.sizeBytes,
                bytesDone = actualSize.takeIf { it > 0 } ?: fs.sizeBytes,
                success = true
            )
        }

        if (isTarBz2Archive) {
            val fs = files.first()
            val archive = File(dir, fs.filename)
            if (!archive.exists()) throw RuntimeException("模型包缺失: ${fs.filename}")
            val expectedSize = resolvedSizes[fs.filename] ?: fs.sizeBytes
            if (!isDownloadedSizeValid(archive.length(), fs.sizeBytes, expectedSize)) {
                archive.delete()
                throw RuntimeException("模型包大小异常（已自动清理，请重试下载）")
            }
            extractArchiveWithProgress(spec, archive, dir, deleteOnFailure = true)
        }
    }

    private suspend fun tryExtractLocalArchive(
        spec: AsrModelSpec,
        archive: File,
        dir: File,
        deleteOnFailure: Boolean
    ): Boolean = try {
        extractArchiveWithProgress(spec, archive, dir, deleteOnFailure)
        true
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "复用本地整包解压失败（${e.message}），已清理后改为重新下载")
        false
    }

    private suspend fun extractArchiveWithProgress(
        spec: AsrModelSpec,
        archive: File,
        dir: File,
        deleteOnFailure: Boolean
    ) {
        val archiveBytes = archive.length().coerceAtLeast(1L)
        val estimatedUnpacked = spec.unpackedSizeBytes.takeIf { it > 0 } ?: (archiveBytes * 21L / 10L)
        ensureEnoughDiskSpace(dir, estimatedUnpacked + DISK_SAFETY_MARGIN_BYTES)

        val cancelCtx = currentCoroutineContext()
        val startedAt = System.currentTimeMillis()
        var lastEmit = 0L

        Log.i(TAG, "开始解压模型包 ${archive.name} (${archiveBytes / 1024 / 1024} MB) ...")
        setDownloading(
            spec.id, true, 0f,
            DownloadStats(
                phase = "解压中",
                isExtracting = true,
                mirror = "正在解压模型包…",
                totalBytes = archiveBytes,
                doneBytes = 0L,
                outputBytes = 0L
            )
        )

        try {
            extractTarBz2(
                archive = archive,
                destDir = dir,
                onCancelCheck = { cancelCtx.ensureActive() }
            ) { compressedRead, uncompressedWritten ->
                val now = System.currentTimeMillis()
                if (now - lastEmit < 200L && compressedRead < archiveBytes) return@extractTarBz2
                lastEmit = now
                val done = compressedRead.coerceIn(0L, archiveBytes)
                val progress = (done.toFloat() / archiveBytes).coerceIn(0f, 0.99f)
                val elapsedMs = (now - startedAt).coerceAtLeast(1L)
                val speedBps = (done.toDouble() / elapsedMs * 1000.0).toLong()
                val eta = if (speedBps > 1024) ((archiveBytes - done).coerceAtLeast(0L) / speedBps) else -1L
                setDownloading(
                    spec.id,
                    true,
                    progress,
                    DownloadStats(
                        phase = "解压中",
                        isExtracting = true,
                        bytesPerSec = speedBps,
                        etaSec = eta,
                        mirror = "已解出 ${uncompressedWritten / 1024 / 1024} MB",
                        totalBytes = archiveBytes,
                        doneBytes = done,
                        outputBytes = uncompressedWritten
                    )
                )
            }
            pruneRedundantFp32(dir)
            if (!isInstalled(spec)) {
                throw RuntimeException("解压完成但缺少必要模型文件，压缩包可能不完整")
            }
            archive.delete()
            Log.i(TAG, "模型包解压并校验完成: ${archive.name}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (deleteOnFailure) {
                Log.w(TAG, "解压失败，删除损坏压缩包避免死循环重试: ${archive.name}")
                archive.delete()
            }
            throw RuntimeException("模型包解压失败：${e.message ?: "压缩包可能已损坏"}", e)
        }
    }

    private fun ensureEnoughDiskSpace(dir: File, requiredBytes: Long) {
        if (requiredBytes <= 0L) return
        val usable = dir.usableSpace
        if (usable in 1 until requiredBytes) {
            val needMb = (requiredBytes / 1024 / 1024).coerceAtLeast(1L)
            val freeMb = (usable / 1024 / 1024).coerceAtLeast(0L)
            throw RuntimeException("存储空间不足（需约 ${needMb}MB，当前可用 ${freeMb}MB）")
        }
    }

    private fun cleanupStaleArchiveFiles(dir: File, fallbackFiles: List<ModelFileSpec>) {
        val prefixes = fallbackFiles.map { it.filename }
        dir.listFiles()?.forEach { f ->
            if (f.isFile && prefixes.any { f.name == it || f.name.startsWith("$it$PART_SUFFIX") || f.name == "$it.tmp" }) {
                f.delete()
            }
        }
    }

    // ---- 导入压缩包（支持 .zip 与 .tar.bz2 / k2-fsa 官方整包）----

    suspend fun importFromArchive(spec: AsrModelSpec, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (spec.bundled) return@withContext true
        if (activeDownloads[spec.id]?.isActive == true) {
            return@withContext false
        }
        val myJob = coroutineContext[kotlinx.coroutines.Job]
        if (myJob != null) activeDownloads[spec.id] = myJob
        val dir = modelDir(spec)
        setDownloading(spec.id, true, 0f, DownloadStats(phase = "解压中", isExtracting = true), clearError = true)
        val totalSize = querySize(uri)
        val cancelCtx = currentCoroutineContext()
        val startedAt = System.currentTimeMillis()
        var lastEmit = 0L
        try {
            dir.deleteRecursively()
            dir.mkdirs()
            val resolver = context.contentResolver
            val displayName = queryDisplayName(uri)
            val input = resolver.openInputStream(uri) ?: throw RuntimeException("无法打开所选文件")
            val isTarBz2 = displayName.endsWith(".tar.bz2", true) || displayName.endsWith(".tbz2", true) ||
                    displayName.endsWith(".bz2", true)
            val onProgress: (Long, Long) -> Unit = { compressedRead, outputBytes ->
                val now = System.currentTimeMillis()
                if (now - lastEmit >= 200L || (totalSize > 0 && compressedRead >= totalSize)) {
                    lastEmit = now
                    reportImportProgress(spec.id, compressedRead, totalSize, outputBytes, now - startedAt)
                }
            }
            val extracted = input.use { stream ->
                if (isTarBz2) {
                    extractTarBz2Stream(
                        input = stream,
                        destDir = dir,
                        onCancelCheck = { cancelCtx.ensureActive() },
                        onProgress = onProgress
                    )
                } else {
                    extractZipStream(
                        input = stream,
                        destDir = dir,
                        onCancelCheck = { cancelCtx.ensureActive() },
                        onProgress = onProgress
                    )
                }
            }
            if (extracted == 0) throw RuntimeException("压缩包里没有可用的模型文件")
            pruneRedundantFp32(dir)
            if (!isInstalled(spec)) throw RuntimeException("导入后仍缺少必要文件，请确认压缩包内容与所选模型一致")
            refresh()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            dir.deleteRecursively()
            refresh()
            throw e
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "压缩包格式不支持或已损坏"
            Log.e(TAG, "导入失败: $msg", e)
            dir.deleteRecursively()
            setError(spec.id, "导入失败：$msg")
            refresh()
            false
        } finally {
            activeDownloads.remove(spec.id)
            setDownloading(spec.id, false, 0f, null, clearError = false)
        }
    }

    /** 导入进度：按真实「已读压缩字节 / 压缩包大小」计算，单调推进 0%→99%。 */
    private fun reportImportProgress(
        specId: String,
        compressedRead: Long,
        totalSize: Long,
        outputBytes: Long,
        elapsedMs: Long
    ) {
        val safeElapsed = elapsedMs.coerceAtLeast(1L)
        val speedBps = (compressedRead.toDouble() / safeElapsed * 1000.0).toLong()
        val progress = if (totalSize > 0) (compressedRead.toFloat() / totalSize).coerceIn(0f, 0.99f) else 0f
        val eta = if (totalSize > 0 && speedBps > 1024) ((totalSize - compressedRead).coerceAtLeast(0L) / speedBps) else -1L
        setDownloading(
            specId,
            true,
            progress,
            DownloadStats(
                phase = "解压中",
                isExtracting = true,
                bytesPerSec = speedBps,
                etaSec = eta,
                mirror = "已解出 ${outputBytes / 1024 / 1024} MB",
                totalBytes = totalSize.coerceAtLeast(0L),
                doneBytes = if (totalSize > 0) compressedRead.coerceAtMost(totalSize) else compressedRead,
                outputBytes = outputBytes
            )
        )
    }

    /** 记录底层输入流已读取的压缩字节数，用于精确汇报解压进度（0%→100%）。 */
    private class CountingInputStream(delegate: InputStream) : FilterInputStream(delegate) {
        @Volatile
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) bytesRead += n.toLong()
            return n
        }

        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0) bytesRead += skipped
            return skipped
        }
    }

    /**
     * 流式解压 zip。路径规则与 [extractTarBz2Stream] 一致：剥掉单层顶层目录、保留子目录结构、
     * 跳过 macOS 元数据（._*）与 test_wavs。返回提取的文件数。
     */
    private fun extractZipStream(
        input: InputStream,
        destDir: File,
        onCancelCheck: () -> Unit = {},
        onProgress: (compressedRead: Long, uncompressedWritten: Long) -> Unit
    ): Int {
        var extracted = 0
        var outputBytes = 0L
        val counting = CountingInputStream(input)
        val destPrefix = destDir.canonicalPath.let { if (it.endsWith(File.separator)) it else it + File.separator }
        ZipInputStream(BufferedInputStream(counting, EXTRACT_IO_BUFFER_BYTES)).use { zis ->
            var entry = zis.nextEntry
            val buf = ByteArray(128 * 1024)
            while (entry != null) {
                onCancelCheck()
                val rel = archiveEntryRelPath(entry.name)
                if (!entry.isDirectory && rel != null) {
                    val outFile = File(destDir, rel)
                    if (outFile.canonicalPath.startsWith(destPrefix)) {
                        outFile.parentFile?.mkdirs()
                        BufferedOutputStream(outFile.outputStream(), 128 * 1024).use { out ->
                            var n: Int
                            while (zis.read(buf).also { n = it } != -1) {
                                onCancelCheck()
                                out.write(buf, 0, n)
                                outputBytes += n
                                onProgress(counting.bytesRead, outputBytes)
                            }
                        }
                        extracted++
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        onProgress(counting.bytesRead, outputBytes)
        return extracted
    }

    /**
     * 流式解压 tar.bz2（k2-fsa 官方模型整包格式）。返回提取的文件数。
     * 支持多流拼接（pbzip2 / lbzip2）、实时压缩字节进度与协程取消检查。
     */
    private fun extractTarBz2Stream(
        input: InputStream,
        destDir: File,
        onCancelCheck: () -> Unit = {},
        onProgress: (compressedRead: Long, uncompressedWritten: Long) -> Unit
    ): Int {
        var extracted = 0
        var outputBytes = 0L
        val counting = CountingInputStream(input)
        val destPrefix = destDir.canonicalPath.let { if (it.endsWith(File.separator)) it else it + File.separator }
        TarArchiveInputStream(
            BZip2CompressorInputStream(
                BufferedInputStream(counting, EXTRACT_IO_BUFFER_BYTES),
                true // decompressConcatenated：兼容 pbzip2 / lbzip2 生成的多流 bz2
            )
        ).use { tar ->
            var entry = tar.nextEntry
            val buf = ByteArray(EXTRACT_IO_BUFFER_BYTES)
            while (entry != null) {
                onCancelCheck()
                val rel = archiveEntryRelPath(entry.name)
                if (!entry.isDirectory && rel != null) {
                    val outFile = File(destDir, rel)
                    if (outFile.canonicalPath.startsWith(destPrefix)) {
                        outFile.parentFile?.mkdirs()
                        BufferedOutputStream(outFile.outputStream(), EXTRACT_IO_BUFFER_BYTES).use { out ->
                            var n: Int
                            while (tar.read(buf).also { n = it } != -1) {
                                onCancelCheck()
                                out.write(buf, 0, n)
                                outputBytes += n
                                onProgress(counting.bytesRead, outputBytes)
                            }
                        }
                        extracted++
                    }
                }
                entry = tar.nextEntry
            }
        }
        onProgress(counting.bytesRead, outputBytes)
        return extracted
    }

    /** 解压/导入后清理：同目录若有 `X.int8.onnx` 又有 fp32 的 `X.onnx`，删 fp32 版省空间。 */
    private fun pruneRedundantFp32(dir: File) {
        dir.walkTopDown().filter { it.isFile && it.name.endsWith(".int8.onnx") }.forEach { int8 ->
            val fp32 = File(int8.parentFile, int8.name.removeSuffix(".int8.onnx") + ".onnx")
            if (fp32.exists() && fp32.length() > int8.length()) {
                Log.i(TAG, "删除冗余 fp32 模型（保留 int8）: ${fp32.name} (${fp32.length() / 1024 / 1024}MB)")
                fp32.delete()
            }
        }
    }

    /** 就地解压模型目录里的 tar.bz2 整包（下载通道的解压步骤）。 */
    private fun extractTarBz2(
        archive: File,
        destDir: File,
        onCancelCheck: () -> Unit = {},
        onProgress: (compressedRead: Long, uncompressedWritten: Long) -> Unit = { _, _ -> }
    ) {
        archive.inputStream().use { input ->
            val n = extractTarBz2Stream(input, destDir, onCancelCheck, onProgress)
            if (n == 0) throw RuntimeException("模型包解压失败：未提取到文件")
        }
    }

    private fun queryDisplayName(uri: Uri): String = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else ""
        } ?: ""
    } catch (e: Exception) { "" }

    // =============================================================================
    // 关键：单文件多段并行下载
    // =============================================================================

    /** 进度快照：封装每段的本段字节进度 → 通过 ticker 安全合并到全局进度，采用滑动窗口计算真实实时网速。 */
    private class DownloadTicker(val specId: String, initialTotalBytes: Long) {
        @Volatile var lastEmitAt: Long = 0
        @Volatile var wallStart: Long = System.currentTimeMillis()
        @Volatile var totalBytes: Long = initialTotalBytes
        val globalDone = AtomicLong(0L)
        private val sessionDone = AtomicLong(0L)
        @Volatile private var windowStartAt: Long = System.currentTimeMillis()
        @Volatile private var windowStartBytes: Long = 0L
        @Volatile private var smoothedBps: Long = 0L

        /** 本次下载新写入字节（计入速度与总进度）。 */
        fun add(deltaBytes: Long) {
            if (deltaBytes <= 0L) return
            globalDone.addAndGet(deltaBytes)
            sessionDone.addAndGet(deltaBytes)
        }

        /** 断点续传已有字节（计入总进度，但不虚增本次瞬时网速）。 */
        fun addResumed(existingBytes: Long) {
            if (existingBytes <= 0L) return
            globalDone.addAndGet(existingBytes)
        }

        /** 单流兜底前重置进度，避免沿用失败的分段计数跳到 100%。 */
        fun resetForSingleStream(fileExpectedBytes: Long) {
            globalDone.set(0L)
            sessionDone.set(0L)
            if (fileExpectedBytes > 0) totalBytes = fileExpectedBytes
            val now = System.currentTimeMillis()
            wallStart = now
            windowStartAt = now
            windowStartBytes = 0L
            smoothedBps = 0L
            lastEmitAt = 0L
        }

        /** 探测到文件真实大小与声明不符时修正总量。 */
        fun adjustTotal(deltaBytes: Long) {
            totalBytes = (totalBytes + deltaBytes).coerceAtLeast(1L)
        }

        /**
         * 每 200ms 才会更新 UI。force=true 跳过节流。
         * 使用 1.2s 滑动窗口 + 指数平滑，切换后台/恢复后网速与 ETA 始终精准不虚高。
         */
        fun maybeTick(force: Boolean = false, onTick: (doneBytes: Long, speedBps: Long, etaSec: Long) -> Unit) {
            val now = System.currentTimeMillis()
            if (!force && now - lastEmitAt < 200) return
            val done = globalDone.get().coerceAtMost(totalBytes)
            val sess = sessionDone.get()
            val winElapsed = (now - windowStartAt).coerceAtLeast(1L)
            val winDelta = (sess - windowStartBytes).coerceAtLeast(0L)
            val instantBps = (winDelta.toDouble() / winElapsed * 1000.0).toLong()
            if (winElapsed >= 1200L) {
                smoothedBps = if (smoothedBps <= 0L) instantBps else ((smoothedBps * 0.45) + (instantBps * 0.55)).toLong()
                windowStartAt = now
                windowStartBytes = sess
            } else if (smoothedBps <= 0L) {
                smoothedBps = instantBps
            }
            val speedBps = smoothedBps.coerceAtLeast(0L)
            val remaining = (totalBytes - done).coerceAtLeast(0L)
            val eta = if (speedBps > 1024L) (remaining / speedBps) else -1L
            lastEmitAt = now
            onTick(done, speedBps, eta)
        }
    }

    private suspend fun downloadFileParallel(
        spec: AsrModelSpec,
        fs: ModelFileSpec,
        dir: File,
        urls: List<String>,
        actualSize: Long,
        total: Long,
        ticker: DownloadTicker
    ): Boolean {
        val finalFile = File(dir, fs.filename)
        // 文件名可能带子目录（如 Qwen3 的 tokenizer/merges.txt），先建父目录
        finalFile.parentFile?.mkdirs()

        // 已有完整文件（有精确大小时严格比对）就直接跳过
        if (finalFile.exists() && isDownloadedSizeValid(finalFile.length(), fs.sizeBytes, actualSize)) {
            Log.i(TAG, "${fs.filename} 已存在且大小完整，跳过")
            ticker.addResumed(finalFile.length())
            ticker.maybeTick(force = true) { done, speed, eta ->
                pushDownloadProgressFromValues(spec.id, ticker.totalBytes, done, speed, eta)
            }
            return true
        }

        // 清理可能超长的异常旧分段，防止续传写出损坏文件
        val chunks = planChunks(actualSize)
        Log.i(TAG, "${fs.filename} 切分为 ${chunks.size} 段 (size=$actualSize)")

        var alreadyDone = 0L
        for (chunk in chunks) {
            val part = chunkFile(dir, fs.filename, chunk.index)
            if (part.exists()) {
                if (part.length() > chunk.length) {
                    Log.w(TAG, "发现异常超长分段 ${part.name} (${part.length()} > ${chunk.length})，删除重下")
                    part.delete()
                } else {
                    alreadyDone += part.length()
                }
            }
        }
        if (alreadyDone > 0) ticker.addResumed(alreadyDone)

        val results: List<Boolean> = coroutineScope {
            chunks.map { chunk ->
                async(Dispatchers.IO) {
                    downloadChunkWithFallback(
                        spec = spec,
                        fs = fs,
                        dir = dir,
                        urls = urls,
                        chunk = chunk,
                        ticker = ticker,
                        tellTickerOnEntry = false
                    )
                }
            }.awaitAll()
        }

        if (results.all { it }) {
            // 合并所有段文件 → finalFile（严格校验每一段长度）
            try {
                mergeChunks(dir, fs.filename, chunks)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "${fs.filename} 合并失败: ${e.message}")
                finalFile.delete()
                return false
            }
            if (!isDownloadedSizeValid(finalFile.length(), fs.sizeBytes, actualSize)) {
                Log.w(TAG, "${fs.filename} 合并后大小不符 (got ${finalFile.length()} expected=$actualSize / declared=${fs.sizeBytes})")
                finalFile.delete()
                return false
            }
            Log.i(TAG, "${fs.filename} 下载完成 (${finalFile.length()} bytes)")
            ticker.maybeTick(force = true) { done, speed, eta ->
                pushDownloadProgressFromValues(spec.id, ticker.totalBytes, done, speed, eta)
            }
            return true
        }
        return false
    }

    /** 单段下载：按镜像顺序重试，每镜像用指数退避（200ms→4s）。 */
    private suspend fun downloadChunkWithFallback(
        spec: AsrModelSpec,
        fs: ModelFileSpec,
        dir: File,
        urls: List<String>,
        chunk: ChunkRange,
        ticker: DownloadTicker,
        tellTickerOnEntry: Boolean = true
    ): Boolean {
        var lastError: Exception? = null
        val chunkDone = AtomicLong(
            if (chunkFile(dir, fs.filename, chunk.index).exists())
                chunkFile(dir, fs.filename, chunk.index).length().coerceAtMost(chunk.length)
            else 0L
        )
        if (tellTickerOnEntry && chunkDone.get() > 0) {
            ticker.add(chunkDone.get())
        }
        for (url in urls) {
            for (attempt in 1..maxRetriesPerChunk) {
                try {
                    currentCoroutineContext().ensureActive()
                    downloadChunkOnce(
                        url = url,
                        fs = fs,
                        dir = dir,
                        chunk = chunk,
                        ticker = ticker,
                        chunkDone = chunkDone
                    )
                    return true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    val backoffMs = (200L * (1L shl (attempt - 1))).coerceAtMost(4_000L)
                    Log.w(TAG, "chunk[${chunk.index}] retry attempt=$attempt mirror=${hostOf(url)}: ${e.message}; sleep ${backoffMs}ms")
                    delay(backoffMs)
                }
            }
            Log.w(TAG, "chunk[${chunk.index}] mirror=${hostOf(url)} exhausted, trying next mirror")
        }
        Log.e(TAG, "chunk[${chunk.index}] all mirrors failed: ${lastError?.message}")
        return false
    }

    /**
     * 一次段下载：发 Range 请求 → RandomAccessFile seek 到已有偏移 → 写 → 校验完整性。
     */
    private suspend fun downloadChunkOnce(
        url: String,
        fs: ModelFileSpec,
        dir: File,
        chunk: ChunkRange,
        ticker: DownloadTicker,
        chunkDone: AtomicLong
    ) {
        val partFile = chunkFile(dir, fs.filename, chunk.index)
        var existing = if (partFile.exists()) partFile.length() else 0L
        if (existing > chunk.length) {
            partFile.delete()
            existing = 0L
        }
        if (existing == chunk.length) return  // 段已经完整下完

        val startByte = chunk.start + existing
        val endByte = chunk.start + chunk.length - 1

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 BiliTranscript/3")
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$startByte-$endByte")

        val call = client.newCall(reqBuilder.build())
        call.execute().use { resp ->
            when (resp.code) {
                206 -> {
                    val rangeStart = resp.header("Content-Range")
                        ?.substringAfter("bytes ")
                        ?.substringBefore("-")
                        ?.toLongOrNull()
                    if (rangeStart != null && rangeStart != startByte) {
                        throw RuntimeException("Content-Range 起点不符: got $rangeStart, want $startByte")
                    }
                }
                200 -> {
                    if (chunk.start != 0L || existing != 0L) {
                        throw RuntimeException("HTTP 200: 服务器不支持 Range（忽略分段/续传请求）")
                    }
                }
                else -> throw RuntimeException("HTTP ${resp.code}")
            }
            val body = resp.body ?: throw RuntimeException("empty body")

            RandomAccessFile(partFile, "rw").use { raf ->
                raf.seek(existing)
                body.byteStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    var n: Int
                    var totalReadForChunk = existing
                    val targetChunkLength = chunk.length
                    while (input.read(buf).also { n = it } != -1) {
                        currentCoroutineContext().ensureActive()
                        // 无论 200 还是 206，都严禁写入超过本段目标长度，防止异常 CDN 污染 .part 文件
                        val remainingInChunk = targetChunkLength - totalReadForChunk
                        if (remainingInChunk <= 0) break
                        val toWrite = n.toLong().coerceAtMost(remainingInChunk).toInt()

                        raf.write(buf, 0, toWrite)
                        val delta = toWrite.toLong()
                        totalReadForChunk += delta
                        chunkDone.addAndGet(delta)
                        ticker.add(delta)
                        ticker.maybeTick(force = false) { done, speed, eta ->
                            pushDownloadProgressFromValues(
                                specId = ticker.specId,
                                total = ticker.totalBytes,
                                done = done,
                                speedBps = speed,
                                etaSec = eta
                            )
                        }
                        if (totalReadForChunk >= targetChunkLength) {
                            break
                        }
                    }
                    if (targetChunkLength > 0 && totalReadForChunk < targetChunkLength) {
                        throw IOException("分段提前中断: got $totalReadForChunk, want $targetChunkLength")
                    }
                }
            }
        }
    }

    /**
     * 单流连续下载兜底（当服务器/镜像源不支持 HTTP Range 206 时使用）。
     */
    private suspend fun downloadSingleStream(
        spec: AsrModelSpec,
        fs: ModelFileSpec,
        dir: File,
        urls: List<String>,
        actualSize: Long,
        ticker: DownloadTicker
    ): Boolean {
        val finalFile = File(dir, fs.filename)
        val expected = actualSize.takeIf { it > 0 } ?: fs.sizeBytes
        var lastErr: Exception? = null
        for (url in urls) {
            try {
                currentCoroutineContext().ensureActive()
                ticker.resetForSingleStream(expected)
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 BiliTranscript/3")
                    .header("Accept-Encoding", "identity")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 206) throw RuntimeException("HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("empty body")
                    val tempFile = File(dir, "${fs.filename}.tmp")
                    if (tempFile.exists()) tempFile.delete()
                    BufferedOutputStream(tempFile.outputStream(), 128 * 1024).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(256 * 1024)
                            var n: Int
                            while (input.read(buf).also { n = it } != -1) {
                                currentCoroutineContext().ensureActive()
                                out.write(buf, 0, n)
                                ticker.add(n.toLong())
                                ticker.maybeTick(force = false) { done, speed, eta ->
                                    pushDownloadProgressFromValues(spec.id, ticker.totalBytes, done, speed, eta)
                                }
                            }
                        }
                    }
                    val downloadedSize = tempFile.length()
                    if (!isDownloadedSizeValid(downloadedSize, fs.sizeBytes, actualSize)) {
                        tempFile.delete()
                        throw RuntimeException("单流下载大小不符 (got $downloadedSize, expected=$expected)")
                    }
                    if (tempFile.renameTo(finalFile) || (finalFile.delete() && tempFile.renameTo(finalFile))) {
                        Log.i(TAG, "单流下载成功: ${fs.filename}")
                        return true
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastErr = e
                Log.w(TAG, "镜像 ${hostOf(url)} 单流下载失败: ${e.message}")
            }
        }
        Log.e(TAG, "所有镜像单流下载均失败: ${lastErr?.message}")
        return false
    }

    private fun pushDownloadProgressFromValues(
        specId: String,
        total: Long,
        done: Long,
        speedBps: Long,
        etaSec: Long
    ) {
        val progress = (done.toFloat() / total).coerceIn(0f, 1f)
        val mirror = _statuses.value.firstOrNull { it.spec.id == specId }?.stats?.mirror ?: ""
        setDownloading(
            specId, true, progress,
            DownloadStats(
                phase = "下载中",
                isExtracting = false,
                bytesPerSec = speedBps,
                etaSec = etaSec,
                mirror = mirror,
                totalBytes = total,
                doneBytes = done
            )
        )
    }

    // =============================================================================
    // 镜像直链解析与测速
    // =============================================================================

    private data class MirrorProbe(
        val originalUrl: String,
        val latencyMs: Long,
        val totalSizeBytes: Long,
        val ok: Boolean
    )

    /**
     * 发送 Range: bytes=0-0 探测（使用短超时 probeClient，不可达镜像 6–10s 快速失败）：
     * 1. 确认镜像可达（跟随 302/308 验证整条链路），并测量延迟用于排序
     * 2. 从 Content-Range / Content-Length 提取文件精准字节数
     * 3. 返回按延迟升序的**原始镜像 URL** 列表（避免签名直链中途过期 403）
     */
    private suspend fun probeMirrorsAndResolve(urls: List<String>, fallbackSize: Long): Triple<List<String>, Long, Boolean> = coroutineScope {
        val probes: List<Deferred<MirrorProbe>> = urls.map { url ->
            async(Dispatchers.IO) {
                val t0 = System.currentTimeMillis()
                var latency = Long.MAX_VALUE
                var size = -1L
                var ok = false
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 BiliTranscript/3")
                        .header("Range", "bytes=0-0")
                        .build()
                    probeClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful || resp.code == 206) {
                            ok = true
                            latency = System.currentTimeMillis() - t0
                            val rangeHeader = resp.header("Content-Range")
                            if (rangeHeader != null && rangeHeader.contains("/")) {
                                size = rangeHeader.substringAfter("/").toLongOrNull() ?: -1L
                            }
                            if (size <= 0) {
                                size = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "镜像探测失败 ${hostOf(url)}: ${e.message}")
                }
                MirrorProbe(url, latency, size, ok)
            }
        }
        val results = probes.awaitAll()
        val okProbes = results.filter { it.ok }.sortedBy { it.latencyMs }
        val failedProbes = results.filter { !it.ok }

        val sortedUrls = (okProbes.map { it.originalUrl } + failedProbes.map { it.originalUrl }).distinct()
        val detectedSize = okProbes.firstOrNull { it.totalSizeBytes > 0 }?.totalSizeBytes ?: fallbackSize

        Log.i(TAG, "镜像解析探测完成: 发现 ${okProbes.size}/${results.size} 个可用通道, 精确大小=$detectedSize bytes")
        Triple(sortedUrls, detectedSize, okProbes.isNotEmpty())
    }

    // =============================================================================
    // 切分与合并
    // =============================================================================

    /** 一段下载的字节范围。 */
    private data class ChunkRange(
        val index: Int,
        val start: Long,           // 包含
        val length: Long           // 字节数
    )

    /** 段文件命名：`<basename>.part<N>`。 */
    private fun chunkFile(dir: File, filename: String, index: Int): File {
        val name = "$filename$PART_SUFFIX$index"
        return File(dir, name)
    }

    /** 按文件大小切分。 */
    private fun planChunks(fileSize: Long): List<ChunkRange> {
        if (fileSize <= 0) {
            return listOf(ChunkRange(0, 0, 0))
        }
        val wantCount = maxChunksPerFile.coerceAtLeast(1)
        val chunkLen = (fileSize + wantCount - 1) / wantCount
        val targetCount = if (chunkLen < minChunkBytes) 1 else wantCount.coerceAtMost(
            (fileSize / minChunkBytes).toInt().coerceAtLeast(1)
        )
        val realChunkLen = (fileSize + targetCount - 1) / targetCount
        val out = mutableListOf<ChunkRange>()
        var pos = 0L
        var idx = 0
        while (pos < fileSize) {
            val len = min(realChunkLen, fileSize - pos)
            out += ChunkRange(idx, pos, len)
            pos += len
            idx++
        }
        return out
    }

    /**
     * 把所有 `.part<N>` 顺序合并到 finalFile，严格校验每一段存在且字节数精确匹配。
     */
    private suspend fun mergeChunks(dir: File, filename: String, chunks: List<ChunkRange>) {
        for (chunk in chunks) {
            val part = chunkFile(dir, filename, chunk.index)
            if (!part.exists()) {
                throw IOException("合并失败：缺少分段 ${part.name}")
            }
            if (chunk.length > 0 && part.length() != chunk.length) {
                throw IOException("合并失败：分段 ${part.name} 大小不符 (${part.length()} != ${chunk.length})")
            }
        }
        val finalFile = File(dir, filename)
        val tempMerged = File(dir, "$filename.merge.tmp")
        if (tempMerged.exists()) tempMerged.delete()
        BufferedOutputStream(tempMerged.outputStream(), 256 * 1024).use { out ->
            val buf = ByteArray(256 * 1024)
            for (chunk in chunks) {
                val part = chunkFile(dir, filename, chunk.index)
                part.inputStream().use { input ->
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        currentCoroutineContext().ensureActive()
                        out.write(buf, 0, n)
                    }
                }
            }
        }
        if (!(tempMerged.renameTo(finalFile) || (finalFile.delete() && tempMerged.renameTo(finalFile)))) {
            tempMerged.delete()
            throw IOException("合并后重命名失败: $filename")
        }
        for (chunk in chunks) {
            chunkFile(dir, filename, chunk.index).delete()
        }
    }

    // =============================================================================
    // 私有工具
    // =============================================================================

    private fun querySize(uri: Uri): Long = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && c.moveToFirst()) c.getLong(idx) else -1L
        } ?: -1L
    } catch (e: Exception) { -1L }

    /** 进度更新入口。 */
    private fun setDownloading(
        id: String,
        downloading: Boolean,
        progress: Float,
        stats: DownloadStats?,
        clearError: Boolean = false
    ) {
        _statuses.value = _statuses.value.map {
            if (it.spec.id == id) it.copy(
                installed = if (!downloading) isInstalled(it.spec) else it.installed,
                downloading = downloading,
                progress = progress,
                stats = stats,
                lastError = if (clearError) null else it.lastError
            ) else it
        }
    }

    private fun setError(id: String, error: String?) {
        _statuses.value = _statuses.value.map {
            if (it.spec.id == id) it.copy(lastError = error) else it
        }
    }

    /** 更新当前下载的统计字段（速度/ETA/镜像）而不重置 downloading flag。 */
    private fun updateStats(id: String, transform: (DownloadStats) -> DownloadStats) {
        _statuses.value = _statuses.value.map {
            if (it.spec.id == id) {
                val cur = it.stats ?: DownloadStats()
                it.copy(stats = transform(cur))
            } else it
        }
    }

    private fun hostOf(url: String): String =
        try { java.net.URI(url).host ?: url } catch (e: Exception) { url }

    companion object {
        private const val TAG = "ModelManager"

        /** 单文件最多并行段数（8 路并发 Range 分段，配合 OkHttp Dispatcher 32/16 拉满宽带）。 */
        private const val MAX_CHUNKS_PER_FILE = 8

        /** 每段最小大小；小文件就不要分了。 */
        private const val MIN_CHUNK_BYTES = 4L * 1024 * 1024  // 4 MB

        /** 每段在切到下一镜像前最多重试次数。 */
        private const val MAX_RETRIES_PER_CHUNK = 3

        /** 解压 I/O 缓冲大小（256KB 降低 Android 闪存系统调用开销）。 */
        private const val EXTRACT_IO_BUFFER_BYTES = 256 * 1024

        /** 预留磁盘安全余量（64MB）。 */
        private const val DISK_SAFETY_MARGIN_BYTES = 64L * 1024 * 1024

        private const val HF_MIRROR = "https://hf-mirror.com/csukuangfj"
        private const val HF_ORIGIN = "https://huggingface.co/csukuangfj"
        private const val HF_MIRROR_2 = "https://hf-mirror.com/csukuangfj2"
        private const val HF_ORIGIN_2 = "https://huggingface.co/csukuangfj2"
        private const val GH_ASR_RELEASES = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"
        private const val GH_PROXY_ASR_RELEASES = "https://gh-proxy.com/$GH_ASR_RELEASES"
        private const val GH_FAST_ASR_RELEASES = "https://ghfast.top/$GH_ASR_RELEASES"
        private const val GH_NET_ASR_RELEASES = "https://ghproxy.net/$GH_ASR_RELEASES"

        /** ModelScope（魔搭）zhaochaoqun 的 sherpa-onnx 官方模型国内镜像仓。 */
        private const val MS_ZHAO = "https://modelscope.cn/models/zhaochaoqun/sherpa-onnx-asr-models/resolve/master"

        /** ModelScope wuyangwang 的 Fun-ASR-Nano 单文件仓（与 zhaochaoqun 互为备份）。 */
        private const val MS_WUYANG_NANO = "https://modelscope.cn/models/wuyangwang/funasr-nano/resolve/master/funasr"

        /** ModelScope jkman2023 的 Qwen3-ASR 0.6B sherpa-onnx 官方拆包单文件仓。 */
        private const val MS_QWEN3 = "https://modelscope.cn/models/jkman2023/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/resolve/master"
        private const val HF_QWEN3 = "$HF_ORIGIN/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/resolve/main"
        private const val HFM_QWEN3 = "$HF_MIRROR/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/resolve/main"

        private const val HFM_COHERE_2_NANO = "$HF_MIRROR/sherpa-onnx-cohere-transcribe-2.0-nano-int8/resolve/main"
        private const val HF_COHERE_2_NANO = "$HF_ORIGIN/sherpa-onnx-cohere-transcribe-2.0-nano-int8/resolve/main"
        private const val HFM_FIRERED_CTC = "$HF_MIRROR_2/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25/resolve/main"
        private const val HF_FIRERED_CTC = "$HF_ORIGIN_2/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25/resolve/main"

        /**
         * 校验已下载文件字节数：
         * - 若镜像探测到了精确 [actualSize] (>0)，严格要求字节数完全一致（防止截断的 tar.bz2 蒙混过关）；
         * - 否则按 [declaredSize] 做宽松双向容差校验（兼容镜像重打包）。
         */
        internal fun isDownloadedSizeValid(got: Long, declaredSize: Long, actualSize: Long): Boolean {
            if (got <= 0) return false
            if (actualSize > 0) return got == actualSize
            if (declaredSize <= 0) return true
            return if (declaredSize < 2_000_000) got in (declaredSize / 2)..(declaredSize * 2)
            else got >= declaredSize * 9 / 10 && got <= declaredSize * 11 / 10
        }

        /**
         * 归档内路径 → 模型目录内相对路径：
         * 规范化前导 `./` 与 `/`、剥掉单层顶层包名目录（k2-fsa 整包约定）、拒绝 `..` 路径穿越；
         * `tokenizer/` 开头的子目录路径与平铺文件原样保留；跳过目录项、macOS 元数据（._*）、test_wavs 与隐藏文件。
         */
        internal fun archiveEntryRelPath(rawName: String): String? {
            var name = rawName.replace('\\', '/').trimStart('/')
            while (name.startsWith("./")) {
                name = name.removePrefix("./")
            }
            if (name.isEmpty() || name.endsWith("/")) return null
            if (name.split('/').any { it == ".." }) return null
            val rel = when {
                !name.contains('/') -> name
                name.startsWith("tokenizer/") -> name  // 已是目标子目录结构（平铺 zip），原样保留
                else -> name.substringAfter('/')       // k2-fsa 单层顶层包名目录，剥掉
            }
            if (rel.isEmpty() || rel.split('/').any { it == ".." }) return null
            val firstSeg = rel.substringBefore('/')
            if (firstSeg == "test_wavs") return null
            val base = File(rel).name
            if (base.startsWith("._") || base.startsWith(".")) return null
            return rel
        }

        val BUNDLED_SENSEVOICE = AsrModelSpec(
            id = "sensevoice",
            name = "SenseVoice（内置保底）",
            engine = AsrEngine.SENSEVOICE,
            bundled = true,
            approxSizeMb = 230,
            description = "已内置，免下载。极快，中/英/日/韩/粤，干净人声表现佳；有强 BGM 时较弱。",
            tier = ModelTier.BUNDLED,
            longDescription = "SenseVoice Small（2024），内置免下载、开箱即用。识别速度极快，适合干净人声的日常视频；遇背景音乐/远场时精度下降，作为所有模型的安全保底。",
            downloadReliability = 100,
            reliabilityNote = "APK 内置，免下载、即装即有"
        )

        /** 旗舰首选：Cohere Transcribe 2.0 Nano (450M int8, 2026-12)，优先免解压直链，不可达时回退 tar.bz2 整包。 */
        val COHERE_2_NANO = AsrModelSpec(
            id = "cohere-transcribe-2-nano",
            name = "Cohere Transcribe 2 Nano（旗舰·推荐）",
            engine = AsrEngine.COHERE,
            bundled = false,
            approxSizeMb = 910,
            description = "2026-12 新一代 450M 端侧 SOTA：14 语种 + 自动语种 + 原生去口水词精简文案。",
            tier = ModelTier.MID,
            longDescription = "Cohere Labs 2026 年 12 月开源的 450M 端侧旗舰模型（Apache-2.0）：仅 1/4 参数即超越前代 2B 模型，支持中/英/日/韩等 14 国语言与自动语种检测，独家支持 Clean 口语精简模式。默认走免解压直链（约 910MB，下完即用）；不可达时自动回退 492MB 压缩包。",
            downloadReliability = 96,
            reliabilityNote = "hf-mirror / HF 直链免解压（约 910MB）；不可达时自动回退 gh-proxy 整包（492MB）",
            extractTarBz2 = false,
            unpackedSizeBytes = 970_362_880L,
            files = listOf(
                ModelFileSpec(
                    "cohere-encoder.int8.onnx",
                    listOf(
                        "$HFM_COHERE_2_NANO/cohere-encoder.int8.onnx",
                        "$HF_COHERE_2_NANO/cohere-encoder.int8.onnx?download=true"
                    ),
                    754_558_826L
                ),
                ModelFileSpec(
                    "cohere-decoder.int8.onnx",
                    listOf(
                        "$HFM_COHERE_2_NANO/cohere-decoder.int8.onnx",
                        "$HF_COHERE_2_NANO/cohere-decoder.int8.onnx?download=true"
                    ),
                    199_935_724L
                ),
                ModelFileSpec(
                    "tokens.txt",
                    listOf(
                        "$HFM_COHERE_2_NANO/tokens.txt",
                        "$HF_COHERE_2_NANO/tokens.txt?download=true"
                    ),
                    207_432L
                )
            ),
            archiveFallbackFiles = listOf(
                ModelFileSpec(
                    "sherpa-onnx-cohere-transcribe-2.0-nano-int8.tar.bz2",
                    listOf(
                        "$GH_PROXY_ASR_RELEASES/sherpa-onnx-cohere-transcribe-2.0-nano-int8.tar.bz2",
                        "$GH_FAST_ASR_RELEASES/sherpa-onnx-cohere-transcribe-2.0-nano-int8.tar.bz2",
                        "$GH_NET_ASR_RELEASES/sherpa-onnx-cohere-transcribe-2.0-nano-int8.tar.bz2",
                        "$GH_ASR_RELEASES/sherpa-onnx-cohere-transcribe-2.0-nano-int8.tar.bz2"
                    ),
                    515_904_224L
                )
            )
        )

        /** 中档方言强项：FireRedASR2 CTC (int8, 2026-02)，优先免解压直链，不可达时回退 tar.bz2 整包。 */
        val FIRERED_ASR2_CTC = AsrModelSpec(
            id = "firered-asr2-ctc",
            name = "FireRedASR2 CTC（中文方言·歌声）",
            engine = AsrEngine.FIRERED_CTC,
            bundled = false,
            approxSizeMb = 740,
            description = "小红书开源工业级中文 ASR：普通话 + 20+ 方言口音 + 歌声/BGM 鲁棒，非自回归极快。",
            tier = ModelTier.MID,
            longDescription = "FireRedASR2 CTC（2026-02 int8），针对普通话、粤语/川渝/吴语/闽南等 20+ 中国方言与中英混说、唱歌片段专项优化；非自回归架构推理极快。默认走免解压直链（约 740MB，下完即用）；不可达时自动回退 496MB 压缩包。",
            downloadReliability = 95,
            reliabilityNote = "hf-mirror / HF 直链免解压（约 740MB）；不可达时自动回退多国内代理整包（496MB）",
            extractTarBz2 = false,
            unpackedSizeBytes = 780_000_000L,
            files = listOf(
                ModelFileSpec(
                    "model.int8.onnx",
                    listOf(
                        "$HFM_FIRERED_CTC/model.int8.onnx",
                        "$HF_FIRERED_CTC/model.int8.onnx?download=true"
                    ),
                    775_861_420L
                ),
                ModelFileSpec(
                    "tokens.txt",
                    listOf(
                        "$HFM_FIRERED_CTC/tokens.txt",
                        "$HF_FIRERED_CTC/tokens.txt?download=true"
                    ),
                    79_172L
                )
            ),
            archiveFallbackFiles = listOf(
                ModelFileSpec(
                    "sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2",
                    listOf(
                        "$GH_PROXY_ASR_RELEASES/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2",
                        "$GH_FAST_ASR_RELEASES/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2",
                        "$GH_NET_ASR_RELEASES/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2",
                        "$GH_ASR_RELEASES/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2"
                    ),
                    520_516_278L
                )
            )
        )

        /** 轻档：Fun-ASR-Nano（SenseVoice 架构新一代），双 ModelScope 源。 */
        val FUNASR_NANO = AsrModelSpec(
            id = "funasr-nano",
            name = "Fun-ASR-Nano（轻档·极速）",
            engine = AsrEngine.SENSEVOICE,
            bundled = false,
            approxSizeMb = 252,
            description = "阿里轻量化强模型。远场/高噪/口音大幅增强，体积仅 252MB，速度极快。",
            tier = ModelTier.LIGHT,
            longDescription = "阿里 Fun-ASR-Nano（2025-12），SenseVoice 架构新一代：针对远场、高噪、背景音乐深度优化，支持 7 大方言与 26 种地方口音，中英混说更稳，速度极快。",
            downloadReliability = 98,
            reliabilityNote = "双 ModelScope 国内镜像互备，实测 4MB/s+ 高速",
            files = listOf(
                ModelFileSpec(
                    "model.int8.onnx",
                    listOf(
                        "$MS_ZHAO/sherpa-onnx-sense-voice-funasr-nano-int8-2025-12-17/model.int8.onnx",
                        "$MS_WUYANG_NANO/model.int8.onnx"
                    ),
                    263_531_902
                ),
                ModelFileSpec(
                    "tokens.txt",
                    listOf(
                        "$MS_ZHAO/sherpa-onnx-sense-voice-funasr-nano-int8-2025-12-17/tokens.txt",
                        "$MS_WUYANG_NANO/tokens.txt"
                    ),
                    939_815
                )
            )
        )

        /** 中档：Paraformer-large 三语（中英粤），ModelScope 整包 + 自动解压。 */
        val PARAFORMER_TRI = AsrModelSpec(
            id = "paraformer-trilingual",
            name = "Paraformer 三语（中/英/粤）",
            engine = AsrEngine.PARAFORMER,
            bundled = false,
            approxSizeMb = 1010,
            description = "阿里工业级中文 ASR，自带标点，中英粤混合识别强。",
            tier = ModelTier.MID,
            longDescription = "阿里 Paraformer-large 三语版（中/英/粤），工业级中文识别精度，输出自带标点，方言口音覆盖好，速度远快于同精度大模型。整包 1GB 下载后自动解压（实际占用约 245MB）。",
            downloadReliability = 92,
            reliabilityNote = "ModelScope 单镜像整包，下载后自动解压",
            extractTarBz2 = true,
            files = listOf(
                ModelFileSpec(
                    "paraformer-trilingual.tar.bz2",
                    listOf("$MS_ZHAO/sherpa-onnx-paraformer-trilingual-zh-cantonese-en.tar.bz2"),
                    1_059_453_702
                )
            )
        )

        /** 重档：Qwen3-ASR 0.6B（LLM 听写），单文件多段下载。 */
        val QWEN3_0_6B = AsrModelSpec(
            id = "qwen3-asr-0.6b",
            name = "Qwen3-ASR 0.6B（重档·LLM）",
            engine = AsrEngine.QWEN3,
            bundled = false,
            approxSizeMb = 941,
            description = "通义 2026 LLM 听写模型，52 语言+22 方言，上下文理解极强。",
            tier = ModelTier.HEAVY,
            longDescription = "通义 Qwen3-ASR 0.6B（2026-03），基于大语言模型的听写模型：支持 52 种语言与 22 种中国方言，上下文理解强、噪声鲁棒；速度较慢、占用最高。",
            downloadReliability = 90,
            reliabilityNote = "ModelScope 单文件镜像 + HF 备用，分段断点续传",
            files = listOf(
                ModelFileSpec(
                    "conv_frontend.onnx",
                    listOf(
                        "$MS_QWEN3/conv_frontend.onnx",
                        "$HF_QWEN3/conv_frontend.onnx?download=true",
                        "$HFM_QWEN3/conv_frontend.onnx?download=true"
                    ),
                    44_148_281
                ),
                ModelFileSpec(
                    "encoder.int8.onnx",
                    listOf(
                        "$MS_QWEN3/encoder.int8.onnx",
                        "$HF_QWEN3/encoder.int8.onnx?download=true",
                        "$HFM_QWEN3/encoder.int8.onnx?download=true"
                    ),
                    182_491_662
                ),
                ModelFileSpec(
                    "decoder.int8.onnx",
                    listOf(
                        "$MS_QWEN3/decoder.int8.onnx",
                        "$HF_QWEN3/decoder.int8.onnx?download=true",
                        "$HFM_QWEN3/decoder.int8.onnx?download=true"
                    ),
                    755_914_231
                ),
                ModelFileSpec(
                    "tokenizer/merges.txt",
                    listOf(
                        "$MS_QWEN3/tokenizer/merges.txt",
                        "$HF_QWEN3/tokenizer/merges.txt?download=true",
                        "$HFM_QWEN3/tokenizer/merges.txt?download=true"
                    ),
                    1_671_853
                ),
                ModelFileSpec(
                    "tokenizer/vocab.json",
                    listOf(
                        "$MS_QWEN3/tokenizer/vocab.json",
                        "$HF_QWEN3/tokenizer/vocab.json?download=true",
                        "$HFM_QWEN3/tokenizer/vocab.json?download=true"
                    ),
                    2_776_833
                ),
                ModelFileSpec(
                    "tokenizer/tokenizer_config.json",
                    listOf(
                        "$MS_QWEN3/tokenizer/tokenizer_config.json",
                        "$HF_QWEN3/tokenizer/tokenizer_config.json?download=true",
                        "$HFM_QWEN3/tokenizer/tokenizer_config.json?download=true"
                    ),
                    12_487
                )
            )
        )

        val CATALOG = listOf(
            COHERE_2_NANO,
            BUNDLED_SENSEVOICE,
            FUNASR_NANO,
            FIRERED_ASR2_CTC,
            PARAFORMER_TRI,
            QWEN3_0_6B
        )
    }
}
