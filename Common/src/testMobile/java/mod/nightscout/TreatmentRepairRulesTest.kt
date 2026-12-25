package mod.nightscout

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tk.glucodata.data.journal.JournalEntryEntity
import tk.glucodata.mod.nightscout.ModTreatmentRepair
import tk.glucodata.mod.nightscout.ModTreatmentRetry
import tk.glucodata.mod.nightscout.TreatmentRetryRules

/** JugglucoNGmod, Nightscout: an entry whose document is gone from the server is created again. No database here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TreatmentRepairRulesTest {

    @Before
    @After
    fun freshRules() {
        ModTreatmentRetry.rules = TreatmentRetryRules()
    }

    private fun entry(id: Long, remoteId: String?, uploadedAt: Long?) = JournalEntryEntity(
        id = id, timestamp = 1_000L, sensorSerial = null, entryType = "TEMP_BASAL", title = "made-up", note = null,
        amount = 0.8f, glucoseValueMgDl = null, durationMinutes = 30, intensity = null, insulinPresetId = null,
        source = "HEALTH_CONNECT", sourceRecordId = "made-up", createdAt = 1L, updatedAt = 9L,
        nsUploadedAt = uploadedAt, nsRemoteId = remoteId,
    )

    @Test
    fun onlyTheRefusedChangeOfThatVeryDocumentIsRepaired() {
        assertTrue(ModTreatmentRepair.isGone(true, "jng-j-1-a", "jng-j-1-a", 404))
        assertTrue(ModTreatmentRepair.isGone(true, "jng-j-1-a", "jng-j-1-a", 410))
        assertFalse("another refusal", ModTreatmentRepair.isGone(true, "jng-j-1-a", "jng-j-1-a", 403))
        assertFalse("its time was moved: a new document", ModTreatmentRepair.isGone(true, "jng-j-1-a", "jng-j-1-b", 404))
        assertFalse("never sent", ModTreatmentRepair.isGone(true, null, "jng-j-1-a", 404))
        assertFalse("API v1 has no change in place", ModTreatmentRepair.isGone(false, "jng-j-1", "jng-j-1", 404))
    }

    @Test
    fun aGoneDocumentIsCreatedOnceAndThenChangedInPlace() {
        val sent = entry(101L, "jng-j-65-3e8", 5L)
        assertEquals("jng-j-65-3e8", ModTreatmentRepair.remoteIdOnServer(sent))
        assertFalse(ModTreatmentRepair.holdAfterFailure(sent, "jng-j-65-3e8", useV3 = true, code = 404))
        assertTrue("the next pass goes at once", ModTreatmentRetry.due())
        assertNull("no copy on the server: created", ModTreatmentRepair.remoteIdOnServer(sent))
        assertNull("until the server takes it", ModTreatmentRepair.remoteIdOnServer(sent))
        val taken = entry(101L, "jng-j-65-3e8", 12L)
        assertEquals("jng-j-65-3e8", ModTreatmentRepair.remoteIdOnServer(taken))
        assertEquals("another entry is not touched", "jng-j-66-1", ModTreatmentRepair.remoteIdOnServer(entry(102L, "jng-j-66-1", 5L)))
    }

    @Test
    fun aProxysRefusalOfTheNewDocumentIsNoLoop() {
        val sent = entry(103L, "jng-j-67-3e8", 5L)
        assertFalse(ModTreatmentRepair.holdAfterFailure(sent, "jng-j-67-3e8", useV3 = true, code = 404))
        assertTrue(ModTreatmentRetry.due())
        assertTrue("upstream's hold", ModTreatmentRepair.holdAfterFailure(sent, "jng-j-67-3e8", useV3 = true, code = 404))
        assertFalse(ModTreatmentRetry.due())
        assertNull("still to be created", ModTreatmentRepair.remoteIdOnServer(sent))
    }
}
