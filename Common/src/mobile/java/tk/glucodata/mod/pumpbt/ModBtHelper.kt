package tk.glucodata.mod.pumpbt

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import tk.glucodata.R
import tk.glucodata.mod.carelink.BtOffRound
import tk.glucodata.mod.carelink.CareLinkNotifier
import tk.glucodata.mod.carelink.CareLinkSettings
import tk.glucodata.mod.carelink.NotifyRepeatRules
import tk.glucodata.mod.notify.ModTopNotify
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Auto
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Kind
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Mode
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Verdict
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * JugglucoNGmod, pump pairing insurance (Bluetooth helper, step 1): the Android side - what the pump window's item
 * shows, installing and updating the helper from this APK's assets, the manual check and the update notification.
 * Only platform API (no upstream code): [PackageInstaller], [PackageManager], a bound service and a binder.
 *
 * - State: the helper inside this APK (`assets/mod_bthelper.apk`, its version read from a copy in the cache; no asset -
 *   not a `mod` build, the item is hidden), the installed helper (version, same signing certificates as this app),
 *   Bluetooth on, the last check. Kept between processes: the last check and the helper version already told by the
 *   update notification (`noBackupFilesDir/mod-pumpbt/helper.json`).
 * - Install / update: a [PackageInstaller] session with the asset, committed to our own receiver
 *   ([ModBtHelperInstallReceiver], not exported); Android shows its confirmation when it wants one. Without the
 *   permission to install apps the system setting for this app opens. Never on its own: only by the person's tap.
 * - Check: binds the helper, asks RESTART, follows [BluetoothAdapter.ACTION_STATE_CHANGED] itself (off after, on after
 *   - ms from the request), reads whether the pump is still bonded and the helper's STATUS; one to three journal lines
 *   `helper: ...`; unbinds after the result or after [ModBtHelperRules.CHECK_TIMEOUT_MS]. The delayed check runs 60 s
 *   later under this app's partial wake lock.
 * - Update notice: at the process start ([ModPumpStarter]) and after an app update ([PumpBtUpdateReceiver]): an
 *   installed helper of ours older than the one inside - one ordinary notification per new version.
 *
 * Step 2 (decision of the owner 06.12):
 * - Automatic restart: the link ([tk.glucodata.mod.pumpbt.ble.PumpLink]) calls [autoRestart] when the paired pump is
 *   still held [ModBtHelperRules.AUTO_RESTART_MS] after its connection; the same cycle as "Check now", without a
 *   screen. Every held connection gets its restart (the owner's decision 13.12: no count stops them); only a fault in
 *   the code is kept from looping by [ModBtHelperRules.AutoGuard] (not more often than
 *   [ModBtHelperRules.AUTO_MIN_GAP_MS]). Many restarts in a short time ([ModBtHelperRules.frequentDue]) bring a silent
 *   notice on its own channel ([FREQUENT_CHANNEL]): why headphones and the watch drop for a moment. The hot path
 *   (critic of step 2) decides on its own thread ([fast]) from the state read before - no [load], no APK hashes - and
 *   the helper is bound in advance from [ModBtHelperRules.PREBIND_AT_MS] after the pump's connection ([pumpWindowOpen]).
 * - Another app's server in front of ours ([frontJudged], from the link's own judgement): still there at the first
 *   re-check - a restart, [ModBtHelperRules.HELPER_TRIES] per case and then once an hour while it lasts (build 48); the
 *   next judgement is written. The count is in the state file; [PumpFrontCall] asks it ([frontHelper]) and calls the
 *   person when the restarts did not help, whose "Restart Bluetooth" comes back here ([restartAsked]).
 * - "Did not work" notice (once an hour), the "frequent restarts" notice, the daily "helper on line" check
 *   ([dailyCheck], STATUS only, from the watchdog's alarm), the switch "Restart Bluetooth automatically" and the
 *   helper's battery state. A notice's tap opens the pump window at the page "Pairing insurance" ([openInsurance]).
 */
internal object ModBtHelper {

    data class LastCheck(
        val atMs: Long,
        val verdict: Verdict,
        val offAfterMs: Long?,
        val onAfterMs: Long?,
        val delayed: Boolean,
        /** The helper's STATUS was of a newer format: update JugglucoNGmod. */
        val helperNewer: Boolean = false,
    )

    enum class InstallNote { NONE, NEED_PERMISSION, INSTALLING, WAITING_CONFIRM, INSTALLED, FAILED }

    data class State(
        val bundled: Long? = null,
        val installed: Long? = null,
        val ours: Boolean = false,
        val kind: Kind = Kind.NONE,
        val bluetoothOn: Boolean = false,
        val checking: Boolean = false,
        /** When the delayed check starts (wall clock); null - none set. */
        val delayedAtMs: Long? = null,
        val lastCheck: LastCheck? = null,
        val note: InstallNote = InstallNote.NONE,
        val noteDetail: String? = null,
        /** "Restart Bluetooth automatically" (on unless the person turned it off). */
        val autoOn: Boolean = true,
        val lastAuto: LastAuto? = null,
        /** The installed helper is exempt from battery optimization; null - no helper or not known. */
        val batteryFree: Boolean? = null,
    )

    /**
     * The last automatic restart or the reason it could not go: [verdict] - how a cycle ended (null - no cycle);
     * [fail] - why the insurance did not work (null - it worked, or nothing to tell).
     */
    data class LastAuto(
        val atMs: Long,
        val mode: Mode,
        val verdict: Verdict?,
        val fail: ModBtHelperRules.Fail?,
    )

    const val ACTION_INSTALL = "tk.glucodata.mod.pumpbt.HELPER_INSTALL_STATUS"
    /** The pump window's intent extra: open this page ([PAGE_INSURANCE]). */
    const val EXTRA_PAGE = "tk.glucodata.mod.pumpbt.PAGE"
    const val PAGE_INSURANCE = "insurance"
    private const val NOTIFY_ID = 1_947_040
    private const val ID_BT_OFF = NOTIFY_ID + 1
    private const val ID_FAIL = NOTIFY_ID + 2
    /** Build 44 and older: the notice of the hour's rest (the rest is gone) - cancelled once if it still shows, never reused. */
    private const val ID_RETIRED = NOTIFY_ID + 3
    private const val ID_DAILY = NOTIFY_ID + 4
    private const val ID_FREQUENT = NOTIFY_ID + 5
    /** The silent "frequent restarts" notice's own channel (low importance: no sound, no vibration). */
    const val FREQUENT_CHANNEL = "mod_bthelper_frequent"
    private const val WAKE_TAG = "JugglucoNGmod:bthelper"
    private const val STATE_FILE = "helper.json"
    private const val K_NOTIFIED = "notified_version"
    private const val K_LAST = "last_check"
    private const val K_AUTO = "auto_on"
    private const val K_EVER = "ever_installed"
    private const val K_LAST_AUTO = "last_auto"
    private const val K_FAIL_AT = "fail_notice_at"
    private const val K_DAILY_AT = "daily_at"
    private const val K_DAILY_NOTICE_AT = "daily_notice_at"
    private const val K_FRONT_AT = "front_restart_at"
    private const val K_FRONT_AWAIT = "front_await"
    /** Restarts of the present case of a server in front (build 48); absent - none. */
    private const val K_FRONT_TRIES = "front_tries"
    /** The last such restart did not work at all ([ModBtHelperRules.failOf]): the person is called at once. */
    private const val K_FRONT_FAILED = "front_failed"
    /** Build 47 and older: the app update that allowed one more restart within the day - never read, dropped. */
    private const val K_UPDATED_RETIRED = "app_updated_at"
    /** The open "Bluetooth is off" case: when its notice was last shown (07.12); absent - no case open. */
    private const val K_BT_OFF_AT = "bt_off_notice_at"
    /** When that case began (build 48, "since ..." in its notice). */
    private const val K_BT_OFF_SINCE = "bt_off_since"

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** A notice asked the pump window to open the page "Pairing insurance"; the window sets it back to false. */
    val openInsurance = MutableStateFlow(false)

    /**
     * The automatic restart could go now (our helper installed, the switch on, as [load] read them) - read by the link
     * on the main thread to decide whether it holds the phone awake until [ModBtHelperRules.AUTO_RESTART_MS] and binds
     * the helper in advance.
     */
    val autoReady: Boolean
        get() = readyBase

    /** Our helper installed and the switch on ([load]). */
    @Volatile private var readyBase = false

    /**
     * Build 46: the link's call on the main thread when [autoReady] turns true (after a process start [load] runs in the
     * background, and a check the link armed before that still needs its wake hold and binding in advance); null - none.
     */
    @Volatile var onAutoReady: (() -> Unit)? = null

    /** The notice of build 44's rest was cancelled in this process ([clearRetired]). */
    @Volatile private var retiredCleared = false

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ModBtHelper").apply { isDaemon = true } }

    /**
     * The automatic restart's decision, the binding in advance and the helper's RESTART call: never queued behind [io]'s
     * slow work ([load] copies and hashes APKs).
     */
    private val fast = Executors.newSingleThreadExecutor { r -> Thread(r, "ModBtHelperFast").apply { isDaemon = true } }

    /** [readFile] / [writeFile] from [io] and [fast]. */
    private val fileLock = Any()

    /** [load] ran in this process: [state] holds the helper's kind and the switch. */
    @Volatile private var loaded = false
    private val main = Handler(Looper.getMainLooper())
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")
    /** The time in a notice's text (hours and minutes are enough for a person). */
    private val shortTimeFormat = DateTimeFormatter.ofPattern("HH:mm")

    /** The asset's version, read once per process; [NO_ASSET] - none in this APK. */
    @Volatile private var bundledCache: Long? = null
    private const val NO_ASSET = -1L

    // main thread
    private var check: Check? = null
    private var delayed: Runnable? = null
    private var daily: Daily? = null
    private var pre: Prebind? = null
    /** Raised by [pumpWindowClosed]: a binding in advance asked before it is not made. */
    private var windowGen = 0

    fun time(ms: Long): String = timeFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    // MARK: - State

    /** Reads everything again in the background (the window calls it when it comes to the front). */
    fun refresh(context: Context) {
        val app = context.applicationContext
        io.execute { load(app) }
    }

    /** Background thread. */
    private fun load(app: Context): State {
        val bundled = bundledVersion(app)
        val info = installedInfo(app)
        val ours = info != null && ModBtHelperRules.sameSigners(signers(app, ModBtHelperRules.PACKAGE), signers(app, app.packageName))
        val installedVersion = info?.let(::versionOf)
        // the same versionCode: compare the bytes too (a changed helper whose versionCode was not raised, critic 05.12)
        val sameContent = if (ours && bundled != null && installedVersion == bundled) {
            val a = bundledFile(app)?.let(::sha256)
            val b = info?.applicationInfo?.sourceDir?.let { File(it) }?.let(::sha256)
            a == null || b == null || a == b
        } else {
            true
        }
        val kind = ModBtHelperRules.kind(bundled, installedVersion, ours, sameContent)
        val file = readFile(app)
        val last = file.optJSONObject(K_LAST)?.let(::lastFrom)
        // a helper of ours seen installed: its later absence is "removed", told by the notice (step 2)
        if (ModBtHelperRules.installedOurs(kind) && !file.optBoolean(K_EVER, false)) {
            runCatching { writeFile(app) { it.put(K_EVER, true) } }
        }
        val autoOn = file.optBoolean(K_AUTO, true)
        clearRetired(app, file)
        val wasReady = readyBase
        readyBase = ModBtHelperRules.installedOurs(kind) && autoOn
        if (readyBase && !wasReady) {
            main.post {
                try {
                    onAutoReady?.invoke()
                } catch (t: Throwable) {
                    PumpBtLog.w("helper: ready hook failed (${t.javaClass.simpleName})")
                }
            }
        }
        val batteryFree = if (info != null) batteryFree(app) else null
        _state.update {
            it.copy(
                bundled = bundled,
                installed = info?.let(::versionOf),
                ours = ours,
                kind = kind,
                bluetoothOn = bluetoothOn(app),
                autoOn = autoOn,
                lastAuto = file.optJSONObject(K_LAST_AUTO)?.let(::lastAutoFrom),
                batteryFree = batteryFree,
                lastCheck = it.lastCheck ?: last,
                note = if (it.note == InstallNote.INSTALLING || it.note == InstallNote.WAITING_CONFIRM) {
                    if (kind == Kind.WORKS) InstallNote.INSTALLED else it.note
                } else {
                    it.note
                },
            )
        }
        loaded = true
        return _state.value
    }

    /**
     * Once per process, at the first [load] (an automatic restart loads first too): build 44's notice of the hour's rest
     * goes if it still shows, and the rest's end is dropped from the state file (it is never read). Background thread.
     */
    private fun clearRetired(app: Context, file: JSONObject) {
        if (retiredCleared) return
        retiredCleared = true
        // never in the way of the restart that loads first: nothing here may throw into [load]
        runCatching {
            app.getSystemService(NotificationManager::class.java)?.cancel(ID_RETIRED)
            if (file.has(ModBtHelperRules.GUARD_RETIRED)) {
                // only the retired key goes: the guard as it is in the file now stays (not this older snapshot)
                writeFile(app) { it.remove(ModBtHelperRules.GUARD_RETIRED) }
                journal(app, "helper: the hour's rest of an older build is gone - its time dropped, every held pump gets its restart")
            }
        }
    }

    /**
     * The helper's kind for the automatic restart without [load]: [cached] checked again with two package lookups (no
     * APK copied or hashed) - removed since ([Kind.NOT_INSTALLED]), signed with another key ([Kind.FOREIGN]), or ours.
     */
    private fun liveKind(app: Context, cached: Kind): Kind = when {
        cached == Kind.NONE -> Kind.NONE
        installedInfo(app) == null -> Kind.NOT_INSTALLED
        !signedLikeUs(app) -> Kind.FOREIGN
        ModBtHelperRules.installedOurs(cached) -> cached
        else -> Kind.WORKS
    }

    private fun signedLikeUs(app: Context): Boolean =
        ModBtHelperRules.sameSigners(signers(app, ModBtHelperRules.PACKAGE), signers(app, app.packageName))

    /** versionCode of the helper inside this APK; null - none (not a `mod` build). Background thread. */
    private fun bundledVersion(app: Context): Long? {
        bundledCache?.let { return if (it == NO_ASSET) null else it }
        val file = bundledFile(app)
        val v = file?.let {
            try {
                app.packageManager.getPackageArchiveInfo(it.path, 0)?.let(::versionOf)
            } catch (_: Throwable) {
                null
            }
        }
        bundledCache = v ?: NO_ASSET
        return v
    }

    /** A copy of the asset in the cache (the installer and getPackageArchiveInfo need a file); null - no asset. */
    private fun bundledFile(app: Context): File? {
        val dir = File(app.cacheDir, "mod-bthelper")
        val out = File(dir, ModBtHelperRules.ASSET)
        return try {
            app.assets.open(ModBtHelperRules.ASSET).use { input ->
                dir.mkdirs()
                val tmp = File(dir, ModBtHelperRules.ASSET + ".part")
                tmp.outputStream().use { input.copyTo(it) }
                if (!tmp.renameTo(out)) {
                    out.delete()
                    if (!tmp.renameTo(out)) return null
                }
            }
            out
        } catch (_: java.io.FileNotFoundException) {
            null
        } catch (t: Throwable) {
            PumpBtLog.w("helper asset not copied (${t.javaClass.simpleName})")
            null
        }
    }

    /** SHA-256 (hex) of a file; null - not readable. Background thread. */
    private fun sha256(f: File): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) {
        null
    }

    private fun installedInfo(app: Context): PackageInfo? = try {
        app.packageManager.getPackageInfo(ModBtHelperRules.PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (t: Throwable) {
        PumpBtLog.w("helper not looked up (${t.javaClass.simpleName})")
        null
    }

    @Suppress("DEPRECATION")
    private fun versionOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    /** SHA-256 (hex) of the certificates that signed [pkg]'s APK; empty - not known. */
    @Suppress("DEPRECATION")
    private fun signers(app: Context, pkg: String): Set<String> = try {
        val pm = app.packageManager
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        }
        sigs.orEmpty().filterNotNull().map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    } catch (_: Throwable) {
        emptySet()
    }

    private fun adapter(app: Context): BluetoothAdapter? =
        (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun bluetoothOn(app: Context): Boolean = try {
        adapter(app)?.isEnabled == true
    } catch (_: Throwable) {
        false
    }

    /** Bluetooth is on and not turning off or on (for the automatic restart). */
    private fun bluetoothSteadyOn(app: Context): Boolean = try {
        adapter(app)?.state == BluetoothAdapter.STATE_ON
    } catch (_: Throwable) {
        false
    }

    /**
     * The installed helper is on the device's power allowlist ("Battery: Unrestricted"):
     * [PowerManager.isIgnoringBatteryOptimizations] takes any package name ("whether the given application package
     * name is on the device's power allowlist", developer.android.com, read 06.12; no permission named) and the helper
     * is visible to us through `<queries>`. null - not known.
     */
    private fun batteryFree(app: Context): Boolean? = try {
        (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isIgnoringBatteryOptimizations(ModBtHelperRules.PACKAGE)
    } catch (_: Throwable) {
        null
    }

    // MARK: - Install, update, remove

    /** "Install the helper" / "Update the helper": only by the person's tap. [context] - the window (an activity). */
    fun install(context: Context) {
        val app = context.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            journal(app, "helper: install - this app may not install apps yet, the system setting opened")
            _state.update { it.copy(note = InstallNote.NEED_PERMISSION, noteDetail = null) }
            start(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName)))
            return
        }
        _state.update { it.copy(note = InstallNote.INSTALLING, noteDetail = null) }
        io.execute {
            val failure = try {
                commit(app)
            } catch (t: Throwable) {
                t.javaClass.simpleName
            }
            if (failure != null) {
                journal(app, "helper: install not started ($failure)")
                _state.update { it.copy(note = InstallNote.FAILED, noteDetail = failure) }
            }
        }
    }

    /** Background thread. null - committed (the result comes to [ModBtHelperInstallReceiver]); else why not. */
    private fun commit(app: Context): String? {
        val file = bundledFile(app) ?: return "no helper inside this app"
        val version = bundledVersion(app)
        val installer = app.packageManager.packageInstaller
        // our own sessions for the helper left by an earlier try (never upstream's updater sessions)
        runCatching {
            installer.mySessions.filter { it.appPackageName == ModBtHelperRules.PACKAGE }
                .forEach { runCatching { installer.abandonSession(it.sessionId) } }
        }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ModBtHelperRules.PACKAGE)
            // Android decides whether it asks: an update of the helper this app installed may go without the window
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED) }
            }
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 64 * 1024) }
                    session.fsync(out)
                }
                val intent = Intent(app, ModBtHelperInstallReceiver::class.java).setAction(ACTION_INSTALL)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(app, NOTIFY_ID, intent, flags).intentSender)
            }
        } catch (t: Throwable) {
            runCatching { installer.abandonSession(id) }
            throw t
        }
        journal(app, "helper: install of version ${version ?: "?"} handed to Android")
        return null
    }

    /** [ModBtHelperInstallReceiver]: the session's status. */
    internal fun installStatus(context: Context, intent: Intent) {
        val app = context.applicationContext
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(160)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                journal(app, "helper: install waits for the confirmation on screen")
                _state.update { it.copy(note = InstallNote.WAITING_CONFIRM, noteDetail = null) }
                if (confirm != null) start(app, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> {
                _state.update { it.copy(note = InstallNote.INSTALLED, noteDetail = null) }
                io.execute {
                    val s = load(app)
                    journal(app, "helper: installed, version ${s.installed ?: "?"}" + if (s.ours) "" else " - NOT our signature")
                    cancelNotice(app)
                }
            }
            else -> {
                journal(app, "helper: install failed - status $status" + (message?.let { " ($it)" } ?: ""))
                _state.update { it.copy(note = InstallNote.FAILED, noteDetail = message ?: "status $status") }
                refresh(app)
            }
        }
    }

    /** "Remove": the system's own removal dialog for the helper (one with another signature is never used). */
    fun uninstall(context: Context) {
        val app = context.applicationContext
        journal(app, "helper: removal asked (installed helper with another signature)")
        val uri = Uri.parse("package:" + ModBtHelperRules.PACKAGE)
        if (!start(context, Intent(Intent.ACTION_DELETE, uri))) {
            start(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
        }
    }

    /** The helper's own app page in the system settings (there: Battery → Unrestricted). */
    fun openHelperSettings(context: Context) {
        start(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ModBtHelperRules.PACKAGE)))
    }

    /** The page's switch "Restart Bluetooth automatically". */
    fun setAuto(context: Context, on: Boolean) {
        val app = context.applicationContext
        _state.update { it.copy(autoOn = on) }
        io.execute {
            try {
                writeFile(app) { it.put(K_AUTO, on) }
                journal(app, "helper: automatic restart switched ${if (on) "on" else "off"} on the page")
                load(app)
            } catch (t: Throwable) {
                PumpBtLog.w("helper: switch not kept (${t.javaClass.simpleName})")
            }
        }
    }

    private fun start(context: Context, intent: Intent): Boolean = try {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (t: Throwable) {
        PumpBtLog.w("helper: activity not started (${t.javaClass.simpleName})")
        false
    }

    // MARK: - Update notice

    /** Process start and app update: one ordinary notification per new helper version inside this APK. */
    fun checkUpdate(context: Context) {
        val app = context.applicationContext
        io.execute {
            try {
                val s = load(app)
                val told = readFile(app).optLong(K_NOTIFIED, 0L)
                if (!ModBtHelperRules.shouldNotify(s.kind, s.bundled, told)) return@execute
                if (notice(app)) {
                    writeFile(app) { it.put(K_NOTIFIED, s.bundled ?: 0L) }
                    PumpBtJournal.init(app)
                    PumpBtJournal.add("helper: version ${s.installed} installed, ${s.bundled} inside this app - update notice shown")
                }
            } catch (t: Throwable) {
                PumpBtLog.w("helper update check failed (${t.javaClass.simpleName})")
            }
        }
    }

    /** The update notice: a service message, on the pump's other channel; false - not shown (notifications or it off). */
    private fun notice(app: Context): Boolean = plainNotice(
        app, NOTIFY_ID, app.getString(R.string.mod_bthelper_notify_title), app.getString(R.string.mod_bthelper_notify_text),
        important = false,
    )

    /**
     * A notification whose tap opens the pump window at "Pairing insurance" (the app's start screen when the window is
     * not declared): [important] - on the pump's top channel ([ModTopNotify.onTop], build 48), else on
     * [CareLinkNotifier.OTHER_CHANNEL]. false - not shown (notifications or the channel off).
     */
    private fun plainNotice(app: Context, id: Int, title: String, text: String, important: Boolean, silent: Boolean = false): Boolean {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        if (important) CareLinkNotifier.ensureChannel(app) else CareLinkNotifier.ensureOtherChannel(app)
        val off = if (important) CareLinkNotifier.channelOff(app) else CareLinkNotifier.otherChannelOff(app)
        if (off) return false
        val tap = insuranceTap(app, id)
        val now = System.currentTimeMillis()
        val n = NotificationCompat.Builder(app, if (important) CareLinkNotifier.CHANNEL else CareLinkNotifier.OTHER_CHANNEL)
            .setSmallIcon(R.drawable.novalue)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .apply { if (tap != null) setContentIntent(tap) }
            .apply { if (important) ModTopNotify.onTop(app, this, CareLinkNotifier.CHANNEL, id, now, sinceMs = null, shownMs = now) }
            .apply { if (silent) setSilent(true) }
            .build()
        return try {
            nm.notify(id, n)
            true
        } catch (t: Throwable) {
            PumpBtLog.w("helper notice refused (${t.javaClass.simpleName})")
            false
        }
    }

    /** A notice's tap: the pump window at the page "Pairing insurance" (the app's start screen without the window). */
    private fun insuranceTap(app: Context, id: Int): PendingIntent? =
        (PumpBtActivity.intentIfDeclared(app)?.putExtra(EXTRA_PAGE, PAGE_INSURANCE)
            ?: app.packageManager.getLaunchIntentForPackage(app.packageName))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?.let { PendingIntent.getActivity(app, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }

    /**
     * "The phone restarts Bluetooth often" on its own low-importance channel [FREQUENT_CHANNEL] - no sound, no
     * vibration, swipeable; the same id, so every next frequent restart updates it and one swiped away comes back with
     * the next. [inHour] - restarts in the last hour, [lastAtMs] - the last one. Never throws.
     */
    private fun frequentNotice(app: Context, inHour: Int, lastAtMs: Long): PumpNoticeResult = try {
        val nm = app.getSystemService(NotificationManager::class.java)
        when {
            nm == null -> PumpNoticeResult.FAILED
            !nm.areNotificationsEnabled() -> PumpNoticeResult.NOTIFICATIONS_OFF
            !ensureFrequentChannel(app, nm) -> PumpNoticeResult.FAILED
            nm.getNotificationChannel(FREQUENT_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE -> PumpNoticeResult.CHANNEL_OFF
            else -> {
                val text = app.getString(R.string.mod_bthelper_frequent_text, inHour, shortTimeFormat.format(Instant.ofEpochMilli(lastAtMs).atZone(ZoneId.systemDefault())))
                val n = NotificationCompat.Builder(app, FREQUENT_CHANNEL)
                    .setSmallIcon(R.drawable.novalue)
                    .setContentTitle(app.getString(R.string.mod_bthelper_frequent_title))
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setSilent(true)
                    .setOnlyAlertOnce(true)
                    .setWhen(lastAtMs)
                    .setShowWhen(true)
                    .setAutoCancel(true)
                    .apply { insuranceTap(app, ID_FREQUENT)?.let { setContentIntent(it) } }
                    .build()
                nm.notify(ID_FREQUENT, n)
                PumpNoticeResult.SHOWN
            }
        }
    } catch (t: Throwable) {
        PumpBtLog.w("helper: frequent restarts notice refused (${t.javaClass.simpleName})")
        PumpNoticeResult.FAILED
    }

    /**
     * Makes [FREQUENT_CHANNEL] (low importance, no sound, no vibration) if it is not there or has an older name; made
     * again with the same id, Android keeps the person's importance. false - could not be made.
     */
    private fun ensureFrequentChannel(app: Context, nm: NotificationManager): Boolean = try {
        val name = app.getString(R.string.mod_bthelper_frequent_channel)
        val existing = nm.getNotificationChannel(FREQUENT_CHANNEL)
        if (existing == null || existing.name?.toString() != name) {
            nm.createNotificationChannel(
                NotificationChannel(FREQUENT_CHANNEL, name, NotificationManager.IMPORTANCE_LOW).apply {
                    enableVibration(false)
                    setSound(null, null)
                },
            )
        }
        true
    } catch (t: Throwable) {
        PumpBtLog.w("helper: frequent restarts channel not made (${t.javaClass.simpleName})")
        false
    }

    /** The window was opened by a notice for the page "Pairing insurance" (its intent's [EXTRA_PAGE]). */
    fun pageAsked(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_PAGE) == PAGE_INSURANCE) openInsurance.value = true
    }

    private fun failText(app: Context, fail: ModBtHelperRules.Fail): String = app.getString(
        when (fail) {
            ModBtHelperRules.Fail.HELPER_GONE -> R.string.mod_bthelper_fail_gone
            ModBtHelperRules.Fail.FOREIGN -> R.string.mod_bthelper_fail_foreign
            ModBtHelperRules.Fail.REFUSED -> R.string.mod_bthelper_fail_refused
            ModBtHelperRules.Fail.NO_ANSWER -> R.string.mod_bthelper_fail_no_answer
            ModBtHelperRules.Fail.NOT_OFF -> R.string.mod_bthelper_fail_not_off
            ModBtHelperRules.Fail.NO_BLUETOOTH -> R.string.mod_bthelper_fail_no_bluetooth
        },
    )

    /** "Pairing insurance did not work: why" - not more often than once an hour. Background thread ([io]). */
    private fun failNotice(app: Context, fail: ModBtHelperRules.Fail, nowMs: Long, silent: Boolean = false) {
        val last = readFile(app).optLong(K_FAIL_AT, -1L).takeIf { it >= 0 }
        if (!ModBtHelperRules.noticeDue(last, nowMs, ModBtHelperRules.FAIL_NOTICE_GAP_MS)) {
            journal(app, "helper: \"did not work\" notice not repeated (one an hour)")
            return
        }
        if (plainNotice(app, ID_FAIL, app.getString(R.string.mod_bthelper_fail_title), failText(app, fail), important = true, silent = silent)) {
            writeFile(app) { it.put(K_FAIL_AT, nowMs) }
            journal(app, "helper: \"did not work\" notice shown (${fail.name.lowercase()})")
        } else {
            journal(app, "helper: \"did not work\" notice not shown (notifications or the pump channel off)")
        }
    }

    /**
     * A cycle ended with Bluetooth off ([io]): "Bluetooth is off" for a new case at once, within an open case only as
     * its repeat ([NotifyRepeatRules.bluetoothOffAfterCheck]; before 07.12 after every cycle). The case is open while the
     * time of its last notice is kept ([K_BT_OFF_AT]); [onSeen] - Bluetooth was on when this cycle began.
     */
    private fun bluetoothOffAfterCheck(app: Context, onSeen: Boolean, nowMs: Long, what: String) {
        val f = readFile(app)
        val caseAt = f.optLong(K_BT_OFF_AT, -1L).takeIf { it >= 0 }
        if (!NotifyRepeatRules.bluetoothOffAfterCheck(caseAt, onSeen, nowMs, repeatMin(app))) {
            journal(app, "helper: Bluetooth is still off after the $what - notice already shown, not repeated yet")
            return
        }
        journal(app, "helper: Bluetooth is still off after the $what - notice to turn it on")
        if (caseAt != null && !onSeen) cancelBluetoothOff(app)
        val since = if (caseAt == null || onSeen) nowMs else btOffSince(f, caseAt)
        if (bluetoothOffNotice(app, since)) {
            writeFile(app) {
                it.put(K_BT_OFF_AT, nowMs)
                it.put(K_BT_OFF_SINCE, since)
            }
        } else if (onSeen && caseAt != null) {
            writeFile(app) {
                it.remove(K_BT_OFF_AT)
                it.remove(K_BT_OFF_SINCE)
            }
        }
    }

    /** When the open "Bluetooth is off" case began; one opened by an older build - its last notice ([caseAt]). */
    private fun btOffSince(f: JSONObject, caseAt: Long): Long = f.optLong(K_BT_OFF_SINCE, -1L).takeIf { it >= 0 } ?: caseAt

    /**
     * The watchdog's round (every 5 min with the pump source on; also a change of "Repeat notification"): an open
     * "Bluetooth is off" case - Bluetooth on again: the case is over and its notice goes; still off and the interval
     * passed: the notice again, with its sound. Nothing else is read (one small file).
     */
    fun bluetoothOffRound(context: Context) {
        val app = context.applicationContext
        io.execute {
            try {
                val f = readFile(app)
                val caseAt = f.optLong(K_BT_OFF_AT, -1L).takeIf { it >= 0 } ?: return@execute
                val now = System.currentTimeMillis()
                when (NotifyRepeatRules.bluetoothOffRound(caseAt, bluetoothOn(app), now, repeatMin(app))) {
                    BtOffRound.NONE -> {}
                    BtOffRound.CLOSE -> closeBluetoothOffCase(app, cancel = true)
                    BtOffRound.REPEAT -> {
                        cancelBluetoothOff(app)
                        val shown = bluetoothOffNotice(app, btOffSince(f, caseAt))
                        // not shown: the time stays, so the first round after the notifications are on again tells it;
                        // the journal line only when that changes, not every 5 min (critic 07.12)
                        if (shown) {
                            writeFile(app) { it.put(K_BT_OFF_AT, now) }
                            btOffNotShownTold = false
                            journal(app, "helper: Bluetooth is still off - notice shown again")
                        } else if (!btOffNotShownTold) {
                            btOffNotShownTold = true
                            journal(app, "helper: Bluetooth is still off - notice not shown (notifications or the pump channel off)")
                        }
                    }
                }
            } catch (t: Throwable) {
                PumpBtLog.w("helper: Bluetooth notice round failed (${t.javaClass.simpleName})")
            }
        }
    }

    /** The journal already says the repeat of "Bluetooth is off" could not be shown (this process; [io] only). */
    private var btOffNotShownTold = false

    /** Bluetooth seen on: the "Bluetooth is off" case is over ([cancel] - its notice goes too). [io]. */
    private fun closeBluetoothOffCase(app: Context, cancel: Boolean) {
        if (!readFile(app).has(K_BT_OFF_AT)) return
        writeFile(app) {
            it.remove(K_BT_OFF_AT)
            it.remove(K_BT_OFF_SINCE)
        }
        if (cancel) cancelBluetoothOff(app)
        journal(app, "helper: Bluetooth is on again - the \"Bluetooth is off\" case is over")
    }

    private fun cancelBluetoothOff(app: Context) {
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(ID_BT_OFF) }
    }

    /** "Repeat notification" of the pump window (minutes, 0 - off); the default when it cannot be read. */
    private fun repeatMin(app: Context): Int = try {
        CareLinkSettings(app).repeatMin
    } catch (_: Throwable) {
        NotifyRepeatRules.DEFAULT_MIN
    }

    /**
     * Bluetooth stayed off after a check: a notification whose tap opens Android's "turn Bluetooth on?" window, at the
     * top with "since [sinceMs]". false - not shown (the app's notifications or our channel off, refused).
     */
    private fun bluetoothOffNotice(app: Context, sinceMs: Long): Boolean {
        try {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return false
            if (!nm.areNotificationsEnabled()) return false
            CareLinkNotifier.ensureChannel(app)
            // our channel turned off: Android would drop it silently (as CareLinkNotifier.post; critic 07.12)
            if (CareLinkNotifier.channelOff(app)) return false
            val tap = PendingIntent.getActivity(
                app, ID_BT_OFF,
                Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val text = app.getString(R.string.mod_bthelper_bt_still_off_text)
            val n = NotificationCompat.Builder(app, CareLinkNotifier.CHANNEL)
                .setSmallIcon(R.drawable.novalue)
                .setContentTitle(app.getString(R.string.mod_bthelper_bt_still_off_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(tap)
                .apply { ModTopNotify.onTop(app, this, CareLinkNotifier.CHANNEL, ID_BT_OFF, System.currentTimeMillis(), sinceMs) }
                .build()
            nm.notify(ID_BT_OFF, n)
            return true
        } catch (t: Throwable) {
            PumpBtLog.w("helper: Bluetooth notice refused (${t.javaClass.simpleName})")
            return false
        }
    }

    private fun cancelNotice(app: Context) {
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) }
    }

    // MARK: - Check

    /** "Check now". Main thread. */
    fun checkNow(context: Context) = startCheck(context.applicationContext, Mode.MANUAL, wake = null)

    /**
     * "Restart Bluetooth" with another app's server in front of ours ([PumpFrontCall.restartPressed]): the same cycle,
     * counted as a restart of the case. false - one runs already. Main thread.
     */
    fun restartAsked(context: Context): Boolean {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        // counted before the start: a cycle that ends at once must find itself counted
        if (check == null) io.execute { runCatching { frontCounted(app, now) } }
        return startCheck(app, Mode.ASKED, wake = null)
    }

    /** "Insurance check in 60 s": the same check 60 s later, under this app's partial wake lock. Main thread. */
    fun checkIn60s(context: Context) {
        val app = context.applicationContext
        if (check != null || delayed != null) return
        val wake = wakeLock(app, ModBtHelperRules.DELAYED_CHECK_MS + ModBtHelperRules.CHECK_TIMEOUT_MS + 20_000L)
        val at = System.currentTimeMillis() + ModBtHelperRules.DELAYED_CHECK_MS
        val r = Runnable {
            delayed = null
            _state.update { it.copy(delayedAtMs = null) }
            startCheck(app, Mode.DELAYED, wake = wake)
        }
        delayed = r
        _state.update { it.copy(delayedAtMs = at) }
        journal(app, "helper: check after 60 s set, it starts at ${time(at)}")
        main.postDelayed(r, ModBtHelperRules.DELAYED_CHECK_MS)
    }

    private fun wakeLock(app: Context, ms: Long): PowerManager.WakeLock? = try {
        (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG)
            ?.apply {
                setReferenceCounted(false)
                acquire(ms)
            }
    } catch (t: Throwable) {
        PumpBtLog.w("helper: no wake lock (${t.javaClass.simpleName})")
        null
    }

    /**
     * Starts a cycle; false - refused (one runs already). [connectedAt] - elapsedRealtime of the held pump's connection
     * (the timing line); [verified] - the helper's signature was checked right before on [fast] (automatic restart).
     */
    private fun startCheck(
        app: Context, mode: Mode, wake: PowerManager.WakeLock?, connectedAt: Long? = null, verified: Boolean = false,
    ): Boolean {
        if (check != null) {
            journal(app, "helper: a check is running already")
            release(wake)
            return false
        }
        val c = Check(app, mode, wake ?: wakeLock(app, ModBtHelperRules.CHECK_TIMEOUT_MS + 20_000L), connectedAt, verified)
        check = c
        _state.update { it.copy(checking = true) }
        // a call to the person that is up says "Restarting..." now
        PumpFrontCall.check(app)
        c.start()
        // the cycle holds its own binding now (or failed): the one in advance is no longer needed
        pumpWindowClosed()
        return true
    }

    private fun release(wake: PowerManager.WakeLock?) {
        try {
            if (wake?.isHeld == true) wake.release()
        } catch (_: Throwable) {
        }
    }

    /** One binder call; null - no answer (the helper went away, refused the call). Background thread. */
    private fun transact(binder: IBinder, code: Int, read: (Parcel) -> Unit): Int? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ModBtHelperRules.DESCRIPTOR)
            if (!binder.transact(code, data, reply, 0)) return null
            val answer = reply.readInt()
            if (answer == ModBtHelperRules.OK) read(reply)
            answer
        } catch (t: Throwable) {
            PumpBtLog.w("helper call $code failed (${t.javaClass.simpleName})")
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** Is the pump still among the bonded devices; null - not known (no address kept, Bluetooth off, no permission). */
    private fun pumpBonded(app: Context): Boolean? = try {
        if (!PumpBtStore.addressKnown(app)) {
            null
        } else {
            val address = PumpBtSource.store(app).pumpAddress
            val a = adapter(app)
            if (a == null || !a.isEnabled) {
                null
            } else {
                @Suppress("MissingPermission")
                val bonded = a.bondedDevices?.map { d -> d.address to runCatching { d.name }.getOrNull() } ?: emptyList()
                PumpBtAlertRules.bondedFrom(address, bonded)
            }
        }
    } catch (_: Throwable) {
        null
    }

    /**
     * One cycle (a check or an automatic restart, [mode]): bind, RESTART, follow Bluetooth, the bond, STATUS, journal,
     * unbind. Main thread except the calls.
     */
    private class Check(
        val app: Context, val mode: Mode, val wake: PowerManager.WakeLock?, val connectedAt: Long?, val verified: Boolean,
    ) : ServiceConnection {
        @Volatile private var requestAt = 0L
        /** ms from the pump's connection until Bluetooth was off ([connectedAt] known). */
        private var offFromConnect: Long? = null
        private var prebound = false
        private var offAfter: Long? = null
        private var onAfter: Long? = null
        private var answer: Int? = null
        private var binder: IBinder? = null
        private var bound = false
        private var registered = false
        private var done = false
        private val timeout = Runnable { finish() }

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED || requestAt == 0L || done) return
                val nowElapsed = SystemClock.elapsedRealtime()
                val t = nowElapsed - requestAt
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_OFF -> if (offAfter == null) {
                        offAfter = t
                        offFromConnect = connectedAt?.let { nowElapsed - it }
                    }
                    BluetoothAdapter.STATE_ON -> if (offAfter != null && onAfter == null) {
                        onAfter = t
                        // the bonded devices a moment later
                        main.removeCallbacks(timeout)
                        main.postDelayed(timeout, ModBtHelperRules.BOND_READ_DELAY_MS)
                    }
                }
            }
        }

        fun start() {
            try {
                ContextCompat.registerReceiver(
                    app, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            } catch (t: Throwable) {
                PumpBtLog.w("helper: Bluetooth state not followed (${t.javaClass.simpleName})")
            }
            // the signature again right before binding: the helper may have been replaced since the window read it (critic
            // 05.12); an automatic restart checked it on [fast] a moment ago
            if (!verified && !signedLikeUs(app)) {
                journal(app, "helper: not used - not installed or signed with another key")
                finish()
                return
            }
            val intent = Intent().setComponent(ComponentName(ModBtHelperRules.PACKAGE, ModBtHelperRules.SERVICE))
            bound = try {
                app.bindService(intent, this, Context.BIND_AUTO_CREATE)
            } catch (t: Throwable) {
                PumpBtLog.w("helper: not bound (${t.javaClass.simpleName})")
                false
            }
            if (!bound) {
                // Android asks for unbindService even after a refused bind
                runCatching { app.unbindService(this) }
                journal(app, "helper: not reachable (bindService refused)")
                finish()
                return
            }
            // binding, the helper's 15 + 15 s and a margin
            main.postDelayed(timeout, ModBtHelperRules.CHECK_TIMEOUT_MS)
            // the helper bound in advance: asked at once through that binder (our own binding keeps its process after
            // the one in advance goes; its own onServiceConnected comes later and is ignored)
            val early = pre?.binder?.takeIf { it.isBinderAlive }
            if (early != null) {
                prebound = true
                onServiceConnected(null, early)
            }
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (done || service == null || binder != null) return
            binder = service
            fast.execute {
                requestAt = SystemClock.elapsedRealtime()
                val a = transact(service, ModBtHelperRules.CODE_RESTART) {}
                main.post {
                    if (done) return@post
                    answer = a
                    if (a != ModBtHelperRules.OK) finish()
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // the helper's process went away; Bluetooth is still followed until the timeout
        }

        override fun onBindingDied(name: ComponentName?) {
            if (answer == null) finish()
        }

        override fun onNullBinding(name: ComponentName?) {
            finish()
        }

        fun finish() {
            if (done) return
            done = true
            main.removeCallbacks(timeout)
            if (registered) runCatching { app.unregisterReceiver(receiver) }
            val a = answer
            val off = offAfter
            val on = onAfter
            val b = binder
            val asked = requestAt.takeIf { it > 0L }
            val toRequest = connectedAt?.let { c -> asked?.let { it - c } }
            val toOff = offFromConnect
            val early = prebound
            io.execute {
                if (connectedAt != null) journal(app, ModBtHelperRules.timingLine(mode, toRequest, toOff, early))
                val bonded = if (a == ModBtHelperRules.OK) pumpBonded(app) else null
                var parsed: ModBtHelperRules.Parsed? = null
                if (b != null && a != null && a != ModBtHelperRules.NOT_OURS) {
                    transact(b, ModBtHelperRules.CODE_STATUS) { reply -> parsed = ModBtHelperRules.parseStatus(reply.createLongArray()) }
                }
                val verdict = ModBtHelperRules.verdict(a, off, on, bonded)
                val isDelayed = mode == Mode.DELAYED
                journal(app, ModBtHelperRules.checkLine(a, off, on, bonded, isDelayed, ModBtHelperRules.label(mode)))
                parsed?.let { p -> journal(app, ModBtHelperRules.statusLine(p) { ms -> time(ms) }) }
                val now = System.currentTimeMillis()
                // a check keeps its own line on the page; an automatic restart its own ("Last automatic")
                val last = if (ModBtHelperRules.automatic(mode)) null
                else LastCheck(now, verdict, off, on, isDelayed, parsed is ModBtHelperRules.Parsed.Newer)
                if (last != null) runCatching { writeFile(app) { it.put(K_LAST, lastJson(last)) } }
                // the helper turned Bluetooth off and it is not on again (its process died mid-cycle, ...): say so with
                // Android's own "turn Bluetooth on?" window - the sensor and the pump need it (critic 05.12); after an
                // automatic restart that is its notice too (step 2)
                // since 07.12 once per case (Bluetooth seen on - before this cycle turned it off, or now - ends a case),
                // again every "Repeat notification" interval while it stays off ([bluetoothOffRound])
                val btOn = bluetoothOn(app)
                if (a == ModBtHelperRules.OK && !btOn) {
                    runCatching { bluetoothOffAfterCheck(app, onSeen = off != null, nowMs = now, what = ModBtHelperRules.label(mode)) }
                } else if (btOn) {
                    runCatching { closeBluetoothOffCase(app, cancel = true) }
                }
                if (ModBtHelperRules.automatic(mode)) runCatching { autoFinished(app, mode, verdict, now) }
                if (ModBtHelperRules.forFront(mode)) runCatching { frontFinished(app, verdict) }
                main.post {
                    if (bound) runCatching { app.unbindService(this) }
                    release(wake)
                    if (check === this) check = null
                    _state.update { it.copy(checking = false, lastCheck = last ?: it.lastCheck, bluetoothOn = bluetoothOn(app)) }
                    // whether it helped is judged by the link; one that did not work at all calls the person now
                    PumpFrontCall.check(app)
                }
            }
        }
    }

    // MARK: - Step 2: the automatic restart

    /**
     * The link (main thread): the paired pump connected at [connectedAt] (elapsedRealtime) and has not secured the link
     * by [ModBtHelperRules.AUTO_RESTART_MS] - no encryption, no SAKE subscription. [pairing] - pairing mode or a pairing
     * shown (never restarted then). The trial command `helper-auto` comes here too ([connectedAt] null).
     */
    fun autoRestart(context: Context, connectedAt: Long?, pairing: Boolean) =
        automaticRestart(context.applicationContext, Mode.AUTO, connectedAt, pairing)

    /**
     * Decides and starts an automatic restart ([Mode.AUTO] or [Mode.FRONT]). Main thread: this app's own wake hold is
     * taken at once, before the link lets go of its hold. The decision runs on [fast] from the state read before
     * ([load] only if it never ran in this process) and the helper's package looked up again (no APK hashes); the loop
     * guard counts the restart only when the cycle really started; the rest (notices, the page's lines) goes to [io].
     */
    private fun automaticRestart(app: Context, mode: Mode, connectedAt: Long?, pairing: Boolean) {
        val busy = check != null || delayed != null
        val wake = wakeLock(app, ModBtHelperRules.CHECK_TIMEOUT_MS + 20_000L)
        val front = mode == Mode.FRONT
        fast.execute {
            var go = false
            try {
                val s = if (loaded) _state.value else load(app)
                val kind = liveKind(app, s.kind)
                // the page catches up with a helper removed or replaced since it was read
                if (kind != s.kind) refresh(app)
                val f = readFile(app)
                val now = System.currentTimeMillis()
                val g = ModBtHelperRules.guardFrom(f)
                val auto = ModBtHelperRules.autoDecide(
                    pairing, s.autoOn, kind, f.optBoolean(K_EVER, false), bluetoothSteadyOn(app), busy, now, g, front,
                )
                val since = connectedAt?.let { SystemClock.elapsedRealtime() - it }
                journal(app, ModBtHelperRules.autoLine(auto, mode, since, g, now))
                if (auto == Auto.GO) go = true else io.execute { runCatching { autoSkipped(app, mode, auto, now) } }
            } catch (t: Throwable) {
                PumpBtLog.w("helper: automatic restart not decided (${t.javaClass.simpleName})")
            }
            if (go) {
                main.post {
                    val now = System.currentTimeMillis()
                    // counted before the start: a cycle that ends at once must find itself counted (its end is on [io] too)
                    if (front && check == null) io.execute { runCatching { autoStarted(app, now, true) } }
                    val started = startCheck(app, mode, wake, connectedAt, verified = true)
                    if (started && !front) io.execute { runCatching { autoStarted(app, now, false) } }
                }
            } else {
                release(wake)
                main.post { pumpWindowClosed() }
            }
        }
    }

    /**
     * An automatic restart began: the loop guard keeps its time; one for a held pump is counted among the recent ones
     * and, when they are frequent, brings the silent notice; the one for the server in front counts in its case. [io].
     */
    private fun autoStarted(app: Context, nowMs: Long, front: Boolean) {
        val g = ModBtHelperRules.afterAttempt(ModBtHelperRules.guardFrom(readFile(app)), nowMs, front, started = true)
        writeGuard(app, g)
        if (front) {
            frontCounted(app, nowMs)
        } else if (ModBtHelperRules.frequentDue(g, nowMs)) {
            val result = frequentNotice(app, ModBtHelperRules.recentWithin(g, nowMs, ModBtHelperRules.RECENT_KEEP_MS), nowMs)
            journal(app, ModBtHelperRules.frequentLine(g, nowMs, result))
        }
    }

    /**
     * A restart for the server in front began ([Mode.FRONT] or [Mode.ASKED]): counted at its start, so that a process
     * that dies in the middle does not begin the count again. Our next judgement tells whether it helped - it may come
     * before the cycle's own end, hence the mark now. [io].
     */
    private fun frontCounted(app: Context, nowMs: Long) {
        var tries = 0
        writeFile(app) {
            tries = it.optInt(K_FRONT_TRIES, 0) + 1
            it.put(K_FRONT_TRIES, tries)
            it.put(K_FRONT_AT, nowMs)
            it.put(K_FRONT_AWAIT, true)
        }
        journal(app, "helper: restart $tries of this case of a server in front")
    }

    /** A restart for the server in front ended with [verdict]: why it did not work at all is kept for [frontHelper]. [io]. */
    private fun frontFinished(app: Context, verdict: Verdict) {
        val fail = ModBtHelperRules.failOf(verdict)
        writeFile(app) {
            if (fail != null) {
                it.put(K_FRONT_FAILED, fail.name)
                // Bluetooth was not restarted: the next judgement tells nothing of it
                it.remove(K_FRONT_AWAIT)
            } else {
                it.remove(K_FRONT_FAILED)
            }
        }
    }

    /**
     * The helper as [PumpFrontCall] needs it to decide whom to call: looked up again as for an automatic restart (one
     * removed a moment ago must not leave the person waiting for it). Background thread, not [io] or [fast]: the first
     * [load] of a process runs on [io] and is waited for.
     */
    fun frontHelper(context: Context): FrontHelper {
        val app = context.applicationContext
        val s = if (loaded) _state.value else io.submit<State> { if (loaded) _state.value else load(app) }.get()
        val kind = liveKind(app, s.kind)
        val f = readFile(app)
        val fail = f.optString(K_FRONT_FAILED).let { name -> ModBtHelperRules.Fail.entries.firstOrNull { it.name == name } }
        return FrontHelper(
            installed = ModBtHelperRules.installedOurs(kind), on = s.autoOn, restarting = _state.value.checking,
            tries = f.optInt(K_FRONT_TRIES, 0), failed = f.has(K_FRONT_FAILED),
            trouble = ModBtHelperRules.frontTrouble(kind, f.optBoolean(K_EVER, false), s.autoOn, fail),
        )
    }

    /**
     * [PumpFrontCall]: a case is over in which the person was called because the helper could not do it - now [fail], why.
     * During the case the call said only what to do at once, and nothing else would tell: the next one to need the helper
     * is a pump that hangs, with seconds left. Silent - nothing has to be done this minute.
     */
    fun troubleNotice(context: Context, fail: ModBtHelperRules.Fail) {
        val app = context.applicationContext
        io.execute { runCatching { failNotice(app, fail, System.currentTimeMillis(), silent = true) } }
    }

    /** An automatic restart did not go ([auto]): the notice says why when it is worth telling. [io]. */
    private fun autoSkipped(app: Context, mode: Mode, auto: Auto, nowMs: Long) {
        ModBtHelperRules.failOf(auto)?.let { fail ->
            lastAuto(app, LastAuto(nowMs, mode, null, fail))
            if (mode != Mode.FRONT) failNotice(app, fail, nowMs)
        }
    }

    // MARK: - Step 2: the helper bound in advance

    /**
     * The link (main thread): the paired pump has not secured the link [ModBtHelperRules.PREBIND_AT_MS] after its
     * connection, the automatic restart ready - the helper is bound now (its process starts), so the restart at
     * [ModBtHelperRules.AUTO_RESTART_MS] asks it at once. Only an installed helper of ours (looked up again on [fast]).
     */
    fun pumpWindowOpen(context: Context) {
        val app = context.applicationContext
        if (pre != null || check != null) return
        val gen = windowGen
        fast.execute {
            val ok = try {
                loaded && ModBtHelperRules.installedOurs(liveKind(app, _state.value.kind))
            } catch (_: Throwable) {
                false
            }
            if (!ok) return@execute
            main.post {
                if (gen != windowGen || pre != null || check != null) return@post
                val p = Prebind(app)
                if (p.bind()) {
                    pre = p
                    journal(app, "helper: bound in advance - the pump has not secured the link ${ModBtHelperRules.PREBIND_AT_MS / 1000} s after connecting")
                }
            }
        }
    }

    /** The link (main thread): the pump secured the link, left, or the link stopped - the binding in advance goes. */
    fun pumpWindowClosed() {
        windowGen++
        val p = pre ?: return
        pre = null
        p.unbind()
    }

    /** The helper bound in advance (main thread); let go by [pumpWindowClosed] or after [ModBtHelperRules.PREBIND_LIMIT_MS]. */
    private class Prebind(val app: Context) : ServiceConnection {
        @Volatile var binder: IBinder? = null
        private var bound = false
        private val limit = Runnable { if (pre === this) pumpWindowClosed() else unbind() }

        fun bind(): Boolean {
            val intent = Intent().setComponent(ComponentName(ModBtHelperRules.PACKAGE, ModBtHelperRules.SERVICE))
            bound = try {
                app.bindService(intent, this, Context.BIND_AUTO_CREATE)
            } catch (t: Throwable) {
                PumpBtLog.w("helper: not bound in advance (${t.javaClass.simpleName})")
                false
            }
            if (!bound) {
                runCatching { app.unbindService(this) }
                return false
            }
            main.postDelayed(limit, ModBtHelperRules.PREBIND_LIMIT_MS)
            return true
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binder = service
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
        }

        override fun onBindingDied(name: ComponentName?) {
            binder = null
        }

        override fun onNullBinding(name: ComponentName?) {
            binder = null
        }

        fun unbind() {
            main.removeCallbacks(limit)
            binder = null
            if (!bound) return
            bound = false
            runCatching { app.unbindService(this) }
        }
    }

    /**
     * An automatic cycle ended with [verdict]: its line on the page and, when it did not work, the notice; for a server in
     * front [PumpFrontCall] calls the person right after it and says what to do - not two sounds for one thing; why it did
     * not work is told when that is over ([troubleNotice]). [io].
     */
    private fun autoFinished(app: Context, mode: Mode, verdict: Verdict, nowMs: Long) {
        val fail = ModBtHelperRules.failOf(verdict)
        lastAuto(app, LastAuto(nowMs, mode, verdict, fail))
        if (fail != null && mode != Mode.FRONT) failNotice(app, fail, nowMs)
    }

    private fun lastAuto(app: Context, l: LastAuto) {
        runCatching { writeFile(app) { it.put(K_LAST_AUTO, lastAutoJson(l)) } }
        _state.update { it.copy(lastAuto = l) }
    }

    /**
     * The link: the paired pump encrypted the link (Android 14+) or finished the handshake - the journal's count of
     * restarts since the last encryption starts again.
     */
    fun pumpEncrypted(context: Context) {
        val app = context.applicationContext
        io.execute {
            try {
                val g = ModBtHelperRules.guardFrom(readFile(app))
                if (g.inRow == 0) return@execute
                writeGuard(app, ModBtHelperRules.afterEncryption(g))
                journal(app, "helper: the pump encrypted - the count of restarts since the last encryption (${g.inRow}) starts again")
            } catch (t: Throwable) {
                PumpBtLog.w("helper: count not reset (${t.javaClass.simpleName})")
            }
        }
    }

    /** [PumpBtUpdateReceiver]: the app was just updated - the restarts of a server in front are counted anew. */
    fun appUpdated(context: Context) {
        val app = context.applicationContext
        io.execute { runCatching { writeFile(app) { frontForgotten(it) } } }
    }

    /**
     * [PumpFrontCall]: a case begins - no restart of an earlier one counts in it (one closed by the source's switch or by
     * "call the pump anyway" keeps its count: the link did not judge its end). Background thread, never throws.
     */
    fun frontBegins(context: Context) {
        val app = context.applicationContext
        try {
            val f = readFile(app)
            if (listOf(K_FRONT_TRIES, K_FRONT_FAILED, K_FRONT_AT, K_FRONT_AWAIT).any { f.has(it) }) writeFile(app) { frontForgotten(it) }
        } catch (t: Throwable) {
            PumpBtLog.w("helper: the last case's count not forgotten (${t.javaClass.simpleName})")
        }
    }

    /** The count of restarts for a server in front, and what goes with it, out of the state file's object [o]. */
    private fun frontForgotten(o: JSONObject) {
        listOf(K_FRONT_TRIES, K_FRONT_FAILED, K_FRONT_AT, K_FRONT_AWAIT, K_UPDATED_RETIRED).forEach { o.remove(it) }
    }

    /**
     * The link judged where our services stand (main thread, after every set-up of our GATT server): [foreign] - another
     * app's services lie in front of ours; [still] - they were in front at the judgement before too (the first re-check,
     * ≈ 30 s later: right after an update our own old process may still lie in front and go by itself). Still in front,
     * no pump and no pairing, our helper installed and the switch on - a restart when one is due
     * ([ModBtHelperRules.frontRestartDue]); refused as too soon or busy - at the next judgement. The judgement after a
     * restart is written to the journal; our services the first - the case's count is forgotten.
     */
    fun frontJudged(context: Context, foreign: Boolean, still: Boolean, pairing: Boolean, pumpPresent: Boolean) {
        val app = context.applicationContext
        io.execute {
            try {
                val f = readFile(app)
                val now = System.currentTimeMillis()
                val tries = f.optInt(K_FRONT_TRIES, 0)
                if (f.optBoolean(K_FRONT_AWAIT, false)) {
                    writeFile(app) { it.remove(K_FRONT_AWAIT) }
                    journal(app, ModBtHelperRules.frontAfterLine(foreign, tries))
                }
                if (!foreign) {
                    if (tries > 0 || f.has(K_FRONT_FAILED) || f.has(K_FRONT_AT)) writeFile(app) { frontForgotten(it) }
                    return@execute
                }
                if (!still || pumpPresent || pairing) return@execute
                // our helper and the switch on, as read now (not the link's cached [autoReady])
                val s = if (loaded) _state.value else load(app)
                if (!ModBtHelperRules.frontReady(s.kind, s.autoOn)) return@execute
                if (!ModBtHelperRules.frontRestartDue(tries, f.optLong(K_FRONT_AT, -1L).takeIf { it >= 0 }, now)) return@execute
                main.post { automaticRestart(app, Mode.FRONT, null, pairing) }
            } catch (t: Throwable) {
                PumpBtLog.w("helper: server in front not handled (${t.javaClass.simpleName})")
            }
        }
    }

    /**
     * Trial command `helper-update`: as after an app update with another app's server still in front of ours - the
     * same decision and restart as [frontJudged] would start (an emulator has nothing in front); the link's next
     * judgement of our services (Bluetooth on again, the link running) is written as after a real one.
     */
    internal fun frontRestartForTrial(context: Context) {
        val app = context.applicationContext
        io.execute {
            runCatching { writeFile(app) { frontForgotten(it) } }
            journal(app, "helper: trial - as after an app update with another app's server still in front of ours")
            main.post { automaticRestart(app, Mode.FRONT, null, pairing = false) }
        }
    }

    /**
     * Trial command `helper-auto` with an argument (main thread, then [autoRestart]): `reset` - the loop guard starts
     * empty (no count, no recent restarts, no last time); `skip` - the last automatic restart counts as
     * [ModBtHelperRules.AUTO_MIN_GAP_MS] older, so the next one can follow at once (a `reset` and then a `skip` before
     * each next one bring the "frequent restarts" notice at the [ModBtHelperRules.FREQUENT_COUNT]th).
     */
    internal fun autoForTrial(context: Context, arg: String) {
        val app = context.applicationContext
        io.execute {
            try {
                val g = ModBtHelperRules.guardFrom(readFile(app))
                val next = when (arg) {
                    "reset" -> ModBtHelperRules.AutoGuard()
                    "skip" -> g.copy(lastAtMs = g.lastAtMs?.minus(ModBtHelperRules.AUTO_MIN_GAP_MS))
                    else -> g
                }
                if (next != g) {
                    writeGuard(app, next)
                    journal(
                        app,
                        "helper: trial - loop guard ${if (arg == "reset") "emptied" else "last restart moved ${ModBtHelperRules.AUTO_MIN_GAP_MS / 1000} s back"}" +
                            " (count ${next.inRow}, ${next.recentMs.size} recent)",
                    )
                }
            } catch (t: Throwable) {
                PumpBtLog.w("helper: trial guard not changed (${t.javaClass.simpleName})")
            }
            main.post { autoRestart(app, connectedAt = null, pairing = false) }
        }
    }

    // MARK: - Step 2: the daily check

    /**
     * The watchdog's alarm (every 5 min with the pump source on): once a day ([ModBtHelperRules.DAILY_MS]) STATUS of an
     * installed helper - Bluetooth is not touched. Not answered or not ours - the notice (once a day) and a journal line.
     * [force] - now (trial command `helper-daily`).
     */
    fun dailyCheck(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        io.execute {
            try {
                // first "is it time" from the small file: the watchdog comes every 5 min, load() copies and hashes APKs
                val last = readFile(app).optLong(K_DAILY_AT, -1L).takeIf { it >= 0 }
                if (!force && !ModBtHelperRules.dailyTimeDue(last, System.currentTimeMillis())) return@execute
                val s = load(app)
                val installed = s.kind == Kind.WORKS || s.kind == Kind.UPDATE || s.kind == Kind.FOREIGN
                if (!installed) {
                    if (force) journal(app, "helper: daily check - no helper installed, nothing to check")
                    return@execute
                }
                if (!force && !ModBtHelperRules.dailyDue(s.kind, last, System.currentTimeMillis())) return@execute
                main.post { startDaily(app, s.ours, force) }
            } catch (t: Throwable) {
                PumpBtLog.w("helper: daily check not started (${t.javaClass.simpleName})")
            }
        }
    }

    private fun startDaily(app: Context, ours: Boolean, force: Boolean) {
        if (check != null || delayed != null || daily != null) {
            // tried again at the next round
            if (force) journal(app, "helper: daily check - not now, a check or a restart runs")
            return
        }
        io.execute { runCatching { writeFile(app) { it.put(K_DAILY_AT, System.currentTimeMillis()) } } }
        val d = Daily(app, ours, wakeLock(app, ModBtHelperRules.DAILY_TIMEOUT_MS + 10_000L))
        daily = d
        d.start()
    }

    /** One daily check: bind, STATUS, unbind; a helper not ours is not bound (answer "not ours"). Main thread except the call. */
    private class Daily(val app: Context, val ours: Boolean, val wake: PowerManager.WakeLock?) : ServiceConnection {
        private var bound = false
        private var done = false
        private var binder: IBinder? = null
        private val timeout = Runnable { finish(null, null) }

        fun start() {
            if (!ours || !ModBtHelperRules.sameSigners(signers(app, ModBtHelperRules.PACKAGE), signers(app, app.packageName))) {
                finish(ModBtHelperRules.NOT_OURS, null)
                return
            }
            val intent = Intent().setComponent(ComponentName(ModBtHelperRules.PACKAGE, ModBtHelperRules.SERVICE))
            bound = try {
                app.bindService(intent, this, Context.BIND_AUTO_CREATE)
            } catch (t: Throwable) {
                PumpBtLog.w("helper: daily check not bound (${t.javaClass.simpleName})")
                false
            }
            if (!bound) {
                runCatching { app.unbindService(this) }
                finish(null, null)
                return
            }
            main.postDelayed(timeout, ModBtHelperRules.DAILY_TIMEOUT_MS)
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (done || service == null || binder != null) return
            binder = service
            io.execute {
                var parsed: ModBtHelperRules.Parsed? = null
                val a = transact(service, ModBtHelperRules.CODE_STATUS) { reply -> parsed = ModBtHelperRules.parseStatus(reply.createLongArray()) }
                main.post { finish(a, parsed) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {}

        override fun onBindingDied(name: ComponentName?) = finish(null, null)

        override fun onNullBinding(name: ComponentName?) = finish(null, null)

        fun finish(answer: Int?, parsed: ModBtHelperRules.Parsed?) {
            if (done) return
            done = true
            main.removeCallbacks(timeout)
            if (bound) runCatching { app.unbindService(this) }
            if (daily === this) daily = null
            io.execute {
                try {
                    val battery = batteryFree(app)
                    journal(app, ModBtHelperRules.dailyLine(answer, parsed, battery))
                    _state.update { it.copy(batteryFree = battery) }
                    if (!ModBtHelperRules.dailyAnswered(answer, parsed)) dailyNotice(app)
                } catch (t: Throwable) {
                    PumpBtLog.w("helper: daily check not written (${t.javaClass.simpleName})")
                }
                release(wake)
            }
        }
    }

    /** "Pairing insurance does not answer" - once a day at most. [io]. */
    private fun dailyNotice(app: Context) {
        val now = System.currentTimeMillis()
        val last = readFile(app).optLong(K_DAILY_NOTICE_AT, -1L).takeIf { it >= 0 }
        if (!ModBtHelperRules.noticeDue(last, now, ModBtHelperRules.DAILY_MS)) return
        val shown = plainNotice(app, ID_DAILY, app.getString(R.string.mod_bthelper_daily_title), app.getString(R.string.mod_bthelper_daily_text), important = true)
        if (shown) writeFile(app) { it.put(K_DAILY_NOTICE_AT, now) }
        journal(app, "helper: \"does not answer\" notice " + if (shown) "shown" else "not shown (notifications or the pump channel off)")
    }

    // MARK: - Small file

    private fun writeGuard(app: Context, g: ModBtHelperRules.AutoGuard) {
        writeFile(app) { o -> ModBtHelperRules.guardTo(g, o) }
    }

    private fun lastAutoJson(l: LastAuto) = JSONObject().apply {
        put("at", l.atMs)
        put("mode", l.mode.name)
        l.verdict?.let { put("verdict", it.name) }
        l.fail?.let { put("fail", it.name) }
    }

    /**
     * null - none or not readable. A record with neither a verdict nor a failure (build 44's start of the hour's rest,
     * its flag `rest` not read) means nothing now: none.
     */
    private fun lastAutoFrom(o: JSONObject): LastAuto? = try {
        LastAuto(
            atMs = o.getLong("at"),
            mode = Mode.valueOf(o.optString("mode", Mode.AUTO.name)),
            verdict = o.optString("verdict", "").takeIf { it.isNotEmpty() }?.let { Verdict.valueOf(it) },
            fail = o.optString("fail", "").takeIf { it.isNotEmpty() }?.let { ModBtHelperRules.Fail.valueOf(it) },
        ).takeIf { it.verdict != null || it.fail != null }
    } catch (_: Throwable) {
        null
    }

    private fun stateFile(app: Context) = File(File(app.noBackupFilesDir, PumpBtStore.DIR), STATE_FILE)

    /** Background thread ([io] or [fast]; one at a time - [fileLock]). */
    private fun readFile(app: Context): JSONObject = synchronized(fileLock) {
        try {
            val f = stateFile(app)
            if (f.isFile) JSONObject(f.readText(Charsets.UTF_8)) else JSONObject()
        } catch (_: Throwable) {
            JSONObject()
        }
    }

    private fun writeFile(app: Context, change: (JSONObject) -> Unit) = synchronized(fileLock) {
        val o = readFile(app)
        change(o)
        val f = stateFile(app)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, "$STATE_FILE.tmp")
        tmp.writeText(o.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    private fun lastJson(l: LastCheck) = JSONObject().apply {
        put("at", l.atMs)
        put("verdict", l.verdict.name)
        put("off", l.offAfterMs ?: -1L)
        put("on", l.onAfterMs ?: -1L)
        put("delayed", l.delayed)
        put("newer", l.helperNewer)
    }

    private fun lastFrom(o: JSONObject): LastCheck? = try {
        LastCheck(
            atMs = o.getLong("at"),
            verdict = Verdict.valueOf(o.getString("verdict")),
            offAfterMs = o.optLong("off", -1L).takeIf { it >= 0 },
            onAfterMs = o.optLong("on", -1L).takeIf { it >= 0 },
            delayed = o.optBoolean("delayed", false),
            helperNewer = o.optBoolean("newer", false),
        )
    } catch (_: Throwable) {
        null
    }

    /** A `helper:` line to the link journal and to logcat (no addresses or values in them; the trial reads logcat). */
    private fun journal(app: Context, line: String) {
        PumpBtJournal.init(app)
        PumpBtJournal.add(line)
        PumpBtLog.i(line)
    }
}

/**
 * The helper install session's status ([ModBtHelper.installStatus]). Not exported: only our own explicit PendingIntent
 * (the session's commit) reaches it.
 */
class ModBtHelperInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ModBtHelper.ACTION_INSTALL) return
        try {
            ModBtHelper.installStatus(context, intent)
        } catch (t: Throwable) {
            PumpBtLog.w("helper install status failed (${t.javaClass.simpleName})")
        }
    }
}
