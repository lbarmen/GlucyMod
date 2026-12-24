package tk.glucodata.mod.nightscout

import java.util.concurrent.ConcurrentHashMap
import tk.glucodata.Log
import tk.glucodata.data.journal.JournalEntryEntity

/**
 * JugglucoNGmod, Nightscout: a changed entry whose copy is gone from the server is sent anew.
 *
 * Upstream changes a sent entry in place (PATCH). Nightscout answers 404 when it has no such document - a server put
 * back from a backup, a record deleted on the site - and 410 when it is marked deleted. Upstream stops the pass at the
 * first failure and tries the same entry first the next time, so nothing after it was sent any more while glucose went
 * on; the running basal segment changes every 20 min, so one lost segment was enough. Creating the document again under
 * the same name is safe also when the answer was a proxy's: Nightscout replaces a document it does have.
 *
 * The journal keeps the remote name all the while: a deletion or a moved time in between must still find a copy that
 * was there after all, or the dose would stand in Nightscout twice. What is to be created is known here only; after a
 * restart of the app the next 404 tells it again.
 */
object ModTreatmentRepair {

    private const val TAG = "ModNsRetry"
    private const val NOT_FOUND = 404
    private const val GONE = 410

    /** The copy of an entry as it was last accepted: once it is accepted anew, this one is history. */
    private data class Copy(val remoteId: String?, val uploadedAt: Long?)

    private val gone = ConcurrentHashMap<Long, Copy>()

    /** Is this the refused change of a document the server no longer has? */
    internal fun isGone(useV3: Boolean, storedRemoteId: String?, remoteId: String, code: Int): Boolean =
        useV3 && storedRemoteId == remoteId && (code == NOT_FOUND || code == GONE)

    /** `MOD-HOOK:ns-retry-gone`: the remote name of [entry] for upstream's choice between a change and a new document. */
    fun remoteIdOnServer(entry: JournalEntryEntity): String? {
        val copy = gone[entry.id] ?: return entry.nsRemoteId
        if (copy == Copy(entry.nsRemoteId, entry.nsUploadedAt)) return null
        gone.remove(entry.id)
        return entry.nsRemoteId
    }

    /**
     * `MOD-HOOK:ns-retry-hold`: [entry] was not accepted under the name [remoteId]. True - upstream's hold of this entry
     * applies (a refusal), false - it does not (no answer, or its document is created in the next pass).
     */
    fun holdAfterFailure(entry: JournalEntryEntity, remoteId: String, useV3: Boolean, code: Int): Boolean {
        val copy = Copy(entry.nsRemoteId, entry.nsUploadedAt)
        // a second 404 is the answer to creating it: a refusal like any other
        if (isGone(useV3, entry.nsRemoteId, remoteId, code) && gone.put(entry.id, copy) != copy) {
            Log.i(TAG, "entry id=${entry.id}: its document is gone from the server ($code), sent anew")
            ModTreatmentRetry.retryNow()
            return false
        }
        return ModTreatmentRetry.writeFailed(code)
    }
}
