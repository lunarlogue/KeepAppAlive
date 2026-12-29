package app.keepalive.studio.clone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserManager
import android.provider.Settings

data class CloneProfile(
    val label: String,
    val sourcePackage: String,
    val cloneId: String,
    val method: String
)

class CloneManager(private val context: Context) {

    val configuredClones: List<CloneProfile> = listOf(
        CloneProfile(
            label = "Roblox Alt",
            sourcePackage = "com.roblox.client",
            cloneId = "com.roblox.client#u11",
            method = "work_profile"
        ),
        CloneProfile(
            label = "Roblox Alt",
            sourcePackage = "com.roblox.client",
            cloneId = "com.roblox.client#u10",
            method = "work_profile"
        )
    )

    fun hasSecondaryProfile(): Boolean {
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        return userManager.userProfiles.any { it != Process.myUserHandle() }
    }

    fun listProfileCount(): Int {
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        return userManager.userProfiles.size
    }

    fun launchInSecondaryProfile(packageName: String): Boolean {
        val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        val secondary = userManager.userProfiles.firstOrNull { it != Process.myUserHandle() }
            ?: return false
        val activity = launcherApps.getActivityList(packageName, secondary).firstOrNull()
            ?: return false
        return try {
            launcherApps.startMainActivity(activity.componentName, secondary, null, null)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun buildShizukuInstallCommand(packageName: String, userId: Int = 10): String {
        return "pm install-existing --user $userId $packageName"
    }

    fun copyToClipboard(label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun openDeveloperSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            )
        }
    }
}
