package mod.pumpbt

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import mod.pumpbt.B2Fixtures.ZONE
import mod.pumpbt.B2Fixtures.at
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tk.glucodata.R
import tk.glucodata.mod.notify.ModTopNotify
import tk.glucodata.mod.pumpbt.PumpNotice
import tk.glucodata.mod.pumpbt.PumpNoticeKind
import tk.glucodata.mod.pumpbt.PumpNoticeNotifier
import tk.glucodata.mod.pumpbt.PumpNoticeResult
import java.time.LocalDateTime

/**
 * Pump signals (09.12): the quiet channel at the top (build 48; no sound), one id per kind, the signal's time in the
 * text, the newest above, the texts in English and Russian, nothing shown with the channel or the app's notifications
 * off. Made-up signals only; read at 12:00 on 2026-10-15, UTC+3.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PumpNoticeNotifierTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private fun shown(kind: PumpNoticeKind): Notification? =
        nm.activeNotifications.firstOrNull { it.id == PumpNoticeNotifier.id(kind) }?.notification

    private fun notice(kind: PumpNoticeKind, t: LocalDateTime, type: Int = 0x069, units: Double? = null, days: Int? = null) =
        PumpNotice(kind, type, t, true, at(12, 0), t.atZone(ZONE).toInstant().toEpochMilli(), units, days)

    @Before
    fun setUp() {
        shadowOf(nm).setNotificationsEnabled(true)
        nm.cancelAll()
    }

    @After
    fun tearDown() {
        nm.cancelAll()
        nm.deleteNotificationChannel(PumpNoticeNotifier.CHANNEL)
    }

    @Test
    fun aSignalGoesQuietlyOnItsOwnChannelWithItsTime() {
        val result = PumpNoticeNotifier.show(app, notice(PumpNoticeKind.LOW_RESERVOIR, at(4, 22), units = 18.5))
        assertEquals(PumpNoticeResult.SHOWN, result)
        val channel = nm.getNotificationChannel(PumpNoticeNotifier.CHANNEL)!!
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertNull(channel.sound)
        assertEquals("Pump signals", channel.name.toString())
        assertEquals(1_947_060, PumpNoticeNotifier.id(PumpNoticeKind.LOW_RESERVOIR))
        val n = shown(PumpNoticeKind.LOW_RESERVOIR)!!
        assertEquals(PumpNoticeNotifier.CHANNEL, n.channelId)
        assertEquals("Pump: low reservoir", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("18.5 U left then · at 04:22", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        // the signal's hour is in the text: the header shows no clock, which a lift would make wrong - only the day, and
        // only once it is over (this signal is of 2026-10-15)
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        val at = at(4, 22).atZone(ZONE).toInstant().toEpochMilli()
        assertNull(ModTopNotify.header(app, at + 60_000L, null, at))
        assertEquals(ModTopNotify.header(app, System.currentTimeMillis(), null, at), n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        // quiet though at the top: posted silent, the channel without sound or vibration
        assertEquals(Notification.GROUP_ALERT_SUMMARY, n.groupAlertBehavior)
        assertFalse(channel.shouldVibrate())
        assertTrue(n.flags and Notification.FLAG_AUTO_CANCEL != 0)
        // ids of the kinds: 1 947 060-070, apart from the other notifications of the app (up to 044, from 101)
        assertEquals(1_947_070, PumpNoticeNotifier.id(PumpNoticeKind.OTHER))
        assertEquals(PumpNoticeKind.values().size, PumpNoticeKind.values().map(PumpNoticeNotifier::id).toSet().size)
    }

    @Test
    fun ofSeveralSignalsInARowTheNewestStandsAbove() {
        val kinds = listOf(PumpNoticeKind.LOW_RESERVOIR, PumpNoticeKind.SET_CHANGE, PumpNoticeKind.NO_DELIVERY)
        for (k in kinds) PumpNoticeNotifier.show(app, notice(k, at(11, 0)))
        val times = kinds.map { shown(it)!!.`when` }
        assertTrue(times.toString(), times[0] < times[1] && times[1] < times[2])
        // each on its own: Android does not fold them into one row
        assertEquals(kinds.size, kinds.map { shown(it)!!.group }.toSet().size)
    }

    @Test
    fun theOldChannelUnderTheOthersGoesWithItsChoiceKept() {
        nm.createNotificationChannel(NotificationChannel("mod_pump_notices", "Pump signals", NotificationManager.IMPORTANCE_NONE))
        assertEquals(PumpNoticeResult.CHANNEL_OFF, PumpNoticeNotifier.show(app, notice(PumpNoticeKind.SET_CHANGE, at(11, 0))))
        assertNull(nm.getNotificationChannel("mod_pump_notices"))
    }

    @Test
    fun aNewerSignalOfTheSameKindReplacesTheText() {
        PumpNoticeNotifier.show(app, notice(PumpNoticeKind.OTHER, at(9, 0), type = 0x0F1))
        PumpNoticeNotifier.show(app, notice(PumpNoticeKind.OTHER, at(23, 10, day = 14), type = 0x06B))
        assertEquals(1, nm.activeNotifications.size)
        val n = shown(PumpNoticeKind.OTHER)!!
        assertEquals("Pump: signal", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Details on the pump · 14.10 at 23:10 (code 0x06B)", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertNull("the text names the day itself", n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    @Test
    fun withoutANumberTheTextIsTheTime() {
        val (title, text) = PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.SET_CHANGE, at(22, 20, day = 14)))
        assertEquals("Pump: time to change the infusion set", title)
        assertEquals("Signal 14.10 at 22:20", text)
        assertEquals("Set in for 3 days · at 22:20", PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.SET_CHANGE, at(22, 20), days = 3)).second)
        assertEquals("Set in for 1 day · at 22:20", PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.SET_CHANGE, at(22, 20), days = 1)).second)
        assertEquals("Signal at 04:22", PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.LOW_RESERVOIR, at(4, 22))).second)
        assertEquals("Pump: battery failure, replace it" to "Signal at 04:22", PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.BATTERY_FAILED, at(4, 22))))
    }

    @Test
    @Config(qualifiers = "ru")
    fun russianTexts() {
        assertEquals(
            "Помпа: мало инсулина" to "Было 18,5 ЕД · в 04:22",
            PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.LOW_RESERVOIR, at(4, 22), units = 18.5)),
        )
        assertEquals("Было 18 ЕД · в 04:22", PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.LOW_RESERVOIR, at(4, 22), units = 18.0)).second)
        assertEquals("Сигнал в 04:22", PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.LOW_RESERVOIR, at(4, 22))).second)
        assertEquals(
            "Помпа: пора сменить набор" to "Набор стоит 3 дн. · 14.10 в 22:20",
            PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.SET_CHANGE, at(22, 20, day = 14), days = 3)),
        )
        assertEquals(
            "Помпа: сигнал" to "Подробности на помпе · в 09:00 (код 0x0F1)",
            PumpNoticeNotifier.texts(app, notice(PumpNoticeKind.OTHER, at(9, 0), type = 0x0F1)),
        )
        PumpNoticeNotifier.ensureChannel(app)
        val channel = nm.getNotificationChannel(PumpNoticeNotifier.CHANNEL)!!
        assertEquals("Сигналы помпы", channel.name.toString())
        assertEquals("Что сообщила помпа: мало инсулина, смена набора и другое. Без звука и вибрации — громко сигналит сама помпа. Приходят с задержкой до 10 минут.", channel.description)
    }

    @Test
    fun nothingIsShownWithTheChannelOrNotificationsOff() {
        // the switch-off is made up: Robolectric takes a channel made again with a lower importance
        nm.createNotificationChannel(
            NotificationChannel(PumpNoticeNotifier.CHANNEL, app.getString(R.string.mod_pumpbt_notice_channel_name), NotificationManager.IMPORTANCE_NONE)
                .apply { description = app.getString(R.string.mod_pumpbt_notice_channel_description) },
        )
        assertEquals(PumpNoticeResult.CHANNEL_OFF, PumpNoticeNotifier.show(app, notice(PumpNoticeKind.SET_CHANGE, at(11, 0), days = 3)))
        assertTrue(nm.activeNotifications.isEmpty())
        nm.deleteNotificationChannel(PumpNoticeNotifier.CHANNEL)
        shadowOf(nm).setNotificationsEnabled(false)
        assertEquals(PumpNoticeResult.NOTIFICATIONS_OFF, PumpNoticeNotifier.show(app, notice(PumpNoticeKind.SET_CHANGE, at(11, 0), days = 3)))
        assertTrue(nm.activeNotifications.isEmpty())
    }
}
