package app.kerneltuner.sys

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import app.kerneltuner.R
import app.kerneltuner.core.BatteryGuard
import app.kerneltuner.core.MonitorConfig
import app.kerneltuner.core.Reconciler
import app.kerneltuner.core.Snapshot
import app.kerneltuner.core.Telemetry
import app.kerneltuner.hw.Hardware
import app.kerneltuner.ui.MainActivity

/** Starts and stops the monitor service to match the settings. Both features default to off, so by default nothing runs. */
object Monitor {
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        try {
            if (Store(app).monitor.anyOn) app.startForegroundService(Intent(app, MonitorService::class.java))
            else app.stopService(Intent(app, MonitorService::class.java))
        } catch (_: Throwable) {
            // Starting a foreground service can be refused in some background states; the next app open retries.
        }
    }
}

/**
 * One light foreground service for the heat guard and the status notification. It sleeps between ticks, reads
 * everything in one batched call, stops sampling for the notification while the screen is off, and does not
 * exist at all when both features are off.
 */
class MonitorService : Service() {
    companion object {
        private const val ID = 200
        private const val CH_PUBLIC = "monitor_public"
        private const val CH_SECRET = "monitor_secret"
        private const val GUARD_ON_MS = 10_000L
        private const val GUARD_OFF_MS = 30_000L
        private const val REASSERT_EVERY = 6
    }

    private lateinit var thread: HandlerThread
    private lateinit var h: Handler
    private lateinit var store: Store
    private val fs = AppFs()
    private var hw: Hardware? = null
    private var sampler: Sampler? = null
    private var cfg = MonitorConfig()
    private var lastGuardMs = 0L
    private var guardTicks = 0
    private var started = false
    private var lastTitle = ""

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            h.removeCallbacks(tick)
            h.post(tick)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val next = try { step() } catch (_: Throwable) { 15_000L }
            if (next > 0) h.postDelayed(this, next)
        }
    }

    private fun screenOn() = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        thread = HandlerThread("kt-monitor", android.os.Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        h = Handler(thread.looper)
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        cfg = store.monitor
        if (!cfg.anyOn) { stopSelf(); return START_NOT_STICKY }
        postForeground(null)
        if (!started) {
            started = true
            registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
        }
        h.removeCallbacks(tick)
        h.post { releaseIfGuardOff(); lastTitle = "" }
        h.post(tick)
        return START_STICKY
    }

    override fun onDestroy() {
        h.removeCallbacks(tick)
        if (started) try { unregisterReceiver(screen) } catch (_: Throwable) { }
        // Give the speed limits back before leaving. Run on the worker so the shell call never blocks the main thread.
        val t = Thread { try { Guard.apply(applicationContext, 0, hw, fs) } catch (_: Throwable) { } }
        t.start()
        thread.quitSafely()
        super.onDestroy()
    }

    private fun ensureHw(): Hardware? {
        hw?.let { return it }
        if (!Root.available()) return null
        val d = HwProbe.detect(this, fs)
        hw = d
        sampler = Sampler(this, d)
        return d
    }

    private fun releaseIfGuardOff() {
        if (!cfg.guardOn && (store.guardLevel > 0 || store.guardClusters.isNotEmpty())) {
            Guard.apply(applicationContext, 0, ensureHw(), fs)
        }
    }

    /** One pass. Returns the delay until the next one, 0 to stop ticking until the screen comes back on. */
    private fun step(): Long {
        cfg = store.monitor
        if (!cfg.anyOn) { stopSelf(); return 0 }
        val on = screenOn()
        val now = android.os.SystemClock.elapsedRealtime()
        var reading: app.kerneltuner.core.Reading? = null
        if (cfg.guardOn && now - lastGuardMs >= (if (on) GUARD_ON_MS else GUARD_OFF_MS) - 500) {
            lastGuardMs = now
            val t = Sampler.battTempC(this, fs)
            if (t != null) {
                val prev = store.guardLevel
                val lvl = BatteryGuard.level(t, prev, cfg)
                guardTicks++
                // Re-assert about once a minute while capping, in case the system reset something.
                if (lvl != prev || (lvl > 0 && guardTicks % REASSERT_EVERY == 0)) {
                    ensureHw()?.let { Guard.apply(applicationContext, lvl, it, fs) }
                }
                if (!cfg.notifOn) updateGuardNotice(lvl, t)
            }
        } else if (!cfg.guardOn) releaseIfGuardOff()
        if (cfg.notifOn) {
            if (!on) return if (cfg.guardOn) GUARD_OFF_MS else 0   // screen off: no sampling, no updates
            val d = ensureHw()
            val s = sampler
            if (d != null && s != null) {
                reading = s.sample(cfg)
                postForeground(reading)
            } else postForeground(null)
            return cfg.intervalSec * 1000L
        }
        return if (on) GUARD_ON_MS else GUARD_OFF_MS
    }

    private fun updateGuardNotice(level: Int, tempC: Double) {
        val title = "Heat guard on: battery ${"%.1f".format(java.util.Locale.US, tempC)} C" + if (level > 0) " (limiting)" else ""
        if (title == lastTitle) return
        lastTitle = title
        postForeground(null, title, BatteryGuard.describe(level, cfg))
    }

    private fun postForeground(r: app.kerneltuner.core.Reading?, titleOverride: String? = null, textOverride: String? = null) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val secretLock = !cfg.lockScreen
        val ch = if (secretLock) CH_SECRET else CH_PUBLIC
        nm.createNotificationChannel(NotificationChannel(CH_PUBLIC, "Status (visible on lock screen)", NotificationManager.IMPORTANCE_LOW).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC; setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_SECRET, "Status (hidden on lock screen)", NotificationManager.IMPORTANCE_LOW).apply {
            lockscreenVisibility = Notification.VISIBILITY_SECRET; setShowBadge(false)
        })
        val b = Notification.Builder(this, ch)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setVisibility(if (secretLock) Notification.VISIBILITY_SECRET else Notification.VISIBILITY_PUBLIC)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        if (cfg.notifOn) {
            val text = if (r != null) Telemetry.lines(cfg.fields, r) else emptyList()
            b.setContentTitle(if (r != null) Telemetry.title(cfg.fields, r) else "Kernel Tuner status")
            if (text.isNotEmpty()) b.setContentText(text.first()).setStyle(Notification.BigTextStyle().bigText(text.joinToString("\n")))
            val it = r?.let { Telemetry.iconText(cfg.icon, it) }
            if (it != null) b.setSmallIcon(StatusIcon.of(it)) else b.setSmallIcon(R.drawable.ic_stat_tuner)
        } else {
            b.setSmallIcon(R.drawable.ic_stat_tuner)
            b.setContentTitle(titleOverride ?: "Heat guard on")
            b.setContentText(textOverride ?: "Watching the battery temperature")
        }
        val n = b.build()
        // First call turns the service into a foreground one; later calls just update the same notification.
        if (!fgDone) {
            if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
            fgDone = true
        } else nm.notify(ID, n)
    }

    private var fgDone = false
}

/** Applies the heat guard level through the same planner/whitelist/verify path as every other CPU limit. */
object Guard {
    @Synchronized
    fun apply(ctx: Context, level: Int, hw: Hardware?, fs: AppFs) {
        val store = Store(ctx)
        if (hw == null || !Root.available()) return
        val stock = store.stock?.takeIf { it.bootId == store.bootId() }?.settings
        if (stock == null && level > 0) {
            // Early in boot the boot pass may still be recording what stock is: wait, then try again on the next tick.
            if (android.os.SystemClock.elapsedRealtime() < 150_000L) return
            // Remember what stock is before we lower anything, exactly like the boot pass does.
            store.stock = StockSnapshot(store.bootId(), HwProbe.withStockCache(ctx, Snapshot.read(fs, hw)))
        }
        val st = store.stock?.takeIf { it.bootId == store.bootId() }?.settings
        val prev = store.guardClusters
        val capped = Reconciler.cappedIds(hw, level)
        store.guardLevel = level
        store.guardClusters = prev + capped
        val want = Reconciler.effective(hw, store.held?.settings, st, level, store.guardClusters)
        val ops = Reconciler.fixups(hw, want, fs)
        if (ops.isNotEmpty()) Applier.write(fs, ops)
        if (level == 0) store.guardClusters = emptySet()
        if (level > 0) Reconcile.schedule(ctx)
    }
}
