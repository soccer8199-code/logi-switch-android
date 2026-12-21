package kr.logiswitch

import kr.logiswitch.updater.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppUpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseReleaseJsonExtractsVersionCodeShaAndApkUrl() {
        val sampleSha = "a".repeat(64)
        val json = """
            {
              "tag_name": "v0.3.0",
              "html_url": "https://github.com/soccer8199-code/logi-switch-android/releases/tag/v0.3.0",
              "body": "## LogiSwitch v0.3.0\n\nversionCode: 3\nSHA256: $sampleSha\n\n- Logi Options+ UI redesign",
              "assets": [
                {
                  "name": "LogiSwitch-v0.3.0-signed.apk",
                  "size": 5242880,
                  "browser_download_url": "https://github.com/soccer8199-code/logi-switch-android/releases/download/v0.3.0/LogiSwitch-v0.3.0-signed.apk"
                },
                {
                  "name": "SHA256SUMS.txt",
                  "size": 100,
                  "browser_download_url": "https://github.com/soccer8199-code/logi-switch-android/releases/download/v0.3.0/SHA256SUMS.txt"
                }
              ]
            }
        """.trimIndent()

        val result = AppUpdater.parseReleaseJson(json)
        assertTrue(result.isSuccess)
        val info = result.getOrThrow()
        assertEquals("v0.3.0", info.tagName)
        assertEquals("0.3.0", info.versionName)
        assertEquals(3, info.versionCode)
        assertEquals(sampleSha, info.expectedSha256)
        assertEquals("LogiSwitch-v0.3.0-signed.apk", info.apkName)
        assertEquals(
            "https://github.com/soccer8199-code/logi-switch-android/releases/download/v0.3.0/LogiSwitch-v0.3.0-signed.apk",
            info.apkDownloadUrl
        )
        assertEquals(
            "https://github.com/soccer8199-code/logi-switch-android/releases/download/v0.3.0/SHA256SUMS.txt",
            info.sha256SumsUrl
        )
    }

    @Test
    fun versionComparisonWorksAccurately() {
        assertTrue(AppUpdater.isUpdateAvailable(currentVersionCode = 2, latestVersionCode = 3))
        assertFalse(AppUpdater.isUpdateAvailable(currentVersionCode = 3, latestVersionCode = 3))
        assertFalse(AppUpdater.isUpdateAvailable(currentVersionCode = 4, latestVersionCode = 3))
    }

    @Test
    fun parseSha256SumsMatchesApkFilename() {
        val sha1 = "0123456789abcdef".repeat(4)
        val sha2 = "fedcba9876543210".repeat(4)
        val sums = """
            $sha1  other.bin
            $sha2  LogiSwitch-v0.3.0-signed.apk
        """.trimIndent()

        assertEquals(sha2, AppUpdater.parseSha256Sums(sums, "LogiSwitch-v0.3.0-signed.apk"))
        assertEquals(sha2, AppUpdater.parseSha256Sums(sums, null))
    }

    @Test
    fun verifyDownloadedApkRejectsTooSmallAndHashMismatchAndAcceptsValid() {
        val tinyFile = tempFolder.newFile("tiny.apk")
        tinyFile.writeBytes(ByteArray(273) { 0x42 })
        val tinySha = AppUpdater.computeSha256(tinyFile)
        val tinyRes = AppUpdater.verifyDownloadedApk(tinyFile, tinySha)
        assertTrue("273-byte file must be rejected", tinyRes.isFailure)

        val validFile: File = tempFolder.newFile("valid.apk")
        validFile.writeBytes(ByteArray(150_000) { (it % 251).toByte() })
        val validSha = AppUpdater.computeSha256(validFile)

        val okRes = AppUpdater.verifyDownloadedApk(validFile, validSha)
        assertTrue(okRes.isSuccess)
        assertEquals(validSha, okRes.getOrThrow())

        val badSha = "f".repeat(64)
        val mismatchRes = AppUpdater.verifyDownloadedApk(validFile, badSha)
        assertTrue("Hash mismatch must fail", mismatchRes.isFailure)
    }
}
