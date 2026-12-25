package mod.pumpbt

import android.app.Application
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tk.glucodata.mod.carelink.CareLinkClock
import tk.glucodata.mod.carelink.CareLinkSettings
import tk.glucodata.mod.carelink.PumpSourceSwitch
import tk.glucodata.mod.pumpbt.BondCheck
import tk.glucodata.mod.pumpbt.PumpBtAlert
import tk.glucodata.mod.pumpbt.PumpBtAlertKind
import tk.glucodata.mod.pumpbt.PumpBtAlertMemory
import tk.glucodata.mod.pumpbt.PumpBtAlertRules
import tk.glucodata.mod.pumpbt.PumpBtSource
import tk.glucodata.mod.pumpbt.PumpBtStore
import java.io.File
import java.util.Collections

/**
 * JugglucoNGmod, repeat of the important pump notifications (07.12): "the phone forgot the pump" told again every
 * "Repeat notification" interval while the bond stays lost - its time kept in the link state file (a restart does not
 * start it anew); off - once per loss; bonded again - no repeats. Made-up times only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NotifyRepeatBondTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private var now = 1_800_000_000_000L
    private val min = 60_000L

    private val alerts = Collections.synchronizedList(mutableListOf<PumpBtAlert>())
    private val cancelled = Collections.synchronizedList(mutableListOf<PumpBtAlertKind>())
    private val dir get() = File(app.noBackupFilesDir, "mod-pumpbt")

    private fun hooks() {
        PumpBtSource.alert = { _, a -> alerts += a }
        PumpBtSource.cancelAlert = { _, k -> cancelled += k }
    }

    private fun lost(at: Long) {
        now = at
        runBlocking { PumpBtSource.applyBondForTest(app, paired = true, bonded = false) }
    }

    private fun bondAlerts() = alerts.count { it.kind == PumpBtAlertKind.BOND_LOST }

    @Before
    fun setUp() {
        dir.deleteRecursively()
        PumpBtSource.resetForTest()
        PumpSourceSwitch.override = null
        CareLinkClock.now = { now }
        PumpSourceSwitch.set(app, true, now)
        hooks()
    }

    @After
    fun tearDown() {
        PumpBtSource.resetForTest()
        PumpSourceSwitch.set(app, false, now)
        CareLinkClock.now = { System.currentTimeMillis() }
        dir.deleteRecursively()
    }

    @Test
    fun theBondRuleTellsAgainOnlyWhenTheRepeatIsDue() {
        assertEquals(BondCheck(lost = true, alert = true, told = true), PumpBtAlertRules.bond(true, false, told = false))
        assertEquals(BondCheck(lost = true, alert = false, told = true), PumpBtAlertRules.bond(true, false, told = true))
        assertEquals(BondCheck(lost = true, alert = true, told = true), PumpBtAlertRules.bond(true, false, told = true, repeatDue = true))
        // bonded again or not known: no repeat
        assertEquals(BondCheck(lost = false, alert = false, told = false), PumpBtAlertRules.bond(true, true, told = true, repeatDue = true))
        assertEquals(BondCheck(lost = null, alert = false, told = true), PumpBtAlertRules.bond(true, null, told = true, repeatDue = true))
    }

    @Test
    fun theLostBondIsToldAgainEveryHour() {
        val start = now
        lost(start)
        assertEquals(1, bondAlerts())
        assertEquals(start, PumpBtSource.store(app).alerts.bondLostToldAtMs)
        assertFalse(PumpBtSource.bondLostToTell())
        // the watchdog's checks within the hour: nothing
        lost(start + 30 * min)
        lost(start + 55 * min)
        assertEquals(1, bondAlerts())
        // an hour later: the watchdog is asked to check, and the check tells it again (the old one taken away first)
        now = start + 60 * min
        assertTrue(PumpBtSource.bondLostToTell())
        lost(start + 60 * min)
        assertEquals(2, bondAlerts())
        assertEquals(listOf(PumpBtAlertKind.BOND_LOST), cancelled.toList())
        assertEquals(start + 60 * min, PumpBtSource.store(app).alerts.bondLostToldAtMs)
        assertFalse(PumpBtSource.bondLostToTell())
        // bonded again: the mark and the time go, no repeats
        now = start + 70 * min
        runBlocking { PumpBtSource.applyBondForTest(app, paired = true, bonded = true) }
        assertFalse(PumpBtSource.store(app).alerts.bondLostTold)
        assertNull(PumpBtSource.store(app).alerts.bondLostToldAtMs)
        now = start + 200 * min
        assertFalse(PumpBtSource.bondLostToTell())
        assertEquals(2, bondAlerts())
    }

    @Test
    fun offTellsOncePerLoss() {
        CareLinkSettings(app).repeatMin = 0
        lost(now)
        lost(now + 600 * min)
        assertEquals(1, bondAlerts())
        assertFalse(PumpBtSource.bondLostToTell())
    }

    @Test
    fun theTimeOutlivesARestart() {
        val start = now
        lost(start)
        PumpBtSource.store(app).awaitWrites()
        // the process dies; the new one checks the bond at its start (init) 40 min later: not told again yet
        PumpBtSource.resetForTest()
        hooks()
        lost(start + 40 * min)
        assertEquals(1, bondAlerts())
        lost(start + 60 * min)
        assertEquals(2, bondAlerts())
    }

    @Test
    fun theTimeIsKeptInTheLinkStateFile() {
        val f = File(app.cacheDir, "alerts-repeat-test.json").apply { delete() }
        val m = PumpBtAlertMemory(bondLostTold = true, bondLostToldAtMs = 1_234L)
        PumpBtStore(f, null).apply {
            alerts = m
            awaitWrites()
        }
        assertEquals(m, PumpBtStore(f, null).alerts)
        // a file of an older build: no time
        val old = PumpBtAlertMemory(bondLostTold = true)
        PumpBtStore(f, null).apply {
            alerts = old
            awaitWrites()
        }
        assertNull(PumpBtStore(f, null).alerts.bondLostToldAtMs)
    }
}
