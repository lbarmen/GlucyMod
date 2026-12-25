package tk.glucodata.mod.watch

import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import tk.glucodata.GlucoseValueRefresh
import tk.glucodata.GlucoseValueRefreshAccess

/**
 * JugglucoNGmod, watch block (build 31, battery item 1 of 03.12.2026): no complication updates while our face is on.
 *
 * Upstream asks every complication data source of theirs and their tile to update on each reading - twice
 * (`SuperGattCallback` and `UiRefreshBus.refreshWatchFaceSurfaces`), 24 requests to the system a reading (watch log
 * 03.12: 1440 an hour). Our face has no complication slots, and the owner has none of their complications or tile in
 * use (03.12: "I don't quite understand what that tile is"). Both calls go through upstream's public one-slot registry
 * [GlucoseValueRefreshAccess] (filled once by their `Specific.registerBridges` from `Applic.onCreate`), so ours takes
 * the slot, as [NoOngoingActivity] does for the ongoing activity - no hook in their files:
 * - our face is drawn (a live, not headless [tk.glucodata.mod.watch.face.ModFaceRenderer], [faceStarted] /
 *   [faceStopped]): the complications are not asked; their tile at most once in [TILE_MIN_GAP_MS], so it stays right
 *   should it ever be added;
 * - our face is not drawn (another face chosen, or the process before the face came up): upstream's own refresh, as
 *   it was in the slot ([displaced]) - complications on another face work as before. When our face goes, theirs runs
 *   once at once, so a face chosen instead does not wait for the next reading.
 *
 * Timing as [NoOngoingActivity]: [claimAfterStart] from our process-start provider (right after `Application.onCreate`)
 * and [claim] on each phone tick and when our face starts. Upstream's two direct calls past the slot (the "no sensor
 * data" alarm, a colour change) stay as they are. Never throws.
 */
object NoComplicationRefresh : GlucoseValueRefresh {

    /**
     * Their tile is asked at most this often while our face is on: once a reading (upstream's two calls of a reading
     * come within a second). Build 32 (critic of build 31, item 3): 30 s, not 55 - a reading that came a little early
     * was skipped and the tile lagged up to two minutes.
     */
    const val TILE_MIN_GAP_MS = 30_000L

    /** Upstream's, as it was in the slot when ours took it. */
    @Volatile
    private var displaced: GlucoseValueRefresh? = null

    /** Live, not headless renderers of our face (normally 0 or 1). */
    private val faces = AtomicInteger(0)

    private val tileAt = AtomicLong(Long.MIN_VALUE)

    /** Their tile's update (`GlucoseTileService.update()`); a test puts its own. */
    @Volatile
    internal var tileUpdate: () -> Unit = { tk.glucodata.tile.GlucoseTileService.update() }

    /** Clock for the tile's gap (elapsed time; a test puts its own). */
    @Volatile
    internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    override fun updateAll() {
        try {
            if (faces.get() > 0) {
                val now = clock()
                val last = tileAt.get()
                if (tileDue(last, now) && tileAt.compareAndSet(last, now)) tileUpdate()
            } else {
                displaced?.updateAll()
            }
        } catch (_: Throwable) {
        }
    }

    /** Their 1.3.4 journal complications (insulin, carbs): passed on as [updateAll] is, none while our face is drawn. */
    override fun updateJournal() {
        try {
            if (faces.get() == 0) displaced?.updateJournal()
        } catch (_: Throwable) {
        }
    }

    /** Their tile is asked at [nowMs]: never yet ([lastMs] [Long.MIN_VALUE]) or [TILE_MIN_GAP_MS] since, or the clock went back. */
    internal fun tileDue(lastMs: Long, nowMs: Long): Boolean =
        lastMs == Long.MIN_VALUE || nowMs - lastMs !in 0 until TILE_MIN_GAP_MS

    /** Our face started drawing (not a headless preview). */
    fun faceStarted() {
        faces.incrementAndGet()
        claim()
    }

    /** That face stopped (another face chosen, the face service gone): upstream's refresh runs once now. */
    fun faceStopped() {
        if (faces.updateAndGet { if (it > 0) it - 1 else 0 } == 0) {
            try {
                displaced?.updateAll()
            } catch (_: Throwable) {
            }
        }
    }

    /** Whether our face is drawn now (for the journal and tests). */
    val faceOn: Boolean get() = faces.get() > 0

    /** Puts ours in upstream's slot unless it is there; true when it replaced another. Never throws. */
    fun claim(): Boolean = try {
        val current = GlucoseValueRefreshAccess.get()
        if (current === this) {
            false
        } else {
            val had = current != null
            if (current != null) displaced = current
            GlucoseValueRefreshAccess.register(this)
            ModWatchLog.i("complication refresh: ours (${if (had) "replaced upstream's" else "slot was empty"})")
            true
        }
    } catch (t: Throwable) {
        ModWatchLog.w("complication refresh not replaced: ${t.javaClass.simpleName}")
        false
    }

    /** [claim] on the main thread as the next message (from a provider: right after `Application.onCreate`). */
    fun claimAfterStart() {
        try {
            Handler(Looper.getMainLooper()).postAtFrontOfQueue { claim() }
        } catch (t: Throwable) {
            ModWatchLog.w("complication refresh claim not posted: ${t.javaClass.simpleName}")
        }
    }

    /** Back to nothing (tests). */
    internal fun resetForTest() {
        displaced = null
        faces.set(0)
        tileAt.set(Long.MIN_VALUE)
    }
}
