package com.example.bilitranscript

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** 解析出的待导入模型仓库报告（供用户预览格式、兼容度、体积与下载通道后一键入库）。 */
data class ModelRepoInspectResult(
    val spec: AsrModelSpec,
    val sourcePlatform: String,
    val detectedFiles: List<String>,
    val compatibilitySummary: String,
    val canRunNatively: Boolean,
    val warning: String? = null
)

/**
 * 自由模型仓库解析器：
 *  支持粘贴以下任意转文字模型链接，自动探测真实文件树、识别底层格式与架构、补全国内镜像下载通道：
 *   1. HuggingFace / hf-mirror 仓库（`https://huggingface.co/owner/repo` 或 `https://hf-mirror.com/owner/repo`）
 *   2. ModelScope 魔搭仓库（`https://modelscope.cn/models/owner/repo`）
 *   3. GitHub Release 直链 / 仓库（`https://github.com/owner/repo/releases/download/tag/model.tar.bz2` 或 `https://github.com/owner/repo`）
 *   4. 任意 HTTP/HTTPS 直链压缩包（`.tar.bz2` / `.zip` / `.onnx` / `.gguf`）
 */
object RepoImporter {
    private const val TAG = "RepoImporter"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    data class RemoteFileEntry(val path: String, val sizeBytes: Long)

    suspend fun inspectModelUrl(rawUrl: String, customName: String = ""): ModelRepoInspectResult =
        withContext(Dispatchers.IO) {
            val url = rawUrl.trim()
            require(url.startsWith("http://", true) || url.startsWith("https://", true)) {
                "请输入以 http:// 或 https:// 开头的模型仓库或直链地址"
            }

            // 1) 直链归档 / 单模型文件（含 GitHub releases/download、HF resolve 等）
            val lower = url.lowercase().substringBefore('?')
            if (lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".zip") ||
                lower.endsWith(".onnx") || lower.endsWith(".gguf") || lower.endsWith(".bin") ||
                lower.endsWith(".mnn") || lower.endsWith(".pte")
            ) {
                return@withContext buildDirectFileResult(url, customName)
            }

            // 2) HuggingFace / hf-mirror 仓库
            val hfMatch = Regex("""(?:huggingface\.co|hf-mirror\.com)/([^/]+)/([^/?#]+)""", RegexOption.IGNORE_CASE).find(url)
            if (hfMatch != null) {
                val owner = hfMatch.groupValues[1]
                val repo = hfMatch.groupValues[2]
                if (!owner.equals("datasets", true) && !owner.equals("spaces", true)) {
                    return@withContext inspectHuggingFaceRepo(owner, repo, url, customName)
                }
            }

            // 3) ModelScope 仓库
            val msMatch = Regex("""modelscope\.cn/models/([^/]+)/([^/?#]+)""", RegexOption.IGNORE_CASE).find(url)
            if (msMatch != null) {
                val owner = msMatch.groupValues[1]
                val repo = msMatch.groupValues[2]
                return@withContext inspectModelScopeRepo(owner, repo, url, customName)
            }

            // 4) GitHub 仓库（探测 releases 里的 .tar.bz2 / .zip / .gguf 资产）
            val ghMatch = Regex("""github\.com/([^/]+)/([^/?#]+)""", RegexOption.IGNORE_CASE).find(url)
            if (ghMatch != null) {
                val owner = ghMatch.groupValues[1]
                val repo = ghMatch.groupValues[2].removeSuffix(".git")
                return@withContext inspectGithubReleaseRepo(owner, repo, url, customName)
            }

            throw IllegalArgumentException("暂无法识别该地址格式，请粘贴 HuggingFace、ModelScope、GitHub 仓库链接或 .tar.bz2/.zip/.gguf 直链")
        }

    private suspend fun inspectHuggingFaceRepo(
        owner: String,
        repo: String,
        originalUrl: String,
        customName: String
    ): ModelRepoInspectResult {
        val apiUrls = listOf(
            "https://hf-mirror.com/api/models/$owner/$repo/tree/main?recursive=1",
            "https://huggingface.co/api/models/$owner/$repo/tree/main?recursive=1"
        )
        var rawBody: String? = null
        for (api in apiUrls) {
            coroutineContext.ensureActive()
            runCatching {
                val req = Request.Builder().url(api).header("User-Agent", "BiliTranscript/3").build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) rawBody = resp.body?.string()
                }
            }
            if (!rawBody.isNullOrBlank()) break
        }
        val entries = parseHfTree(rawBody)
        require(entries.isNotEmpty()) { "无法读取 HuggingFace 仓库文件列表（可能是私有仓库或网络受限）" }

        val (format, engine, selectedFiles, warning) = classifyRepoFiles("$owner/$repo", entries)
        val fileSpecs = selectedFiles.map { entry ->
            val hfm = "https://hf-mirror.com/$owner/$repo/resolve/main/${entry.path}?download=true"
            val hf = "https://huggingface.co/$owner/$repo/resolve/main/${entry.path}?download=true"
            ModelFileSpec(
                filename = entry.path,
                urls = listOf(hfm, hf),
                sizeBytes = entry.sizeBytes.coerceAtLeast(1024L)
            )
        }
        val totalMb = (fileSpecs.sumOf { it.sizeBytes } / (1024L * 1024L)).toInt().coerceAtLeast(1)
        val isArchive = fileSpecs.size == 1 && (fileSpecs[0].filename.endsWith(".tar.bz2", true) || fileSpecs[0].filename.endsWith(".tbz2", true))
        val id = buildCustomId("hf", "$owner-$repo")
        val spec = AsrModelSpec(
            id = id,
            name = customName.ifBlank { repo },
            engine = engine,
            bundled = false,
            approxSizeMb = totalMb,
            description = "自定义导入自 HuggingFace ($owner/$repo) · ${format.label}",
            files = fileSpecs,
            tier = tierBySize(totalMb),
            longDescription = "来自 $originalUrl，共 ${fileSpecs.size} 个模型文件（约 ${totalMb}MB），自动配置 hf-mirror 国内镜像 + HuggingFace 官方双源。",
            downloadReliability = 90,
            reliabilityNote = "hf-mirror 国内镜像 + HuggingFace 官方双源并行",
            extractTarBz2 = isArchive,
            custom = true,
            sourceUrl = originalUrl,
            format = format
        )
        return ModelRepoInspectResult(
            spec = spec,
            sourcePlatform = "HuggingFace",
            detectedFiles = selectedFiles.map { it.path },
            compatibilitySummary = compatSummaryFor(format, engine),
            canRunNatively = format == ModelFormat.ONNX_SHERPA && engine != AsrEngine.EXTERNAL,
            warning = warning
        )
    }

    private suspend fun inspectModelScopeRepo(
        owner: String,
        repo: String,
        originalUrl: String,
        customName: String
    ): ModelRepoInspectResult {
        coroutineContext.ensureActive()
        val apiUrl = "https://modelscope.cn/api/v1/models/$owner/$repo/repo/files?Revision=master&Recursive=true"
        var body: String? = null
        runCatching {
            val req = Request.Builder().url(apiUrl).header("User-Agent", "Mozilla/5.0 BiliTranscript/3").build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) body = resp.body?.string()
            }
        }
        val entries = parseModelScopeFiles(body)
        require(entries.isNotEmpty()) { "无法读取 ModelScope 仓库文件列表（请确认公开仓库路径正确）" }

        val (format, engine, selectedFiles, warning) = classifyRepoFiles("$owner/$repo", entries)
        val fileSpecs = selectedFiles.map { entry ->
            val dl = "https://modelscope.cn/models/$owner/$repo/resolve/master/${entry.path}"
            ModelFileSpec(
                filename = entry.path,
                urls = listOf(dl),
                sizeBytes = entry.sizeBytes.coerceAtLeast(1024L)
            )
        }
        val totalMb = (fileSpecs.sumOf { it.sizeBytes } / (1024L * 1024L)).toInt().coerceAtLeast(1)
        val isArchive = fileSpecs.size == 1 && (fileSpecs[0].filename.endsWith(".tar.bz2", true) || fileSpecs[0].filename.endsWith(".tbz2", true))
        val id = buildCustomId("ms", "$owner-$repo")
        val spec = AsrModelSpec(
            id = id,
            name = customName.ifBlank { repo },
            engine = engine,
            bundled = false,
            approxSizeMb = totalMb,
            description = "自定义导入自 ModelScope ($owner/$repo) · ${format.label}",
            files = fileSpecs,
            tier = tierBySize(totalMb),
            longDescription = "来自魔搭社区 $originalUrl，国内直连高速下载，共 ${fileSpecs.size} 个文件（约 ${totalMb}MB）。",
            downloadReliability = 96,
            reliabilityNote = "ModelScope 国内直连高速通道",
            extractTarBz2 = isArchive,
            custom = true,
            sourceUrl = originalUrl,
            format = format
        )
        return ModelRepoInspectResult(
            spec = spec,
            sourcePlatform = "ModelScope",
            detectedFiles = selectedFiles.map { it.path },
            compatibilitySummary = compatSummaryFor(format, engine),
            canRunNatively = format == ModelFormat.ONNX_SHERPA && engine != AsrEngine.EXTERNAL,
            warning = warning
        )
    }

    private suspend fun inspectGithubReleaseRepo(
        owner: String,
        repo: String,
        originalUrl: String,
        customName: String
    ): ModelRepoInspectResult {
        coroutineContext.ensureActive()
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/releases?per_page=5")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "BiliTranscript/3")
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("GitHub API 请求失败 (HTTP ${resp.code})")
            resp.body?.string().orEmpty()
        }
        val releases = json.parseToJsonElement(body).jsonArray
        val assets = mutableListOf<Triple<String, String, Long>>()
        for (relEl in releases) {
            val rel = relEl.jsonObject
            val arr = rel["assets"] as? JsonArray ?: continue
            for (aEl in arr) {
                val a = aEl.jsonObject
                val name = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val dl = a["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sz = a["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val nl = name.lowercase()
                if (nl.endsWith(".tar.bz2") || nl.endsWith(".zip") || nl.endsWith(".onnx") || nl.endsWith(".gguf")) {
                    assets += Triple(name, dl, sz)
                }
            }
            if (assets.isNotEmpty()) break
        }
        require(assets.isNotEmpty()) { "该 GitHub 仓库的 Releases 中未找到 .tar.bz2 / .zip / .onnx / .gguf 模型包，可直接复制单个资产下载链接导入" }

        // 优先挑 int8 模型包
        val picked = assets.firstOrNull { it.first.contains("int8", true) } ?: assets.first()
        return buildDirectFileResult(
            url = picked.second,
            customName = customName.ifBlank { picked.first.removeSuffix(".tar.bz2").removeSuffix(".zip") },
            knownSizeBytes = picked.third
        )
    }

    private suspend fun buildDirectFileResult(
        url: String,
        customName: String,
        knownSizeBytes: Long = -1L
    ): ModelRepoInspectResult {
        val cleanPath = url.substringBefore('?')
        val fileName = cleanPath.substringAfterLast('/').ifBlank { "custom-model.tar.bz2" }
        val lower = fileName.lowercase()
        val (format, engine) = inferArchFromName(url)
        val accelerated = InferenceEngineRegistry.buildAcceleratedUrls(url)

        val probedSize = if (knownSizeBytes > 0) knownSizeBytes else probeRemoteSize(accelerated.first())
        val sizeBytes = probedSize.coerceAtLeast(1024L)
        val sizeMb = (sizeBytes / (1024L * 1024L)).toInt().coerceAtLeast(1)
        val isTarBz2 = lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2")
        val id = buildCustomId("url", fileName.substringBefore('.'))

        val host = runCatching { URI(url).host ?: "直链" }.getOrDefault("直链")
        val warning = when {
            format != ModelFormat.ONNX_SHERPA -> "该文件属于 ${format.label} 格式，下载后需搭配支持该格式的自定义推理引擎（如 whisper.cpp / 本地服务）。"
            lower.endsWith(".onnx") -> "单个 .onnx 文件通常还需配套 tokens.txt；建议粘贴完整模型仓库主页或 .tar.bz2 整包直链。"
            else -> null
        }

        val spec = AsrModelSpec(
            id = id,
            name = customName.ifBlank { fileName.removeSuffix(".tar.bz2").removeSuffix(".zip") },
            engine = engine,
            bundled = false,
            approxSizeMb = sizeMb,
            description = "自定义直链导入 ($host) · ${format.label}",
            files = listOf(ModelFileSpec(fileName, accelerated, sizeBytes)),
            tier = tierBySize(sizeMb),
            longDescription = "来自 $url，自动启用 ${accelerated.size} 条加速下载通道。",
            downloadReliability = if (accelerated.size > 1) 93 else 85,
            reliabilityNote = "${accelerated.size} 路镜像自动测速并发下载",
            extractTarBz2 = isTarBz2,
            custom = true,
            sourceUrl = url,
            format = format
        )
        return ModelRepoInspectResult(
            spec = spec,
            sourcePlatform = if (url.contains("github.com", true)) "GitHub Release" else host,
            detectedFiles = listOf(fileName),
            compatibilitySummary = compatSummaryFor(format, engine),
            canRunNatively = format == ModelFormat.ONNX_SHERPA && engine != AsrEngine.EXTERNAL,
            warning = warning
        )
    }

    private fun probeRemoteSize(url: String): Long = try {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 BiliTranscript/3")
            .header("Range", "bytes=0-0")
            .build()
        client.newCall(req).execute().use { resp ->
            val range = resp.header("Content-Range")
            range?.substringAfter('/')?.toLongOrNull()
                ?: resp.header("Content-Length")?.toLongOrNull()
                ?: -1L
        }
    } catch (_: Exception) {
        -1L
    }

    internal fun parseHfTree(raw: String?): List<RemoteFileEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.parseToJsonElement(raw).jsonArray.mapNotNull { el ->
                val o = el.jsonObject
                if (o["type"]?.jsonPrimitive?.contentOrNull != "file") return@mapNotNull null
                val p = o["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val lfsSize = (o["lfs"] as? JsonObject)?.get("size")?.jsonPrimitive?.longOrNull
                val sz = lfsSize ?: o["size"]?.jsonPrimitive?.longOrNull ?: 0L
                RemoteFileEntry(p, sz)
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseModelScopeFiles(raw: String?): List<RemoteFileEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            val data = root["Data"]?.jsonObject ?: return emptyList()
            val files = data["Files"] as? JsonArray ?: return emptyList()
            files.mapNotNull { el ->
                val o = el.jsonObject
                if (o["Type"]?.jsonPrimitive?.contentOrNull != "blob") return@mapNotNull null
                val p = o["Path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val sz = o["Size"]?.jsonPrimitive?.longOrNull ?: 0L
                RemoteFileEntry(p, sz)
            }
        }.getOrDefault(emptyList())
    }

    data class RepoClassification(
        val format: ModelFormat,
        val engine: AsrEngine,
        val selectedFiles: List<RemoteFileEntry>,
        val warning: String?
    )

    /**
     * 智能分析模型仓库文件树，识别最佳架构与需要下载的最小精简文件集合（优先挑 int8 避免同时下 fp32 浪费流量）。
     */
    internal fun classifyRepoFiles(repoName: String, entries: List<RemoteFileEntry>): RepoClassification {
        val namesLower = entries.map { it.path.lowercase() }
        val onnxFiles = entries.filter { it.path.endsWith(".onnx", true) || it.path.endsWith(".onnx.data", true) }
        val ggufFiles = entries.filter { it.path.endsWith(".gguf", true) || (it.path.startsWith("ggml-", true) && it.path.endsWith(".bin", true)) }
        val mnnFiles = entries.filter { it.path.endsWith(".mnn", true) }
        val pteFiles = entries.filter { it.path.endsWith(".pte", true) }
        val tarBz2 = entries.filter { it.path.endsWith(".tar.bz2", true) }

        // 优先 1：ONNX + sherpa-onnx 兼容结构
        if (onnxFiles.isNotEmpty()) {
            val prunedOnnx = pruneFp32WhenInt8Exists(onnxFiles)
            val supportFiles = entries.filter { e ->
                val l = e.path.lowercase()
                l.endsWith("tokens.txt") || l.endsWith("vocab.json") || l.endsWith("merges.txt") ||
                    l.endsWith("tokenizer_config.json") || l.endsWith("tokenizer.json") ||
                    l.endsWith("bpe.model") || l.endsWith("configuration.json")
            }
            val combined = (prunedOnnx + supportFiles).distinctBy { it.path }
            val (_, guessed) = inferArchFromFilesAndName(repoName, combined.map { it.path })
            val warning = if (supportFiles.isEmpty()) {
                "检测到 ONNX 文件但未找到 tokens.txt / tokenizer，加载时可能报错，请确认该仓库是否为 sherpa-onnx 格式。"
            } else null
            return RepoClassification(ModelFormat.ONNX_SHERPA, guessed, combined, warning)
        }

        // 优先 2：仓库内已有打包好的 .tar.bz2
        if (tarBz2.isNotEmpty()) {
            val picked = tarBz2.firstOrNull { it.path.contains("int8", true) } ?: tarBz2.first()
            val (fmt, eng) = inferArchFromName("$repoName/${picked.path}")
            return RepoClassification(fmt, eng, listOf(picked), null)
        }

        // 优先 3：GGUF / GGML（whisper.cpp / llama.cpp 格式）
        if (ggufFiles.isNotEmpty()) {
            val picked = ggufFiles.firstOrNull { it.path.contains("q5", true) || it.path.contains("q4", true) || it.path.contains("q8", true) }
                ?: ggufFiles.first()
            return RepoClassification(
                ModelFormat.GGUF_GGML,
                AsrEngine.EXTERNAL,
                listOf(picked),
                "检测到 GGUF/GGML 量化模型，内置 ONNX 引擎不直接运行 GGUF，可在「引擎栏」接入 whisper.cpp 推理服务搭配使用。"
            )
        }

        if (mnnFiles.isNotEmpty()) {
            return RepoClassification(
                ModelFormat.MNN,
                AsrEngine.EXTERNAL,
                mnnFiles,
                "检测到 MNN 移动端模型，需在引擎栏搭配 MNN 推理引擎。"
            )
        }

        if (pteFiles.isNotEmpty()) {
            return RepoClassification(
                ModelFormat.EXECUTORCH,
                AsrEngine.EXTERNAL,
                pteFiles,
                "检测到 ExecuTorch (.pte) 模型，需搭配 ExecuTorch 运行时。"
            )
        }

        // 原始 PyTorch 权重（safetensors / pytorch_model.bin）
        val rawWeights = entries.filter {
            val l = it.path.lowercase()
            l.endsWith(".safetensors") || l.endsWith(".bin") || l.endsWith(".pt") || l.endsWith("config.json")
        }
        if (rawWeights.isNotEmpty()) {
            return RepoClassification(
                ModelFormat.PYTORCH_RAW,
                AsrEngine.EXTERNAL,
                rawWeights.take(4),
                "该仓库为原始 PyTorch 权重（未导出为移动端 ONNX/GGUF），手机端无法直接推理；建议搜索同名的 sherpa-onnx 或 onnx/gguf 量化版仓库。"
            )
        }

        throw IllegalArgumentException("未在仓库中找到可识别的模型权重文件（.onnx / .tar.bz2 / .gguf / .mnn / .pte）")
    }

    private fun pruneFp32WhenInt8Exists(files: List<RemoteFileEntry>): List<RemoteFileEntry> {
        val int8Bases = files.mapNotNull {
            if (it.path.endsWith(".int8.onnx", true)) it.path.removeSuffix(".int8.onnx") else null
        }.toSet()
        return files.filter { f ->
            if (f.path.endsWith(".onnx", true) && !f.path.endsWith(".int8.onnx", true)) {
                val base = f.path.removeSuffix(".onnx")
                base !in int8Bases
            } else true
        }
    }

    internal fun inferArchFromName(text: String): Pair<ModelFormat, AsrEngine> {
        val l = text.lowercase()
        val fmt = when {
            l.endsWith(".gguf") || (l.contains("ggml") && l.endsWith(".bin")) -> ModelFormat.GGUF_GGML
            l.endsWith(".mnn") -> ModelFormat.MNN
            l.endsWith(".pte") -> ModelFormat.EXECUTORCH
            else -> ModelFormat.ONNX_SHERPA
        }
        if (fmt != ModelFormat.ONNX_SHERPA) return fmt to AsrEngine.EXTERNAL
        val eng = when {
            l.contains("cohere") -> AsrEngine.COHERE
            l.contains("fire-red") || l.contains("firered") ->
                if (l.contains("aed")) AsrEngine.FIRERED_AED else AsrEngine.FIRERED_CTC
            l.contains("qwen3") -> AsrEngine.QWEN3
            l.contains("sense-voice") || l.contains("sensevoice") || l.contains("funasr-nano") -> AsrEngine.SENSEVOICE
            l.contains("paraformer") -> AsrEngine.PARAFORMER
            l.contains("whisper") -> AsrEngine.WHISPER
            l.contains("moonshine") -> AsrEngine.MOONSHINE
            l.contains("dolphin") -> AsrEngine.DOLPHIN
            l.contains("parakeet-tdt") || l.contains("zipformer") || l.contains("transducer") -> AsrEngine.TRANSDUCER
            l.contains("nemo") || l.contains("parakeet") -> AsrEngine.NEMO_CTC
            else -> AsrEngine.SENSEVOICE
        }
        return fmt to eng
    }

    internal fun inferArchFromFilesAndName(repoName: String, paths: List<String>): Pair<ModelFormat, AsrEngine> {
        val lowerPaths = paths.map { it.lowercase() }
        val hasJoiner = lowerPaths.any { it.contains("joiner") && it.endsWith(".onnx") }
        val hasConvFrontend = lowerPaths.any { it.endsWith("conv_frontend.onnx") }
        val hasPreprocess = lowerPaths.any { it.contains("preprocess") && it.endsWith(".onnx") }
        val hasEncoder = lowerPaths.any { it.contains("encoder") && it.endsWith(".onnx") }
        val hasDecoder = lowerPaths.any { it.contains("decoder") && it.endsWith(".onnx") }
        val l = repoName.lowercase()

        val eng = when {
            hasConvFrontend || l.contains("qwen3") -> AsrEngine.QWEN3
            hasJoiner -> AsrEngine.TRANSDUCER
            hasPreprocess || l.contains("moonshine") -> AsrEngine.MOONSHINE
            l.contains("cohere") -> AsrEngine.COHERE
            l.contains("fire-red") || l.contains("firered") ->
                if (hasEncoder && hasDecoder) AsrEngine.FIRERED_AED else AsrEngine.FIRERED_CTC
            l.contains("dolphin") -> AsrEngine.DOLPHIN
            l.contains("paraformer") -> AsrEngine.PARAFORMER
            l.contains("sense") || l.contains("funasr") -> AsrEngine.SENSEVOICE
            l.contains("whisper") -> AsrEngine.WHISPER
            l.contains("nemo") || l.contains("parakeet") -> if (hasJoiner) AsrEngine.TRANSDUCER else AsrEngine.NEMO_CTC
            hasEncoder && hasDecoder -> AsrEngine.WHISPER
            else -> AsrEngine.SENSEVOICE
        }
        return ModelFormat.ONNX_SHERPA to eng
    }

    private fun compatSummaryFor(format: ModelFormat, engine: AsrEngine): String = when {
        format == ModelFormat.ONNX_SHERPA && engine != AsrEngine.EXTERNAL ->
            "✅ 原生兼容内置 sherpa-onnx 2.0.4+（识别架构：${engine.name}），下载后直接离线运行"
        format == ModelFormat.GGUF_GGML ->
            "⚠️ GGUF/GGML 格式，需在引擎栏搭配 whisper.cpp / 本地推理服务运行"
        format == ModelFormat.MNN || format == ModelFormat.EXECUTORCH ->
            "⚠️ ${format.label} 格式，需搭配对应外部推理引擎"
        else ->
            "❌ 原始 PyTorch 权重未导出为移动端格式，暂不可直接离线运行"
    }

    private fun tierBySize(mb: Int): ModelTier = when {
        mb <= 280 -> ModelTier.LIGHT
        mb <= 650 -> ModelTier.MID
        else -> ModelTier.HEAVY
    }

    private fun buildCustomId(prefix: String, raw: String): String {
        val slug = raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(36)
        return "custom_${prefix}_${slug}_${(raw.hashCode().toUInt() % 997u)}"
    }
}
