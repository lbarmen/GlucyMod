package tk.glucodata.mod.snooze

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import tk.glucodata.Log
import tk.glucodata.R

/**
 * JugglucoNGmod, alert pause: our notifications (channel `mod_snooze`, quiet). While a pause lasts - "Alerts paused:
 * lows until 14:30" with "Turn on" (takes off everything the pause put on); its end - "Pause over, alerts on again",
 * gone by itself after 10 minutes. A tap opens the pause window. Android 14 lets the person swipe even an ongoing
 * notification away; we do not post it back (the settings row still shows the pause, the next check posts it again).
 */
object ModSnoozeNotifier {

    const val CHANNEL = "mod_snooze"
    internal const val ID_ONGOING = 1_947_301
    internal const val ID_ENDED = 1_947_302
    private const val RC_RESUME = 1_947_303
    private const val RC_OPEN = 1_947_304
    private const val ENDED_TIMEOUT_MS = 10 * 60_000L

    fun showOngoing(context: Context, record: PauseRecord, nowMs: Long) {
        val app = context.applicationContext
        val text = ModSnoozeTexts.rowSubtitle(app, record, nowMs)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val resume = PendingIntent.getBroadcast(
            app, RC_RESUME,
            Intent(app, ModSnoozeReceiver::class.java).setAction(ModSnooze.ACTION_RESUME), flags,
        )
        cancel(app, ID_ENDED)
        post(app, ID_ONGOING) {
            setContentTitle(app.getString(R.string.mod_snooze_note_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .addAction(0, app.getString(R.string.mod_snooze_turn_on), resume)
        }
    }

    fun showEnded(context: Context) {
        val app = context.applicationContext
        val text = app.getString(R.string.mod_snooze_ended_text)
        post(app, ID_ENDED) {
            setContentTitle(app.getString(R.string.mod_snooze_ended_title))
                .setContentText(text)
                .setAutoCancel(true)
                .setTimeoutAfter(ENDED_TIMEOUT_MS)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
        }
    }

    fun cancelOngoing(context: Context) = cancel(context.applicationContext, ID_ONGOING)

    private fun cancel(app: Context, id: Int) {
        try {
            app.getSystemService(NotificationManager::class.java)?.cancel(id)
        } catch (_: Throwable) {
        }
    }

    private fun post(app: Context, id: Int, fill: NotificationCompat.Builder.() -> NotificationCompat.Builder) {
        try {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            if (!nm.areNotificationsEnabled()) return
            ensureChannel(app, nm)
            val open = (ModSnoozeActivity.intentIfDeclared(app)
                ?: app.packageManager.getLaunchIntentForPackage(app.packageName))
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val b = NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.novalue)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setSilent(true)
            if (open != null) {
                b.setContentIntent(PendingIntent.getActivity(app, RC_OPEN, open,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            nm.notify(id, b.fill().build())
        } catch (t: Throwable) {
            Log.stack("ModSnooze", "notification", t)
        }
    }

    private fun ensureChannel(app: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, app.getString(R.string.mod_snooze_channel_name), NotificationManager.IMPORTANCE_LOW)
                .apply { description = app.getString(R.string.mod_snooze_channel_description) },
        )
    }
}
