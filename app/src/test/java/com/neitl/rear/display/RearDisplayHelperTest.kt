package com.neitl.rear.display

import android.view.Display
import com.neitl.rear.data.RearTab
import com.neitl.rear.provider.AlarmReader
import com.neitl.rear.provider.MediaControllerHelper
import com.neitl.rear.provider.NotificationStore
import com.neitl.rear.provider.RearCallAction
import com.neitl.rear.provider.RearCallState
import com.neitl.rear.provider.RearNotificationItem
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
        assertEquals(5, RearTab.entries.size)
        assertEquals(RearTab.MUSIC, RearTab.fromId("music"))
        assertEquals(RearTab.NOTIFICATIONS, RearTab.fromId("notifications"))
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

    @Test
    fun parsesTaskLocationFromHyperOsStackList() {
        val sample = """
            RootTask id=153 bounds=[0,0][1220,2656] displayId=0 userId=0
              taskId=153: com.neitl.rear/com.neitl.rear.ui.MainActivity bounds=[0,0][1220,2656]
            RootTask id=154 bounds=[0,0][904,572] displayId=1 userId=0
              taskId=154: com.neitl.rear/com.neitl.rear.ui.RearActivity bounds=[0,0][904,572]
        """.trimIndent()
        val loc = RearDisplayHelper.parseTaskLocationFromStackList(sample, "com.neitl.rear", "RearActivity")
        assertEquals(TaskLocation(taskId = 154, displayId = 1), loc)

        val altFormat = """
            Stack id=42 bounds=[0,0][904,572] display=1 userId=0
              taskId=42: com.neitl.rear/com.neitl.rear.ui.RearActivity visible=true
        """.trimIndent()
        assertEquals(
            TaskLocation(taskId = 42, displayId = 1),
            RearDisplayHelper.parseTaskLocationFromStackList(altFormat, "com.neitl.rear", "RearActivity")
        )
    }

    @Test
    fun parsesRearPhysicalIdFromDumpsysDisplay() {
        val sample = """
            mDisplayId=0
            mPrimaryDisplayDevice=Built-in Screen, uniqueId=local:4630946949513469331
            mDisplayId=1
            mPrimaryDisplayDevice=Xiaomi SubScreen, uniqueId=local:4630946949513469332
        """.trimIndent()
        assertEquals("4630946949513469332", RearDisplayHelper.parseRearPhysicalId(sample, 1))
        assertEquals("4630946949513469331", RearDisplayHelper.parseRearPhysicalId(sample, 0))
        assertNull(RearDisplayHelper.parseRearPhysicalId(sample, 2))
    }

    @Test
    fun detectsPanelWhereFromSurfaceFlingerDump() {
        val physRear = "4630946949513469332"
        val onRear = """
            Display 4630946949513469331 (active) HWC layers:
              com.miui.home/com.miui.home.launcher.Launcher#123
            Display 4630946949513469332 (active) HWC layers:
              com.neitl.rear/com.neitl.rear.ui.RearActivity#456
        """.trimIndent()
        assertEquals(
            PanelLocation.REAR,
            RearDisplayHelper.parsePanelWhereFromSurfaceFlinger(onRear, physRear, "com.neitl.rear", "RearActivity")
        )

        val onMain = """
            Display 4630946949513469331 (active) HWC layers:
              com.neitl.rear/com.neitl.rear.ui.RearActivity#456
            Display 4630946949513469332 (inactive) HWC layers:
        """.trimIndent()
        assertEquals(
            PanelLocation.MAIN,
            RearDisplayHelper.parsePanelWhereFromSurfaceFlinger(onMain, physRear, "com.neitl.rear", "RearActivity")
        )

        val displaced = """
            Display 4630946949513469331 (inactive) HWC layers:
            Display 4630946949513469332 (active) HWC layers:
              com.xiaomi.subscreencenter/com.xiaomi.subscreencenter.SubScreenLauncher#789
        """.trimIndent()
        assertEquals(
            PanelLocation.DISPLACED,
            RearDisplayHelper.parsePanelWhereFromSurfaceFlinger(displaced, physRear, "com.neitl.rear", "RearActivity")
        )

        val dark = """
            Display 4630946949513469331 (active) HWC layers:
              com.miui.home/com.miui.home.launcher.Launcher#123
            Display 4630946949513469332 (inactive) HWC layers:
        """.trimIndent()
        assertEquals(
            PanelLocation.NOWHERE,
            RearDisplayHelper.parsePanelWhereFromSurfaceFlinger(dark, physRear, "com.neitl.rear", "RearActivity")
        )
    }

    @Test
    fun parsesHyperOsAlarmsAndFiltersSecurityCenterAndPreArrivingAlerts() {
        val tz = java.util.TimeZone.getTimeZone("Europe/Moscow")
        val nowMs = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            .apply { timeZone = tz }
            .parse("2026-12-26 21:38:00")!!.time

        val dump = """
            RTC_WAKEUP #10: Alarm{abc com.miui.securitycenter}
              tag=*walarm*:com.miui.securitycenter.CHECK
              Alarm clock:
                triggerTime=2026-12-26 21:49:14.836
                showIntent=PendingIntent{bca39ed: PendingIntentRecord{d0f1022 com.miui.securitycenter startService}}
            RTC_WAKEUP #55: Alarm{de69e34 com.android.deskclock}
              tag=*walarm*:com.android.deskclock.ALARM_ARRIVING
              Alarm clock:
                triggerTime=2026-12-27 05:50:00.000
                showIntent=PendingIntent{391c473: PendingIntentRecord{2dddf30 com.android.deskclock startActivity}}
            RTC_WAKEUP #58: Alarm{78641d2 com.android.deskclock}
              tag=*walarm*:com.android.deskclock.ALARM_ARRIVING_TRANSPARENT
              Alarm clock:
                triggerTime=2026-12-27 06:35:00.000
                showIntent=PendingIntent{7e4565: PendingIntentRecord{2dddf30 com.android.deskclock startActivity}}
            RTC_WAKEUP #64: Alarm{7a036b3 com.android.deskclock}
              tag=*walarm*:com.android.deskclock.ALARM_ALERT
              Alarm clock:
                triggerTime=2026-12-27 06:50:00.000
                showIntent=PendingIntent{f08bc1d: PendingIntentRecord{2dddf30 com.android.deskclock startActivity}}
        """.trimIndent()

        val alarms = AlarmReader.parseDumpsysAlarmClocks(dump, nowMs, tz)
        assertEquals(1, alarms.size)
        assertEquals("com.android.deskclock", alarms[0].sourcePackage)
        assertEquals("06:50", AlarmReader.formatAlarmTime(alarms[0].triggerMillis, timeZone = tz))
    }

    @Test
    fun filtersAndSerializesRearNotifications() {
        val allowed = setOf("org.telegram.messenger", "ru.sberbankmobile")
        // Selected-only mode allows Telegram, blocks WhatsApp, blocks ongoing/media/self
        assertEquals(
            true,
            NotificationStore.shouldInclude(
                packageName = "org.telegram.messenger",
                isOngoing = false,
                isGroupSummary = false,
                isMediaStyle = false,
                hasVisibleText = true,
                onlySelectedApps = true,
                allowedPackages = allowed
            )
        )
        assertEquals(
            false,
            NotificationStore.shouldInclude(
                packageName = "com.whatsapp",
                isOngoing = false,
                isGroupSummary = false,
                isMediaStyle = false,
                hasVisibleText = true,
                onlySelectedApps = true,
                allowedPackages = allowed
            )
        )
        assertEquals(
            false,
            NotificationStore.shouldInclude(
                packageName = "com.miui.securitycenter",
                isOngoing = false,
                isGroupSummary = false,
                isMediaStyle = false,
                hasVisibleText = true,
                onlySelectedApps = false,
                allowedPackages = emptySet()
            )
        )

        val items = listOf(
            RearNotificationItem("k1", "org.telegram.messenger", "Telegram", "Иван", "Привет!", 1798300000000L)
        )
        val roundTrip = NotificationStore.deserialize(NotificationStore.serialize(items))
        assertEquals(items, roundTrip)
    }

    @Test
    fun detectsClassifiesAndSerializesIncomingCalls() {
        assertEquals(
            true,
            NotificationStore.isIncomingCallNotification(
                packageName = "com.android.incallui",
                category = "call",
                template = null,
                isOngoing = true,
                hasActions = true
            )
        )
        assertEquals(
            true,
            NotificationStore.isIncomingCallNotification(
                packageName = "org.telegram.messenger",
                category = "call",
                template = "android.app.Notification\$CallStyle",
                isOngoing = true,
                hasActions = true
            )
        )
        val dec = NotificationStore.classifyCallAction("Отклонить", 0)
        val ans = NotificationStore.classifyCallAction("Ответить", 1)
        assertEquals(true, dec.isDecline)
        assertEquals(false, dec.isAnswer)
        assertEquals(true, ans.isAnswer)
        assertEquals(false, ans.isDecline)

        val state = RearCallState(
            key = "call_1",
            packageName = "com.android.incallui",
            appName = "Телефон",
            caller = "+7 999 123-45-67",
            statusText = "Входящий вызов",
            postTime = 1798300000000L,
            actions = listOf(dec, ans)
        )
        val decoded = NotificationStore.deserializeCall(NotificationStore.serializeCall(state))
        assertEquals(state, decoded)
    }
}
