package app.keepalive.studio.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

class WakeLockController(context: Context) {

    private val powerManager =
        context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    val isCpuLockHeld: Boolean
        get() = cpuWakeLock?.isHeld == true

    val isWifiLockHeld: Boolean
        get() = wifiLock?.isHeld == true

    fun acquireCpuLock(mode: String = "partial", timeoutMs: Long = 10 * 60 * 60 * 1000L) {
        if (mode == "none") {
            releaseCpuLock()
            return
        }
        releaseCpuLock()
        val level = if (mode == "dim") {
            @Suppress("DEPRECATION")
            PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE
        } else {
            PowerManager.PARTIAL_WAKE_LOCK
        }
        val lock = powerManager.newWakeLock(level, "KeepAliveStudio::CpuGuardLock")
        lock.setReferenceCounted(false)
        lock.acquire(timeoutMs)
        cpuWakeLock = lock
    }

    fun acquireWifiLock(modeName: String = "high_perf") {
        if (modeName == "none") {
            releaseWifiLock()
            return
        }
        releaseWifiLock()
        val mode = when {
            modeName == "low_latency" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else -> {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
        }
        val lock = wifiManager.createWifiLock(mode, "KeepAliveStudio::WifiGuardLock")
        lock.setReferenceCounted(false)
        lock.acquire()
        wifiLock = lock
    }

    private fun releaseCpuLock() {
        try {
            cpuWakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
            // Safe guard if OS revoked lock during deep sleep
        }
        cpuWakeLock = null
    }

    private fun releaseWifiLock() {
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
            // Safe guard if Wi-Fi was toggled off
        }
        wifiLock = null
    }

    fun releaseAll() {
        releaseCpuLock()
        releaseWifiLock()
    }
}
