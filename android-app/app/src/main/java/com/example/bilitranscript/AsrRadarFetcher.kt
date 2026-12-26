package com.example.bilitranscript

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** 一条实时抓取到的近 3 个月前沿 ASR 模型 / 推理引擎情报。 */
@Serializable
data class RadarModelItem(
    val id: String,
    val title: String,
    /** 来源：sherpa-onnx 官方 / HuggingFace / ModelScope / GitHub 新项目 */
    val source: String,
    /** 类型：MODEL 或 ENGINE */
    val itemType: String = "MODEL",
    val publishedDate: String,
    val publishedEpochMs: Long,
    val sizeBytes: Long = 0L,
    val popularity: Int = 0,
    val summary: String = "",
    val formatLabel: String = "ONNX · sherpa",
    val runnableNatively: Boolean = false,
    /** 仓库主页或原始链接 */
    val repoUrl: String,
    /** 可用的下载通道列表（已自动补充国内加速镜像） */
    val downloadChannels: List<String> = emptyList(),
    val tags: List<String> = emptyList()
)

/** 实时抓取雷达缓存快照。 */
@Serializable
data class RadarSnapshot(
    val fetchedAtMs: Long = 0L,
    val windowDays: Int = 90,
    val items: List<RadarModelItem> = emptyList(),
    val sourceStats: Map<String, Int> = emptyMap(),
    val lastError: String? = null
)

/**
 * 前沿语音转文字模型实时抓取器（近 90 天 / 3 个月）：
 *  并发直连四大实时源，无需第三方中转后端：
 *   1. GitHub `k2-fsa/sherpa-onnx` `asr-models` Release（近 90 天新上传的端侧成品 `.tar.bz2`，一键下载直接能跑）
 *   2. HuggingFace Hub API（自动 `hf-mirror.com` + `huggingface.co` 双源，按 `lastModified` 抓取最新 ASR 仓库）
 *   3. ModelScope 魔搭社区 API（国内直连高速，抓取 `auto-speech-recognition` 最新模型）
 *   4. GitHub Search API（抓取近 90 天新开源的高星 ASR / 移动端推理项目）
 *
 *  支持实时手动抓取 + 本地 JSON 缓存 + 定时自动增量刷新（间隔可在设置里配 6h / 12h / 24h）。
 */
class AsrRadarFetcher(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val cacheFile: File
        get() = File(context.filesDir, "asr_radar_cache.json")

    private val _snapshot = MutableStateFlow(loadCache())
    val snapshot: StateFlow<RadarSnapshot> = _snapshot

    private val _fetching = MutableStateFlow(false)
    val fetching: StateFlow<Boolean> = _fetching

    private fun loadCache(): RadarSnapshot = runCatching {
        if (!cacheFile.isFile) RadarSnapshot()
        else json.decodeFromString<RadarSnapshot>(cacheFile.readText())
    }.getOrDefault(RadarSnapshot())

    private fun saveCache(snap: RadarSnapshot) {
        runCatching { cacheFile.writeText(json.encodeToString(snap)) }
    }

    /** 是否已超过自动刷新间隔，需要在后台静默实时抓取。 */
    fun isRefreshDue(intervalHours: Int): Boolean {
        val last = _snapshot.value.fetchedAtMs
        if (last <= 0L) return true
        return System.currentTimeMillis() - last >= intervalHours.coerceAtLeast(1) * 3_600_000L
    }

    /** 并发实时抓取近 [windowDays] 天内全网新发布的转文字模型与下载通道。 */
    suspend fun fetchLive(windowDays: Int = 90): RadarSnapshot = withContext(Dispatchers.IO) {
        if (_fetching.value) return@withContext _snapshot.value
        _fetching.value = true
        val nowMs = System.currentTimeMillis()
        val cutoffMs = nowMs - windowDays.coerceIn(7, 180).toLong() * 86_400_000L
        val cutoffDate = Instant.ofEpochMilli(cutoffMs).atOffset(ZoneOffset.UTC).toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)

        try {
            val results = coroutineScope {
                listOf(
                    async { "sherpa-onnx 官方" to runCatching { fetchSherpaOfficialAssets(cutoffMs) }.getOrElse { emptyList() } },
                    async { "HuggingFace" to runCatching { fetchHuggingFaceModels(cutoffMs) }.getOrElse { emptyList() } },
                    async { "ModelScope" to runCatching { fetchModelScopeModels(cutoffMs) }.getOrElse { emptyList() } },
                    async { "GitHub 开源" to runCatching { fetchGithubTrendingAsr(cutoffDate, cutoffMs) }.getOrElse { emptyList() } }
                ).awaitAll()
            }

            val stats = results.associate { it.first to it.second.size }
            val merged = results.flatMap { it.second }
                .distinctBy { it.id }
                .sortedWith(
                    compareByDescending<RadarModelItem> { it.runnableNatively }
                        .thenByDescending { it.publishedEpochMs }
                        .thenByDescending { it.popularity }
                )

            val snap = RadarSnapshot(
                fetchedAtMs = nowMs,
                windowDays = windowDays,
                items = merged,
                sourceStats = stats,
                lastError = if (merged.isEmpty()) "本次未抓到新条目，请检查网络后重试" else null
            )
            _snapshot.value = snap
            saveCache(snap)
            Log.i(TAG, "实时抓取完成（近 ${windowDays}天）：共 ${merged.size} 条 $stats")
            snap
        } catch (e: Exception) {
            Log.e(TAG, "实时抓取异常: ${e.message}", e)
            val errSnap = _snapshot.value.copy(lastError = e.message ?: "抓取失败")
            _snapshot.value = errSnap
            errSnap
        } finally {
            _fetching.value = false
        }
    }

    /** 源 1：k2-fsa/sherpa-onnx asr-models Release 近 N 天新上传成品模型包（直接原生可跑！）。 */
    private fun fetchSherpaOfficialAssets(cutoffMs: Long): List<RadarModelItem> {
        val req = Request.Builder()
            .url("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/asr-models")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "BiliTranscript/3")
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string().orEmpty()
        }
        val assets = json.parseToJsonElement(body).jsonObject["assets"] as? JsonArray ?: return emptyList()
        return assets.mapNotNull { el ->
            val a = el as? JsonObject ?: return@mapNotNull null
            val name = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dl = a["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val size = a["size"]?.jsonPrimitive?.longOrNull ?: 0L
            val updated = a["updated_at"]?.jsonPrimitive?.contentOrNull
                ?: a["created_at"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!name.endsWith(".tar.bz2", true) || dl.isBlank()) return@mapNotNull null
            val epoch = parseIsoMillis(updated)
            if (epoch < cutoffMs) return@mapNotNull null

            val (_, arch) = RepoImporter.inferArchFromName(name)
            val cleanTitle = name.removePrefix("sherpa-onnx-").removeSuffix(".tar.bz2")
            val isInt8 = name.contains("int8", true) || name.contains("int4", true)
            RadarModelItem(
                id = "sherpa:$name",
                title = cleanTitle,
                source = "sherpa-onnx 官方",
                itemType = "MODEL",
                publishedDate = updated.take(10),
                publishedEpochMs = epoch,
                sizeBytes = size,
                popularity = if (isInt8) 120 else 80,
                summary = "端侧成品包（${arch.name}，${formatMb(size)}），下载解压即直接离线运行",
                formatLabel = "ONNX · sherpa",
                runnableNatively = true,
                repoUrl = dl,
                downloadChannels = InferenceEngineRegistry.buildAcceleratedUrls(dl),
                tags = buildList {
                    add(arch.name)
                    if (isInt8) add("量化加速")
                    add("原生可跑")
                }
            )
        }.sortedByDescending { it.publishedEpochMs }.take(24)
    }

    /** 源 2：HuggingFace Hub API（优先 hf-mirror，失败回落 huggingface.co）。 */
    private fun fetchHuggingFaceModels(cutoffMs: Long): List<RadarModelItem> {
        val queries = listOf(
            "api/models?pipeline_tag=automatic-speech-recognition&sort=downloads&direction=-1&limit=45",
            "api/models?search=sherpa-onnx&sort=lastModified&direction=-1&limit=25"
        )
        val hosts = listOf("https://hf-mirror.com/", "https://huggingface.co/")
        val found = mutableListOf<RadarModelItem>()

        for (q in queries) {
            var body: String? = null
            for (h in hosts) {
                runCatching {
                    val req = Request.Builder().url("$h$q").header("User-Agent", "BiliTranscript/3").build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) body = resp.body?.string()
                    }
                }
                if (!body.isNullOrBlank()) break
            }
            if (body.isNullOrBlank()) continue
            val arr = runCatching { json.parseToJsonElement(body!!).jsonArray }.getOrNull() ?: continue
            for (el in arr) {
                val o = el as? JsonObject ?: continue
                val id = o["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (id.isBlank()) continue
                val ts = o["lastModified"]?.jsonPrimitive?.contentOrNull
                    ?: o["createdAt"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val epoch = parseIsoMillis(ts)
                if (epoch < cutoffMs) continue

                val downloads = o["downloads"]?.jsonPrimitive?.intOrNull ?: 0
                val likes = o["likes"]?.jsonPrimitive?.intOrNull ?: 0
                val tags = (o["tags"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                val l = (id + " " + tags.joinToString(" ")).lowercase()
                val isOnnx = l.contains("onnx") || l.contains("sherpa")
                val isGguf = l.contains("gguf") || l.contains("ggml")
                // 过滤既非端侧格式又无下载热度的测试空仓
                if (!isOnnx && !isGguf && downloads < 20 && likes < 3) continue

                val formatLabel = when {
                    isOnnx -> "ONNX · sherpa"
                    isGguf -> "GGUF / GGML"
                    else -> "PyTorch / 开源权重"
                }
                val repoUrl = "https://huggingface.co/$id"
                val mirrorUrl = "https://hf-mirror.com/$id"
                found += RadarModelItem(
                    id = "hf:$id",
                    title = id.substringAfter('/'),
                    source = "HuggingFace",
                    itemType = "MODEL",
                    publishedDate = ts.take(10),
                    publishedEpochMs = epoch,
                    popularity = likes * 5 + (downloads / 100),
                    summary = "作者 ${id.substringBefore('/')} · 下载 ${downloads} · 点赞 ${likes}",
                    formatLabel = formatLabel,
                    runnableNatively = isOnnx,
                    repoUrl = repoUrl,
                    downloadChannels = listOf(mirrorUrl, repoUrl),
                    tags = buildList {
                        if (isOnnx) add("ONNX")
                        if (isGguf) add("GGUF")
                        if (l.contains("zh") || l.contains("chinese")) add("中文")
                        if (l.contains("multilingual")) add("多语种")
                    }
                )
            }
        }
        return found.distinctBy { it.id }.sortedByDescending { it.publishedEpochMs }.take(24)
    }

    /** 源 3：ModelScope 魔搭社区最新语音识别模型（国内直连高速）。 */
    private fun fetchModelScopeModels(cutoffMs: Long): List<RadarModelItem> {
        val payload = """{"PageSize":25,"PageNumber":1,"SortBy":"GmtModified","Criterion":[{"category":"tasks","predicate":"contains","values":["auto-speech-recognition"]}]}"""
        val req = Request.Builder()
            .url("https://modelscope.cn/api/v1/dolphin/models")
            .put(payload.toRequestBody("application/json".toMediaType()))
            .header("User-Agent", "Mozilla/5.0 BiliTranscript/3")
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string().orEmpty()
        }
        val models = runCatching {
            json.parseToJsonElement(body).jsonObject["Data"]?.jsonObject
                ?.get("Model")?.jsonObject?.get("Models")?.jsonArray
        }.getOrNull() ?: return emptyList()

        return models.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val owner = o["Path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val name = o["Name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (owner.isBlank() || name.isBlank()) return@mapNotNull null
            val updatedSec = o["LastUpdatedTime"]?.jsonPrimitive?.longOrNull ?: 0L
            val epoch = if (updatedSec > 10_000_000_000L) updatedSec else updatedSec * 1000L
            if (epoch < cutoffMs) return@mapNotNull null

            val downloads = o["Downloads"]?.jsonPrimitive?.intOrNull ?: 0
            val stars = o["Stars"]?.jsonPrimitive?.intOrNull ?: 0
            val desc = o["ChineseName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                .ifBlank { o["Description"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            val l = "$owner/$name $desc".lowercase()
            val isOnnx = l.contains("onnx") || l.contains("sherpa")
            val isGguf = l.contains("gguf") || l.contains("ggml")
            val repoUrl = "https://modelscope.cn/models/$owner/$name"
            val dateStr = Instant.ofEpochMilli(epoch).atOffset(ZoneOffset.UTC).toLocalDate()
                .format(DateTimeFormatter.ISO_LOCAL_DATE)

            RadarModelItem(
                id = "ms:$owner/$name",
                title = name,
                source = "ModelScope",
                itemType = "MODEL",
                publishedDate = dateStr,
                publishedEpochMs = epoch,
                popularity = stars * 8 + downloads,
                summary = desc.ifBlank { "魔搭社区 $owner · 下载 $downloads · 收藏 $stars" }.take(90),
                formatLabel = when {
                    isOnnx -> "ONNX · sherpa"
                    isGguf -> "GGUF / GGML"
                    else -> "魔搭仓库"
                },
                runnableNatively = isOnnx,
                repoUrl = repoUrl,
                downloadChannels = listOf(repoUrl),
                tags = buildList {
                    add("国内直连")
                    if (isOnnx) add("ONNX")
                    if (isGguf) add("GGUF")
                }
            )
        }.take(20)
    }

    /** 源 4：GitHub 近 N 天高星新发布 ASR / 语音转文字 / 推理引擎项目。 */
    private fun fetchGithubTrendingAsr(cutoffDate: String, cutoffMs: Long): List<RadarModelItem> {
        val q = java.net.URLEncoder.encode("(speech-to-text OR ASR OR transcribe OR whisper OR sherpa-onnx) created:>=$cutoffDate", "UTF-8")
        val req = Request.Builder()
            .url("https://api.github.com/search/repositories?q=$q&sort=stars&order=desc&per_page=15")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "BiliTranscript/3")
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string().orEmpty()
        }
        val items = json.parseToJsonElement(body).jsonObject["items"] as? JsonArray ?: return emptyList()
        return items.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val fullName = o["full_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val htmlUrl = o["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val desc = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val stars = o["stargazers_count"]?.jsonPrimitive?.intOrNull ?: 0
            val created = o["created_at"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (fullName.isBlank() || htmlUrl.isBlank()) return@mapNotNull null
            val epoch = parseIsoMillis(created).takeIf { it >= cutoffMs } ?: return@mapNotNull null
            val l = "$fullName $desc".lowercase()
            val looksEngine = l.contains("runtime") || l.contains("engine") || l.contains("inference") ||
                l.contains("cpp") || l.contains("onnx") || l.contains("android")
            RadarModelItem(
                id = "gh:$fullName",
                title = fullName,
                source = "GitHub 开源",
                itemType = if (looksEngine) "ENGINE" else "MODEL",
                publishedDate = created.take(10),
                publishedEpochMs = epoch,
                popularity = stars,
                summary = desc.ifBlank { "近 3 个月新发布开源项目 · ★ $stars" }.take(110),
                formatLabel = if (looksEngine) "推理引擎 / 框架" else "开源 ASR 项目",
                runnableNatively = false,
                repoUrl = htmlUrl,
                downloadChannels = listOf(htmlUrl, "https://gh-proxy.com/$htmlUrl"),
                tags = listOf("★ $stars", if (looksEngine) "可导入引擎" else "开源项目")
            )
        }
    }

    internal fun parseIsoMillis(iso: String): Long = runCatching {
        Instant.parse(iso.trim()).toEpochMilli()
    }.getOrElse {
        runCatching {
            LocalDate.parse(iso.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrDefault(0L)
    }

    private fun formatMb(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "未知大小"
    }

    companion object {
        private const val TAG = "AsrRadarFetcher"
    }
}
