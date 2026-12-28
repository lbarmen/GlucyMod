package tk.glucodata.mod.watch

import android.content.Context
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import tk.glucodata.mod.watch.alarm.PhoneAlarm
import tk.glucodata.mod.watch.alarm.PhoneLead

/**
 * JugglucoNGmod, watch block: our Data Layer messages on the watch (filter `/mod/` in
 * Common/src/wearMod/AndroidManifest.xml; upstream's MessageReceiver never sees these paths). Runs on a background
 * thread. A path we do not know yet is ignored: later parts add theirs here.
 *
 * `/mod/tick` (part 2): the phone battery goes to [PhoneBatteryStore] with the watch's time of receipt, the pump's
 * active insulin to [PumpIobStore] (watch face, 20.11; a tick without it removes the kept one; neither from a tick
 * older than one already taken, [TickOrder]; one write of our preferences file since build 31), and the tick - not one sent for the active insulin alone -
 * wakes the heart rate and steps hand-over ([HealthTick], filled by part 4) and the history hole check
 * ([HistoryGapFill]); with heart rate and steps collection off (build 31, [tk.glucodata.mod.health.HealthCollect]) the
 * hand-over does nothing. Each tick claims upstream's two slots again ([NoOngoingActivity], [NoComplicationRefresh]).
 *
 * `/mod/forecast` (build 32): the phone's forecast line and active insulin with every reading, kept in memory
 * ([PhoneForecastStore], [PumpIobStore.putFromForecast]) - no write of the file, no hand-over, no hole check, no claims.
 *
 * The phone's alert settings come by upstream's own path since build 52 (`/alertconfig`, their MessageReceiver); the
 * `/mod/alerts` of an older phone app of ours is not read any more. Here only what theirs does not bring
 * (`/mod/alert-extras`), and with every tick a look that the watch's own alarms stay vibration only ([WatchAlertGuard]).
 *
 * `/mod/alarm` (build 43): the phone's alarm begins or is over, or "no alarm" in answer to our question
 * ([PhoneAlarm]); the mark "the phone decides about the alarms" in a tick and a forecast goes to [PhoneLead].
 */
class ModWearListener : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        // build 32: this watch app takes the phone's forecast (once a process; the face declares it as well)
        PhoneForecastStore.announce(applicationContext)
        PhoneAlarm.announce(applicationContext)
        try {
            if (messageEvent.path == AlarmRelayMessages.PATH_ALARM) {
                PhoneAlarm.onMessage(applicationContext, messageEvent.data, messageEvent.sourceNodeId)
                return
            }
            handle(applicationContext, messageEvent.path, messageEvent.data)
        } catch (t: Throwable) {
            ModWatchLog.w("watch listener failed: ${t.javaClass.simpleName}")
        }
    }

    companion object {
        /** One message received at [nowMs] (watch time); returns true when the path was ours and its message valid. */
        fun handle(context: Context, path: String?, data: ByteArray?, nowMs: Long = System.currentTimeMillis()): Boolean {
            when (path) {
                ModWatchMessages.PATH_TICK -> {
                    val tick = ModWatchMessages.decodeTick(data)
                    if (tick == null) {
                        ModWatchLog.w("watch listener: bad $path message")
                        return false
                    }
                    // critic 9, L3: a tick older than one already taken (two sending threads on the phone) leaves
                    // the battery and the active insulin as they are. Build 31: the order, the battery and the active
                    // insulin go into our preferences file as one write. Build 32 (critic 31, item 5): the whole
                    // write is guarded - a failure there no longer skips the hand-over, the hole check and the claims
                    var iobChange: PumpIobStore.Change? = null
                    try {
                        val edit = PhoneBatteryStore.prefs(context).edit()
                        val inOrder = try {
                            TickOrder.accept(context, tick.sentAtMs, edit)
                        } catch (_: Throwable) {
                            true
                        }
                        if (inOrder) {
                            PhoneBatteryStore.put(edit, tick, nowMs)
                            // the pump's active insulin for the face; a tick without it removes the kept one
                            try {
                                iobChange = PumpIobStore.put(context, edit, tick, nowMs)
                            } catch (t: Throwable) {
                                ModWatchLog.w("pump iob not kept: ${t.javaClass.simpleName}")
                            }
                        } else {
                            ModWatchLog.i("watch listener: tick out of order")
                        }
                        PhoneLead.onSign(tick.leads, nowMs, edit)
                        edit.apply()
                    } catch (t: Throwable) {
                        iobChange = null
                        ModWatchLog.w("tick not kept: ${t.javaClass.simpleName}")
                    }
                    // after the write: the face reads the new number at once
                    PumpIobStore.announce(iobChange)
                    // critic 9, M1: the active insulin's own tick does not start the hand-over and the hole check
                    val cycle = tick.reason != ModWatchMessages.REASON_IOB
                    if (cycle) HealthTick.onTick(context, nowMs)
                    if (cycle) HistoryGapFill.onTick(context, nowMs)
                    NoOngoingActivity.claim()
                    NoComplicationRefresh.claim()
                    WatchAlertGuard.guard(context)
                    return true
                }
                ModWatchMessages.PATH_FORECAST -> {
                    val forecast = ModWatchMessages.decodeForecast(data)
                    if (forecast == null) {
                        ModWatchLog.w("watch listener: bad $path message")
                        return false
                    }
                    PhoneLead.onSign(forecast.leads, nowMs, null)
                    // build 32: in memory only - no file write, no hand-over, no hole check, no claims (the 5-minute
                    // tick does those); the active insulin rides along, the face is woken once by the forecast
                    // (the listener's one thread: the order checked, the active insulin kept, then the forecast
                    // kept - which wakes the face with both in place)
                    if (!PhoneForecastStore.inOrder(forecast)) {
                        ModWatchLog.i("watch listener: forecast out of order")
                        return true
                    }
                    var iobChange: PumpIobStore.Change? = null
                    try {
                        iobChange = PumpIobStore.putFromForecast(context, forecast.iob, nowMs)
                    } catch (t: Throwable) {
                        ModWatchLog.w("pump iob not kept: ${t.javaClass.simpleName}")
                    }
                    PhoneForecastStore.put(forecast, nowMs)
                    PumpIobStore.log(iobChange)
                    ModWatchLog.i("forecast ${forecast.state}: received n=${forecast.points.size} lane=${forecast.lane}" +
                        " iob=${if (forecast.iob != null) 1 else 0}")
                    return true
                }
                ModWatchMessages.PATH_ALERT_EXTRAS -> {
                    val extras = ModWatchMessages.decodeAlertExtras(data)
                    if (extras == null) {
                        ModWatchLog.w("watch listener: bad $path message")
                        return false
                    }
                    WatchAlertGuard.take(context, extras)
                    return true
                }
                ModWatchMessages.PATH_SNOOZE_DONE -> {
                    val done = ModWatchMessages.decodeSnoozeDone(data)
                    if (done == null) {
                        ModWatchLog.w("watch listener: bad $path message")
                        return false
                    }
                    SnoozeButton.onPhoneAnswer(context, done)
                    return true
                }
                else -> return false
            }
        }
    }
}
