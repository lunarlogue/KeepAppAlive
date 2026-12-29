package app.keepalive.studio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.keepalive.studio.clone.CloneManager
import app.keepalive.studio.service.GuardRuntimeState
import app.keepalive.studio.service.KeepAliveService
import kotlinx.coroutines.delay

data class InstalledAppEntry(
    val label: String,
    val packageName: String,
    val isFavorite: Boolean,
    val defaultWakeLock: String = "partial",
    val defaultWifiLock: String = "high_perf",
    val defaultIntervalMs: Long = 15000L,
    val defaultAutoRelaunch: Boolean = false
)

class MainActivity : ComponentActivity() {

    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KeepAliveService.hydrateStateFromPrefs(this)

        setContent {
            val darkTheme = isSystemInDarkTheme()
            val colorScheme = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && darkTheme ->
                    dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    dynamicLightColorScheme(this)
                darkTheme -> darkColorScheme()
                else -> lightColorScheme()
            }

            MaterialTheme(colorScheme = colorScheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    KeepAliveAppScreen(
                        resumeTick = resumeTick,
                        installedApps = remember { loadInstalledApps() },
                        cloneManager = remember { CloneManager(this) },
                        onStartGuard = { entry, wakeMode, wifiMode, autoRelaunch ->
                            startGuard(entry, wakeMode, wifiMode, autoRelaunch)
                        },
                        onStopGuard = { stopGuard() },
                        onOpenApp = { pkg -> launchPackage(pkg) },
                        onRequestBatteryExemption = { requestBatteryExemption() },
                        onOpenUsageAccess = { openUsageAccessSettings() },
                        onOpenOverlaySettings = { openOverlaySettings() },
                        onOpenAppDetails = { openAppInfoSettings() },
                        checkBatteryExempt = { isIgnoringBatteryOptimizations() },
                        checkUsageAccess = { KeepAliveService.hasUsageStatsPermission(this) },
                        checkOverlay = { Settings.canDrawOverlays(this) },
                        checkNotifications = { hasNotificationPermission() }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick += 1
    }

    private fun loadInstalledApps(): List<InstalledAppEntry> {
        val favoriteMap = KeepAliveService.configuredProfiles.associateBy { it.packageName }
        val pm = packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = pm.queryIntentActivities(launchIntent, 0)
        val discovered = resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == packageName) return@mapNotNull null
                val fav = favoriteMap[pkg]
                InstalledAppEntry(
                    label = info.loadLabel(pm).toString().ifBlank { pkg },
                    packageName = pkg,
                    isFavorite = fav != null,
                    defaultWakeLock = fav?.wakeLockMode ?: "partial",
                    defaultWifiLock = fav?.wifiLockMode ?: "high_perf",
                    defaultIntervalMs = fav?.watchdogIntervalMs ?: 15000L,
                    defaultAutoRelaunch = fav?.autoRelaunch ?: false
                )
            }
            .distinctBy { it.packageName }

        // Ensure configured favorites (e.g. Roblox) stay visible even if package not installed yet
        val existingPkgs = discovered.map { it.packageName }.toSet()
        val missingFavorites = KeepAliveService.configuredProfiles
            .filter { it.packageName !in existingPkgs }
            .map { fav ->
                InstalledAppEntry(
                    label = fav.label,
                    packageName = fav.packageName,
                    isFavorite = true,
                    defaultWakeLock = fav.wakeLockMode,
                    defaultWifiLock = fav.wifiLockMode,
                    defaultIntervalMs = fav.watchdogIntervalMs,
                    defaultAutoRelaunch = fav.autoRelaunch
                )
            }

        return (missingFavorites + discovered).sortedWith(
            compareByDescending<InstalledAppEntry> { it.isFavorite }.thenBy { it.label.lowercase() }
        )
    }

    private fun startGuard(
        entry: InstalledAppEntry,
        wakeMode: String,
        wifiMode: String,
        autoRelaunch: Boolean
    ) {
        val intent = Intent(this, KeepAliveService::class.java).apply {
            action = KeepAliveService.ACTION_START
            putExtra(KeepAliveService.EXTRA_LABEL, entry.label)
            putExtra(KeepAliveService.EXTRA_PACKAGE, entry.packageName)
            putExtra(KeepAliveService.EXTRA_WAKE_LOCK_MODE, wakeMode)
            putExtra(KeepAliveService.EXTRA_WIFI_LOCK_MODE, wifiMode)
            putExtra(KeepAliveService.EXTRA_INTERVAL_MS, entry.defaultIntervalMs)
            putExtra(KeepAliveService.EXTRA_AUTO_RELAUNCH, autoRelaunch)
            putExtra(KeepAliveService.EXTRA_TITLE, "Keeping ${entry.label} active")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun stopGuard() {
        startService(Intent(this, KeepAliveService::class.java).apply {
            action = KeepAliveService.ACTION_STOP
        })
    }

    private fun launchPackage(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Toast.makeText(this, "$pkg is not installed on this device", Toast.LENGTH_SHORT).show()
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun requestBatteryExemption() {
        if (!isIgnoringBatteryOptimizations()) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun openUsageAccessSettings() {
        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    }

    private fun openOverlaySettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
        )
    }

    private fun openAppInfoSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
    }
}

@Composable
private fun KeepAliveAppScreen(
    resumeTick: Int,
    installedApps: List<InstalledAppEntry>,
    cloneManager: CloneManager,
    onStartGuard: (InstalledAppEntry, String, String, Boolean) -> Unit,
    onStopGuard: () -> Unit,
    onOpenApp: (String) -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenUsageAccess: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    checkBatteryExempt: () -> Boolean,
    checkUsageAccess: () -> Boolean,
    checkOverlay: () -> Boolean,
    checkNotifications: () -> Boolean
) {
    val guardState by KeepAliveService.state.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }

    var wakeMode by remember { mutableStateOf("partial") }
    var wifiMode by remember { mutableStateOf("high_perf") }
    var autoRelaunch by remember { mutableStateOf(false) }

    var notifGranted by remember(resumeTick) { mutableStateOf(checkNotifications()) }
    var batteryExempt by remember(resumeTick) { mutableStateOf(checkBatteryExempt()) }
    var usageGranted by remember(resumeTick) { mutableStateOf(checkUsageAccess()) }
    var overlayGranted by remember(resumeTick) { mutableStateOf(checkOverlay()) }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Lock, contentDescription = null) },
                    label = { Text("Apps") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Share, contentDescription = null) },
                    label = { Text("Cloner") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Setup") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            when (selectedTab) {
                0 -> AppsTabContent(
                    guardState = guardState,
                    apps = installedApps,
                    searchQuery = searchQuery,
                    favoritesOnly = favoritesOnly,
                    wakeMode = wakeMode,
                    wifiMode = wifiMode,
                    autoRelaunch = autoRelaunch,
                    onSearchChange = { searchQuery = it },
                    onFavoritesOnlyChange = { favoritesOnly = it },
                    onWakeModeChange = { wakeMode = it },
                    onWifiModeChange = { wifiMode = it },
                    onAutoRelaunchChange = { autoRelaunch = it },
                    onStart = { entry ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        onStartGuard(entry, wakeMode, wifiMode, autoRelaunch)
                    },
                    onStop = onStopGuard,
                    onOpenApp = onOpenApp
                )
                1 -> ClonerTabContent(
                    cloneManager = cloneManager,
                    apps = installedApps
                )
                2 -> SetupTabContent(
                    notifGranted = notifGranted,
                    batteryExempt = batteryExempt,
                    usageGranted = usageGranted,
                    overlayGranted = overlayGranted,
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onRequestBattery = onRequestBatteryExemption,
                    onOpenUsage = onOpenUsageAccess,
                    onOpenOverlay = onOpenOverlaySettings,
                    onOpenAppInfo = onOpenAppDetails
                )
            }
        }
    }
}

@Composable
private fun AppsTabContent(
    guardState: GuardRuntimeState,
    apps: List<InstalledAppEntry>,
    searchQuery: String,
    favoritesOnly: Boolean,
    wakeMode: String,
    wifiMode: String,
    autoRelaunch: Boolean,
    onSearchChange: (String) -> Unit,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    onWakeModeChange: (String) -> Unit,
    onWifiModeChange: (String) -> Unit,
    onAutoRelaunchChange: (Boolean) -> Unit,
    onStart: (InstalledAppEntry) -> Unit,
    onStop: () -> Unit,
    onOpenApp: (String) -> Unit
) {
    var elapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(guardState.isRunning, guardState.startedAtMs) {
        while (guardState.isRunning && guardState.startedAtMs > 0L) {
            elapsedSec = ((System.currentTimeMillis() - guardState.startedAtMs) / 1000L).coerceAtLeast(0L)
            delay(1000L)
        }
        if (!guardState.isRunning) elapsedSec = 0L
    }

    val filtered = remember(apps, searchQuery, favoritesOnly) {
        val q = searchQuery.trim().lowercase()
        apps.filter { app ->
            if (favoritesOnly && !app.isFavorite) return@filter false
            if (q.isEmpty()) return@filter true
            app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "KeepAlive Studio",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Keep games and tools like Roblox alive using foreground services and wake locks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (guardState.isRunning && guardState.activePackage != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Guarding ${guardState.activeLabel ?: guardState.activePackage}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Uptime ${formatElapsed(elapsedSec)} · Wake: ${guardState.wakeLockMode} · Wi-Fi: ${guardState.wifiLockMode}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            IconButton(onClick = onStop) {
                                Icon(Icons.Default.Close, contentDescription = "Stop Guard")
                            }
                        }
                        Text(
                            text = guardState.lastStatus,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onOpenApp(guardState.activePackage!!) }) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Open App")
                            }
                            OutlinedButton(onClick = onStop) {
                                Text("Stop Guard")
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Guard profile for next launch", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = wakeMode == "partial",
                            onClick = { onWakeModeChange("partial") },
                            label = { Text("CPU Lock") }
                        )
                        FilterChip(
                            selected = wakeMode == "dim",
                            onClick = { onWakeModeChange("dim") },
                            label = { Text("Screen Dim") }
                        )
                        FilterChip(
                            selected = wakeMode == "none",
                            onClick = { onWakeModeChange("none") },
                            label = { Text("No Lock") }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Wi-Fi low-latency lock", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Prevents Wi-Fi radio sleep during idle",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = wifiMode != "none",
                            onCheckedChange = { onWifiModeChange(if (it) "high_perf" else "none") }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Watchdog auto-relaunch", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Needs Usage Access + Overlay permissions",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = autoRelaunch, onCheckedChange = onAutoRelaunchChange)
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search installed apps or package ID") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !favoritesOnly,
                    onClick = { onFavoritesOnlyChange(false) },
                    label = { Text("All (${apps.size})") }
                )
                FilterChip(
                    selected = favoritesOnly,
                    onClick = { onFavoritesOnlyChange(true) },
                    label = { Text("Configured (${apps.count { it.isFavorite }})") }
                )
            }
        }

        items(filtered, key = { it.packageName }) { app ->
            val isGuarded = guardState.isRunning && guardState.activePackage == app.packageName
            Card(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                if (app.isFavorite) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.secondaryContainer
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = app.label.take(1).uppercase(),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = isGuarded,
                        onCheckedChange = { checked ->
                            if (checked) onStart(app) else onStop()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ClonerTabContent(
    cloneManager: CloneManager,
    apps: List<InstalledAppEntry>
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasSecondary = remember { cloneManager.hasSecondaryProfile() }
    val profileCount = remember { cloneManager.listProfileCount() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "App Cloner",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Detected Android user profiles: $profileCount. For Roblox, use Work Profile or Shizuku multi-user to keep APK signatures intact.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!hasSecondary) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("No secondary Work Profile detected", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Create a Work Profile (via Shelter/Island) or enable Wireless Debugging for Shizuku multi-user, then copy the install command below.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedButton(onClick = { cloneManager.openDeveloperSettings() }) {
                            Text("Open Developer Options")
                        }
                    }
                }
            }
        }

        if (cloneManager.configuredClones.isNotEmpty()) {
            item {
                Text("Configured Clone Profiles", style = MaterialTheme.typography.titleMedium)
            }
            items(cloneManager.configuredClones) { clone ->
                Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(clone.label, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${clone.cloneId} · ${clone.method}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val launched = cloneManager.launchInSecondaryProfile(clone.sourcePackage)
                                if (!launched) {
                                    Toast.makeText(
                                        context,
                                        "No secondary profile found with ${clone.sourcePackage}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }) {
                                Text("Launch Clone")
                            }
                            OutlinedButton(onClick = {
                                val cmd = cloneManager.buildShizukuInstallCommand(clone.sourcePackage)
                                cloneManager.copyToClipboard("Shizuku Clone Command", cmd)
                                Toast.makeText(context, "Copied: $cmd", Toast.LENGTH_SHORT).show()
                            }) {
                                Text("Copy ADB Cmd")
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            Text("Quick Clone Commands", style = MaterialTheme.typography.titleMedium)
        }

        items(apps.take(20), key = { "clone-" + it.packageName }) { app ->
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(app.label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(onClick = {
                        val cmd = cloneManager.buildShizukuInstallCommand(app.packageName)
                        cloneManager.copyToClipboard("Clone Command", cmd)
                        Toast.makeText(context, "Copied: $cmd", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Copy Cmd")
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupTabContent(
    notifGranted: Boolean,
    batteryExempt: Boolean,
    usageGranted: Boolean,
    overlayGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onRequestBattery: () -> Unit,
    onOpenUsage: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAppInfo: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Permissions & Setup",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Grant these Android settings so foreground wake locks and watchdog relaunch work reliably.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            PermissionActionCard(
                title = "Post Notifications",
                subtitle = "Required on Android 13+ to show the active keep-alive notification.",
                granted = notifGranted,
                buttonLabel = "Allow",
                onClick = onRequestNotifications
            )
        }
        item {
            PermissionActionCard(
                title = "Ignore Battery Optimizations",
                subtitle = "Prevents Doze standby from pausing KeepAlive wake locks.",
                granted = batteryExempt,
                buttonLabel = "Exempt",
                onClick = onRequestBattery
            )
        }
        item {
            PermissionActionCard(
                title = "Usage Access",
                subtitle = "Lets the watchdog detect whether your guarded app stopped running.",
                granted = usageGranted,
                buttonLabel = "Open",
                onClick = onOpenUsage
            )
        }
        item {
            PermissionActionCard(
                title = "Display Over Other Apps",
                subtitle = "Required to relaunch an evicted app automatically from the background.",
                granted = overlayGranted,
                buttonLabel = "Open",
                onClick = onOpenOverlay
            )
        }

        item {
            Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Vendor Steps · ${KeepAliveService.oemVendorName}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    KeepAliveService.oemSetupSteps.forEachIndexed { idx, step ->
                        Text(
                            text = "${idx + 1}. $step",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(onClick = onOpenAppInfo) {
                        Text("Open KeepAlive App Info")
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionActionCard(
    title: String,
    subtitle: String,
    granted: Boolean,
    buttonLabel: String,
    onClick: () -> Unit
) {
    Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (granted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        "Granted",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                Button(onClick = onClick) {
                    Text(buttonLabel)
                }
            }
        }
    }
}

private fun formatElapsed(totalSeconds: Long): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) String.format("%02d:%02d:%02d", h, m, s)
    else String.format("%02d:%02d", m, s)
}
