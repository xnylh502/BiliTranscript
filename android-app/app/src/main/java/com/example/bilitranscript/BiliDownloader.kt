package com.example.bilitranscript

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * B站及多平台视频下载器
 * 流程：解析链接 → 获取视频信息 → [可选抓取官方字幕] → 获取音频流 → 断流续传下载音频
 *
 * v3 修复：
 *  - 所有 OkHttp Response 统一使用 `.use { ... }` 关闭，杜绝连接池与 socket 泄漏
 *  - playurl 支持携带 SESSDATA Cookie
 *  - 升级 B站 av2bv 算法至 2023+ 新规范并修正 av 匹配边界（大小写不敏感，不再误匹配普通单词）
 *  - 短链重定向支持多跳追踪（最多 5 跳）
 */
class BiliDownloader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val redirectClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1"

        private val BV_REGEX = Regex("BV[1-9A-HJ-NP-Za-km-z]{10}")
        private val AV_REGEX = Regex("(?i)(?:^|[^a-z0-9])av(\\d+)(?:$|[^a-z0-9])")

        /** B站 2023+ 新版 av2bv 算法（支持超大 av 号）。 */
        internal fun av2bv(aid: Long): String {
            val table = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
            val xorCode = 23442827791579L
            val maxAid = 1L shl 51
            val base = 58L

            val chars = charArrayOf('B', 'V', '1', '0', '0', '0', '0', '0', '0', '0', '0', '0')
            var tmp = (maxAid or aid) xor xorCode
            var idx = 11
            while (tmp > 0 && idx >= 3) {
                chars[idx] = table[(tmp % base).toInt()]
                tmp /= base
                idx--
            }
            // 按官方位序交换 (3,9) 与 (4,7)
            val t1 = chars[3]; chars[3] = chars[9]; chars[9] = t1
            val t2 = chars[4]; chars[4] = chars[7]; chars[7] = t2
            return String(chars)
        }

        /** 识别文本中所属平台名（用于卡片平台标签与剪贴板识别）。 */
        fun detectPlatform(input: String): String {
            val s = input.trim()
            return when {
                s.contains("douyin.com") || s.contains("iesdouyin.com") -> "抖音"
                s.contains("xiaohongshu.com") || s.contains("xhslink.com") -> "小红书"
                s.contains("kuaishou.com") || s.contains("gifshow.com") -> "快手"
                s.contains("bilibili.com") || s.contains("b23.tv") || s.contains("bili2233.cn") ||
                    BV_REGEX.containsMatchIn(s) || AV_REGEX.containsMatchIn(s) -> "B站"
                else -> ""
            }
        }

        /** 判断一段剪贴板文字是否像支持的视频分享链接。 */
        fun looksLikeSupportedLink(text: String): Boolean = detectPlatform(text).isNotEmpty()
    }

    /**
     * 从各种视频链接中提取平台标识：
     *  - B站 → BV 号
     *  - 抖音/小红书/快手 → `dy_/xhs_/ks_` + 编码后的原始链接
     */
    fun extractBvid(url: String): String? {
        val trimmed = url.trim()

        if (trimmed.contains("douyin.com") || trimmed.contains("v.douyin.com") || trimmed.contains("iesdouyin.com")) {
            return "dy_" + URLEncoder.encode(trimmed, "UTF-8")
        }
        if (trimmed.contains("xiaohongshu.com") || trimmed.contains("xhslink.com")) {
            return "xhs_" + URLEncoder.encode(trimmed, "UTF-8")
        }
        if (trimmed.contains("kuaishou.com") || trimmed.contains("v.kuaishou.com") || trimmed.contains("gifshow.com")) {
            return "ks_" + URLEncoder.encode(trimmed, "UTF-8")
        }

        // 1. 直接从文本中提取 BV 号
        BV_REGEX.find(trimmed)?.let { return it.value }

        // 2. 短链接 b23.tv / bili2233.cn
        if (trimmed.contains("b23.tv") || trimmed.contains("bili2233.cn")) {
            return resolveShortLink(trimmed)
        }

        // 3. AV 号转 BV 号（大小写不敏感且要求词边界）
        AV_REGEX.find(trimmed)?.let { match ->
            val aid = match.groupValues[1].toLongOrNull() ?: return null
            return av2bv(aid)
        }

        return null
    }

    private fun resolveShortLink(shortUrl: String): String? {
        val shortLinkRegex = Regex("https?://(b23\\.tv|bili2233\\.cn)/[A-Za-z0-9]+")
        val match = shortLinkRegex.find(shortUrl) ?: return null
        val actualShortUrl = match.value

        return try {
            val resolved = getFinalRedirectUrl(actualShortUrl)
            if (resolved != null && resolved != actualShortUrl) {
                extractBvid(resolved)?.let { return it }
            }
            val getRequest = Request.Builder()
                .url(actualShortUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                .build()
            client.newCall(getRequest).execute().use { resp ->
                extractBvid(resp.request.url.toString())
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getVideoInfo(bvid: String): VideoInfo {
        if (bvid.startsWith("dy_")) {
            val shareUrl = URLDecoder.decode(bvid.substring(3), "UTF-8")
            return VideoInfo(bvid = bvid, cid = 0L, title = fetchExternalTitle(shareUrl) ?: "抖音视频", duration = 0)
        }
        if (bvid.startsWith("xhs_")) {
            val shareUrl = URLDecoder.decode(bvid.substring(4), "UTF-8")
            return VideoInfo(bvid = bvid, cid = 0L, title = fetchExternalTitle(shareUrl) ?: "小红书视频", duration = 0)
        }
        if (bvid.startsWith("ks_")) {
            val shareUrl = URLDecoder.decode(bvid.substring(3), "UTF-8")
            return VideoInfo(bvid = bvid, cid = 0L, title = fetchExternalTitle(shareUrl) ?: "快手视频", duration = 0)
        }

        val infoUrl = "https://api.bilibili.com/x/web-interface/view?bvid=$bvid"
        val infoRequest = Request.Builder()
            .url(infoUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
            .header("Referer", "https://www.bilibili.com/")
            .build()

        client.newCall(infoRequest).execute().use { infoResponse ->
            if (!infoResponse.isSuccessful) {
                throw Exception("获取视频信息失败: HTTP ${infoResponse.code}")
            }
            val infoBody = infoResponse.body?.string() ?: throw Exception("响应为空")
            val infoData = json.decodeFromString<BiliResponse<VideoDetail>>(infoBody)

            if (infoData.code != 0) {
                throw Exception("B站 API 错误: ${infoData.message}")
            }
            val detail = infoData.data ?: throw Exception("视频信息为空")
            return VideoInfo(
                bvid = bvid,
                cid = detail.cid,
                title = detail.title,
                duration = detail.duration
            )
        }
    }

    fun fetchSubtitle(videoInfo: VideoInfo, sessdata: String = ""): SubtitleData? {
        return try {
            val url = "https://api.bilibili.com/x/player/v2?bvid=${videoInfo.bvid}&cid=${videoInfo.cid}"
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                .header("Referer", "https://www.bilibili.com/video/${videoInfo.bvid}")
            if (sessdata.isNotBlank()) builder.header("Cookie", "SESSDATA=$sessdata")

            val body = client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string() ?: return null
            }

            val parsed = json.decodeFromString<BiliResponse<PlayerV2Data>>(body)
            val subtitles = parsed.data?.subtitle?.subtitles.orEmpty()
            if (subtitles.isEmpty()) return null

            val chosen = subtitles.firstOrNull { it.lan.lowercase() in CHINESE_LANS }
                ?: subtitles.first()

            var subUrl = chosen.subtitleUrl
            if (subUrl.isBlank()) return null
            if (subUrl.startsWith("//")) subUrl = "https:$subUrl"

            val subBody = client.newCall(
                Request.Builder()
                    .url(subUrl)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                    .build()
            ).execute().use { subResp ->
                if (!subResp.isSuccessful) return null
                subResp.body?.string() ?: return null
            }

            val parsedSub = json.decodeFromString<SubtitleBody>(subBody)
            val lines = parsedSub.body.filter { it.content.isNotBlank() }
            if (lines.isEmpty()) return null

            val segments = lines.map {
                TranscriptSegment(
                    startMs = (it.from * 1000).toLong(),
                    endMs = (it.to * 1000).toLong(),
                    text = it.content.trim()
                )
            }
            SubtitleData(
                text = segments.joinToString("\n") { it.text },
                segments = segments,
                langDoc = chosen.lanDoc.ifBlank { chosen.lan }
            )
        } catch (e: Exception) {
            android.util.Log.w("BiliDownloader", "字幕抓取失败（降级到语音识别）: ${e.message}")
            null
        }
    }

    fun downloadAudio(
        videoInfo: VideoInfo,
        outputFile: File,
        lowBitrate: Boolean = true,
        sessdata: String = "",
        onProgress: ((Long, Long) -> Unit)? = null
    ): Boolean {
        if (videoInfo.bvid.startsWith("dy_")) {
            return try {
                val shareUrl = URLDecoder.decode(videoInfo.bvid.substring(3), "UTF-8")
                downloadUrlToFile(getDouyinStreamUrl(shareUrl), outputFile, onProgress = onProgress)
            } catch (e: Exception) {
                android.util.Log.e("BiliDownloader", "抖音视频下载失败: ${e.message}", e)
                throw e
            }
        }
        if (videoInfo.bvid.startsWith("xhs_")) {
            return try {
                val shareUrl = URLDecoder.decode(videoInfo.bvid.substring(4), "UTF-8")
                downloadUrlToFile(getXiaohongshuStreamUrl(shareUrl), outputFile, onProgress = onProgress)
            } catch (e: Exception) {
                android.util.Log.e("BiliDownloader", "小红书视频下载失败: ${e.message}", e)
                throw e
            }
        }
        if (videoInfo.bvid.startsWith("ks_")) {
            return try {
                val shareUrl = URLDecoder.decode(videoInfo.bvid.substring(3), "UTF-8")
                downloadUrlToFile(getKuaishouStreamUrl(shareUrl), outputFile, onProgress = onProgress)
            } catch (e: Exception) {
                android.util.Log.e("BiliDownloader", "快手视频下载失败: ${e.message}", e)
                throw e
            }
        }

        val playUrl = "https://api.bilibili.com/x/player/playurl?bvid=${videoInfo.bvid}&cid=${videoInfo.cid}&fnval=16"
        val playReqBuilder = Request.Builder()
            .url(playUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
            .header("Referer", "https://www.bilibili.com/")
        if (sessdata.isNotBlank()) playReqBuilder.header("Cookie", "SESSDATA=$sessdata")

        val playBody = client.newCall(playReqBuilder.build()).execute().use { playResponse ->
            android.util.Log.d("BiliDownloader", "playurl response code=${playResponse.code}")
            if (!playResponse.isSuccessful) return false
            playResponse.body?.string() ?: return false
        }

        val playData = json.decodeFromString<BiliResponse<PlayData>>(playBody)
        if (playData.code != 0 || playData.data == null) {
            android.util.Log.e("BiliDownloader", "playurl API error: code=${playData.code}, msg=${playData.message}")
            return false
        }

        val dashAudios = playData.data.dash?.audio.orEmpty()
        val selectedDash = if (lowBitrate) dashAudios.minByOrNull { it.id } else dashAudios.maxByOrNull { it.id }
        val primaryUrl = playData.data.durl?.firstOrNull()?.url ?: selectedDash?.baseUrl ?: return false

        val candidateUrls = buildList {
            add(primaryUrl)
            selectedDash?.backupUrl?.forEach { if (it.isNotBlank()) add(it) }
            playData.data.durl?.firstOrNull()?.backupUrl?.forEach { if (it.isNotBlank()) add(it) }
        }.distinct()

        for (candidate in candidateUrls) {
            if (downloadBiliAudioUrl(candidate, videoInfo.bvid, outputFile, onProgress)) {
                return true
            }
        }
        return false
    }

    private fun downloadBiliAudioUrl(
        audioUrl: String,
        bvid: String,
        outputFile: File,
        onProgress: ((Long, Long) -> Unit)?
    ): Boolean {
        val audioRequest = Request.Builder()
            .url(audioUrl)
            .header("User-Agent", CHROME_UA)
            .header("Referer", "https://www.bilibili.com/video/$bvid")
            .header("Origin", "https://www.bilibili.com")
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .build()

        var contentLen = -1L
        val firstOk = client.newCall(audioRequest).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                android.util.Log.w("BiliDownloader", "音频流请求失败: HTTP ${resp.code}")
                false
            } else {
                contentLen = resp.body?.contentLength() ?: -1L
                pumpToFile(resp, outputFile, append = false, totalForProgress = contentLen, alreadyHave = 0, onProgress = onProgress)
                true
            }
        }
        if (!firstOk) return false

        resumeUntilComplete(audioUrl, bvid, outputFile, contentLen, onProgress)
        val success = isComplete(outputFile, contentLen)
        if (!success) outputFile.delete()
        return success
    }

    private fun pumpToFile(
        resp: okhttp3.Response,
        outputFile: File,
        append: Boolean,
        totalForProgress: Long,
        alreadyHave: Long,
        onProgress: ((Long, Long) -> Unit)?
    ) {
        resp.body?.byteStream()?.use { input ->
            java.io.FileOutputStream(outputFile, append).use { output ->
                val buffer = ByteArray(16 * 1024)
                var written = 0L
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    output.write(buffer, 0, read)
                    written += read
                    if (totalForProgress > 0) onProgress?.invoke(alreadyHave + written, totalForProgress)
                }
            }
        }
    }

    private fun resumeUntilComplete(
        audioUrl: String,
        bvid: String,
        outputFile: File,
        contentLen: Long,
        onProgress: ((Long, Long) -> Unit)?
    ) {
        var rounds = 0
        while (contentLen > 0 && outputFile.length() < contentLen && rounds < 3) {
            rounds++
            android.util.Log.w("BiliDownloader", "音频不完整(${outputFile.length()}/$contentLen)，第 $rounds 轮 Range 续传...")
            try {
                val resumeReq = Request.Builder()
                    .url(audioUrl)
                    .header("User-Agent", CHROME_UA)
                    .header("Referer", "https://www.bilibili.com/video/$bvid")
                    .header("Origin", "https://www.bilibili.com")
                    .header("Accept", "*/*")
                    .header("Range", "bytes=${outputFile.length()}-")
                    .build()
                client.newCall(resumeReq).execute().use { rr ->
                    if (!rr.isSuccessful && rr.code != 206) {
                        android.util.Log.w("BiliDownloader", "续传请求被拒: HTTP ${rr.code}")
                        return
                    }
                    pumpToFile(rr, outputFile, append = true, totalForProgress = contentLen, alreadyHave = outputFile.length(), onProgress = onProgress)
                }
            } catch (e: Exception) {
                android.util.Log.w("BiliDownloader", "续传异常(第${rounds}轮): ${e.message}")
            }
        }
    }

    private fun isComplete(outputFile: File, contentLen: Long): Boolean =
        outputFile.exists() && outputFile.length() > 0 && (contentLen <= 0 || outputFile.length() >= contentLen)

    private fun getDouyinStreamUrl(shareUrl: String): String {
        val realUrl = getFinalRedirectUrl(shareUrl) ?: shareUrl
        val req = Request.Builder().url(realUrl).header("User-Agent", MOBILE_UA).build()
        client.newCall(req).execute().use { resp ->
            val html = resp.body?.string() ?: throw Exception("抖音页面内容为空")
            val decoded = try { URLDecoder.decode(html, "UTF-8") } catch (_: Exception) { "" }
            val haystacks = listOf(html, decoded)
            val patterns = listOf(
                Regex("\"playAddr\"\\s*:\\s*\"([^\"]+)\""),
                Regex("\"play_addr\"\\s*:\\s*\\{\\s*\"url_list\"\\s*:\\s*\\[\\s*\"([^\"]+)\""),
                Regex("\"download_addr\"[^}]*\"url_list\"\\s*:\\s*\\[\\s*\"([^\"]+)\""),
                Regex("property=\"og:video\"\\s*content=\"([^\"]+)\""),
                Regex("https?://[a-zA-Z0-9.-]+/aweme/v1/play/[^\"\\s]+")
            )
            for (hay in haystacks) {
                for (p in patterns) {
                    val m = p.find(hay)
                    if (m != null) {
                        return m.groupValues.getOrNull(1).orEmpty().ifBlank { m.value }
                            .replace("\\u002F", "/").replace("\\u0026", "&")
                    }
                }
            }
            throw Exception("抖音链接解析失败：平台风控或需登录验证，请稍后重试或改用本地文件导入")
        }
    }

    private fun getXiaohongshuStreamUrl(shareUrl: String): String {
        val realUrl = getFinalRedirectUrl(shareUrl) ?: shareUrl
        val req = Request.Builder().url(realUrl).header("User-Agent", CHROME_UA).build()
        client.newCall(req).execute().use { resp ->
            val html = resp.body?.string() ?: throw Exception("小红书页面内容为空")
            val patterns = listOf(
                Regex("\"masterUrl\"\\s*:\\s*\"([^\"]+)\""),
                Regex("property=\"og:video\"\\s*content=\"([^\"]+)\""),
                Regex("\"url\"\\s*:\\s*\"(https?://[^\"]*?\\.mp4[^\"]*)\""),
                Regex("\"h264\"[^}]*\"url\"\\s*:\\s*\"([^\"]+)\"")
            )
            for (p in patterns) {
                val m = p.find(html)
                if (m != null) {
                    return m.groupValues[1].replace("\\u002F", "/").replace("\\u0026", "&")
                }
            }
            if (html.contains("imageList") || html.contains("\"images\"")) {
                throw Exception("该小红书笔记为图文贴，没有音轨可提取")
            }
            throw Exception("小红书链接解析失败：页面需登录或触发风控，请稍后重试")
        }
    }

    private fun getKuaishouStreamUrl(shareUrl: String): String {
        val realUrl = getFinalRedirectUrl(shareUrl) ?: shareUrl
        val req = Request.Builder().url(realUrl).header("User-Agent", MOBILE_UA).build()
        client.newCall(req).execute().use { resp ->
            val html = resp.body?.string() ?: throw Exception("快手页面内容为空")
            val decoded = try { URLDecoder.decode(html, "UTF-8") } catch (_: Exception) { "" }
            val haystacks = listOf(html, decoded)
            val patterns = listOf(
                Regex("\"playUrl\"\\s*:\\s*\"([^\"]+)\""),
                Regex("\"photoUrl\"\\s*:\\s*\"([^\"]+)\""),
                Regex("\"mainMvUrls\"\\s*:\\s*\\[\\s*\\{[^}]*\"url\"\\s*:\\s*\"([^\"]+)\""),
                Regex("property=\"og:video\"\\s*content=\"([^\"]+)\"")
            )
            for (hay in haystacks) {
                for (p in patterns) {
                    val m = p.find(hay)
                    if (m != null) {
                        return m.groupValues[1].replace("\\u002F", "/").replace("\\u0026", "&")
                    }
                }
            }
            throw Exception("快手链接解析失败：页面需登录或触发风控，请稍后重试")
        }
    }

    private fun fetchExternalTitle(shareUrl: String): String? {
        return try {
            val realUrl = getFinalRedirectUrl(shareUrl) ?: shareUrl
            val req = Request.Builder().url(realUrl).header("User-Agent", MOBILE_UA).build()
            client.newCall(req).execute().use { resp ->
                val html = resp.body?.string() ?: return null
                val patterns = listOf(
                    Regex("property=\"og:title\"\\s*content=\"([^\"]+)\""),
                    Regex("\"desc\"\\s*:\\s*\"([^\"]{1,80})\""),
                    Regex("\"caption\"\\s*:\\s*\"([^\"]{1,80})\""),
                    Regex("<title>([^<]{1,80})</title>")
                )
                patterns.firstNotNullOfOrNull { p -> p.find(html)?.groupValues?.get(1) }
                    ?.replace("\\u002F", "/")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !it.contains("验证") && !it.contains("登录") }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 追踪短链接多跳重定向（最多 5 跳）。 */
    private fun getFinalRedirectUrl(shortUrl: String): String? {
        val urlPattern = Regex("https?://[a-zA-Z0-9./_?=&%-]+")
        var current = urlPattern.find(shortUrl)?.value ?: return null
        return try {
            for (hop in 0 until 5) {
                val req = Request.Builder().url(current).head().header("User-Agent", MOBILE_UA).build()
                val nextLoc = redirectClient.newCall(req).execute().use { resp ->
                    resp.header("Location")
                }
                if (nextLoc.isNullOrBlank()) return current
                current = when {
                    nextLoc.startsWith("http") -> nextLoc
                    nextLoc.startsWith("//") -> "https:$nextLoc"
                    else -> current
                }
            }
            current
        } catch (_: Exception) {
            current
        }
    }

    private fun downloadUrlToFile(url: String, outputFile: File, onProgress: ((Long, Long) -> Unit)? = null): Boolean {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", CHROME_UA)
            .header("Accept", "*/*")
            .build()
        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) return false
            val contentLen = response.body?.contentLength() ?: -1L
            pumpToFile(response, outputFile, append = false, totalForProgress = contentLen, alreadyHave = 0, onProgress = onProgress)
            val ok = isComplete(outputFile, contentLen)
            if (!ok) {
                android.util.Log.e("BiliDownloader", "站外音频下载不完整: ${outputFile.length()}/$contentLen")
                outputFile.delete()
            }
            return ok
        }
    }
}

// ============ 数据类 ============

data class VideoInfo(
    val bvid: String,
    val cid: Long,
    val title: String,
    val duration: Int
)

@Serializable
data class BiliResponse<T>(
    val code: Int,
    val message: String,
    val data: T? = null
)

@Serializable
data class VideoDetail(
    val bvid: String,
    val cid: Long,
    val title: String,
    val duration: Int
)

@Serializable
data class PlayData(
    val dash: DashData? = null,
    val durl: List<DurlData>? = null
)

@Serializable
data class DashData(
    val audio: List<DashAudio>? = null
)

@Serializable
data class DashAudio(
    val baseUrl: String,
    @SerialName("backup_url")
    val backupUrl: List<String>? = null,
    val id: Int
)

@Serializable
data class DurlData(
    val url: String,
    @SerialName("backup_url")
    val backupUrl: List<String>? = null,
    val size: Long
)

// ============ 字幕相关 ============

private val CHINESE_LANS = setOf("zh-cn", "zh-hans", "zh", "chi", "ai-zh")

data class SubtitleData(
    val text: String,
    val segments: List<TranscriptSegment>,
    val langDoc: String
)

@Serializable
data class PlayerV2Data(
    val subtitle: SubtitleInfo? = null
)

@Serializable
data class SubtitleInfo(
    val subtitles: List<SubtitleItem> = emptyList()
)

@Serializable
data class SubtitleItem(
    val lan: String = "",
    @SerialName("lan_doc")
    val lanDoc: String = "",
    @SerialName("subtitle_url")
    val subtitleUrl: String = ""
)

@Serializable
data class SubtitleBody(
    val body: List<SubtitleLine> = emptyList()
)

@Serializable
data class SubtitleLine(
    val from: Double = 0.0,
    val to: Double = 0.0,
    val content: String = ""
)
