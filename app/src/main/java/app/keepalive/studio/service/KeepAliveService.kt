package app.keepalive.studio.service

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationCompat
import app.keepalive.studio.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TargetAppProfile(
    val label: String,
    val packageName: String,
    val wakeLockMode: String = "partial",
    val wifiLockMode: String = "high_perf",
    val watchdogIntervalMs: Long = 15000L,
    val autoRelaunch: Boolean = false,
    val notificationTitle: String = ""
)

data class GuardRuntimeState(
    val isRunning: Boolean = false,
    val activePackage: String? = null,
    val activeLabel: String? = null,
    val wakeLockMode: String = "partial",
    val wifiLockMode: String = "high_perf",
    val autoRelaunch: Boolean = false,
    val watchdogIntervalMs: Long = 15000L,
    val startedAtMs: Long = 0L,
    val cpuLockHeld: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val lastStatus: String = "Idle",
    val relaunchCount: Int = 0
)

class KeepAliveService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wakeLockController: WakeLockController

    private var activePackage: String = "com.roblox.client"
    private var activeLabel: String = "Roblox"
    private var wakeLockMode: String = "partial"
    private var wifiLockMode: String = "high_perf"
    private var watchdogIntervalMs: Long = 15000L
    private var autoRelaunch: Boolean = true
    private var customTitle: String = "Keeping Roblox active"
    private var startedAtMs: Long = 0L
    private var lastRelaunchAtMs: Long = 0L
    private var relaunchCount: Int = 0

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val statusMessage = checkTargetHealth()
            updateState(statusMessage)
            updateNotification(statusMessage)
            handler.postDelayed(this, watchdogIntervalMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        wakeLockController = WakeLockController(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopGuard()
            return START_NOT_STICKY
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (intent != null) {
            activePackage = intent.getStringExtra(EXTRA_PACKAGE)
                ?: prefs.getString(KEY_PACKAGE, activePackage)
                ?: activePackage
            activeLabel = intent.getStringExtra(EXTRA_LABEL)
                ?: prefs.getString(KEY_LABEL, activeLabel)
                ?: activeLabel
            wakeLockMode = intent.getStringExtra(EXTRA_WAKE_LOCK_MODE)
                ?: prefs.getString(KEY_WAKE_LOCK, wakeLockMode)
                ?: "partial"
            wifiLockMode = intent.getStringExtra(EXTRA_WIFI_LOCK_MODE)
                ?: prefs.getString(KEY_WIFI_LOCK, wifiLockMode)
                ?: "high_perf"
            watchdogIntervalMs = intent.getLongExtra(
                EXTRA_INTERVAL_MS,
                prefs.getLong(KEY_INTERVAL_MS, watchdogIntervalMs)
            ).coerceAtLeast(10000L)
            autoRelaunch = intent.getBooleanExtra(
                EXTRA_AUTO_RELAUNCH,
                prefs.getBoolean(KEY_AUTO_RELAUNCH, autoRelaunch)
            )
            customTitle = intent.getStringExtra(EXTRA_TITLE)
                ?: prefs.getString(KEY_TITLE, "")
                ?: ""
        } else {
            // Sticky restart after OS process eviction: restore last active guard
            if (!prefs.getBoolean(KEY_RUNNING, false)) {
                stopSelf()
                return START_NOT_STICKY
            }
            activePackage = prefs.getString(KEY_PACKAGE, activePackage) ?: activePackage
            activeLabel = prefs.getString(KEY_LABEL, activeLabel) ?: activeLabel
            wakeLockMode = prefs.getString(KEY_WAKE_LOCK, wakeLockMode) ?: "partial"
            wifiLockMode = prefs.getString(KEY_WIFI_LOCK, wifiLockMode) ?: "high_perf"
            watchdogIntervalMs = prefs.getLong(KEY_INTERVAL_MS, watchdogIntervalMs).coerceAtLeast(10000L)
            autoRelaunch = prefs.getBoolean(KEY_AUTO_RELAUNCH, autoRelaunch)
            customTitle = prefs.getString(KEY_TITLE, "") ?: ""
        }

        if (startedAtMs == 0L) {
            startedAtMs = System.currentTimeMillis()
        }

        prefs.edit()
            .putBoolean(KEY_RUNNING, true)
            .putString(KEY_PACKAGE, activePackage)
            .putString(KEY_LABEL, activeLabel)
            .putString(KEY_WAKE_LOCK, wakeLockMode)
            .putString(KEY_WIFI_LOCK, wifiLockMode)
            .putLong(KEY_INTERVAL_MS, watchdogIntervalMs)
            .putBoolean(KEY_AUTO_RELAUNCH, autoRelaunch)
            .putString(KEY_TITLE, customTitle)
            .putLong(KEY_STARTED_AT, startedAtMs)
            .apply()

        val initialText = "Guarding $activeLabel ($activePackage)"
        val notification = buildNotification(initialText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        wakeLockController.acquireCpuLock(wakeLockMode)
        wakeLockController.acquireWifiLock(wifiLockMode)
        updateState("Active · CPU lock: $wakeLockMode · Wi-Fi: $wifiLockMode")

        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, watchdogIntervalMs)
        return START_STICKY
    }

    private fun checkTargetHealth(): String {
        if (!hasUsageStatsPermission(this)) {
            return "Foreground lock active · Grant Usage Access to monitor $activeLabel"
        }
        val activeRecently = isAppActiveRecently(activePackage)
        if (activeRecently) {
            return "$activeLabel active in recent foreground/background window"
        }
        if (!autoRelaunch) {
            return "$activeLabel moved idle · Wake locks held (auto-relaunch off)"
        }
        val canOverlay = Settings.canDrawOverlays(this)
        val now = System.currentTimeMillis()
        if (!canOverlay) {
            return "Grant Display Over Other Apps to allow auto-relaunch"
        }
        if (now - lastRelaunchAtMs < MIN_RELAUNCH_COOLDOWN_MS) {
            return "Cooldown active before checking $activeLabel again"
        }
        return if (relaunchTarget(activePackage)) {
            lastRelaunchAtMs = now
            relaunchCount += 1
            "Relaunched $activeLabel (count: $relaunchCount)"
        } else {
            "Could not resolve launch intent for $activePackage"
        }
    }

    private fun isAppActiveRecently(targetPackage: String): Boolean {
        return try {
            val usageStats = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val start = end - (watchdogIntervalMs * 2).coerceAtLeast(60000L)
            val events = usageStats.queryEvents(start, end)
            val event = UsageEvents.Event()
            var lastEventType = -1
            var lastEventTime = 0L

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.packageName == targetPackage && event.timeStamp >= lastEventTime) {
                    lastEventTime = event.timeStamp
                    lastEventType = event.eventType
                }
            }

            if (lastEventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                lastEventType == UsageEvents.Event.ACTIVITY_PAUSED
            ) {
                return true
            }

            val stats = usageStats.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - 300_000L, end)
            val entry = stats?.firstOrNull { it.packageName == targetPackage }
            entry != null && (end - entry.lastTimeUsed) <= (watchdogIntervalMs * 3).coerceAtLeast(90_000L)
        } catch (_: Throwable) {
            true
        }
    }

    private fun relaunchTarget(packageName: String): Boolean {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        return try {
            startActivity(launchIntent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun stopGuard() {
        handler.removeCallbacks(watchdogRunnable)
        wakeLockController.releaseAll()
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RUNNING, false)
            .putLong(KEY_STARTED_AT, 0L)
            .apply()
        _state.value = GuardRuntimeState()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateState(statusText: String) {
        _state.value = GuardRuntimeState(
            isRunning = true,
            activePackage = activePackage,
            activeLabel = activeLabel,
            wakeLockMode = wakeLockMode,
            wifiLockMode = wifiLockMode,
            autoRelaunch = autoRelaunch,
            watchdogIntervalMs = watchdogIntervalMs,
            startedAtMs = startedAtMs,
            cpuLockHeld = wakeLockController.isCpuLockHeld,
            wifiLockHeld = wakeLockController.isWifiLockHeld,
            lastStatus = statusText,
            relaunchCount = relaunchCount
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Background App Guard",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent status for active wake locks and guarded apps."
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(content: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(content))
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, KeepAliveService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val titleText = if (customTitle.isNotBlank()) customTitle else "Keeping $activeLabel active"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle(titleText)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop Guard", stopIntent)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(watchdogRunnable)
        wakeLockController.releaseAll()
        if (_state.value.isRunning) {
            _state.value = _state.value.copy(
                isRunning = false,
                cpuLockHeld = false,
                wifiLockHeld = false,
                lastStatus = "Stopped"
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "keepalive_guard_channel"
        const val NOTIFICATION_ID = 4101
        const val ACTION_START = "app.keepalive.studio.START"
        const val ACTION_STOP = "app.keepalive.studio.STOP"
        const val EXTRA_PACKAGE = "extra_package"
        const val EXTRA_LABEL = "extra_label"
        const val EXTRA_WAKE_LOCK_MODE = "extra_wake_lock_mode"
        const val EXTRA_WIFI_LOCK_MODE = "extra_wifi_lock_mode"
        const val EXTRA_INTERVAL_MS = "extra_interval_ms"
        const val EXTRA_AUTO_RELAUNCH = "extra_auto_relaunch"
        const val EXTRA_TITLE = "extra_title"

        private const val PREFS_NAME = "keepalive_guard_prefs"
        private const val KEY_RUNNING = "running"
        private const val KEY_PACKAGE = "package"
        private const val KEY_LABEL = "label"
        private const val KEY_WAKE_LOCK = "wake_lock"
        private const val KEY_WIFI_LOCK = "wifi_lock"
        private const val KEY_INTERVAL_MS = "interval_ms"
        private const val KEY_AUTO_RELAUNCH = "auto_relaunch"
        private const val KEY_TITLE = "title"
        private const val KEY_STARTED_AT = "started_at"
        private const val MIN_RELAUNCH_COOLDOWN_MS = 20_000L

        private val _state = MutableStateFlow(GuardRuntimeState())
        val state: StateFlow<GuardRuntimeState> = _state.asStateFlow()

        fun hydrateStateFromPrefs(context: Context) {
            if (_state.value.isRunning) return
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_RUNNING, false)) {
                _state.value = GuardRuntimeState(
                    isRunning = false,
                    activePackage = prefs.getString(KEY_PACKAGE, null),
                    activeLabel = prefs.getString(KEY_LABEL, null),
                    wakeLockMode = prefs.getString(KEY_WAKE_LOCK, "partial") ?: "partial",
                    wifiLockMode = prefs.getString(KEY_WIFI_LOCK, "high_perf") ?: "high_perf",
                    autoRelaunch = prefs.getBoolean(KEY_AUTO_RELAUNCH, false),
                    watchdogIntervalMs = prefs.getLong(KEY_INTERVAL_MS, 15000L),
                    lastStatus = "Tap switch to resume previous guard"
                )
            }
        }

        fun hasUsageStatsPermission(context: Context): Boolean {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }

        val configuredProfiles: List<TargetAppProfile> = listOf(
        TargetAppProfile(
            label = "Roblox",
            packageName = "com.roblox.client",
            wakeLockMode = "partial",
            wifiLockMode = "high_perf",
            watchdogIntervalMs = 15000L,
            autoRelaunch = true,
            notificationTitle = "Keeping Roblox active"
        ),
        TargetAppProfile(
            label = "Minecraft",
            packageName = "com.mojang.minecraftpe",
            wakeLockMode = "partial",
            wifiLockMode = "low_latency",
            watchdogIntervalMs = 30000L,
            autoRelaunch = false,
            notificationTitle = "Keeping Minecraft server live"
        ),
        TargetAppProfile(
            label = "Termux",
            packageName = "com.termux",
            wakeLockMode = "partial",
            wifiLockMode = "high_perf",
            watchdogIntervalMs = 20000L,
            autoRelaunch = true,
            notificationTitle = "Termux session guard"
        )
        )

        val oemVendorName: String = "Samsung (One UI 6/7)"
        val oemSetupSteps: List<String> = listOf(
            "Open Settings > Device care > Battery > Background usage limits.",
            "Turn off \"Put unused apps to sleep\" or add both KeepAlive and Roblox to \"Never sleeping apps\".",
            "Open Roblox App Info > Battery > select \"Unrestricted\".",
            "In Recents, tap the Roblox icon and choose \"Keep open\" (padlock icon)."
        )
    }
}
