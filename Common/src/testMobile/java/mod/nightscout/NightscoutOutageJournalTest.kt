package mod.nightscout

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mod.carelink.CareLinkJournalTestApp
import mod.carelink.CareLinkJournalTestEnv
import mod.carelink.CareLinkJournalTestEnv.dao
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock
import tk.glucodata.Natives
import tk.glucodata.data.journal.JournalEntryEntity
import tk.glucodata.data.journal.JournalEntryInput
import tk.glucodata.data.journal.JournalEntrySource
import tk.glucodata.data.journal.JournalEntryType
import tk.glucodata.data.journal.JournalPendingDeleteEntity
import tk.glucodata.data.journal.JournalRepository
import tk.glucodata.data.journal.JournalTreatmentUploader
import tk.glucodata.mod.nightscout.ModTreatmentRepair
import tk.glucodata.mod.nightscout.ModTreatmentRetry
import tk.glucodata.mod.nightscout.TreatmentRetryRules

/** Upstream's settings for the uploader: API v3, sending on, the address of the test's server. */
@Implements(value = Natives::class, callThroughByDefault = false)
class NightscoutTestNatives {
    companion object {
        @Volatile
        var url = ""

        @JvmStatic
        @Implementation
        fun __staticInitializer__() {
        }

        @JvmStatic
        @Implementation
        fun getnightuploadurl(): String = url

        @JvmStatic
        @Implementation
        fun getnightuploadsecret(): String = "made-up"

        @JvmStatic
        @Implementation
        fun getpostTreatments(): Boolean = true
    }
}

/**
 * JugglucoNGmod, Nightscout: upstream's real journal and uploader against a small server that goes away and comes back.
 * Made-up doses only. What the native loop does with `ModTreatmentRetry.due()` and a refused PATCH (the JVM's
 * HttpURLConnection has none) are checked on the emulator, tools/scenarios (the owner's private folder).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CareLinkJournalTestApp::class, shadows = [NightscoutTestNatives::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class NightscoutOutageJournalTest {

    private val min = 60_000L
    private val now = System.currentTimeMillis()
    private val received = CopyOnWriteArrayList<JSONObject>()
    private val deleted = CopyOnWriteArrayList<String>()
    private var server: HttpServer? = null

    @Before
    fun setUp() {
        CareLinkJournalTestEnv.setUp { now }
        ModTreatmentRetry.rules = TreatmentRetryRules()
        NightscoutTestNatives.url = "http://127.0.0.1:9" // nobody answers here
    }

    @After
    fun tearDown() {
        server?.stop(0)
        ModTreatmentRetry.rules = TreatmentRetryRules()
        CareLinkJournalTestEnv.tearDown()
    }

    private fun startServer() {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val path = exchange.requestURI.path
            val answer = when {
                path.startsWith("/api/v2/authorization/request/") ->
                    200 to """{"token":"made.up.token","exp":${now / 1000 + 86_400},"permissionGroups":[["*"]]}"""
                exchange.requestMethod == "POST" && path == "/api/v3/treatments" -> {
                    received.add(JSONObject(body))
                    201 to """{"status":201}"""
                }
                exchange.requestMethod == "DELETE" -> {
                    deleted.add(path.substringAfterLast('/'))
                    200 to """{"status":200}"""
                }
                else -> 404 to """{"status":404}"""
            }
            val bytes = answer.second.toByteArray()
            exchange.sendResponseHeaders(answer.first, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        s.start()
        server = s
        NightscoutTestNatives.url = "http://127.0.0.1:${s.address.port}"
    }

    private fun add(key: String, type: JournalEntryType, amount: Float, minutesAgo: Long, duration: Int? = null): Long =
        runBlocking {
            JournalRepository().upsertEntry(
                JournalEntryInput(
                    timestamp = now - minutesAgo * min, type = type, title = "made-up", amount = amount,
                    durationMinutes = duration, source = JournalEntrySource.HEALTH_CONNECT, sourceRecordId = key,
                )
            )
        }

    private fun row(id: Long): JournalEntryEntity = CareLinkJournalTestEnv.rows().single { it.id == id }

    @Test
    fun dosesOfAnOutageGoTogetherAsSoonAsTheServerIsBack() {
        add("carelink:test:basal", JournalEntryType.TEMP_BASAL, 0.8f, 50, 30)
        add("carelink:test:insulin", JournalEntryType.INSULIN, 2f, 40)
        add("carelink:test:carbs", JournalEntryType.CARBS, 45f, 39)
        ModTreatmentRetry.glucoseAnswered(-1)
        repeat(6) { assertFalse(JournalTreatmentUploader.uploadAll(true)) }
        assertTrue(CareLinkJournalTestEnv.rows().all { it.nsUploadedAt == null })

        startServer()
        // Robolectric's clock stands still: without this the return falls into the very millisecond of the last failure
        ShadowSystemClock.advanceBy(Duration.ofMillis(min))
        ModTreatmentRetry.glucoseAnswered(201)
        assertTrue("upstream's hold ends with the first reading that got through", ModTreatmentRetry.due())
        assertTrue("and no entry is held for the outage", JournalTreatmentUploader.uploadAll(true))
        assertEquals(listOf("Temp Basal", "Correction Bolus", "Meal Bolus"), received.map { it.getString("eventType") })
        assertTrue(CareLinkJournalTestEnv.rows().all { it.nsUploadedAt != null && it.nsRemoteId != null })
    }

    @Test
    fun anOutageDoesNotUseUpADeletion() = runBlocking {
        dao.enqueuePendingNightscoutDelete(JournalPendingDeleteEntity(entryId = 77L, nsRemoteId = "jng-j-4d-1", deletedAt = now))
        // one refusal short of upstream's limit, left by an older version
        val before = JournalTreatmentUploader.MAX_DELETE_ATTEMPTS - 1
        dao.recordFailedNightscoutDelete(77L, before, now)
        repeat(3) { JournalTreatmentUploader.uploadAll(true) }
        assertEquals(before, dao.getPendingNightscoutDeletes().single().attempts)

        startServer()
        assertTrue(JournalTreatmentUploader.uploadAll(true))
        assertTrue(dao.getPendingNightscoutDeletes().isEmpty())
    }

    @Test
    fun aChangedEntryWhoseDocumentIsGoneIsCreatedAnew() = runBlocking {
        val id = add("carelink:test:basal", JournalEntryType.TEMP_BASAL, 0.8f, 50, 30)
        val name = JournalTreatmentUploader.datedIdentifier(id, row(id).timestamp)
        dao.markEntryUploadedToNightscout(id, name, 1L) // sent once, changed since
        assertEquals(JournalTreatmentUploader.TreatmentWrite.UPDATE, JournalTreatmentUploader.treatmentWrite(row(id).nsRemoteId, name))

        assertFalse(ModTreatmentRepair.holdAfterFailure(row(id), name, useV3 = true, code = 404))
        assertEquals("a deletion must still find it", name, row(id).nsRemoteId)
        assertTrue(ModTreatmentRetry.due())

        startServer()
        assertTrue(JournalTreatmentUploader.uploadAll(true))
        assertEquals(name, received.single().getString("identifier"))
        assertEquals(name, row(id).nsRemoteId)
        assertEquals("changed in place again from now on", name, ModTreatmentRepair.remoteIdOnServer(row(id)))
    }

    @Test
    fun aCopySaidToBeGoneIsStillDeletedWhenTheTimeIsMovedOrTheEntryRemoved() = runBlocking {
        val id = add("carelink:test:insulin", JournalEntryType.INSULIN, 2f, 50)
        val name = JournalTreatmentUploader.datedIdentifier(id, row(id).timestamp)
        dao.markEntryUploadedToNightscout(id, name, 1L)
        // a proxy's 404: the copy is there all the time
        assertFalse(ModTreatmentRepair.holdAfterFailure(row(id), name, useV3 = true, code = 404))

        JournalRepository().upsertEntry(
            JournalEntryInput(
                id = id, timestamp = now - 45 * min, type = JournalEntryType.INSULIN, title = "made-up", amount = 2f,
                source = JournalEntrySource.HEALTH_CONNECT, sourceRecordId = "carelink:test:insulin",
            )
        )
        startServer()
        assertTrue(JournalTreatmentUploader.uploadAll(true))
        val moved = JournalTreatmentUploader.datedIdentifier(id, now - 45 * min)
        assertEquals(moved, received.single().getString("identifier"))
        assertEquals("the old copy goes, or the dose is there twice", listOf(name), deleted.toList())

        assertFalse(ModTreatmentRepair.holdAfterFailure(row(id), moved, useV3 = true, code = 404))
        JournalRepository().deleteEntry(id)
        assertTrue(JournalTreatmentUploader.uploadAll(true))
        assertEquals(listOf(name, moved), deleted.toList())
    }
}
