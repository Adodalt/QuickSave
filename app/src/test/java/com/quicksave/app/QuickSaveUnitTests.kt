package com.quicksave.app

import com.quicksave.app.update.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QuickSaveUnitTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractHttpUrl_preservesYoutubeShortsWithQueryParams() {
        val shared = "Watch this! https://youtube.com/shorts/lKfkc7O8qmQ?si=P64gI-Sbl5JgIS16"
        assertEquals(
            "https://youtube.com/shorts/lKfkc7O8qmQ?si=P64gI-Sbl5JgIS16",
            UrlExtractor.extractHttpUrl(shared)
        )
    }

    @Test
    fun extractHttpUrl_preservesInstagramReelWithQueryParams() {
        val shared = "Check out Mr.Bean on IG: https://www.instagram.com/reel/DhQArU5gcGV/?evlk=eDlnODM3ZDhiemJr!"
        assertEquals(
            "https://www.instagram.com/reel/DhQArU5gcGV/?evlk=eDlnODM3ZDhiemJr",
            UrlExtractor.extractHttpUrl(shared)
        )
    }

    @Test
    fun isExplicitVideoUrl_identifiesVideoAndPhotoUrlsAccurately() {
        assertTrue(UrlExtractor.isExplicitVideoUrl("https://youtube.com/shorts/lKfkc7O8qmQ?si=P64gI-Sbl5JgIS16"))
        assertTrue(UrlExtractor.isExplicitVideoUrl("https://www.instagram.com/reel/DhQArU5gcGV/?evlk=eDlnODM3ZDhiemJr"))
        assertTrue(UrlExtractor.isExplicitVideoUrl("https://www.tiktok.com/@user/video/123456"))
        assertFalse(UrlExtractor.isExplicitVideoUrl("https://www.instagram.com/p/DecyhUzDj7Q/"))
        assertFalse(UrlExtractor.isExplicitVideoUrl("https://www.tiktok.com/@user/photo/123456"))
    }

    @Test
    fun updateManager_parsesManifestAndComparesVersionCode() {
        val sha = "a".repeat(64)
        val json = """
            {
              "versionCode": 2,
              "versionName": "1.1",
              "apkUrl": "https://github.com/Adodalt/QuickSave/releases/download/v1.1/quicksave.apk",
              "sha256": "$sha",
              "changelog": "Fixed thumbnail bug"
            }
        """.trimIndent()

        val manifest = UpdateManager.parseVersionManifest(json)
        assertEquals(2L, manifest.versionCode)
        assertEquals("1.1", manifest.versionName)
        assertEquals(sha, manifest.sha256)
        assertTrue(UpdateManager.isUpdateAvailable(1L, manifest))
        assertFalse(UpdateManager.isUpdateAvailable(2L, manifest))
        assertFalse(UpdateManager.isUpdateAvailable(3L, manifest))
    }

    @Test(expected = IllegalArgumentException::class)
    fun updateManager_rejectsNonHttpsApkUrl() {
        val sha = "b".repeat(64)
        val json = """
            {
              "versionCode": 2,
              "versionName": "1.1",
              "apkUrl": "http://example.com/quicksave.apk",
              "sha256": "$sha",
              "changelog": "Insecure URL"
            }
        """.trimIndent()
        UpdateManager.parseVersionManifest(json)
    }

    @Test
    fun updateManager_verifiesSha256Checksum() {
        val file = tempFolder.newFile("sample.apk")
        file.writeBytes("QuickSave-APK-Payload".toByteArray())
        val expected = UpdateManager.computeSha256(file)
        assertEquals(64, expected.length)
        assertTrue(UpdateManager.verifySha256(file, expected.uppercase()))
        assertFalse(UpdateManager.verifySha256(file, "0".repeat(64)))
    }
}
