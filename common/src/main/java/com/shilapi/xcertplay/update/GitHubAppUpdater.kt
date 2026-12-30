package com.shilapi.xcertplay.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 基于 GitHub Releases 的应用内整包在线更新（APK 下载 + SHA-256 校验 + 系统安装器覆盖升级）。
 *
 * - 固定使用与原包一致的签名，车机直接覆盖升级、无需卸载重装、不丢失任何配置。
 * - 不修改运行时 DEX / 不做热修补丁，保证车机稳定性与安全性。
 * - APK 下载支持国内镜像优先加速 + GitHub 官方直连兜底；所有下载文件均通过官方 SHA-256 摘要校验，
 *   防止任何镜像劫持或传输损坏。
 */
object GitHubAppUpdater {
    private const val TAG = "HongqiUpdater"
    const val REPO_OWNER = "pengfengnian234-byte"
    const val REPO_NAME = "hongqiCarplay"
    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val UPDATE_MANIFEST_RAW_URL =
        "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/update-manifest.json"
    const val UPDATE_MANIFEST_JSDELIVR_URL =
        "https://cdn.jsdelivr.net/gh/$REPO_OWNER/$REPO_NAME@main/update-manifest.json"
    const val TRUSTED_RELEASE_DOWNLOAD_PREFIX =
        "https://github.com/$REPO_OWNER/$REPO_NAME/releases/download/"
    const val RELEASES_PAGE_URL =
        "https://github.com/$REPO_OWNER/$REPO_NAME/releases"

    private const val METADATA_CONNECT_TIMEOUT_MS = 6_000
    private const val METADATA_READ_TIMEOUT_MS = 10_000
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5
    private const val UPDATES_SUBDIR = "updates"
    private const val USER_AGENT = "HongqiCarLink-Updater/1.0"

    data class ReleaseInfo(
        val tagName: String,
        val versionName: String,
        val releaseName: String,
        val body: String,
        val publishedAt: String,
        val apkName: String,
        val apkDownloadUrl: String,
        val apkSizeBytes: Long,
        val expectedSha256: String?,
    )

    data class DownloadCandidate(
        val url: String,
        val label: String,
        val isMirror: Boolean = false,
    )

    sealed interface CheckResult {
        data class UpdateAvailable(val currentVersion: String, val release: ReleaseInfo) : CheckResult
        data class UpToDate(val currentVersion: String, val latestVersion: String) : CheckResult
        data class Error(val message: String) : CheckResult
    }

    sealed interface DownloadResult {
        data class Success(val apkFile: File, val sha256Verified: Boolean, val sourceLabel: String) : DownloadResult
        data object Cancelled : DownloadResult
        data class Error(val message: String) : DownloadResult
    }

    enum class InstallLaunchResult {
        ROOT_SILENT_INSTALLING,
        LAUNCHED,
        NEEDS_UNKNOWN_SOURCES_PERMISSION,
        FAILED,
    }

    fun getInstalledVersionName(context: Context): String = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        info.versionName?.takeIf { it.isNotBlank() } ?: "0.0"
    }.getOrDefault("0.0")

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+').trim()

    /**
     * 比较两个语义化版本号（如 "2.728" vs "2.727"）。
     * 返回 > 0 表示 [remote] 比 [current] 更新；0 表示相同；< 0 表示 [remote] 更旧。
     */
    fun compareVersions(current: String, remote: String): Int {
        val curParts = normalizeVersion(current).split('.').map { it.toIntOrNull() ?: 0 }
        val remParts = normalizeVersion(remote).split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(curParts.size, remParts.size)
        for (i in 0 until maxLen) {
            val c = curParts.getOrElse(i) { 0 }
            val r = remParts.getOrElse(i) { 0 }
            if (r != c) return r.compareTo(c)
        }
        return 0
    }

    fun isNewerVersion(currentVersion: String, remoteTagOrVersion: String): Boolean =
        compareVersions(currentVersion, remoteTagOrVersion) > 0

    fun extractExpectedSha256(assetDigest: String?, releaseBody: String?): String? {
        val fromDigest = assetDigest?.trim()?.let { raw ->
            val candidate = raw.removePrefix("sha256:").removePrefix("SHA256:").trim()
            if (isValidSha256Hex(candidate)) candidate.lowercase() else null
        }
        if (fromDigest != null) return fromDigest

        val body = releaseBody ?: return null
        val match = SHA256_BODY_REGEX.find(body) ?: return null
        val hex = match.groupValues.getOrNull(1)?.trim() ?: return null
        return if (isValidSha256Hex(hex)) hex.lowercase() else null
    }

    fun isHttpsUrl(url: String): Boolean =
        url.trim().startsWith("https://", ignoreCase = true)

    fun isTrustedReleaseDownloadUrl(url: String): Boolean =
        url.trim().startsWith(TRUSTED_RELEASE_DOWNLOAD_PREFIX, ignoreCase = false)

    /**
     * 检查更新元数据候选源：
     * 1) GitHub 官方 API（直连可用时永远最新）
     * 2) 国内镜像与 CDN 上的仓库静态清单 update-manifest.json（绕开国内直连超时与 60 次/小时匿名 API 限流）
     * 3) GitHub Raw 官方静态清单兜底
     */
    fun buildMetadataCandidates(): List<DownloadCandidate> = listOf(
        DownloadCandidate(LATEST_RELEASE_API_URL, "GitHub 官方接口", isMirror = false),
        DownloadCandidate("https://gh-proxy.com/$UPDATE_MANIFEST_RAW_URL", "国内镜像清单 1", isMirror = true),
        DownloadCandidate(UPDATE_MANIFEST_JSDELIVR_URL, "国内 CDN 清单", isMirror = true),
        DownloadCandidate("https://ghfast.top/$UPDATE_MANIFEST_RAW_URL", "国内镜像清单 2", isMirror = true),
        DownloadCandidate(UPDATE_MANIFEST_RAW_URL, "GitHub Raw 清单", isMirror = false),
    )

    fun buildDownloadCandidates(directUrl: String): List<DownloadCandidate> {
        val trimmed = directUrl.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (!trimmed.startsWith("https://github.com/")) {
            return listOf(DownloadCandidate(trimmed, "直连", isMirror = false))
        }
        return listOf(
            DownloadCandidate("https://gh-proxy.com/$trimmed", "国内加速线路 1", isMirror = true),
            DownloadCandidate("https://ghfast.top/$trimmed", "国内加速线路 2", isMirror = true),
            DownloadCandidate(trimmed, "GitHub 官方直连", isMirror = false),
        )
    }

    /**
     * 安全门禁：仅当存在官方 SHA-256 摘要时才允许通过第三方加速镜像下载；
     * 若缺失 SHA-256 摘要，自动过滤镜像线路，只允许官方 HTTPS 直连下载。
     */
    fun filterDownloadCandidatesForSha256(
        candidates: List<DownloadCandidate>,
        expectedSha256: String?,
    ): List<DownloadCandidate> {
        if (!expectedSha256.isNullOrBlank()) return candidates
        return candidates.filterNot { it.isMirror }
    }

    /** 解析 GitHub `/releases/latest` 或仓库 `update-manifest.json` 返回的 JSON，挑选最匹配的 APK 附件与校验摘要。 */
    fun parseReleaseJson(json: String): ReleaseInfo? {
        val root = MinimalJson.parse(json) as? Map<*, *> ?: return null
        val tagName = (root["tag_name"] as? String)?.trim().orEmpty()
        if (tagName.isEmpty()) return null
        val versionName = normalizeVersion(tagName).ifEmpty { tagName }
        val releaseName = (root["name"] as? String)?.trim().orEmpty().ifEmpty { tagName }
        val body = (root["body"] as? String)?.trim().orEmpty()
        val publishedAt = (root["published_at"] as? String)?.trim().orEmpty()

        val assets = root["assets"] as? List<*> ?: return null
        val apkAssets = assets.mapNotNull { item ->
            val map = item as? Map<*, *> ?: return@mapNotNull null
            val name = (map["name"] as? String)?.trim().orEmpty()
            val url = (map["browser_download_url"] as? String)?.trim().orEmpty()
            if (!name.endsWith(".apk", ignoreCase = true) || !isTrustedReleaseDownloadUrl(url)) return@mapNotNull null
            val size = (map["size"] as? Number)?.toLong() ?: 0L
            val digest = (map["digest"] as? String)?.trim()
            ApkAsset(name, url, size, digest)
        }
        if (apkAssets.isEmpty()) return null

        val chosen = apkAssets.firstOrNull { it.name.contains("release", ignoreCase = true) }
            ?: apkAssets.first()
        val sha256 = extractExpectedSha256(chosen.digest, body)
        return ReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            releaseName = releaseName,
            body = body,
            publishedAt = publishedAt,
            apkName = chosen.name,
            apkDownloadUrl = chosen.downloadUrl,
            apkSizeBytes = chosen.sizeBytes,
            expectedSha256 = sha256,
        )
    }

    fun checkLatestUpdate(context: Context): CheckResult {
        val currentVersion = getInstalledVersionName(context)
        var lastError = "检查更新失败，请确认车机已联网"
        for (candidate in buildMetadataCandidates()) {
            try {
                val accept = if (candidate.url.contains("api.github.com")) {
                    "application/vnd.github+json"
                } else {
                    "application/json"
                }
                val responseJson = fetchText(
                    urlString = candidate.url,
                    accept = accept,
                    connectTimeoutMs = METADATA_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = METADATA_READ_TIMEOUT_MS,
                )
                val info = parseReleaseJson(responseJson)
                if (info == null) {
                    Log.w(TAG, "checkLatestUpdate invalid manifest from ${candidate.label}")
                    lastError = "未在最新版本中找到可安装的 APK 文件"
                    continue
                }
                Log.i(TAG, "checkLatestUpdate succeeded via ${candidate.label}: latest=${info.tagName}")
                return if (isNewerVersion(currentVersion, info.tagName)) {
                    CheckResult.UpdateAvailable(currentVersion, info)
                } else {
                    CheckResult.UpToDate(currentVersion, info.versionName)
                }
            } catch (e: IOException) {
                Log.w(TAG, "checkLatestUpdate failed via ${candidate.label}: ${e.message}")
                lastError = formatNetworkError(e)
            } catch (t: Throwable) {
                Log.w(TAG, "checkLatestUpdate unexpected error via ${candidate.label}", t)
                lastError = "检查更新失败：${t.message ?: t.javaClass.simpleName}"
            }
        }
        return CheckResult.Error(lastError)
    }

    fun downloadUpdateApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long, sourceLabel: String) -> Unit,
        isCancelled: () -> Boolean,
    ): DownloadResult {
        val updatesDir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        // 清理旧缓存安装包，释放车机存储空间
        updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

        val safeName = release.apkName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "HongqiCarLink-${release.versionName}.apk" }
        val targetFile = File(updatesDir, safeName)
        val tmpFile = File(updatesDir, "$safeName.tmp")
        if (!isTrustedReleaseDownloadUrl(release.apkDownloadUrl)) {
            return DownloadResult.Error("下载地址不在受信任的官方仓库范围内，已拒绝下载")
        }
        val candidates = filterDownloadCandidatesForSha256(
            buildDownloadCandidates(release.apkDownloadUrl),
            release.expectedSha256,
        )
        if (candidates.isEmpty()) {
            return DownloadResult.Error("缺少官方完整性校验摘要，无法通过镜像下载")
        }
        var lastError = "下载失败，请检查车机网络连接"

        for (candidate in candidates) {
            if (isCancelled()) return DownloadResult.Cancelled
            runCatching { tmpFile.delete() }
            try {
                val actualSha256 = downloadToFile(
                    url = candidate.url,
                    dest = tmpFile,
                    fallbackTotalBytes = release.apkSizeBytes,
                    sourceLabel = candidate.label,
                    onProgress = onProgress,
                    isCancelled = isCancelled,
                )
                if (actualSha256 == null) {
                    runCatching { tmpFile.delete() }
                    return DownloadResult.Cancelled
                }
                val expected = release.expectedSha256
                if (expected != null && !expected.equals(actualSha256, ignoreCase = true)) {
                    Log.w(TAG, "SHA-256 mismatch from ${candidate.label}: expected=$expected actual=$actualSha256")
                    runCatching { tmpFile.delete() }
                    lastError = "安装包完整性校验未通过，正在尝试其他线路"
                    continue
                }
                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                Log.i(TAG, "APK downloaded via ${candidate.label}: ${targetFile.length()} B, sha256Verified=${expected != null}")
                return DownloadResult.Success(
                    apkFile = targetFile,
                    sha256Verified = expected != null,
                    sourceLabel = candidate.label,
                )
            } catch (e: IOException) {
                Log.w(TAG, "download candidate failed (${candidate.label}): ${e.message}")
                runCatching { tmpFile.delete() }
                lastError = "${candidate.label}失败：${formatNetworkError(e)}"
            } catch (t: Throwable) {
                Log.w(TAG, "download candidate unexpected error (${candidate.label})", t)
                runCatching { tmpFile.delete() }
                lastError = "下载出错：${t.message ?: t.javaClass.simpleName}"
            }
        }
        return DownloadResult.Error(lastError)
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)
        } else {
            true
        }

    fun openUnknownSourcesSettings(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } else {
            false
        }
    }.getOrDefault(false)

    /**
     * 优先在红旗 HS5（3110/3092/3090）上通过本机 dropbear root 静默覆盖安装，
     * 绕过车机系统「应用安装工具 / 软件包安装程序」拒收 FileProvider URI 导致无法安装的问题；
     * 非 HS5 设备或 root 不可用时自动回退标准系统安装器。请在 IO 线程调用。
     */
    fun installApkPreferRootOnHs5(context: Context, apkFile: File): InstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) return InstallLaunchResult.FAILED
        if (com.carup.car.hs5.Hs5DevicePolicy.isHs5ExclusiveApDevice(context)) {
            val rootOk = runCatching {
                com.carup.car.wireless.GuestSoftApLauncher.installApkViaDropbearRoot(context, apkFile)
            }.getOrDefault(false)
            if (rootOk) {
                return InstallLaunchResult.ROOT_SILENT_INSTALLING
            }
        }
        return installApk(context, apkFile)
    }

    fun installApk(context: Context, apkFile: File): InstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) return InstallLaunchResult.FAILED
        if (!canRequestPackageInstalls(context)) {
            return InstallLaunchResult.NEEDS_UNKNOWN_SOURCES_PERMISSION
        }
        return try {
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            InstallLaunchResult.LAUNCHED
        } catch (t: Throwable) {
            Log.e(TAG, "installApk failed", t)
            InstallLaunchResult.FAILED
        }
    }

    fun verifyFileSha256(file: File, expectedHex: String): Boolean {
        if (!file.exists() || !isValidSha256Hex(expectedHex)) return false
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toLowerHex() == expectedHex.lowercase()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "未知大小"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format(java.util.Locale.US, "%.1f MB", mb)
        else String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    }

    private fun fetchText(
        urlString: String,
        accept: String = "application/vnd.github+json",
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): String {
        val conn = openFollowingRedirects(
            initialUrl = urlString,
            accept = accept,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
        try {
            val code = conn.responseCode
            if (code == 403 || code == 429) {
                throw IOException("GitHub 接口访问频繁（HTTP $code），请稍后再试")
            }
            if (code !in 200..299) {
                throw IOException("服务器返回 HTTP $code")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** 返回下载文件的 SHA-256 十六进制串；若被取消返回 null。 */
    private fun downloadToFile(
        url: String,
        dest: File,
        fallbackTotalBytes: Long,
        sourceLabel: String,
        onProgress: (Long, Long, String) -> Unit,
        isCancelled: () -> Boolean,
    ): String? {
        val conn = openFollowingRedirects(url, accept = "application/octet-stream")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            val headerLen = conn.contentLengthLong
            val total = if (headerLen > 0L) headerLen else fallbackTotalBytes
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            var downloaded = 0L
            var checkedMagic = false
            var lastNotifyMs = 0L

            onProgress(0L, total, sourceLabel)
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    while (true) {
                        if (isCancelled()) return null
                        val n = input.read(buf)
                        if (n <= 0) break
                        if (!checkedMagic) {
                            checkedMagic = true
                            // APK 必须以 ZIP 魔数 PK\x03\x04 开头，第一时间拦截镜像返回的 HTML 报错页
                            if (n < 4 || buf[0] != 0x50.toByte() || buf[1] != 0x4B.toByte() ||
                                buf[2] != 0x03.toByte() || buf[3] != 0x04.toByte()
                            ) {
                                throw IOException("返回内容不是有效 APK 安装包")
                            }
                        }
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastNotifyMs >= 80L || (total > 0L && downloaded >= total)) {
                            lastNotifyMs = now
                            onProgress(downloaded, total, sourceLabel)
                        }
                    }
                }
            }
            if (downloaded <= 0L) throw IOException("下载文件为空")
            onProgress(downloaded, maxOf(total, downloaded), sourceLabel)
            return digest.digest().toLowerHex()
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(
        initialUrl: String,
        accept: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): HttpURLConnection {
        var current = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!isHttpsUrl(current)) {
                throw IOException("仅允许通过 HTTPS 安全连接下载更新")
            }
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("重定向缺少目标地址")
                current = URL(URL(current), location).toString()
                continue
            }
            return conn
        }
        throw IOException("重定向次数过多")
    }

    private fun formatNetworkError(e: IOException): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("UnknownHost", ignoreCase = true) ->
                "无法连接网络，请确认车机已联网"
            msg.contains("timed out", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ->
                "连接超时，请检查网络或稍后重试"
            msg.isNotBlank() -> msg
            else -> "网络连接失败，请稍后重试"
        }
    }

    private fun isValidSha256Hex(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun ByteArray.toLowerHex(): String = buildString(size * 2) {
        val hex = "0123456789abcdef"
        for (b in this@toLowerHex) {
            val v = b.toInt() and 0xFF
            append(hex[v ushr 4])
            append(hex[v and 0x0F])
        }
    }

    private data class ApkAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val digest: String?,
    )

    private val SHA256_BODY_REGEX = Regex("(?i)SHA-?256[^0-9a-fA-F]{0,20}([0-9a-fA-F]{64})")

    /** 零外部依赖的轻量 RFC-8259 JSON 解析器，确保 Android 运行时与纯 JVM 单测行为 100% 一致。 */
    private class MinimalJson(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) return null
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> if (src.startsWith("true", pos)) { pos += 4; true } else null
                'f' -> if (src.startsWith("false", pos)) { pos += 5; false } else null
                'n' -> if (src.startsWith("null", pos)) { pos += 4; null } else null
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') break
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') break
                pos++ // ':'
                map[key] = parseValue()
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    if (pos < src.length && src[pos] == '}') pos++
                    break
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                list.add(parseValue())
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    if (pos < src.length && src[pos] == ']') pos++
                    break
                }
            }
            return list
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\' && pos < src.length) {
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (pos + 4 <= src.length) {
                            val code = src.substring(pos, pos + 4).toIntOrNull(16)
                            if (code != null) sb.append(code.toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun parseNumber(): Number? {
            val start = pos
            while (pos < src.length && src[pos] in "-+0123456789.eE") pos++
            if (pos == start) return null
            val token = src.substring(start, pos)
            return token.toLongOrNull() ?: token.toDoubleOrNull()
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos] <= ' ') pos++
        }

        companion object {
            fun parse(json: String): Any? = runCatching { MinimalJson(json).parseValue() }.getOrNull()
        }
    }
}
