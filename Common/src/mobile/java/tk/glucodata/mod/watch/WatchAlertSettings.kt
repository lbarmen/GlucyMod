package tk.glucodata.mod.watch

import android.content.Context
import android.content.SharedPreferences
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import tk.glucodata.MessageSender
import tk.glucodata.WearAlertConfigSync
import tk.glucodata.WearMessagePath

/**
 * JugglucoNGmod, watch block (parts 7b, 7d; upstream's own packet since build 52): the phone's alert settings reach our
 * watch app for certain. The watch raises its own alerts by them when the phone is not there to lead.
 *
 * What goes and how the watch keeps it is upstream's: the packet of their 1.3.4 ([WearAlertConfigSync], path
 * `/alertconfig`), written on the watch by their own code. When it goes is ours, on top of their sends: they send an
 * edit once, never learn whether it arrived and repeat only when the watch asks - after a reconnection, when its app is
 * opened, when no reading came for 5 minutes. An edit lost on the way between two that stay connected would leave the
 * watch at the old threshold for hours. So the packet goes
 * - with a tick ([WatchTicker.send] hands over the watches the tick reached) when it differs from what that watch last
 *   got from us, when it got nothing yet in this process or was out of reach since (a new or returning watch), and
 *   once an [RESEND_MS] for safety ([AlertSendMemory]);
 * - always [CHANGE_DELAY_MS] after the last change in upstream's alert file that may touch it ([triggersSend]), so a
 *   slider drag goes once and lands behind their own sends of its steps.
 *
 * Three values are put as our watch takes them ([packet]); what their packet does not bring goes right behind it in a
 * small message of ours ([extras]). Nothing goes while the user has the watch companion switched off (as upstream's own
 * sender). The log has counts only.
 */
object WatchAlertSettings {

    /**
     * After the last change of a sent setting, the settings go to the watch this much later. Not sooner: a watch app of ours
     * before build 52 writes the settings of our old packet again 2, 4 and 6 s after an on/off change - old levels, since
     * that packet does not come any more; ours must land behind them.
     */
    const val CHANGE_DELAY_MS = 10_000L

    /** Unchanged settings go to a watch again after this long. */
    const val RESEND_MS = 60 * 60_000L

    /** Upstream's alert file (AlertRepository.PREFS_NAME, private there). */
    const val ALERT_PREFS = "tk.glucodata.alerts"

    /** The settings common to all alerts that their packet carries too (keys of AlertRepository, private there). */
    val COMMON_KEYS = setOf("same_direction_suppression_min", "acknowledged_high_coverage", "notification_dismiss_action")

    private const val WAIT_SECONDS = 10L

    private val memory = AlertSendMemory()

    /** One send at a time, from reading the settings to the last watch: a later one never carries older settings. */
    private val sending = Any()

    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ModWatchAlerts").apply { isDaemon = true }
    }

    @Volatile
    private var pending: ScheduledFuture<*>? = null

    /** Kept here: SharedPreferences holds its listeners weakly. */
    @Volatile
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /**
     * Upstream's packet with the settings of [snapshot] (the phone's now), three of them as our watch takes them:
     * - no alert sounds there, it vibrates (the owner's rule; the watch holds to it by itself too, `WatchAlertGuard`) - so
     *   ours never writes a "sound on" that the watch would have to turn back;
     * - a repeat "constantly", 0 minutes on the phone, goes as every minute: their reader takes 0 for "not sent" and
     *   would put its default, 5 minutes. The 0 itself comes with the [extras].
     * `null` when no alert could be read.
     */
    internal fun packet(snapshot: WearAlertConfigSync.Snapshot): ByteArray? {
        if (snapshot.configs.isEmpty()) return null
        val configs = snapshot.configs.map {
            it.copy(
                soundEnabled = false,
                vibrationEnabled = true,
                retryIntervalMinutes = it.retryIntervalMinutes.coerceAtLeast(1),
            )
        }
        return WearAlertConfigSync.encode(snapshot.copy(configs = configs))
    }

    /** What their packet does not bring of the alerts in [snapshot], for [ModWatchMessages.PATH_ALERT_EXTRAS]. */
    internal fun extras(snapshot: WearAlertConfigSync.Snapshot): ByteArray = ModWatchMessages.encodeAlertExtras(
        snapshot.configs.associate { it.type.id to ModWatchMessages.AlertExtra(it.hapticProfile.name, it.retryIntervalMinutes) },
    )

    /**
     * Sends the current settings with [client] to those of [nodeIds] that are due ([force]: all of them); [nodeIds]
     * are all the watches reachable now - one missing is forgotten. [label] names the occasion in the log. Blocks up
     * to a few seconds per watch (a worker thread). Returns how many watches got it; never throws.
     */
    fun sendTo(client: MessageClient, nodeIds: Collection<String>, label: String, force: Boolean = false): Int {
        return try {
            memory.keepOnly(nodeIds)
            if (nodeIds.isEmpty()) return 0
            synchronized(sending) {
                val now = System.currentTimeMillis()
                val snapshot = WearAlertConfigSync.currentSnapshot()
                val packet = packet(snapshot)
                if (packet == null) {
                    ModWatchLog.w("alerts $label: nothing to send")
                    return 0
                }
                val extras = extras(snapshot)
                val all = packet + extras
                val due = nodeIds.filter { force || memory.due(it, all, now) }
                if (due.isEmpty()) return 0
                var sent = 0
                for (id in due) {
                    try {
                        // the levels first: they must not wait for the extras (the watch takes the two in any order)
                        Tasks.await(client.sendMessage(id, WearMessagePath.ALERT_CONFIG.wire, packet), WAIT_SECONDS, TimeUnit.SECONDS)
                        Tasks.await(client.sendMessage(id, ModWatchMessages.PATH_ALERT_EXTRAS, extras), WAIT_SECONDS, TimeUnit.SECONDS)
                        memory.sent(id, all, now)
                        sent++
                    } catch (t: Throwable) {
                        memory.failed(id)
                        ModWatchLog.w("alerts $label: node failed: ${t.javaClass.simpleName}")
                    }
                }
                ModWatchLog.i("alerts $label: ${all.size} bytes to $sent of ${due.size}")
                sent
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alerts $label failed: ${t.javaClass.simpleName}")
            0
        }
    }

    /** Looks up our reachable watches and sends them all the settings; blocks (our thread). Never throws. */
    fun sendNow(context: Context, label: String) {
        try {
            if (!MessageSender.outgoingAllowed()) {
                memory.forget()
                ModWatchLog.i("alerts $label: watch companion off")
                return
            }
            val nodes = Tasks.await(
                Wearable.getCapabilityClient(context)
                    .getCapability(ModWatchMessages.CAPABILITY_WATCH, CapabilityClient.FILTER_REACHABLE),
                WAIT_SECONDS, TimeUnit.SECONDS,
            ).nodes
            if (nodes.isEmpty()) {
                memory.forget()
                ModWatchLog.i("alerts $label: no watch")
                return
            }
            sendTo(Wearable.getMessageClient(context), nodes.map { it.id }, label, force = true)
        } catch (t: Throwable) {
            ModWatchLog.w("alerts $label failed: ${t.javaClass.simpleName}")
        }
    }

    /** Our watch app appeared again: the next tick sends it the settings whatever was sent before. */
    fun forget() = memory.forget()

    /**
     * A change of [key] in upstream's alert file may change the packet: a setting of one alert, one common to all, or
     * the whole file (`null`). Not the keys of a pause of the alarms in the same file (`quiet_window_...`): a pause
     * writes some of them with every reading.
     */
    internal fun triggersSend(key: String?): Boolean = key == null || key.startsWith("alert_") || key in COMMON_KEYS

    /** A sent setting changed: [sendNow] once, [CHANGE_DELAY_MS] after the last such call. Returns at once. */
    fun onChanged(context: Context) {
        val app = context.applicationContext ?: context
        try {
            synchronized(this) {
                pending?.cancel(false)
                pending = executor.schedule({ sendNow(app, "change") }, CHANGE_DELAY_MS, TimeUnit.MILLISECONDS)
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alerts change not queued: ${t.javaClass.simpleName}")
        }
    }

    /**
     * Watches upstream's alert preferences for the life of the process (from [ModWatchStarter]; the file is opened on
     * our thread, not the main one). Returns at once.
     */
    fun watchChanges(context: Context) {
        val app = context.applicationContext ?: context
        try {
            executor.execute {
                try {
                    if (listener != null) return@execute
                    val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                        if (triggersSend(key)) onChanged(app)
                    }
                    listener = l
                    app.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
                        .registerOnSharedPreferenceChangeListener(l)
                } catch (t: Throwable) {
                    ModWatchLog.w("alerts listener not registered: ${t.javaClass.simpleName}")
                }
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alerts listener not queued: ${t.javaClass.simpleName}")
        }
    }
}

/**
 * What [WatchAlertSettings] last sent to each watch in this process and the rule for a tick's send, apart from the
 * Data Layer (tests drive it directly). Safe from several threads; a race costs at most one extra message.
 */
class AlertSendMemory {

    private class Sent(val settings: ByteArray, val atMs: Long)

    private val byNode = ConcurrentHashMap<String, Sent>()

    /**
     * [node] is due [settings] (as they go, encoded) at [nowMs]: it got nothing yet (or was forgotten), got others, or
     * got these [WatchAlertSettings.RESEND_MS] ago or longer (a clock set back counts as long ago).
     */
    fun due(node: String, settings: ByteArray, nowMs: Long): Boolean {
        val last = byNode[node] ?: return true
        return !last.settings.contentEquals(settings) || nowMs - last.atMs !in 0 until WatchAlertSettings.RESEND_MS
    }

    fun sent(node: String, settings: ByteArray, nowMs: Long) {
        byNode[node] = Sent(settings, nowMs)
    }

    fun failed(node: String) {
        byNode.remove(node)
    }

    /** Forgets every watch not in [reachable]: when it is back, it is due. */
    fun keepOnly(reachable: Collection<String>) {
        byNode.keys.retainAll(reachable.toSet())
    }

    fun forget() {
        byNode.clear()
    }
}
