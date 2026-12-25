package com.example.bilitranscript

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 轻量级应用内更新检测器（参考 link-downloader 的非打扰更新体验）：
 *  - 静默请求 GitHub Releases latest 接口，不弹窗打断
 *  - 存在更高语义化版本时，在首页顶栏下方展示一条柔和提示条
 *  - 点击后查看更新日志，支持一键走国内镜像/GitHub 直链下载 APK、核对 SHA-256 并调起系统安装器
 */
data class AppReleaseInfo(
    val version: String,
    val title: String,
    val notes: String,
    val pageUrl: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256: String,
    val publishedAt: String
) {
    val canDirectDownload: Boolean get() = apkDownloadUrl.isNotBlank() && apkName.endsWith(".apk", ignoreCase = true)
    val mirrorUrl: String get() = if (apkDownloadUrl.startsWith("https://github.com/")) {
        "https://gh-proxy.com/$apkDownloadUrl"
    } else apkDownloadUrl
}

object AppUpdater {
    private const val TAG = "AppUpdater"
    private const val REPO = "xnylh502/BiliTranscript"
    private const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"

    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Serializable
    private data class GhRelease(
        @SerialName("tag_name") val tagName: String = "",
        val name: String = "",
        val body: String = "",
        @SerialName("html_url") val htmlUrl: String = "",
        @SerialName("published_at") val publishedAt: String = "",
        val assets: List<GhAsset> = emptyList()
    )

    @Serializable
    private data class GhAsset(
        val name: String = "",
        val size: Long = 0L,
        val digest: String? = null,
        @SerialName("browser_download_url") val browserDownloadUrl: String = ""
    )

    /** 比较语义化版本号（如 "3.1.0" > "3.0.0"）。允许带前缀 v/V。 */
    internal fun isNewerVersion(remote: String, current: String): Boolean {
        val r = parseSemver(remote)
        val c = parseSemver(current)
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun parseSemver(v: String): List<Int> =
        v.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }

    /** 查询是否有新版本；无更新或网络失败返回 null。 */
    suspend fun checkLatest(currentVersion: String = BuildConfig.VERSION_NAME): AppReleaseInfo? =
        withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url(LATEST_API)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "BiliTranscript/$currentVersion")
                    .build()
                val body = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    resp.body?.string() ?: return@withContext null
                }
                val rel = json.decodeFromString<GhRelease>(body)
                val remoteVer = rel.tagName.trim().removePrefix("v").removePrefix("V")
                if (remoteVer.isBlank() || !isNewerVersion(remoteVer, currentVersion)) {
                    return@withContext null
                }
                val apk = rel.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
                val sha = apk?.digest?.removePrefix("sha256:")?.trim().orEmpty()
                AppReleaseInfo(
                    version = remoteVer,
                    title = rel.name.ifBlank { "v$remoteVer" },
                    notes = rel.body.trim(),
                    pageUrl = rel.htmlUrl.ifBlank { "https://github.com/$REPO/releases/latest" },
                    apkName = apk?.name.orEmpty(),
                    apkDownloadUrl = apk?.browserDownloadUrl.orEmpty(),
                    apkSizeBytes = apk?.size ?: 0L,
                    sha256 = sha,
                    publishedAt = rel.publishedAt.take(10)
                )
            } catch (e: Exception) {
                Log.d(TAG, "检查更新跳过: ${e.message}")
                null
            }
        }

    /** 下载新版 APK（优先国内镜像，失败切 GitHub 直链）并在有摘要时核对 SHA-256。 */
    suspend fun downloadApk(
        context: Context,
        release: AppReleaseInfo,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(updateDir, "BiliTranscript-${release.version}.apk")
        val tmp = File(updateDir, "BiliTranscript-${release.version}.apk.tmp")

        val urls = listOf(release.mirrorUrl, release.apkDownloadUrl).filter { it.isNotBlank() }.distinct()
        var lastErr: Exception? = null
        for (url in urls) {
            try {
                coroutineContext.ensureActive()
                if (tmp.exists()) tmp.delete()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "BiliTranscript/${BuildConfig.VERSION_NAME}")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("响应为空")
                    val total = body.contentLength().takeIf { it > 0 } ?: release.apkSizeBytes
                    val md = MessageDigest.getInstance("SHA-256")
                    var done = 0L
                    tmp.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            var n: Int
                            while (input.read(buf).also { n = it } != -1) {
                                coroutineContext.ensureActive()
                                out.write(buf, 0, n)
                                md.update(buf, 0, n)
                                done += n
                                if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 0.99f))
                            }
                        }
                    }
                    if (release.sha256.isNotBlank()) {
                        val actualHash = md.digest().joinToString("") { "%02x".format(it) }
                        if (!actualHash.equals(release.sha256, ignoreCase = true)) {
                            tmp.delete()
                            throw RuntimeException("安装包校验失败（SHA-256 不匹配）")
                        }
                    }
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) throw RuntimeException("无法保存安装包")
                    onProgress(1f)
                    return@withContext target
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                tmp.delete()
                throw e
            } catch (e: Exception) {
                lastErr = e
                Log.w(TAG, "更新通道下载失败 ($url): ${e.message}")
            }
        }
        throw lastErr ?: RuntimeException("安装包下载失败")
    }

    /** 调起系统安装包安装界面。 */
    fun installApk(context: Context, apkFile: File) {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    /** 用浏览器打开 Release 页面（无直链 APK 时的兜底）。 */
    fun openReleasePage(context: Context, url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
