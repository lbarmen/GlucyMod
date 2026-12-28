package mod.aod

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import androidx.test.core.app.ApplicationProvider
import java.io.File
import mod.watch.OngoingAlertTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implements
import tk.glucodata.CurrentDisplaySource
import tk.glucodata.JournalSnapshotAccess
import tk.glucodata.Natives
import tk.glucodata.R
import tk.glucodata.SensorReadingAge
import tk.glucodata.mod.aod.ModAodBlock
import tk.glucodata.ui.DisplayValues

/**
 * Glucy mod, the `aod-block` hook (build 52): where it stands in upstream's `AODOverlayService.updateOverlayContent`, what
 * it hands over for a reading that is no longer fresh, and that their window recovery runs after our block. Putting the
 * window up again is tested by upstream's own tests; on a real dozing Samsung only the phone shows it. Made-up values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OngoingAlertTest.TestApplication::class, shadows = [ModAodHookTest.NoNatives::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ModAodHookTest {

    @Implements(value = Natives::class, callThroughByDefault = false)
    class NoNatives

    private lateinit var app: Context
    private lateinit var view: View
    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        view = LayoutInflater.from(app).inflate(R.layout.aod_overlay, null)
    }

    private fun picture(): Bitmap = (view.findViewById<ImageView>(R.id.notification_chart).drawable as BitmapDrawable).bitmap

    private fun show(shown: CurrentDisplaySource.Snapshot?, valueText: String, stale: String?) = ModAodBlock.show(
        app, view, true, emptyList(), emptyList(), shown, valueText, 0f, stale, true, 0, false, "S", now - 180 * minute, now,
    )

    private fun reading() = CurrentDisplaySource.Snapshot(
        timeMillis = now - minute, rate = 0f, sensorId = "S", sensorGen = 0, index = 1, viewMode = 0, source = "test",
        autoValue = 6.2f, rawValue = Float.NaN, sharedDisplayValue = 6.2f, sharedMgdl = 112, isMmol = true,
        displayValues = DisplayValues(primaryValue = 6.2f, primaryStr = "6.2", fullFormatted = "6.2"),
    )

    @Test
    fun aStaleReadingIsDrawnByOurBlockAsTheTextWithItsTime() {
        val stale = SensorReadingAge.timestampStatus(app, now - 26 * minute)
        assertTrue(stale, stale.startsWith(app.getString(R.string.nonewvalue).trimEnd()) && stale.any { it.isDigit() })
        // upstream's text of a stale value ("— 26 min") is handed over too: our block takes the status instead of it
        assertTrue("our block is drawn, not upstream's look", show(null, "— 26 min", stale))
        assertEquals(View.GONE, view.findViewById<View>(R.id.aod_text_container).visibility)
        val first = picture()
        assertTrue(show(null, "— 26 min", stale))
        assertSame("the same picture is not drawn again", first, picture())
        // the reading is back
        assertTrue(show(reading(), "6.2", null))
        assertNotSame(first, picture())
    }

    /** The journal the forecast was drawn without has been loaded: upstream asks for a redraw, and we draw anew. */
    @Test
    fun aJournalLoadedAfterTheDrawingDrawsItAgain() {
        assertTrue(show(reading(), "6.2", null))
        val without = picture()
        assertTrue(show(reading(), "6.2", null))
        assertSame(without, picture())
        JournalSnapshotAccess.noteForecastJournalReady()
        assertTrue(show(reading(), "6.2", null))
        assertNotSame(without, picture())
    }

    @Test
    fun theHookStandsBetweenTheirCheckAndTheirDrawingAndTheirWindowRecoveryRunsAfterIt() {
        val path = "src/main/java/tk/glucodata/accessibility/AODOverlayService.kt"
        val source = listOf(File(path), File("Common/$path")).first { it.isFile }.readText()
        val update = source.substringAfter("BatteryTrace.bump(\"aod.overlay.draw\"")
        val hook = update.indexOf("tk.glucodata.mod.aod.ModAodBlock.show(")
        assertTrue("after their check \"nothing changed\"", hook in 0..200)
        assertTrue("before their own drawing", hook < update.indexOf("NotificationChartDrawer.drawMultiGlucoseText("))
        val call = update.substring(hook).substringBefore("return true }")
        assertTrue("the status only for a reading that is not fresh",
            "if (!dataState.isFresh) tk.glucodata.SensorReadingAge.timestampStatus(this, dataState.latestTimestampMillis) else null" in call)
        assertTrue("their window recovery after our block",
            call.trimEnd().endsWith("{ applyBurnInProtection(allowDozeReattach = allowDozeReattach);"))
        assertTrue("fun applyBurnInProtection(" in source && "windowReattacher" in source)
    }
}
