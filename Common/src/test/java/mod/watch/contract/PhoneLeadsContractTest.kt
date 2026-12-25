package mod.watch.contract

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.Notify
import tk.glucodata.mod.watch.PhoneLeads

/**
 * JugglucoNGmod, alarms together (build 43): what it takes from upstream's alert code, read from the sources (hook
 * `alarm-lead`, mod/HOOKS.md). Red after a merge of a JugglucoNG release means their code moved: look at the hook and
 * at [PhoneLeads], `AlarmRelay` and `PhoneLead` before changing a line here.
 */
class PhoneLeadsContractTest {

    private val root: File = listOf(File("."), File("..")).first { File(it, "mod/HOOKS.md").isFile }

    private fun file(path: String) = File(root, "Common/src/$path")

    private fun source(path: String): String = file(path).readText()

    /** The function that begins with [signature]: from there to its closing brace. */
    private fun body(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("not found: $signature", start >= 0)
        var depth = 0
        for (i in source.indexOf('{', start) until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(start, i + 1)
            }
        }
        throw AssertionError("no end: $signature")
    }

    @After
    fun tearDown() = PhoneLeads.register(null)

    // ------------------------------------------------------------------ the hook

    @Test
    fun theHookIsInIsSuppressedAndOnlyThere() {
        val sync = source("main/java/tk/glucodata/WearAlertSync.kt")
        val line = sync.lines().single { it.contains("PhoneLeads") }
        assertTrue(line, line.contains("fun isSuppressed(kind: Int): Boolean = tk.glucodata.mod.watch.PhoneLeads.holds(kind) || "))
        assertTrue(line, line.trimEnd().endsWith("// MOD-HOOK:alarm-lead"))
        assertEquals(1, Regex("MOD-HOOK:alarm-lead").findAll(sync).count())
        assertTrue(File(root, "mod/HOOKS.md").readText().contains("| alarm-lead | `Common/src/main/java/tk/glucodata/WearAlertSync.kt` |"))
        // the check that closes an alarm window must never ask the phone
        assertFalse(body(sync, "fun shouldCloseAlarm(").contains("PhoneLeads"))
    }

    @Test
    fun allThreeWaysToAnAlarmAskIt() {
        val tracker = source("main/java/tk/glucodata/alerts/AlertStateTracker.kt")
        assertTrue(body(tracker, "fun shouldTrigger(").contains("WearAlertSync.isSuppressed(type.id)"))
        val notify = source("main/java/tk/glucodata/Notify.java")
        assertTrue(body(notify, "private void deliverInitialAlert(").contains("WearAlertSync.isSuppressed(kind)"))
        assertTrue(body(notify, "private boolean lossofsignalalarm(").contains("WearAlertSync.isSuppressed(kind)"))
    }

    @Test
    fun nothingElseAsksIt() {
        // a new caller may ask it for something else than an alarm of its own: look at it
        val callers = listOf("main", "mobile", "wear").flatMap { set ->
            file("$set/java").walk().filter { it.extension == "kt" || it.extension == "java" }.flatMap { f ->
                f.readLines().filter { it.contains("WearAlertSync.isSuppressed(") }.map { f.name }
            }
        }
        assertEquals(listOf("AlertStateTracker.kt", "Notify.java", "Notify.java"), callers.sorted())
    }

    @Test
    fun theAlarmAskedAgainAtDelivery() {
        // a held alarm never gets past the first question: the episode is opened only behind shouldTrigger
        val delivery = body(source("main/java/tk/glucodata/Notify.java"), "private void deliverInitialAlert(")
        val asked = delivery.indexOf("WearAlertSync.isSuppressed(kind)")
        val opened = delivery.indexOf("onAlertTriggered(type, config)")
        val delivered = delivery.indexOf("deliverTriggeredAlert(")
        assertTrue(asked in 0 until opened && opened < delivered)
    }

    // ------------------------------------------------------------------ the gate

    @Test
    fun withoutAGateNothingIsHeld() {
        PhoneLeads.register(null)
        for (kind in -1..14) assertFalse(PhoneLeads.holds(kind))
    }

    @Test
    fun theGateDecidesPerKind() {
        PhoneLeads.register { it == 5 }
        assertTrue(PhoneLeads.holds(5))
        assertFalse(PhoneLeads.holds(0))
    }

    @Test
    fun aGateThatFailsHoldsNothing() {
        PhoneLeads.register { throw IllegalStateException("made-up") }
        assertFalse(PhoneLeads.holds(0))
        PhoneLeads.register { throw StackOverflowError() }
        assertFalse(PhoneLeads.holds(0))
    }

    @Test
    fun onlyTheWatchRegistersAGate() {
        for (set in listOf("main", "mobile")) {
            val found = file("$set/java").walk().filter { it.extension == "kt" || it.extension == "java" }
                .filter { it.readText().contains("PhoneLeads.register") }.map { it.name }.toList()
            assertEquals(emptyList<String>(), found)
        }
    }

    // ------------------------------------------------------------------ what the phone's relay reads

    @Test
    fun theAlarmWindowComesFromTheRegistryWithTheExtrasWeRead() {
        val build = body(source("main/java/tk/glucodata/Notify.java"), "private static Intent buildAlarmActivityIntent(")
        assertTrue(build.contains("tk.glucodata.ui.AlarmActivityAccess.newIntent(Applic.app)"))
        for (extra in listOf("\"EXTRA_ALERT_TYPE_ID\"", "\"EXTRA_GLUCOSE_VAL\"", "\"EXTRA_ALARM_MESSAGE\"", "\"EXTRA_RATE\"",
            "WearAlertSync.EXTRA_PRESENTED_AT_MS", "EXTRA_CUSTOM_ALERT_ID")) {
            assertTrue(extra, build.contains("putExtra($extra, "))
        }
        assertTrue(build.contains("putExtra(WearAlertSync.EXTRA_PRESENTED_AT_MS, System.currentTimeMillis())"))
        // our names for them
        val relay = source("mobile/java/tk/glucodata/mod/watch/AlarmRelay.kt")
        for (name in listOf("EXTRA_ALERT_TYPE_ID", "EXTRA_GLUCOSE_VAL", "EXTRA_ALARM_MESSAGE", "EXTRA_RATE")) {
            assertTrue(name, relay.contains("= \"$name\""))
        }
    }

    @Test
    fun theAlarmWindowsIntentIsBuiltWhenTheAlertIsMarkedPresented() {
        // our look at the intent is the next main thread message: the alert must be "the current one" by then
        val delivered = body(source("main/java/tk/glucodata/Notify.java"), "private void deliverTriggeredAlert(")
        val marked = delivered.indexOf("presentedStandardAlertKind = kind;")
        assertTrue(marked >= 0 && marked < delivered.indexOf("launchOrQueueAlarmActivityResult("))
    }

    @Test
    fun theAcknowledgementsAreKeptUnderTheNamesWeListenTo() {
        val sync = source("main/java/tk/glucodata/WearAlertSync.kt")
        assertTrue(sync.contains("getSharedPreferences(\"wear_alert_ack\", Context.MODE_PRIVATE)"))
        val save = body(sync, "private fun save(")
        assertTrue(save.contains("putLong(\"at_\${action.kind}\", action.actedAtMs)"))
        assertTrue(save.contains("putLong(\"until_\${action.kind}\", action.untilMs)"))
    }

    @Test
    fun thePhonesOwnWindowIsTheOneOurEntryGives() {
        val specific = source("mobile/java/tk/glucodata/Specific.java")
        assertTrue(specific.contains(
            "tk.glucodata.ui.AlarmActivityAccess.register(tk.glucodata.ui.MobileAlarmActivityHost.INSTANCE);"))
    }

    @Test
    fun upstreamLooksAtALossAgainBeforeTheWatchHoldsItAgain() {
        // PhoneLeadRules.RELEASE_MS (the watch's code): a kind let go is upstream's for 10 minutes
        assertTrue(Notify.glucosetimeout < 10 * 60_000L)
    }
}
