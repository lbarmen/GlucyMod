package tk.glucodata.mod.pumpbt

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import tk.glucodata.R
import tk.glucodata.mod.notify.ModTopNotify

/**
 * JugglucoNGmod, pump signals (09.12): the quiet notifications of what the pump announced ([PumpNoticeRules]) on their
 * own channel [CHANNEL] - no sound, no vibration, no pop-up, seen in the shade (since build 48 at its top, among the
 * ordinary ones - [ModTopNotify]): the pump sounds by itself. One id per [PumpNoticeKind] from [ID_BASE] (1 947 060-070;
 * the others' ids: 1 947 000-003, 010-, 020, 040-045, 101-102); a newer signal of the same kind replaces the shown one.
 * The signal's time is in the text; the notification's own is when it was shown and only keeps its place. A tap opens
 * the pump window (the `mod` build), else the app. No repeats. Nothing personal goes to the link journal; the text shows
 * units left and days since the set change as the pump gave them. Never throws.
 */
internal object PumpNoticeNotifier {

    internal const val CHANNEL = ModTopNotify.NOTICES

    /** Before build 48: low importance, under everything; its choice is taken over and it goes. */
    private const val OLD_CHANNEL = "mod_pump_notices"

    internal const val ID_BASE = 1_947_060

    fun id(kind: PumpNoticeKind): Int = ID_BASE + kind.ordinal

    /** Posts [notice]; any thread, never throws. */
    fun show(context: Context, notice: PumpNotice): PumpNoticeResult = try {
        val app = context.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java)
        when {
            nm == null -> PumpNoticeResult.FAILED
            !nm.areNotificationsEnabled() -> PumpNoticeResult.NOTIFICATIONS_OFF
            !ensureChannel(app) -> PumpNoticeResult.FAILED
            ModTopNotify.off(app, CHANNEL) -> PumpNoticeResult.CHANNEL_OFF
            else -> post(app, nm, notice)
        }
    } catch (t: Throwable) {
        PumpBtLog.w("pump notice failed (${t.javaClass.simpleName})")
        PumpNoticeResult.FAILED
    }

    /** Title and text of [notice] (en, ru in values-ru). */
    internal fun texts(app: Context, notice: PumpNotice): Pair<String, String> {
        val time = if (notice.at.toLocalDate() == notice.readAt.toLocalDate()) {
            app.getString(R.string.mod_pumpbt_notice_time_today, PumpNoticeRules.clockText(notice.at))
        } else {
            app.getString(R.string.mod_pumpbt_notice_time_day, PumpNoticeRules.dayText(notice.at), PumpNoticeRules.clockText(notice.at))
        }
        val at = app.getString(R.string.mod_pumpbt_notice_at, time)
        fun titled(title: Int) = app.getString(title) to at
        return when (notice.kind) {
            PumpNoticeKind.LOW_RESERVOIR -> app.getString(R.string.mod_pumpbt_notice_low_title) to (
                notice.units?.let {
                    val locale = app.resources.configuration.locales[0]
                    app.getString(R.string.mod_pumpbt_notice_low_text, PumpNoticeRules.unitsText(it, locale), time)
                } ?: at
                )
            PumpNoticeKind.SET_CHANGE -> app.getString(R.string.mod_pumpbt_notice_set_title) to (
                notice.days?.let { app.resources.getQuantityString(R.plurals.mod_pumpbt_notice_set_text, it, it, time) } ?: at
                )
            PumpNoticeKind.PERSONAL_REMINDER -> titled(R.string.mod_pumpbt_notice_personal_title)
            PumpNoticeKind.CHECK_BG -> titled(R.string.mod_pumpbt_notice_check_bg_title)
            PumpNoticeKind.NO_DELIVERY -> titled(R.string.mod_pumpbt_notice_no_delivery_title)
            PumpNoticeKind.PUMP_ERROR -> titled(R.string.mod_pumpbt_notice_pump_error_title)
            PumpNoticeKind.BATTERY_FAILED -> titled(R.string.mod_pumpbt_notice_battery_title)
            PumpNoticeKind.BOLUS_STOPPED -> titled(R.string.mod_pumpbt_notice_bolus_stopped_title)
            PumpNoticeKind.MAX_FILL -> titled(R.string.mod_pumpbt_notice_max_fill_title)
            PumpNoticeKind.IOB_CLEARED -> titled(R.string.mod_pumpbt_notice_iob_cleared_title)
            PumpNoticeKind.OTHER -> app.getString(R.string.mod_pumpbt_notice_other_title) to
                app.getString(R.string.mod_pumpbt_notice_other_text, time, PumpNoticeRules.codeText(notice.type))
        }
    }

    private fun post(app: Context, nm: NotificationManager, notice: PumpNotice): PumpNoticeResult {
        val id = id(notice.kind)
        val (title, text) = texts(app, notice)
        val tap = tapIntent(app)?.let {
            PendingIntent.getActivity(app, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val n = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.novalue)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(true)
            .setAutoCancel(true)
            .apply { if (tap != null) setContentIntent(tap) }
            .let {
                // the text names the day only of a signal read on a later one; still hanging tomorrow, the header does
                ModTopNotify.onTop(app, it, CHANNEL, id, nextWhen(System.currentTimeMillis()), sinceMs = null,
                    atMs = notice.whenMs.takeIf { notice.at.toLocalDate() == notice.readAt.toLocalDate() })
            }
            .build()
        return try {
            nm.notify(id, n)
            PumpNoticeResult.SHOWN
        } catch (e: SecurityException) {
            PumpBtLog.w("pump notice refused (${e.javaClass.simpleName})")
            PumpNoticeResult.FAILED
        }
    }

    /**
     * The signals of one cycle are posted oldest first, within a moment: each gets a later time than the one before, so
     * that the newest stands above. More than a second ahead of the clock - the clock went back, not the same cycle.
     */
    @Synchronized
    private fun nextWhen(nowMs: Long): Long {
        lastWhenMs = if (nowMs <= lastWhenMs && lastWhenMs - nowMs < 1_000L) lastWhenMs + 1L else nowMs
        return lastWhenMs
    }

    private var lastWhenMs = 0L

    /** Creates [CHANNEL] (silent, at the top - [ModTopNotify]) in place of the old one. false - could not be made. */
    internal fun ensureChannel(context: Context): Boolean {
        val app = context.applicationContext
        return ModTopNotify.ensureChannel(
            app, CHANNEL, app.getString(R.string.mod_pumpbt_notice_channel_name),
            app.getString(R.string.mod_pumpbt_notice_channel_description),
            silentByDefault = true, oldId = OLD_CHANNEL, deleteOld = true,
        )
    }

    /** The pump window when this build has it (the `mod` manifest), else the app's main window. */
    private fun tapIntent(app: Context): Intent? =
        PumpBtActivity.intentIfDeclared(app)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?: app.packageManager.getLaunchIntentForPackage(app.packageName)
}
