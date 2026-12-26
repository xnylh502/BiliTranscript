package com.example.bilitranscript

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** 推理引擎运行时类型。 */
@Serializable
enum class EngineKind(val label: String) {
    /** 内置 sherpa-onnx 2.0.4+ / ONNX Runtime 1.32 ARM KleidiAI CPU */
    ORT_KLEIDIAI("内置 · ORT KleidiAI"),
    /** 内置 sherpa-onnx 2.0.4+ / ONNX Runtime 1.32 XNNPACK */
    ORT_XNNPACK("内置 · ORT XNNPACK"),
    /** 内置 sherpa-onnx 2.0.4+ / ONNX Runtime 1.32 Android NNAPI */
    ORT_NNAPI("内置 · Android NNAPI"),
    /** 自定义本地/局域网推理服务（如 Termux whisper.cpp-server / faster-whisper / FunASR / OpenAI 兼容） */
    LOCAL_OR_LAN_HTTP("自建/本地推理服务"),
    /** 外部导入的引擎仓库运行时（如 whisper.cpp / MNN / ExecuTorch / sherpa-onnx Android 预编译包） */
    EXTERNAL_REPO_RUNTIME("外部导入引擎包")
}

/** 一个推理引擎的完整元信息（内置或用户自由导入）。 */
@Serializable
data class InferenceEngineSpec(
    val id: String,
    val name: String,
    val kind: EngineKind,
    val builtIn: Boolean = false,
    val supportedFormats: List<String> = listOf(ModelFormat.ONNX_SHERPA.name),
    val version: String = "",
    val description: String = "",
    val repoUrl: String = "",
    val endpointUrl: String = "",
    val apiKey: String = "",
    val defaultModelName: String = "",
    val assetDownloadUrl: String = "",
    val assetFileName: String = "",
    val assetSizeBytes: Long = 0L,
    val downloadedAssetPath: String = "",
    val lastLatencyMs: Long = -1L,
    val statusNote: String = ""
) {
    val formats: List<ModelFormat>
        get() = supportedFormats.mapNotNull { runCatching { ModelFormat.valueOf(it) }.getOrNull() }

    /** 是否可直接用于执行语音转文字（内置 ORT 后端，或已配置地址的本地/局域网推理服务）。 */
    val isDirectlyExecutable: Boolean
        get() = builtIn || (kind == EngineKind.LOCAL_OR_LAN_HTTP && endpointUrl.isNotBlank())

    /** 若是下载型引擎包，是否已下载资产到本地。 */
    val isAssetDownloaded: Boolean
        get() = downloadedAssetPath.isNotBlank() && File(downloadedAssetPath).let { it.isFile && it.length() > 1024L }

    /** 兼容旧 provider code 映射（仅内置 ORT 引擎有效）。 */
    val builtInProvider: InferenceProvider?
        get() = when (kind) {
            EngineKind.ORT_KLEIDIAI -> InferenceProvider.CPU
            EngineKind.ORT_XNNPACK -> InferenceProvider.XNNPACK
            EngineKind.ORT_NNAPI -> InferenceProvider.NNAPI
            else -> null
        }
}

/** 仓库/地址探测结果（供 UI 在用户确认导入前展示详细适配性分析）。 */
data class EngineInspectResult(
    val spec: InferenceEngineSpec,
    val compatHint: String,
    val canDownloadAsset: Boolean,
    val detectedAssetsCount: Int = 0
)

/**
 * 推理引擎注册表：
 *  - 统一管理 3 个内置高性能端侧推理后端（ORT 1.32 ARM KleidiAI / XNNPACK / NNAPI）
 *  - 支持用户粘贴任意推理引擎 GitHub/HF 仓库链接（如 whisper.cpp / MNN / ExecuTorch / sherpa-onnx）
 *    自动抓取最新版本与 Android 预编译包并下载管理
 *  - 支持直接接入本地（如 Termux 跑的 whisper.cpp-server）或局域网推理服务并实时测速，与任意模型自由搭配
 */
class InferenceEngineRegistry(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val enginesRoot: File
        get() = File(context.filesDir, "engines").apply { mkdirs() }

    private val storeFile: File
        get() = File(enginesRoot, "custom_engines.json")

    private val _engines = MutableStateFlow(loadAll())
    val engines: StateFlow<List<InferenceEngineSpec>> = _engines

    private fun loadAll(): List<InferenceEngineSpec> {
        val custom = runCatching {
            if (!storeFile.isFile) emptyList()
            else json.decodeFromString<List<InferenceEngineSpec>>(storeFile.readText())
        }.getOrElse {
            Log.w(TAG, "读取自定义引擎列表失败: ${it.message}")
            emptyList()
        }
        return BUILT_IN_ENGINES + custom
    }

    private fun saveCustom(custom: List<InferenceEngineSpec>) {
        runCatching {
            storeFile.parentFile?.mkdirs()
            storeFile.writeText(json.encodeToString(custom))
        }.onFailure {
            Log.e(TAG, "保存自定义引擎失败: ${it.message}", it)
        }
    }

    fun allEngines(): List<InferenceEngineSpec> = _engines.value

    fun customEngines(): List<InferenceEngineSpec> = _engines.value.filter { !it.builtIn }

    fun findById(id: String): InferenceEngineSpec? = _engines.value.firstOrNull { it.id == id }

    fun addOrUpdate(spec: InferenceEngineSpec) {
        if (spec.builtIn) return
        val nextCustom = customEngines().filterNot { it.id == spec.id } + spec
        saveCustom(nextCustom)
        _engines.value = BUILT_IN_ENGINES + nextCustom
    }

    fun remove(id: String) {
        val target = findById(id) ?: return
        if (target.builtIn) return
        File(enginesRoot, id).deleteRecursively()
        val nextCustom = customEngines().filterNot { it.id == id }
        saveCustom(nextCustom)
        _engines.value = BUILT_IN_ENGINES + nextCustom
    }

    /**
     * 智能探测用户粘贴的推理引擎链接：
     *  - GitHub 仓库链接（如 https://github.com/ggml-org/whisper.cpp）→ 抓取最新 Release 与 Android 资产
     *  - 本地/局域网 HTTP 服务地址（如 http://127.0.0.1:8080/inference）→ 实测延迟并构造可直接调用的引擎
     *  - 直链压缩包（.aar / .zip / .tar.gz / .tar.bz2）→ 直接构造可下载引擎运行时
     */
    suspend fun inspectEngineUrl(
        rawUrl: String,
        customName: String = "",
        apiKey: String = "",
        defaultModel: String = ""
    ): EngineInspectResult = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        require(trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            "请输入有效的 http:// 或 https:// 仓库或推理服务地址"
        }

        // 1. 本地/局域网推理服务（whisper.cpp server / faster-whisper / OpenAI-compatible）
        val lower = trimmed.lowercase()
        val isRepoHost = lower.contains("github.com/") || lower.contains("huggingface.co/") ||
            lower.contains("hf-mirror.com/") || lower.contains("modelscope.cn/")
        val isDirectArchive = lower.endsWith(".aar") || lower.endsWith(".zip") ||
            lower.endsWith(".tar.gz") || lower.endsWith(".tar.bz2") || lower.endsWith(".so")

        if (!isRepoHost && !isDirectArchive) {
            val latency = measureHttpLatency(trimmed)
            val guessedFormats = inferFormatsFromUrl(trimmed)
            val id = "http_" + trimmed.hashCode().toUInt().toString(16)
            val host = runCatching { java.net.URI(trimmed).host ?: "local" }.getOrDefault("local")
            val name = customName.ifBlank { "推理服务 ($host)" }
            val spec = InferenceEngineSpec(
                id = id,
                name = name,
                kind = EngineKind.LOCAL_OR_LAN_HTTP,
                builtIn = false,
                supportedFormats = guessedFormats.map { it.name },
                version = "HTTP API",
                description = "兼容 OpenAI / whisper.cpp-server 音频转写接口，支持与任意模型名自由搭配执行",
                endpointUrl = trimmed,
                apiKey = apiKey.trim(),
                defaultModelName = defaultModel.trim().ifBlank { "whisper-1" },
                lastLatencyMs = latency,
                statusNote = if (latency >= 0) "连通正常 (${latency}ms)" else "尚未连通（请确认服务已启动）"
            )
            return@withContext EngineInspectResult(
                spec = spec,
                compatHint = if (latency >= 0) {
                    "已探测到在线推理接口（响应 ${latency}ms），导入后即可直接在模型搭配中启用并真实转写。"
                } else {
                    "识别为本地/局域网推理服务接口（当前未响应，导入后开启服务即可随时使用）。"
                },
                canDownloadAsset = false
            )
        }

        // 2. GitHub 仓库解析
        val ghRepoMatch = Regex("""github\.com/([^/]+)/([^/?#]+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (ghRepoMatch != null && !isDirectArchive) {
            val owner = ghRepoMatch.groupValues[1]
            val repo = ghRepoMatch.groupValues[2].removeSuffix(".git")
            return@withContext inspectGithubEngineRepo(owner, repo, trimmed, customName)
        }

        // 3. 直链引擎压缩包 / AAR
        val fileName = trimmed.substringAfterLast('/').substringBefore('?').ifBlank { "engine-package.zip" }
        val formats = inferFormatsFromUrl(trimmed)
        val id = "pkg_" + trimmed.hashCode().toUInt().toString(16)
        val spec = InferenceEngineSpec(
            id = id,
            name = customName.ifBlank { fileName.substringBeforeLast('.') },
            kind = EngineKind.EXTERNAL_REPO_RUNTIME,
            builtIn = false,
            supportedFormats = formats.map { it.name },
            version = "直链包",
            description = "自定义外部推理引擎运行时包，可下载缓存到本地并与对应格式模型进行适配度评估",
            repoUrl = trimmed,
            assetDownloadUrl = trimmed,
            assetFileName = fileName,
            statusNote = "支持下载引擎包到本地"
        )
        EngineInspectResult(
            spec = spec,
            compatHint = "识别为引擎资产直链（$fileName），支持格式：${formats.joinToString(" / ") { it.label }}。",
            canDownloadAsset = true,
            detectedAssetsCount = 1
        )
    }

    private fun inspectGithubEngineRepo(
        owner: String,
        repo: String,
        originalUrl: String,
        customName: String
    ): EngineInspectResult {
        val formats = inferFormatsFromUrl("$owner/$repo")
        var latestTag = ""
        var pickedAssetName = ""
        var pickedAssetUrl = ""
        var pickedAssetSize = 0L
        var assetsCount = 0
        var repoDesc = ""

        // 读取仓库基本信息
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$owner/$repo")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "BiliTranscript/3")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    repoDesc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }
            }
        }

        // 读取最新 Release 资产（优先挑 Android arm64 / aar / apk / onnx / gguf 运行时）
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$owner/$repo/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "BiliTranscript/3")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    latestTag = obj["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val assets = obj["assets"] as? JsonArray ?: JsonArray(emptyList())
                    assetsCount = assets.size
                    val scored = assets.mapNotNull { el ->
                        val a = el as? JsonObject ?: return@mapNotNull null
                        val n = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val u = a["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val sz = a["size"]?.jsonPrimitive?.longOrNull ?: 0L
                        if (n.isBlank() || u.isBlank()) return@mapNotNull null
                        val nl = n.lowercase()
                        var score = 0
                        if (nl.contains("android")) score += 50
                        if (nl.contains("arm64") || nl.contains("aarch64") || nl.contains("v8a")) score += 40
                        if (nl.endsWith(".aar")) score += 35
                        if (nl.endsWith(".so") || nl.contains("jni") || nl.contains("static")) score += 20
                        if (nl.endsWith(".tar.bz2") || nl.endsWith(".zip") || nl.endsWith(".tar.gz")) score += 10
                        if (nl.contains("win") || nl.contains("macos") || nl.contains("darwin") || nl.contains("ios") || nl.contains("x86_64")) score -= 45
                        Triple(score, Triple(n, u, sz), nl)
                    }.sortedByDescending { it.first }

                    val best = scored.firstOrNull { it.first > 0 } ?: scored.firstOrNull()
                    if (best != null) {
                        pickedAssetName = best.second.first
                        pickedAssetUrl = best.second.second
                        pickedAssetSize = best.second.third
                    }
                }
            }
        }

        val id = "gh_${owner}_${repo}".lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val displayName = customName.ifBlank { "$repo (${owner})" }
        val isSherpa = repo.contains("sherpa", ignoreCase = true)
        val compatHint = when {
            isSherpa -> "检测到 sherpa-onnx 引擎仓库（最新 ${latestTag.ifBlank { "main" }}）。本软件已内置 sherpa-onnx 2.0.4+ 原生运行时，可直接运行 ONNX/sherpa 模型，也可拉取新版本包归档。"
            formats.contains(ModelFormat.GGUF_GGML) -> "检测到 GGUF/GGML 推理引擎仓库（如 whisper.cpp / llama.cpp，最新 ${latestTag.ifBlank { "未知" }}）。导入后可在「智能搭配顾问」中与 GGUF 模型匹配；若在手机 Termux 启动其 server 模式，填入本地端口地址即可直接调用转写。"
            formats.contains(ModelFormat.MNN) -> "检测到阿里 MNN 移动端推理引擎仓库（最新 ${latestTag.ifBlank { "未知" }}），适合匹配 MNN 量化模型。"
            formats.contains(ModelFormat.EXECUTORCH) -> "检测到 PyTorch ExecuTorch 端侧推理引擎仓库（最新 ${latestTag.ifBlank { "未知" }}），适合匹配 .pte 导出模型。"
            else -> "已解析仓库 $owner/$repo（${latestTag.ifBlank { "无正式 Release" }}），检测到 $assetsCount 个发布资产，支持格式：${formats.joinToString(" / ") { it.label }}。"
        }

        val spec = InferenceEngineSpec(
            id = id,
            name = displayName,
            kind = EngineKind.EXTERNAL_REPO_RUNTIME,
            builtIn = false,
            supportedFormats = formats.map { it.name },
            version = latestTag.ifBlank { "repo" },
            description = repoDesc.ifBlank { "来自 GitHub 仓库 $owner/$repo 的外部推理引擎" },
            repoUrl = originalUrl,
            assetDownloadUrl = pickedAssetUrl,
            assetFileName = pickedAssetName,
            assetSizeBytes = pickedAssetSize,
            statusNote = if (pickedAssetName.isNotBlank()) "发现 Android 资产: $pickedAssetName" else "已登记仓库（Android 运行受沙箱限制，建议搭配本地服务或内置 ORT）"
        )
        return EngineInspectResult(
            spec = spec,
            compatHint = compatHint,
            canDownloadAsset = pickedAssetUrl.isNotBlank(),
            detectedAssetsCount = assetsCount
        )
    }

    /** 下载外部引擎资产到本地 engines/<id>/ 目录（自动多国内镜像加速）。 */
    suspend fun downloadEngineAsset(
        spec: InferenceEngineSpec,
        onProgress: (Float) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (spec.assetDownloadUrl.isBlank()) return@withContext false
        val dir = File(enginesRoot, spec.id).apply { mkdirs() }
        val fileName = spec.assetFileName.ifBlank { "engine_asset.bin" }
        val target = File(dir, fileName)
        val tmp = File(dir, "$fileName.tmp")

        val urls = buildAcceleratedUrls(spec.assetDownloadUrl)
        for (url in urls) {
            try {
                coroutineContext.ensureActive()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 BiliTranscript/3")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("empty body")
                    val total = body.contentLength().takeIf { it > 0 } ?: spec.assetSizeBytes.coerceAtLeast(1L)
                    var done = 0L
                    tmp.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(128 * 1024)
                            var n: Int
                            while (input.read(buf).also { n = it } != -1) {
                                coroutineContext.ensureActive()
                                out.write(buf, 0, n)
                                done += n
                                onProgress((done.toFloat() / total).coerceIn(0f, 0.99f))
                            }
                        }
                    }
                }
                if (tmp.length() > 1024L) {
                    if (target.exists()) target.delete()
                    if (tmp.renameTo(target)) {
                        addOrUpdate(
                            spec.copy(
                                downloadedAssetPath = target.absolutePath,
                                assetSizeBytes = target.length(),
                                statusNote = "已下载到本地 (${humanBytes(target.length())})"
                            )
                        )
                        onProgress(1f)
                        return@withContext true
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                tmp.delete()
                throw e
            } catch (e: Exception) {
                tmp.delete()
                Log.w(TAG, "引擎资产下载失败 ($url): ${e.message}")
            }
        }
        false
    }

    /** 对自建/本地 HTTP 引擎做一次真实连通性与延迟测速。 */
    suspend fun pingEngine(spec: InferenceEngineSpec): Long = withContext(Dispatchers.IO) {
        if (spec.endpointUrl.isBlank()) return@withContext -1L
        val ms = measureHttpLatency(spec.endpointUrl)
        addOrUpdate(
            spec.copy(
                lastLatencyMs = ms,
                statusNote = if (ms >= 0) "连通正常 (${ms}ms)" else "连接超时/服务未启动"
            )
        )
        ms
    }

    private fun measureHttpLatency(url: String): Long {
        val base = runCatching {
            val u = java.net.URI(url)
            "${u.scheme}://${u.authority}/"
        }.getOrDefault(url)
        val probeClient = client.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).build()
        val t0 = System.currentTimeMillis()
        return try {
            val req = Request.Builder().url(base).get().build()
            probeClient.newCall(req).execute().use {
                System.currentTimeMillis() - t0
            }
        } catch (_: Exception) {
            -1L
        }
    }

    companion object {
        private const val TAG = "InferenceEngineRegistry"

        val ORT_KLEIDIAI = InferenceEngineSpec(
            id = InferenceProvider.CPU.engineId,
            name = "ONNX Runtime 1.32 · ARM KleidiAI",
            kind = EngineKind.ORT_KLEIDIAI,
            builtIn = true,
            supportedFormats = listOf(ModelFormat.ONNX_SHERPA.name),
            version = "sherpa-onnx 2.0.4+ / ORT 1.32",
            description = "ARM64 KleidiAI SIMD/i8mm/SME 硬件加速路径，对 INT8 量化模型（Cohere 2 Nano / Qwen3 / FireRed）速度最快且最稳定。",
            statusNote = "内置就绪 · 旗舰推荐"
        )

        val ORT_XNNPACK = InferenceEngineSpec(
            id = InferenceProvider.XNNPACK.engineId,
            name = "ONNX Runtime 1.32 · XNNPACK",
            kind = EngineKind.ORT_XNNPACK,
            builtIn = true,
            supportedFormats = listOf(ModelFormat.ONNX_SHERPA.name),
            version = "sherpa-onnx 2.0.4+ / XNNPACK",
            description = "Google 移动端轻量推理后端，对 FP32/FP16 非自回归小模型（SenseVoice / Paraformer / CTC）表现优异。",
            statusNote = "内置就绪"
        )

        val ORT_NNAPI = InferenceEngineSpec(
            id = InferenceProvider.NNAPI.engineId,
            name = "ONNX Runtime 1.32 · Android NNAPI",
            kind = EngineKind.ORT_NNAPI,
            builtIn = true,
            supportedFormats = listOf(ModelFormat.ONNX_SHERPA.name),
            version = "Android NNAPI",
            description = "调用系统 NPU/DSP 加速；仅适合固定形状静态图模型，自回归大模型易产生数据搬运回退。",
            statusNote = "内置就绪 · 谨慎选用"
        )

        val BUILT_IN_ENGINES = listOf(ORT_KLEIDIAI, ORT_XNNPACK, ORT_NNAPI)

        internal fun inferFormatsFromUrl(text: String): List<ModelFormat> {
            val l = text.lowercase()
            return buildList {
                if (l.contains("sherpa") || l.contains("onnx") || l.contains("ort")) add(ModelFormat.ONNX_SHERPA)
                if (l.contains("whisper.cpp") || l.contains("llama.cpp") || l.contains("ggml") || l.contains("gguf")) add(ModelFormat.GGUF_GGML)
                if (l.contains("/mnn") || l.contains("mnn-")) add(ModelFormat.MNN)
                if (l.contains("executorch") || l.contains(".pte")) add(ModelFormat.EXECUTORCH)
                if (isEmpty()) {
                    if (l.startsWith("http://") || l.contains("/v1/") || l.contains("/inference")) {
                        add(ModelFormat.REMOTE_ONLY)
                        add(ModelFormat.GGUF_GGML)
                        add(ModelFormat.ONNX_SHERPA)
                    } else {
                        add(ModelFormat.ONNX_SHERPA)
                    }
                }
            }
        }

        internal fun buildAcceleratedUrls(rawUrl: String): List<String> = when {
            rawUrl.startsWith("https://github.com/") -> listOf(
                "https://gh-proxy.com/$rawUrl",
                "https://ghfast.top/$rawUrl",
                "https://ghproxy.net/$rawUrl",
                rawUrl
            )
            rawUrl.startsWith("https://huggingface.co/") -> listOf(
                rawUrl.replaceFirst("https://huggingface.co/", "https://hf-mirror.com/"),
                rawUrl
            )
            else -> listOf(rawUrl)
        }

        private fun humanBytes(b: Long): String = when {
            b >= 1024L * 1024L -> "%.1f MB".format(b / 1024.0 / 1024.0)
            b >= 1024L -> "%.0f KB".format(b / 1024.0)
            else -> "$b B"
        }
    }
}
