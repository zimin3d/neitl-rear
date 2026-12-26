package com.neitl.rear.display

import android.view.Display
import com.neitl.rear.data.RearTab
import com.neitl.rear.provider.MediaControllerHelper
import com.neitl.rear.ui.RearActivity
import com.neitl.rear.ui.ThemeId
import com.neitl.rear.ui.ThemeManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RearDisplayHelperTest {

    @Test
    fun picksFirstNonDefaultDisplay() {
        val main = DisplayDescriptor(Display.DEFAULT_DISPLAY, "Built-in", 1200, 2670, 480, Display.STATE_ON)
        val rear = DisplayDescriptor(1, "Xiaomi SubScreen", 520, 560, 320, Display.STATE_OFF)

        assertNull(RearDisplayHelper.pickRearDisplay(listOf(main)))
        assertEquals(rear, RearDisplayHelper.pickRearDisplay(listOf(main, rear)))
    }

    @Test
    fun buildsSafeStartActivityArgs() {
        val args = RearDisplayHelper.buildStartActivityArgs(1, "com.neitl.rear/com.neitl.rear.ui.RearActivity")
        assertArrayEquals(
            arrayOf("am", "start", "--display", "1", "-n", "com.neitl.rear/com.neitl.rear.ui.RearActivity"),
            args
        )
        val noAnim = RearDisplayHelper.buildStartActivityNoAnimArgs(1, "com.neitl.rear/com.neitl.rear.ui.RearActivity")
        assertArrayEquals(
            arrayOf(
                "am", "start", "--activity-no-animation", "-f", "0x10020000",
                "--display", "1", "-n", "com.neitl.rear/com.neitl.rear.ui.RearActivity"
            ),
            noAnim
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsShellMetacharactersInComponent() {
        RearDisplayHelper.buildStartActivityArgs(1, "com.neitl.rear/.RearActivity; id")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeDisplayId() {
        RearDisplayHelper.buildStartActivityArgs(-1, "com.neitl.rear/.RearActivity")
    }

    @Test
    fun supportsAllTenNeitlThemes() {
        assertEquals(10, ThemeId.entries.size)
        for (id in ThemeId.entries) {
            val pal = ThemeManager.palette(id)
            assertEquals(id, pal.id)
            assertEquals(id == ThemeId.PAPER, pal.isLight)
        }
    }

    @Test
    fun includesMusicTabAndFormatsMediaHelpers() {
        assertEquals(4, RearTab.entries.size)
        assertEquals(RearTab.MUSIC, RearTab.fromId("music"))
        assertEquals("Яндекс Музыка", MediaControllerHelper.friendlyPlayerName("ru.yandex.music"))
        assertEquals("VK Музыка", MediaControllerHelper.friendlyPlayerName("com.uma.musicvk"))
        assertEquals("Spotify", MediaControllerHelper.friendlyPlayerName("com.spotify.music"))
        assertEquals("2:53", MediaControllerHelper.formatDuration(173_000L))
        assertEquals("1:05:09", MediaControllerHelper.formatDuration(3_909_000L))
    }

    @Test
    fun computesRoundedCornerSafeInsetForXiaomi17Pro() {
        assertEquals(0, RearActivity.computeCornerInsetPx(0))
        // Xiaomi 17 Pro rear screen rounded corner radius = 101px -> ~30px safe arc inset
        assertEquals(30, RearActivity.computeCornerInsetPx(101))
    }
}
