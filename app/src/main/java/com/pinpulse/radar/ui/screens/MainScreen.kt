package com.pinpulse.radar.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pinpulse.radar.BuildConfig
import com.pinpulse.radar.data.AppPreferences
import com.pinpulse.radar.model.Group
import com.pinpulse.radar.model.User
import com.pinpulse.radar.ui.theme.DangerRed
import com.pinpulse.radar.ui.theme.PulseGreen
import com.pinpulse.radar.ui.theme.RadarBlue
import com.pinpulse.radar.ui.theme.RadarCardBg
import com.pinpulse.radar.ui.theme.RadarCardBorder
import com.pinpulse.radar.ui.theme.RadarDarkBg
import com.pinpulse.radar.ui.theme.TextMuted
import com.pinpulse.radar.ui.theme.TextPrimary
import com.pinpulse.radar.ui.theme.TextSecondary
import com.pinpulse.radar.ui.viewmodel.MainViewModel
import com.pinpulse.radar.ui.viewmodel.MapFilter
import com.pinpulse.radar.util.UpdateManager
import com.pinpulse.radar.util.UserAvatar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val currentUser by viewModel.currentUser.collectAsState()
    val visibleUsers by viewModel.visibleUsers.collectAsState()
    val friends by viewModel.friends.collectAsState()
    val groups by viewModel.groups.collectAsState()
    val pendingRequests by viewModel.pendingRequests.collectAsState()
    val hiddenFromGeneral by viewModel.hiddenFromGeneral.collectAsState()
    val mapStyle by viewModel.mapStyle.collectAsState()
    val selfMarkerMode by viewModel.selfMarkerMode.collectAsState()
    val nearbyMarkerMode by viewModel.nearbyMarkerMode.collectAsState()
    val currentFilter by viewModel.currentFilter.collectAsState()
    val selectedPerson by viewModel.selectedPerson.collectAsState()
    val userTrails by viewModel.userTrails.collectAsState()
    val activeAlert by viewModel.activeAlert.collectAsState()
    val kickState by viewModel.kickState.collectAsState()
    val isSirenActive by com.pinpulse.radar.util.SirenHelper.isSirenActive.collectAsState()
    val isSirenPinDialogOpen by viewModel.isSirenPinDialogOpen.collectAsState()
    val showSubscriptionDialog by viewModel.showSubscriptionDialog.collectAsState()
    val showUpgradePlanDialog by viewModel.showUpgradePlanDialog.collectAsState()
    val showPrivacyPolicyDialog by viewModel.showPrivacyPolicyDialog.collectAsState()
    val relayStatus by viewModel.relayStatus.collectAsState()

    val prefs = remember { com.pinpulse.radar.data.AppPreferences(context) }
    var hasAcceptedPrivacy by remember { mutableStateOf(prefs.hasAcceptedPrivacyPolicy) }

    if (!hasAcceptedPrivacy) {
        if (isSirenActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(RadarDarkBg)
                    .statusBarsPadding()
            ) {
                ActiveSirenEmergencyBanner(
                    onStopSiren = { viewModel.stopSirenDirectly(context) },
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }
        } else {
            PrivacyPolicyDialog(
                isMandatoryAcceptance = true,
                onAccept = {
                    prefs.hasAcceptedPrivacyPolicy = true
                    hasAcceptedPrivacy = true
                },
                onDismiss = {}
            )
        }
        return
    }

    var activeTab by remember { mutableStateOf("map") } // "map", "friends", "groups"
    var showProfileDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showSosDialog by remember { mutableStateOf(false) }
    var centerTarget by remember { mutableStateOf<User?>(null) }

    var nowTick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            // Check subscription cutoff once per minute instead of every 1s to avoid continuous UI recomposition
            kotlinx.coroutines.delay(60_000L)
            nowTick = System.currentTimeMillis()
        }
    }

    // Enforce Account Status & Subscription Expiry Lock Screen (blocks entire app & cuts off user from radar)
    val meUser = currentUser
    val isCutOff = remember(meUser, nowTick) { meUser?.isAccountCutOff == true }
    if (meUser != null && isCutOff) {
        LaunchedEffect(meUser.id, meUser.accountStatus, meUser.subscriptionExpiresAt) {
            showSosDialog = false
            showProfileDialog = false
            showSettingsDialog = false
            viewModel.clearSelectedPerson()
            viewModel.cutOffExpiredOrLockedAccount()
        }
        Box(modifier = Modifier.fillMaxSize()) {
            AccountLockScreen(
                user = meUser,
                onSignOut = { viewModel.signOut() }
            )
            if (isSirenActive) {
                ActiveSirenEmergencyBanner(
                    onStopSiren = { viewModel.stopSirenDirectly(context) },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                )
            }
        }
        return
    }

    // Enforce Mandatory Update Screen (shows update screen, but allows user to skip to map)
    var dismissedMandatoryScreen by remember { mutableStateOf(false) }
    val updateState by viewModel.updateState.collectAsState()
    val isMandatoryEnforced = remember(updateState) {
        val appPrefs = AppPreferences(context)
        val minVer = appPrefs.getMinRequiredVersion()
        val isMinVerOutdated = minVer.isNotBlank() && UpdateManager.compareVersions(minVer, BuildConfig.VERSION_NAME)
        updateState.updateAvailable && (updateState.isMandatory || appPrefs.isMandatoryUpdateEnforced || isMinVerOutdated)
    }

    if (isMandatoryEnforced && !dismissedMandatoryScreen) {
        Box(modifier = Modifier.fillMaxSize()) {
            MandatoryUpdateScreen(
                updateState = updateState,
                onUpdateClick = {
                    val apkFile = UpdateManager.getDownloadedUpdateApk(context, updateState.latestVersion)
                    if (apkFile != null) {
                        UpdateManager.installApk(context, apkFile)
                    } else {
                        viewModel.downloadAndInstallUpdate(context)
                    }
                },
                onDismiss = { dismissedMandatoryScreen = true }
            )
            if (isSirenActive) {
                ActiveSirenEmergencyBanner(
                    onStopSiren = { viewModel.stopSirenDirectly(context) },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                )
            }
        }
        return
    }

    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current

    fun checkBgLocationGranted(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun checkBatteryIgnored(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true
        } else true
    }

    fun checkNotificationsGranted(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        } else {
            androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        }
    }

    var isBackgroundLocationGranted by remember { mutableStateOf(checkBgLocationGranted(context)) }
    var isBatteryIgnored by remember { mutableStateOf(checkBatteryIgnored(context)) }
    var isNotificationsGranted by remember { mutableStateOf(checkNotificationsGranted(context)) }
    var isGpsSwitchOn by remember { mutableStateOf(viewModel.isSystemGpsEnabled()) }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                isBackgroundLocationGranted = checkBgLocationGranted(context)
                isBatteryIgnored = checkBatteryIgnored(context)
                isNotificationsGranted = checkNotificationsGranted(context)
                isGpsSwitchOn = viewModel.isSystemGpsEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Periodically refresh GPS switch state and prompt 1-Tap Turn On Location on startup if off
    LaunchedEffect(Unit) {
        viewModel.checkForUpdates()
        val fineAlreadyGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val notifRuntimeGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!viewModel.isSystemGpsEnabled() &&
            !com.pinpulse.radar.util.SirenHelper.isCurrentlyPlaying() &&
            fineAlreadyGranted &&
            notifRuntimeGranted
        ) {
            (context as? com.pinpulse.radar.MainActivity)?.promptTurnOnGpsDialog()
        }
        while (true) {
            kotlinx.coroutines.delay(15_000L)
            isGpsSwitchOn = viewModel.isSystemGpsEnabled()
        }
    }

    // Background Location ("Allow all the time") Permission Launcher for Android 10+
    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        isBackgroundLocationGranted = granted || checkBgLocationGranted(context)
        com.pinpulse.radar.service.LocationTrackingService.start(context)
    }

    // Standalone Android 13+ POST_NOTIFICATIONS Permission Launcher
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        isNotificationsGranted = granted || checkNotificationsGranted(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !checkBgLocationGranted(context)) {
            try {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            } catch (_: Exception) {}
        } else {
            (context as? com.pinpulse.radar.MainActivity)?.requestBatteryOptimizationExemption(force = false)
        }
    }

    // Request Foreground Location and Notification Permissions
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        isNotificationsGranted = checkNotificationsGranted(context)
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineGranted || coarseGranted) {
            (context as? com.pinpulse.radar.MainActivity)?.fetchImmediateLocation()
            com.pinpulse.radar.service.LocationTrackingService.start(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !checkBgLocationGranted(context)) {
                try {
                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } catch (_: Exception) {}
            } else {
                (context as? com.pinpulse.radar.MainActivity)?.requestBatteryOptimizationExemption(force = false)
            }
        }
    }

    LaunchedEffect(Unit) {
        try {
            val appPrefs = com.pinpulse.radar.data.AppPreferences(context)
            val fineAlready = androidx.core.content.ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_FINE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val notifUngrantedOn33Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED

            if (!appPrefs.hasPromptedLocationPermissions || !fineAlready) {
                appPrefs.hasPromptedLocationPermissions = true
                val permissions = mutableListOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                locationPermissionLauncher.launch(permissions.toTypedArray())
            } else if (notifUngrantedOn33Plus) {
                // Always request POST_NOTIFICATIONS on Android 13+ when ungranted, even if location was already prompted
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !checkBgLocationGranted(context)) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            } else {
                (context as? com.pinpulse.radar.MainActivity)?.requestBatteryOptimizationExemption(force = false)
            }
        } catch (_: Exception) {}
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RadarDarkBg)
    ) {
        // 1. Google Maps Canvas View
        MapViewComponent(
            visibleUsers = visibleUsers,
            currentUserId = currentUser?.id,
            mapStyle = mapStyle,
            selfMarkerMode = selfMarkerMode,
            nearbyMarkerMode = nearbyMarkerMode,
            userTrails = userTrails,
            selectedPersonId = selectedPerson?.id,
            onAvatarClick = { userId ->
                viewModel.selectPersonForSheet(userId)
            },
            onMapClick = {
                viewModel.clearSelectedPerson()
            },
            centerTarget = centerTarget
        )

        // 2. Top Filter Bar & Controls
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
        ) {
            // Emergency Siren Active Banner (when phone is being rung)
            if (isSirenActive) {
                ActiveSirenEmergencyBanner(
                    onStopSiren = { viewModel.stopSirenDirectly(context) }
                )
            }

            // Live Alert Banner (when someone turns off location or SOS is received)
            AlertNotificationBanner(
                alert = activeAlert,
                onDismiss = { viewModel.dismissAlert() }
            )

            // Live Relay Disconnected Banner (only shown if disconnected for >6s so startup never flashes)
            var showRelayOfflineBanner by remember { mutableStateOf(false) }
            val isRelayHealthy = relayStatus.state == "CONNECTED" || relayStatus.state == "DOZE_SLEEP"
            LaunchedEffect(relayStatus.state) {
                if (isRelayHealthy) {
                    showRelayOfflineBanner = false
                } else {
                    kotlinx.coroutines.delay(6_000L)
                    if (relayStatus.state != "CONNECTED" && relayStatus.state != "DOZE_SLEEP") {
                        showRelayOfflineBanner = true
                    }
                }
            }
            if (showRelayOfflineBanner && !isRelayHealthy) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .background(Color(0xFF3B1014), RoundedCornerShape(10.dp))
                        .border(1.5.dp, DangerRed, RoundedCornerShape(10.dp))
                        .clickable {
                            viewModel.forceReconnectRelay()
                            android.widget.Toast.makeText(context, "Reconnecting to live radar relay...", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (relayStatus.state == "CONNECTING") "📡 Reconnecting to Live Radar..." else "📡 Live Radar Relay Offline",
                                color = Color(0xFFFCA5A5),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = relayStatus.lastError.ifBlank { "Tap to reconnect and refresh live friends" },
                                color = Color.White,
                                fontSize = 10.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .background(DangerRed, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "Retry",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }
            }

            // 1-Tap Native Turn On Location (GPS) Banner when Phone GPS Switch is OFF
            if (!isGpsSwitchOn) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .background(Color(0xFF451A03), RoundedCornerShape(10.dp))
                        .border(1.5.dp, Color(0xFFF59E0B), RoundedCornerShape(10.dp))
                        .clickable {
                            (context as? com.pinpulse.radar.MainActivity)?.promptTurnOnGpsDialog()
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "📍 Phone GPS is Turned OFF",
                                color = Color(0xFFFDE68A),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "Tap here to turn on GPS in 1 click for exact street tracking",
                                color = Color.White,
                                fontSize = 11.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .background(Color(0xFFF59E0B), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "Turn On",
                                color = Color.Black,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }
            }

            // Filter Chips Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Filter: General (All)
                FilterChipItem(
                    label = "General (All)",
                    isSelected = currentFilter is MapFilter.General,
                    onClick = { viewModel.setFilter(MapFilter.General) }
                )

                // Filter: Friends Only
                FilterChipItem(
                    label = "Friends Only (${friends.size})",
                    isSelected = currentFilter is MapFilter.FriendsOnly,
                    onClick = { viewModel.setFilter(MapFilter.FriendsOnly) }
                )

                // Filter: Individual Groups
                groups.forEach { group ->
                    val isGroupSelected = (currentFilter as? MapFilter.GroupFilter)?.group?.id == group.id
                    FilterChipItem(
                        label = group.name,
                        isSelected = isGroupSelected,
                        onClick = { viewModel.setFilter(MapFilter.GroupFilter(group)) }
                    )
                }
            }

            if (!isBackgroundLocationGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .background(Color(0xFF1E3A8A), RoundedCornerShape(10.dp))
                        .border(1.dp, RadarBlue, RoundedCornerShape(10.dp))
                        .clickable {
                            backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "📍 24/7 Radar: Tap to set Location Permission to 'Allow all the time' so location keeps sending when app is closed.",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 15.sp
                    )
                }
            }

            if (!isNotificationsGranted) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .background(Color(0xFF3B0D1E), RoundedCornerShape(10.dp))
                        .border(1.dp, DangerRed, RoundedCornerShape(10.dp))
                        .clickable {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                androidx.core.content.ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.POST_NOTIFICATIONS
                                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                try {
                                    val notifSettingsIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        }
                                    } else {
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)
                                        )
                                    }
                                    context.startActivity(notifSettingsIntent)
                                } catch (_: Exception) {}
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "🔔 Emergency Alerts Disabled: Tap to enable Notifications so incoming SOS & Siren alerts appear on lockscreen.",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 15.sp
                    )
                }
            }

            if (!isBatteryIgnored) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .background(Color(0xFF3B2508), RoundedCornerShape(10.dp))
                        .border(1.dp, Color(0xFFD97706), RoundedCornerShape(10.dp))
                        .clickable {
                            (context as? com.pinpulse.radar.MainActivity)?.requestBatteryOptimizationExemption(force = true)
                            isBatteryIgnored = checkBatteryIgnored(context)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "⚡ 24/7 Background Tracking: Tap to disable battery restrictions so you stay online when app is closed.",
                        color = Color(0xFFFDE68A),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 15.sp
                    )
                }
            }
        }

        // 3. Floating Quick Buttons (Top Right & Bottom Right)
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 54.dp, end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Settings Dialog Button (Top Right)
            FloatingActionButton(
                onClick = { showSettingsDialog = true },
                modifier = Modifier.size(46.dp),
                containerColor = RadarCardBg,
                contentColor = RadarBlue,
                shape = CircleShape
            ) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", modifier = Modifier.size(22.dp))
            }

            // Map Style Switcher (Streets -> Satellite -> Hybrid)
            FloatingActionButton(
                onClick = {
                    val nextStyle = when (mapStyle) {
                        "streets" -> "satellite"
                        "satellite" -> "hybrid"
                        else -> "streets"
                    }
                    viewModel.setMapStyle(nextStyle)
                },
                modifier = Modifier.size(46.dp),
                containerColor = RadarCardBg,
                contentColor = RadarBlue,
                shape = CircleShape
            ) {
                Icon(Icons.Default.Layers, contentDescription = "Map Style", modifier = Modifier.size(22.dp))
            }

            // Quick Toggle: My Radar Marker (Full Profile -> Discreet Dot -> Hidden from Map)
            FloatingActionButton(
                onClick = {
                    val nextMode = when (selfMarkerMode) {
                        "FULL" -> "DOT"
                        "DOT" -> "HIDDEN"
                        else -> "FULL"
                    }
                    viewModel.setSelfMarkerMode(nextMode)
                    val toastText = when (nextMode) {
                        "DOT" -> "Radar Marker: Discreet Dot (Friends prioritized)"
                        "HIDDEN" -> "Radar Marker: Hidden from Map"
                        else -> "Radar Marker: Full Profile Avatar"
                    }
                    android.widget.Toast.makeText(context, toastText, android.widget.Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.size(46.dp),
                containerColor = RadarCardBg,
                contentColor = when (selfMarkerMode) {
                    "DOT" -> RadarBlue
                    "HIDDEN" -> DangerRed
                    else -> PulseGreen
                },
                shape = CircleShape
            ) {
                Icon(
                    when (selfMarkerMode) {
                        "HIDDEN" -> Icons.Default.VisibilityOff
                        else -> Icons.Default.Visibility
                    },
                    contentDescription = "My Marker Mode",
                    modifier = Modifier.size(22.dp)
                )
            }

            // My Profile Dialog Button
            FloatingActionButton(
                onClick = { showProfileDialog = true },
                modifier = Modifier.size(46.dp),
                containerColor = RadarCardBg,
                contentColor = PulseGreen,
                shape = CircleShape
            ) {
                if (!currentUser?.avatarBase64.isNullOrEmpty()) {
                    UserAvatar(
                        avatarSource = currentUser?.avatarBase64,
                        displayName = currentUser?.displayName ?: "Me",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                        fallbackTextSize = 16.sp
                    )
                } else {
                    Icon(Icons.Default.Person, contentDescription = "Profile", modifier = Modifier.size(22.dp))
                }
            }
        }

        // 🆘 1-Tap SOS Emergency Broadcast Button (Above My Location)
        FloatingActionButton(
            onClick = { showSosDialog = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(bottom = 152.dp, end = 16.dp)
                .size(52.dp),
            containerColor = DangerRed,
            contentColor = Color.White,
            shape = CircleShape
        ) {
            Text(
                text = "SOS",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }

        // Center on My Location Button
        FloatingActionButton(
            onClick = {
                // copy() with a fresh timestamp so pressing the button again always re-centers
                currentUser?.let { centerTarget = it.copy(lastUpdated = System.currentTimeMillis()) }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(bottom = 90.dp, end = 16.dp)
                .size(52.dp),
            containerColor = RadarBlue,
            contentColor = Color.White,
            shape = CircleShape
        ) {
            Icon(Icons.Default.MyLocation, contentDescription = "My Location")
        }

        // 4. Single-Tap Person Details Bottom Sheet
        AnimatedVisibility(
            visible = selectedPerson != null,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it }),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 70.dp)
        ) {
            selectedPerson?.let { person ->
                val currentGroup = (currentFilter as? MapFilter.GroupFilter)?.group
                PersonDetailSheet(
                    targetUser = person,
                    currentUser = currentUser,
                    currentGroup = currentGroup,
                    isHiddenFromGeneral = hiddenFromGeneral.contains(person.id),
                    viewModel = viewModel,
                    onClose = { viewModel.clearSelectedPerson() }
                )
            }
        }

        // 5. Bottom Navigation Bar
        NavigationBar(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            containerColor = RadarCardBg
        ) {
            NavigationBarItem(
                selected = activeTab == "map",
                onClick = {
                    activeTab = "map"
                    viewModel.clearSelectedPerson()
                },
                icon = { Icon(Icons.Default.LocationOn, contentDescription = "Radar") },
                label = { Text("Radar") },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = PulseGreen,
                    selectedTextColor = PulseGreen,
                    unselectedIconColor = TextMuted,
                    unselectedTextColor = TextMuted,
                    indicatorColor = Color(0x2210B981)
                )
            )

            NavigationBarItem(
                selected = activeTab == "friends",
                onClick = { activeTab = "friends" },
                icon = {
                    if (pendingRequests.isNotEmpty()) {
                        BadgedBox(badge = { Badge { Text("${pendingRequests.size}") } }) {
                            Icon(Icons.Default.People, contentDescription = "Friends")
                        }
                    } else {
                        Icon(Icons.Default.People, contentDescription = "Friends")
                    }
                },
                label = { Text("Friends") },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = RadarBlue,
                    selectedTextColor = RadarBlue,
                    unselectedIconColor = TextMuted,
                    unselectedTextColor = TextMuted,
                    indicatorColor = Color(0x223B82F6)
                )
            )

            NavigationBarItem(
                selected = activeTab == "groups",
                onClick = { activeTab = "groups" },
                icon = { Icon(Icons.Default.Group, contentDescription = "Groups") },
                label = { Text("Groups") },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = PulseGreen,
                    selectedTextColor = PulseGreen,
                    unselectedIconColor = TextMuted,
                    unselectedTextColor = TextMuted,
                    indicatorColor = Color(0x2210B981)
                )
            )
        }

        // Bottom Sheets for Friends & Groups
        if (activeTab == "friends") {
            ModalBottomSheet(
                onDismissRequest = { activeTab = "map" },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = RadarCardBg
            ) {
                FriendsSheet(
                    friends = friends,
                    pendingRequests = pendingRequests,
                    currentUser = currentUser,
                    viewModel = viewModel,
                    onSelectFriend = { friend ->
                        activeTab = "map"
                        centerTarget = friend
                        viewModel.selectPersonForSheet(friend.id)
                    }
                )
            }
        }

        if (activeTab == "groups") {
            ModalBottomSheet(
                onDismissRequest = { activeTab = "map" },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = RadarCardBg
            ) {
                GroupsSheet(
                    groups = groups,
                    friends = friends,
                    currentUser = currentUser,
                    viewModel = viewModel,
                    onSelectGroupForFilter = { group ->
                        viewModel.setFilter(MapFilter.GroupFilter(group))
                        activeTab = "map"
                    }
                )
            }
        }

        // Settings Dialog
        if (showSettingsDialog) {
            SettingsDialog(
                viewModel = viewModel,
                onDismiss = { showSettingsDialog = false }
            )
        }

        // Siren Security PIN Dialog (Only owner's PIN can silence the alarm)
        if (isSirenPinDialogOpen && isSirenActive) {
            SirenPinDialog(
                viewModel = viewModel,
                onDismiss = { viewModel.dismissSirenPinDialog() }
            )
        }

        // Profile Dialog
        if (showProfileDialog && currentUser != null) {
            ProfileDialog(
                user = currentUser!!,
                viewModel = viewModel,
                onDismiss = { showProfileDialog = false }
            )
        }

        // 2-Step Kick Confirmation Dialog with 5-Second Countdown
        kickState?.let { state ->
            KickConfirmationDialog(
                state = state,
                viewModel = viewModel
            )
        }

        // Subscription Plan & Quotas Dialog
        if (showSubscriptionDialog && currentUser != null) {
            SubscriptionPlanDialog(
                user = currentUser!!,
                friendsCount = friends.size,
                groupsCount = groups.size,
                onDismiss = { viewModel.closeSubscriptionDialog() }
            )
        }

        // Upgrade Plan & Payment Gateway Placeholder Dialog
        if (showUpgradePlanDialog) {
            UpgradePlanDialog(
                currentUser = currentUser,
                onDismiss = { viewModel.closeUpgradePlanDialog() }
            )
        }

        // Privacy Policy & Tracking Consent Dialog (Viewable anytime from Settings)
        if (showPrivacyPolicyDialog) {
            PrivacyPolicyDialog(
                isMandatoryAcceptance = false,
                onAccept = { viewModel.closePrivacyPolicyDialog() },
                onDismiss = { viewModel.closePrivacyPolicyDialog() }
            )
        }

        // 🆘 SOS Emergency Broadcast 3-Second Countdown / Confirm Dialog
        if (showSosDialog) {
            SosBroadcastDialog(
                onConfirmSendSos = {
                    showSosDialog = false
                    viewModel.triggerSosEmergencyBroadcast()
                },
                onDismiss = { showSosDialog = false }
            )
        }
    }
}

@Composable
private fun ActiveSirenEmergencyBanner(
    onStopSiren: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .background(DangerRed, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("🔊 SIREN RINGING (MAX VOLUME)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(
                    "Emergency SOS: Tap Stop to silence siren instantly (No PIN required)",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp
                )
            }
            Button(
                onClick = onStopSiren,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    "🛑 STOP SIREN",
                    color = DangerRed,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun FilterChipItem(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (isSelected) PulseGreen else RadarCardBg)
            .border(
                width = 1.dp,
                color = if (isSelected) PulseGreen else RadarCardBorder,
                shape = RoundedCornerShape(20.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) Color.Black else TextPrimary
        )
    }
}
