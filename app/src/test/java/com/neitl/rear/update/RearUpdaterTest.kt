package com.neitl.rear.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RearUpdaterTest {

    @Test
    fun comparesSemanticVersionsCorrectly() {
        assertTrue(RearUpdater.isNewerVersion("v0.4.0", "0.3.0"))
        assertTrue(RearUpdater.isNewerVersion("1.0.0", "0.9.9"))
        assertFalse(RearUpdater.isNewerVersion("0.4.0", "0.4.0"))
        assertFalse(RearUpdater.isNewerVersion("0.3.0", "0.4.0"))
    }

    @Test
    fun enforcesHttpsAndAllowedHosts() {
        assertTrue(RearUpdater.isHttpsUrl("https://api.github.com/repos/zimin3d/neitl-rear/releases/latest"))
        assertFalse(RearUpdater.isHttpsUrl("http://api.github.com/repos/zimin3d/neitl-rear/releases/latest"))
        assertTrue(RearUpdater.isAllowedHost("https://objects.githubusercontent.com/file.apk"))
        assertFalse(RearUpdater.isAllowedHost("https://evil.example.com/file.apk"))
    }

    @Test
    fun parsesReleaseJsonAndSkipsDrafts() {
        val json = """
            {
              "tag_name": "v0.4.0",
              "name": "NEITL Rear v0.4.0",
              "draft": false,
              "body": "Updater added",
              "assets": [
                {
                  "name": "NEITL-Rear-v0.4.0.apk",
                  "browser_download_url": "https://github.com/zimin3d/neitl-rear/releases/download/v0.4.0/NEITL-Rear-v0.4.0.apk",
                  "size": 120000
                }
              ]
            }
        """.trimIndent()
        val rel = RearUpdater.parseReleaseJson(json)
        assertNotNull(rel)
        assertEquals("0.4.0", rel!!.version)
        assertEquals("NEITL-Rear-v0.4.0.apk", rel.apkName)

        assertNull(RearUpdater.parseReleaseJson("""{"tag_name":"v0.4.0","draft":true,"assets":[]}"""))
    }

    @Test
    fun sanitizesApkFileName() {
        assertEquals("evil.apk", RearUpdater.sanitizeApkFileName("../../evil.apk"))
        assertEquals("NEITL-Rear-v0.4.0.apk", RearUpdater.sanitizeApkFileName("NEITL-Rear-v0.4.0.apk"))
    }
}
