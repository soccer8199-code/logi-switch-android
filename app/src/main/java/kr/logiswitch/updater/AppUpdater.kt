package kr.logiswitch.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val versionCode: Int,
    val releaseNotes: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256: String?,
    val sha256SumsUrl: String?,
    val htmlUrl: String
)

data class UpdateCheckResult(
    val updateAvailable: Boolean,
    val release: ReleaseInfo
)

/**
 * Lightweight, zero-extra-dependency GitHub Releases in-app updater.
 * Verifies minimum APK size (> 100KB) and SHA-256 checksum before launching PackageInstaller.
 */
object AppUpdater {
    const val REPO_OWNER = "soccer8199-code"
    const val REPO_NAME = "logi-switch-android"
    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val MIN_VALID_APK_BYTES = 100_000L

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5

    private val VERSION_CODE_REGEX = Regex("""(?im)\bversionCode\s*[:=]\s*(\d+)""")
    private val SHA256_BODY_REGEX = Regex("""(?im)\bSHA-?256\s*[:=]\s*`?([a-fA-F0-9]{64})`?""")
    private val SHA256_LINE_REGEX = Regex("""^\s*([a-fA-F0-9]{64})\s+\*?(.+?)\s*$""")

    fun isUpdateAvailable(currentVersionCode: Int, latestVersionCode: Int): Boolean {
        return latestVersionCode > currentVersionCode
    }

    fun parseReleaseJson(jsonString: String): Result<ReleaseInfo> = runCatching {
        val root = JSONObject(jsonString)
        val tagName = root.optString("tag_name").trim()
        require(tagName.isNotEmpty()) { "릴리즈 태그(tag_name)가 비어 있습니다." }

        val body = root.optString("body", "").trim()
        val htmlUrl = root.optString("html_url", "https://github.com/$REPO_OWNER/$REPO_NAME/releases")

        val versionCodeMatch = VERSION_CODE_REGEX.find(body)
            ?: throw IllegalArgumentException("릴리즈 본문에서 versionCode를 찾을 수 없습니다.")
        val versionCode = versionCodeMatch.groupValues[1].toInt()
        require(versionCode > 0) { "유효하지 않은 versionCode: $versionCode" }

        val shaFromBody = SHA256_BODY_REGEX.find(body)?.groupValues?.get(1)?.lowercase()

        val assets = root.optJSONArray("assets")
            ?: throw IllegalArgumentException("릴리즈 첨부 파일(assets)이 없습니다.")

        var apkName: String? = null
        var apkUrl: String? = null
        var apkSize = 0L
        var shaSumsUrl: String? = null

        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name").trim()
            val url = item.optString("browser_download_url").trim()
            if (name.endsWith(".apk", ignoreCase = true) && apkUrl == null) {
                apkName = name
                apkUrl = url
                apkSize = item.optLong("size", 0L)
            } else if (name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                shaSumsUrl = url
            }
        }

        require(!apkUrl.isNullOrEmpty() && !apkName.isNullOrEmpty()) {
            "릴리즈에 APK 파일이 포함되어 있지 않습니다."
        }

        ReleaseInfo(
            tagName = tagName,
            versionName = tagName.removePrefix("v").removePrefix("V"),
            versionCode = versionCode,
            releaseNotes = body,
            apkName = apkName,
            apkDownloadUrl = apkUrl,
            apkSizeBytes = apkSize,
            expectedSha256 = shaFromBody,
            sha256SumsUrl = shaSumsUrl,
            htmlUrl = htmlUrl
        )
    }

    fun parseSha256Sums(content: String, apkFileName: String? = null): String? {
        val parsedLines = content.lineSequence()
            .mapNotNull { line ->
                val m = SHA256_LINE_REGEX.find(line) ?: return@mapNotNull null
                m.groupValues[1].lowercase() to m.groupValues[2].trim()
            }
            .toList()

        if (parsedLines.isEmpty()) return null

        if (!apkFileName.isNullOrBlank()) {
            parsedLines.firstOrNull { (_, file) ->
                file.equals(apkFileName, ignoreCase = true) ||
                    file.endsWith("/$apkFileName", ignoreCase = true)
            }?.let { return it.first }
        }

        parsedLines.firstOrNull { (_, file) -> file.endsWith(".apk", ignoreCase = true) }
            ?.let { return it.first }

        return parsedLines.first().first
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun verifyDownloadedApk(
        file: File,
        expectedSha256: String?,
        minSizeBytes: Long = MIN_VALID_APK_BYTES
    ): Result<String> = runCatching {
        require(file.exists() && file.isFile) { "다운로드된 APK 파일이 존재하지 않습니다." }
        val size = file.length()
        require(size > minSizeBytes) {
            "다운로드 파일 크기가 비정상적으로 작습니다 (${size}B). 네트워크 오류 또는 잘못된 파일일 수 있습니다."
        }
        val expected = expectedSha256?.trim()?.lowercase()
        require(!expected.isNullOrEmpty() && expected.length == 64) {
            "SHA-256 무결성 검증 해시가 누락되었습니다."
        }
        val actual = computeSha256(file).lowercase()
        require(actual == expected) {
            "APK SHA-256 해시가 일치하지 않습니다. (기대: ${expected.take(12)}…, 실제: ${actual.take(12)}…)"
        }
        actual
    }

    suspend fun checkLatestRelease(
        currentVersionCode: Int,
        apiUrl: String = LATEST_RELEASE_API_URL
    ): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val json = fetchText(apiUrl, acceptHeader = "application/vnd.github+json")
            var info = parseReleaseJson(json).getOrThrow()
            if (info.expectedSha256 == null && !info.sha256SumsUrl.isNullOrBlank()) {
                val sumsText = runCatching { fetchText(info.sha256SumsUrl!!) }.getOrNull()
                if (!sumsText.isNullOrBlank()) {
                    val parsedSha = parseSha256Sums(sumsText, info.apkName)
                    if (parsedSha != null) {
                        info = info.copy(expectedSha256 = parsedSha)
                    }
                }
            }
            UpdateCheckResult(
                updateAvailable = isUpdateAvailable(currentVersionCode, info.versionCode),
                release = info
            )
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clean previous temp files
            updatesDir.listFiles()?.forEach { old ->
                if (old.name.endsWith(".part")) old.delete()
            }

            val safeName = release.apkName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val tempFile = File(updatesDir, "$safeName.part")
            val finalFile = File(updatesDir, safeName)

            val conn = openFollowingRedirects(release.apkDownloadUrl, acceptHeader = "application/octet-stream")
            try {
                val code = conn.responseCode
                require(code in 200..299) { "APK 다운로드 실패 (HTTP $code)" }
                val totalBytes = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSizeBytes
                var downloaded = 0L
                var lastPct = -1

                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        output.flush()
                    }
                }
            } finally {
                conn.disconnect()
            }

            val verify = verifyDownloadedApk(tempFile, release.expectedSha256)
            if (verify.isFailure) {
                tempFile.delete()
                throw verify.exceptionOrNull()!!
            }

            if (finalFile.exists()) finalFile.delete()
            check(tempFile.renameTo(finalFile)) { "다운로드 파일 저장에 실패했습니다." }
            onProgress(100)
            finalFile
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createInstallPermissionIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    fun createInstallApkIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun fetchText(urlString: String, acceptHeader: String = "*/*"): String {
        val conn = openFollowingRedirects(urlString, acceptHeader)
        return try {
            val code = conn.responseCode
            require(code in 200..299) { "GitHub 응답 오류 (HTTP $code)" }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(urlString: String, acceptHeader: String): HttpURLConnection {
        var currentUrl = urlString
        repeat(MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LogiSwitch-Android")
                setRequestProperty("Accept", acceptHeader)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                require(!location.isNullOrBlank()) { "리다이렉트 위치가 비어 있습니다." }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("리다이렉트 횟수 제한을 초과했습니다.")
    }
}
