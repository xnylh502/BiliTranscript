package com.example.bilitranscript

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * B站及多平台视频下载器（v3.2 全面抗 412 WAF 增强版）：
 *  - 自动预热 B站匿名会话 Cookie（`/x/frontend/finger/spi` 拉取 `buvid3`/`buvid4` + `b_nut`），合并可选 `SESSDATA`
 *  - 统一真实 Chrome 请求头（`User-Agent` / `Referer` / `Origin` / `Accept-Language`）
 *  - 支持官方 WBI 签名（`/x/web-interface/wbi/view` & `/x/player/wbi/playurl`），自动拉取并缓存 `mixin_key`
 *  - 当 VPN / 海外节点触发 API HTTP 412 风控时，自动降级直解析视频网页 `window.__INITIAL_STATE__` 与
 *    `window.__playinfo__`，同时拿到标题、cid、时长与音频 DASH 地址，无需人工折腾
 *  - 所有 OkHttp Response 统一 `.use {}` 关闭，杜绝泄漏
 */
class BiliDownloader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val redirectClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile private var cachedBuvid3: String? = null
    @Volatile private var cachedBuvid4: String? = null
    @Volatile private var cachedBNut: String? = null
    @Volatile private var cachedMixinKey: String? = null
    @Volatile private var mixinKeyFetchedAt: Long = 0L

    /** 网页兜底解析时顺带缓存的音频流地址（避免 downloadAudio 阶段再次撞 API 412）。 */
    private val htmlAudioFallbackCache = ConcurrentHashMap<String, List<DashAudio>>()

    companion object {
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1"

        private val BV_REGEX = Regex("BV[1-9A-HJ-NP-Za-km-z]{10}")
        private val AV_REGEX = Regex("(?i)(?:^|[^a-z0-9])av(\\d+)(?:$|[^a-z0-9])")

        /** B站 WBI 签名官方重排索引表。 */
        private val MIXIN_KEY_ENC_TAB = intArrayOf(
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
            27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
            37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
            22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52
        )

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
            val t1 = chars[3]; chars[3] = chars[9]; chars[9] = t1
            val t2 = chars[4]; chars[4] = chars[7]; chars[7] = t2
            return String(chars)
        }

        /** 根据 WBI img_key + sub_key 生成 32 位 mixinKey。 */
        internal fun buildWbiMixinKey(imgKey: String, subKey: String): String {
            val raw = imgKey + subKey
            val sb = StringBuilder(32)
            for (i in 0 until 32) {
                val pos = MIXIN_KEY_ENC_TAB[i]
                if (pos < raw.length) sb.append(raw[pos])
            }
            return sb.toString()
        }

        /** 按官方 WBI 规范为参数映射追加 wts 与 w_rid 并返回编码后的查询串。 */
        internal fun signWbiParams(params: Map<String, String>, mixinKey: String, wtsSec: Long = System.currentTimeMillis() / 1000L): String {
            val sorted = sortedMapOf<String, String>()
            params.forEach { (k, v) ->
                sorted[k] = v.replace(Regex("[!'()*]"), "")
            }
            sorted["wts"] = wtsSec.toString()
            val query = sorted.entries.joinToString("&") { (k, v) ->
                "${wbiEncode(k)}=${wbiEncode(v)}"
            }
            val wRid = md5Hex(query + mixinKey)
            return "$query&w_rid=$wRid"
        }

        private fun wbiEncode(s: String): String =
            URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        private fun md5Hex(text: String): String =
            MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /** 从网页 HTML 中提取类似 `window.__INITIAL_STATE__={...};` 的完整配对 JSON 对象。 */
        internal fun extractAssignedJson(html: String, marker: String): String? {
            val idx = html.indexOf(marker)
            if (idx < 0) return null
            val braceStart = html.indexOf('{', idx + marker.length)
            if (braceStart < 0) return null
            var depth = 0
            var inString = false
            var escaped = false
            for (i in braceStart until html.length) {
                val c = html[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) return html.substring(braceStart, i + 1)
                        }
                    }
                }
            }
            return null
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
     * 预热并拼装 B站防 412 会话 Cookie（`buvid3` / `buvid4` / `b_nut` + 可选 `SESSDATA`）。
     */
    @Synchronized
    private fun ensureBiliCookieHeader(sessdata: String = ""): String {
        if (cachedBuvid3.isNullOrBlank()) {
            // 1. 调官方 finger/spi 获取合法 buvid3 / buvid4
            runCatching {
                val req = Request.Builder()
                    .url("https://api.bilibili.com/x/frontend/finger/spi")
                    .header("User-Agent", CHROME_UA)
                    .header("Referer", "https://www.bilibili.com/")
                    .header("Origin", "https://www.bilibili.com")
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val data = json.parseToJsonElement(body).jsonObject["data"]?.jsonObject
                        val b3 = data?.get("b_3")?.jsonPrimitive?.contentOrNull
                        val b4 = data?.get("b_4")?.jsonPrimitive?.contentOrNull
                        if (!b3.isNullOrBlank()) cachedBuvid3 = b3
                        if (!b4.isNullOrBlank()) cachedBuvid4 = b4
                    }
                }
            }
            // 2. 兜底访问主站响应头取 Set-Cookie（顺带拿 b_nut）
            if (cachedBuvid3.isNullOrBlank() || cachedBNut.isNullOrBlank()) {
                runCatching {
                    val req = Request.Builder()
                        .url("https://www.bilibili.com/")
                        .header("User-Agent", CHROME_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        resp.headers("Set-Cookie").forEach { cookie ->
                            val kv = cookie.substringBefore(';')
                            when {
                                kv.startsWith("buvid3=") && cachedBuvid3.isNullOrBlank() ->
                                    cachedBuvid3 = kv.substringAfter("buvid3=")
                                kv.startsWith("buvid4=") && cachedBuvid4.isNullOrBlank() ->
                                    cachedBuvid4 = kv.substringAfter("buvid4=")
                                kv.startsWith("b_nut=") ->
                                    cachedBNut = kv.substringAfter("b_nut=")
                            }
                        }
                    }
                }
            }
            // 3. 极端离线/网络受限时的合法格式兜底
            if (cachedBuvid3.isNullOrBlank()) {
                cachedBuvid3 = "${UUID.randomUUID().toString().uppercase()}${(10000..99999).random()}infoc"
            }
            if (cachedBNut.isNullOrBlank()) {
                cachedBNut = (System.currentTimeMillis() / 1000L).toString()
            }
        }

        return buildList {
            cachedBuvid3?.takeIf { it.isNotBlank() }?.let { add("buvid3=$it") }
            cachedBuvid4?.takeIf { it.isNotBlank() }?.let { add("buvid4=$it") }
            cachedBNut?.takeIf { it.isNotBlank() }?.let { add("b_nut=$it") }
            add("CURRENT_FNVAL=4048")
            val trimmedSess = sessdata.trim()
            if (trimmedSess.isNotBlank()) {
                if (trimmedSess.contains('=')) add(trimmedSess) else add("SESSDATA=$trimmedSess")
            }
        }.joinToString("; ")
    }

    /** 拉取并缓存 WBI mixin_key（有效期 30 分钟）。 */
    @Synchronized
    private fun ensureWbiMixinKey(sessdata: String = ""): String? {
        val now = System.currentTimeMillis()
        val cur = cachedMixinKey
        if (!cur.isNullOrBlank() && now - mixinKeyFetchedAt < 30 * 60_000L) return cur
        return runCatching {
            val req = biliApiRequest("https://api.bilibili.com/x/web-interface/nav", "https://www.bilibili.com/", sessdata)
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val wbiImg = json.parseToJsonElement(body).jsonObject["data"]?.jsonObject
                    ?.get("wbi_img")?.jsonObject ?: return@use null
                val imgUrl = wbiImg["img_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val subUrl = wbiImg["sub_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val imgKey = imgUrl.substringAfterLast('/').substringBefore('.')
                val subKey = subUrl.substringAfterLast('/').substringBefore('.')
                if (imgKey.isBlank() || subKey.isBlank()) return@use null
                buildWbiMixinKey(imgKey, subKey).also {
                    cachedMixinKey = it
                    mixinKeyFetchedAt = now
                }
            }
        }.getOrNull()
    }

    private fun biliApiRequest(url: String, referer: String, sessdata: String = ""): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", CHROME_UA)
            .header("Referer", referer)
            .header("Origin", "https://www.bilibili.com")
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Cookie", ensureBiliCookieHeader(sessdata))
            .build()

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
                .header("User-Agent", CHROME_UA)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            client.newCall(getRequest).execute().use { resp ->
                extractBvid(resp.request.url.toString())
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getVideoInfo(bvid: String, sessdata: String = ""): VideoInfo {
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

        val referer = "https://www.bilibili.com/video/$bvid/"
        var lastError: String? = null

        // 通道 1：带 buvid3/buvid4 会话 + 真实 Chrome 头的标准 view API
        val candidateApiUrls = buildList {
            ensureWbiMixinKey(sessdata)?.let { key ->
                val signed = signWbiParams(mapOf("bvid" to bvid), key)
                add("https://api.bilibili.com/x/web-interface/wbi/view?$signed")
            }
            add("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
        }

        for (apiUrl in candidateApiUrls) {
            try {
                val req = biliApiRequest(apiUrl, referer, sessdata)
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val parsed = json.decodeFromString<BiliResponse<VideoDetail>>(body)
                        if (parsed.code == 0 && parsed.data != null) {
                            return VideoInfo(
                                bvid = bvid,
                                cid = parsed.data.cid,
                                title = parsed.data.title,
                                duration = parsed.data.duration
                            )
                        }
                        lastError = "B站 API 错误 (${parsed.code}): ${parsed.message}"
                    } else {
                        lastError = "HTTP ${resp.code}"
                        android.util.Log.w("BiliDownloader", "view API 返回 HTTP ${resp.code} ($apiUrl)，切换备用通道")
                    }
                }
            } catch (e: Exception) {
                lastError = e.message
                android.util.Log.w("BiliDownloader", "view API 异常: ${e.message}")
            }
        }

        // 通道 2：抗 412 终极兜底 —— 直抓视频 HTML 网页并解析 __INITIAL_STATE__ + __playinfo__
        fetchVideoFromWebPage(bvid, sessdata)?.let { return it }

        throw Exception(
            "获取视频信息失败: ${lastError ?: "未知错误"}" +
                if (lastError?.contains("412") == true) "（B站风控拦截，若开启了 VPN/代理建议切直连或设置 SESSDATA 后重试）" else ""
        )
    }

    /** 直抓 B站视频网页 HTML，提取标题/cid/时长，并顺带把网页内嵌的音频流写入缓存防后续 playurl 412。 */
    private fun fetchVideoFromWebPage(bvid: String, sessdata: String): VideoInfo? {
        val urls = listOf(
            "https://www.bilibili.com/video/$bvid/" to CHROME_UA,
            "https://m.bilibili.com/video/$bvid" to MOBILE_UA
        )
        for ((pageUrl, ua) in urls) {
            try {
                val req = Request.Builder()
                    .url(pageUrl)
                    .header("User-Agent", ua)
                    .header("Referer", "https://www.bilibili.com/")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Cookie", ensureBiliCookieHeader(sessdata))
                    .build()
                val html = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                } ?: continue

                // 同步提取网页内置的 __playinfo__ 音频 DASH 流
                extractAssignedJson(html, "window.__playinfo__=")?.let { playJson ->
                    runCatching {
                        val dataObj = json.parseToJsonElement(playJson).jsonObject["data"]?.jsonObject
                        val audioArr = dataObj?.get("dash")?.jsonObject?.get("audio") as? JsonArray
                        val audios = audioArr?.mapNotNull { el ->
                            val o = el as? JsonObject ?: return@mapNotNull null
                            val base = o["baseUrl"]?.jsonPrimitive?.contentOrNull
                                ?: o["base_url"]?.jsonPrimitive?.contentOrNull
                                ?: return@mapNotNull null
                            val id = o["id"]?.jsonPrimitive?.intOrNull ?: 30216
                            val backups = ((o["backupUrl"] ?: o["backup_url"]) as? JsonArray)
                                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                            DashAudio(baseUrl = base, backupUrl = backups, id = id)
                        }.orEmpty()
                        if (audios.isNotEmpty()) {
                            htmlAudioFallbackCache[bvid] = audios
                            android.util.Log.i("BiliDownloader", "网页兜底成功缓存 ${audios.size} 条音频流: $bvid")
                        }
                    }
                }

                // 提取 __INITIAL_STATE__ 中的 videoData
                extractAssignedJson(html, "window.__INITIAL_STATE__=")?.let { stateJson ->
                    val root = runCatching { json.parseToJsonElement(stateJson).jsonObject }.getOrNull()
                    val videoData = root?.get("videoData")?.jsonObject
                        ?: root?.get("reduxAsyncConnect")?.jsonObject?.get("videoInfo")?.jsonObject
                    if (videoData != null) {
                        val title = videoData["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "B站视频 $bvid" }
                        val cid = videoData["cid"]?.jsonPrimitive?.longOrNull ?: 0L
                        val duration = videoData["duration"]?.jsonPrimitive?.intOrNull ?: 0
                        if (cid > 0L || htmlAudioFallbackCache.containsKey(bvid)) {
                            android.util.Log.i("BiliDownloader", "网页兜底成功解析视频信息: $bvid ($title)")
                            return VideoInfo(bvid = bvid, cid = cid, title = title, duration = duration)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("BiliDownloader", "网页兜底解析失败 ($pageUrl): ${e.message}")
            }
        }
        return null
    }

    fun fetchSubtitle(videoInfo: VideoInfo, sessdata: String = ""): SubtitleData? {
        if (videoInfo.cid <= 0L) return null
        return try {
            val referer = "https://www.bilibili.com/video/${videoInfo.bvid}/"
            val wbiKey = ensureWbiMixinKey(sessdata)
            val url = if (!wbiKey.isNullOrBlank()) {
                val signed = signWbiParams(
                    mapOf("bvid" to videoInfo.bvid, "cid" to videoInfo.cid.toString()),
                    wbiKey
                )
                "https://api.bilibili.com/x/player/wbi/v2?$signed"
            } else {
                "https://api.bilibili.com/x/player/v2?bvid=${videoInfo.bvid}&cid=${videoInfo.cid}"
            }

            val body = client.newCall(biliApiRequest(url, referer, sessdata)).execute().use { resp ->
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
                    .header("User-Agent", CHROME_UA)
                    .header("Referer", referer)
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

        val candidateUrls = resolveBiliAudioUrls(videoInfo, lowBitrate, sessdata)
        if (candidateUrls.isEmpty()) return false

        for (candidate in candidateUrls) {
            if (downloadBiliAudioUrl(candidate, videoInfo.bvid, outputFile, onProgress)) {
                return true
            }
        }
        return false
    }

    /** 依次通过 WBI playurl API → 普通 playurl API → 网页 __playinfo__ 兜底获取音频流候选地址。 */
    private fun resolveBiliAudioUrls(videoInfo: VideoInfo, lowBitrate: Boolean, sessdata: String): List<String> {
        val referer = "https://www.bilibili.com/video/${videoInfo.bvid}/"
        val apiCandidates = buildList {
            if (videoInfo.cid > 0L) {
                ensureWbiMixinKey(sessdata)?.let { key ->
                    val signed = signWbiParams(
                        mapOf(
                            "bvid" to videoInfo.bvid,
                            "cid" to videoInfo.cid.toString(),
                            "fnval" to "16",
                            "qn" to "64"
                        ),
                        key
                    )
                    add("https://api.bilibili.com/x/player/wbi/playurl?$signed")
                }
                add("https://api.bilibili.com/x/player/playurl?bvid=${videoInfo.bvid}&cid=${videoInfo.cid}&fnval=16&qn=64")
            }
        }

        for (playUrl in apiCandidates) {
            try {
                val body = client.newCall(biliApiRequest(playUrl, referer, sessdata)).execute().use { resp ->
                    android.util.Log.d("BiliDownloader", "playurl response code=${resp.code}")
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                } ?: continue

                val playData = json.decodeFromString<BiliResponse<PlayData>>(body)
                if (playData.code == 0 && playData.data != null) {
                    val urls = extractUrlsFromPlayData(playData.data, lowBitrate)
                    if (urls.isNotEmpty()) return urls
                }
            } catch (e: Exception) {
                android.util.Log.w("BiliDownloader", "playurl 解析异常: ${e.message}")
            }
        }

        // 兜底：使用网页 __playinfo__ 缓存（若未缓存则现抓一次网页）
        val cached = htmlAudioFallbackCache[videoInfo.bvid] ?: run {
            fetchVideoFromWebPage(videoInfo.bvid, sessdata)
            htmlAudioFallbackCache[videoInfo.bvid]
        }
        if (!cached.isNullOrEmpty()) {
            val selected = if (lowBitrate) cached.minByOrNull { it.id } else cached.maxByOrNull { it.id }
            return buildList {
                selected?.baseUrl?.takeIf { it.isNotBlank() }?.let { add(it) }
                selected?.backupUrl?.forEach { if (it.isNotBlank()) add(it) }
            }.distinct()
        }
        return emptyList()
    }

    private fun extractUrlsFromPlayData(data: PlayData, lowBitrate: Boolean): List<String> {
        val dashAudios = data.dash?.audio.orEmpty()
        val selectedDash = if (lowBitrate) dashAudios.minByOrNull { it.id } else dashAudios.maxByOrNull { it.id }
        val primaryUrl = data.durl?.firstOrNull()?.url ?: selectedDash?.baseUrl ?: return emptyList()
        return buildList {
            add(primaryUrl)
            selectedDash?.backupUrl?.forEach { if (it.isNotBlank()) add(it) }
            data.durl?.firstOrNull()?.backupUrl?.forEach { if (it.isNotBlank()) add(it) }
        }.distinct()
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
            .header("Referer", "https://www.bilibili.com/video/$bvid/")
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
                val buffer = ByteArray(32 * 1024)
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
                    .header("Referer", "https://www.bilibili.com/video/$bvid/")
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
                        var u = (if (m.groupValues.size > 1) m.groupValues[1] else m.value)
                            .replace("\\u002F", "/").replace("\\u0026", "&").replace("\\/", "/")
                        if (u.startsWith("//")) u = "https:$u"
                        if (u.startsWith("http")) return u.replace("playwm", "play")
                    }
                }
            }
            throw Exception("无法解析抖音视频流（可能受限于网页反爬机制）")
        }
    }

    private fun getXiaohongshuStreamUrl(shareUrl: String): String {
        val realUrl = getFinalRedirectUrl(shareUrl) ?: shareUrl
        val req = Request.Builder().url(realUrl).header("User-Agent", CHROME_UA).build()
        client.newCall(req).execute().use { resp ->
            val html = resp.body?.string() ?: throw Exception("小红书页面内容为空")
            val patterns = listOf(
                Regex("\"masterUrl\"\\s*:\\s*\"([^\"]+)\""),
                Regex("\"originVideoKey\"\\s*:\\s*\"([^\"]+)\""),
                Regex("property=\"og:video\"\\s*content=\"([^\"]+)\""),
                Regex("https?://sns-video-[a-zA-Z0-9.-]+\\.xhscdn\\.com/[^\"\\s\\\\]+")
            )
            for (p in patterns) {
                val m = p.find(html)
                if (m != null) {
                    var u = (if (m.groupValues.size > 1) m.groupValues[1] else m.value)
                        .replace("\\u002F", "/").replace("\\u0026", "&").replace("\\/", "/")
                    if (!u.startsWith("http") && p.pattern.contains("originVideoKey")) {
                        u = "https://sns-video-bd.xhscdn.com/$u"
                    }
                    if (u.startsWith("//")) u = "https:$u"
                    if (u.startsWith("http")) return u
                }
            }
            throw Exception("无法解析小红书视频流（请确认笔记为视频格式而非纯图文）")
        }
    }

    private fun getKuaishouStreamUrl(shareUrl: String): String {
        val realUrl = getFinalRedirectUrl(shareUrl) ?: shareUrl
        val req = Request.Builder().url(realUrl).header("User-Agent", MOBILE_UA).build()
        client.newCall(req).execute().use { resp ->
            val html = resp.body?.string() ?: throw Exception("快手页面内容为空")
            val patterns = listOf(
                Regex("\"photoUrl\"\\s*:\\s*\"([^\"]+)\""),
                Regex("\"srcNoMark\"\\s*:\\s*\"([^\"]+)\""),
                Regex("<video[^>]+src=\"([^\"]+)\""),
                Regex("https?://[a-zA-Z0-9.-]+\\.kwaicdn\\.com/[^\"\\s\\\\]+\\.mp4[^\"\\s\\\\]*")
            )
            for (p in patterns) {
                val m = p.find(html)
                if (m != null) {
                    var u = (if (m.groupValues.size > 1) m.groupValues[1] else m.value)
                        .replace("\\u002F", "/").replace("\\u0026", "&").replace("\\/", "/")
                    if (u.startsWith("//")) u = "https:$u"
                    if (u.startsWith("http")) return u
                }
            }
            throw Exception("无法解析快手视频流")
        }
    }

    private fun fetchExternalTitle(shareUrl: String): String? {
        return try {
            val realUrl = getFinalRedirectUrl(shareUrl) ?: shareUrl
            val req = Request.Builder().url(realUrl).header("User-Agent", CHROME_UA).build()
            client.newCall(req).execute().use { resp ->
                val html = resp.body?.string() ?: return null
                val m = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(html)
                val t = m?.groupValues?.get(1)?.trim()
                if (t.isNullOrBlank()) null else t.take(40)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 追踪短链多跳重定向（最多 5 跳），防止单跳重定向遗漏最终 URL。 */
    private fun getFinalRedirectUrl(url: String): String? {
        val m = Regex("https?://[a-zA-Z0-9./?=_%:-]+").find(url) ?: return null
        var current = m.value
        repeat(5) {
            try {
                val req = Request.Builder().url(current).header("User-Agent", MOBILE_UA).build()
                val next = redirectClient.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) resp.header("Location") else null
                } ?: return current
                current = if (next.startsWith("http")) next else {
                    val base = java.net.URI(current)
                    base.resolve(next).toString()
                }
            } catch (_: Exception) {
                return current
            }
        }
        return current
    }

    private fun downloadUrlToFile(url: String, outputFile: File, onProgress: ((Long, Long) -> Unit)? = null): Boolean {
        val req = Request.Builder().url(url).header("User-Agent", MOBILE_UA).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw Exception("媒体流下载被拒: HTTP ${resp.code}")
            }
            val contentLen = resp.body?.contentLength() ?: -1L
            pumpToFile(resp, outputFile, append = false, totalForProgress = contentLen, alreadyHave = 0, onProgress = onProgress)
            val ok = outputFile.exists() && outputFile.length() > 1024
            if (!ok) {
                outputFile.delete()
                throw Exception("下载的音频文件无效或为空")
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
    val message: String = "",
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
