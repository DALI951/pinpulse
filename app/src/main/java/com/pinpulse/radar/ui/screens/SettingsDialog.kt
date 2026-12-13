package com.pinpulse.radar.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pinpulse.radar.util.UserAvatar
import com.pinpulse.radar.ui.theme.DangerRed
import com.pinpulse.radar.ui.theme.PulseGreen
import com.pinpulse.radar.ui.theme.RadarBlue
import com.pinpulse.radar.ui.theme.RadarCardBg
import com.pinpulse.radar.ui.theme.RadarCardBorder
import com.pinpulse.radar.ui.theme.TextMuted
import com.pinpulse.radar.ui.theme.TextPrimary
import com.pinpulse.radar.ui.theme.TextSecondary
import com.pinpulse.radar.ui.viewmodel.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsState()
    val mapStyle by viewModel.mapStyle.collectAsState()
    val selfMarkerMode by viewModel.selfMarkerMode.collectAsState()
    val nearbyMarkerMode by viewModel.nearbyMarkerMode.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val hasSecurityPin by viewModel.hasSecurityPin.collectAsState()
    val friends by viewModel.friends.collectAsState()

    var isEditingName by remember { mutableStateOf(false) }
    var nameInput by remember(currentUser?.displayName) { mutableStateOf(currentUser?.displayName ?: "") }
    var isEditingPin by remember { mutableStateOf(false) }
    var oldPinInput by remember { mutableStateOf("") }
    var newPinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var oldPinVisible by remember { mutableStateOf(false) }
    var newPinVisible by remember { mutableStateOf(false) }
    var confirmPinVisible by remember { mutableStateOf(false) }
    var pinErrorMessage by remember { mutableStateOf<String?>(null) }
    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var newPasswordInput by remember { mutableStateOf("") }
    var confirmPasswordInput by remember { mutableStateOf("") }
    var newPasswordVisible by remember { mutableStateOf(false) }
    var confirmPasswordVisible by remember { mutableStateOf(false) }
    var passwordChangeError by remember { mutableStateOf<String?>(null) }
    var isSavingPassword by remember { mutableStateOf(false) }
    var isSendingResetEmail by remember { mutableStateOf(false) }
    var emailSentConfirmationFor by remember { mutableStateOf<String?>(null) }

    val avatarPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            viewModel.updatePersonalAvatar(uri, context)
            Toast.makeText(context, "Avatar updated!", Toast.LENGTH_SHORT).show()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF0F172A),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(RadarBlue.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, tint = RadarBlue, modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Settings",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = TextMuted)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // SECTION 1: IN-APP UPDATER
            Card(
                colors = CardDefaults.cardColors(containerColor = RadarCardBg),
                border = androidx.compose.foundation.BorderStroke(1.dp, if (updateState.updateAvailable) PulseGreen else RadarCardBorder),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = if (updateState.updateAvailable) PulseGreen else RadarBlue, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("App Updates", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 15.sp)
                        }

                        Text("v${updateState.currentVersion}", fontSize = 12.sp, color = TextMuted, fontWeight = FontWeight.SemiBold)
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    if (updateState.isDownloading) {
                        Text(
                            text = "Downloading update: ${(updateState.downloadProgress * 100).toInt()}%",
                            fontSize = 12.sp,
                            color = PulseGreen,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { updateState.downloadProgress },
                            color = PulseGreen,
                            trackColor = Color(0xFF1E293B),
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                        )
                    } else if (updateState.updateAvailable || updateState.isDownloaded) {
                        val isReady = updateState.isDownloaded
                        Text(
                            text = if (isReady) "🚀 Update ready to install: v${updateState.latestVersion}" else "🚀 New version available: v${updateState.latestVersion}!",
                            fontSize = 13.sp,
                            color = PulseGreen,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (isReady) "APK is already downloaded! Tap below to install directly without downloading again." else "Install in 1-tap directly without browser downloads.",
                            fontSize = 12.sp,
                            color = if (isReady) Color.White else TextMuted
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { viewModel.downloadAndInstallUpdate(context) },
                            enabled = !updateState.isDownloading,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PulseGreen,
                                disabledContainerColor = Color(0xFF1E293B)
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(42.dp)
                        ) {
                            if (updateState.isDownloading) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = PulseGreen, strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Downloading... (${(updateState.downloadProgress * 100).toInt()}%)", color = TextMuted, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            } else {
                                Icon(if (isReady) Icons.Default.CheckCircle else Icons.Default.Download, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isReady) "Install Now (Already Downloaded)" else "Download & Install Update", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    } else {
                        Text(
                            text = updateState.statusMessage ?: "Check for the latest PinPulse releases directly from GitHub.",
                            fontSize = 12.sp,
                            color = if (updateState.statusMessage?.contains("latest") == true) PulseGreen else TextMuted
                        )
                        if (updateState.errorMessage != null) {
                            Text(updateState.errorMessage ?: "", fontSize = 11.sp, color = DangerRed)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { viewModel.checkForUpdates() },
                            enabled = !updateState.isChecking,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(40.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (updateState.isChecking) "Checking GitHub..." else "Check for Updates",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // APK Storage Auto-Cleanup Status
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF131D2E))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Installer APK Storage", fontSize = 11.sp, color = TextMuted)
                            val apkBytes = remember(updateState) {
                                com.pinpulse.radar.util.UpdateManager.getCachedApkSizeBytes(context)
                            }
                            val apkSizeMb = apkBytes / (1024f * 1024f)
                            Text(
                                if (apkSizeMb > 0.05f) {
                                    if (updateState.isDownloaded) "${String.format("%.1f", apkSizeMb)} MB (Ready to Install)"
                                    else "${String.format("%.1f", apkSizeMb)} MB (Stored)"
                                } else "0.0 MB (Auto-Cleaned)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (updateState.isDownloaded) PulseGreen else (if (apkSizeMb > 0.05f) Color(0xFFF59E0B) else PulseGreen)
                            )
                        }

                        Button(
                            onClick = {
                                val freed = com.pinpulse.radar.util.UpdateManager.cleanupDownloadedApks(context)
                                val freedMb = freed / (1024f * 1024f)
                                Toast.makeText(context, "Storage verified clean! ${String.format("%.1f", freedMb)} MB freed.", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text("Purge Cache", fontSize = 11.sp, color = Color.White)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // SECTION 1.5: SUBSCRIPTION & PLAN MEMBERSHIP
            val user = currentUser
            if (user != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = RadarCardBg),
                    border = androidx.compose.foundation.BorderStroke(1.dp, RadarCardBorder),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(PulseGreen.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Star, contentDescription = null, tint = PulseGreen, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text("Subscription Plan", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 15.sp)
                                    Text(
                                        text = "${user.planDisplayName} • ${if (user.isLifetime) "Never Expires" else "${user.remainingDaysCount} days left"}",
                                        fontSize = 11.sp,
                                        color = if (user.isAccountCutOff) DangerRed else PulseGreen,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (user.isAccountCutOff) DangerRed.copy(alpha = 0.2f) else PulseGreen.copy(alpha = 0.2f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = user.accountStatus,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (user.isAccountCutOff) DangerRed else PulseGreen
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Quotas summary row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF131D2E))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Friend Quota", fontSize = 10.sp, color = TextMuted)
                                Text("${friends.size} / ${user.maxFriends} Friends", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                            Column {
                                Text("Circle Quota", fontSize = 10.sp, color = TextMuted)
                                Text("${viewModel.groups.value.size} / ${user.maxGroups} Circles", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                            Column {
                                Text("Rate Limit", fontSize = 10.sp, color = TextMuted)
                                Text("${user.rateLimitSec}s Updates", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = PulseGreen)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Button(
                            onClick = { viewModel.openUpgradePlanDialog() },
                            colors = ButtonDefaults.buttonColors(containerColor = PulseGreen),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(40.dp)
                        ) {
                            Text("⭐ Upgrade Plan / Membership (Pricing & Checkout)", color = Color.Black, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // SECTION 2: SIREN SECURITY PIN
            Card(
                colors = CardDefaults.cardColors(containerColor = RadarCardBg),
                border = androidx.compose.foundation.BorderStroke(1.dp, RadarCardBorder),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = null,
                                tint = if (hasSecurityPin) PulseGreen else Color(0xFFF59E0B),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                if (hasSecurityPin) "Siren Security PIN" else "Create Security PIN",
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 15.sp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (hasSecurityPin) PulseGreen.copy(alpha = 0.2f) else Color(0xFFF59E0B).copy(alpha = 0.2f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    if (hasSecurityPin) "ACTIVE" else "NOT SET",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (hasSecurityPin) PulseGreen else Color(0xFFF59E0B)
                                )
                            }
                        }

                        Button(
                            onClick = {
                                isEditingPin = !isEditingPin
                                oldPinInput = ""
                                newPinInput = ""
                                confirmPinInput = ""
                                pinErrorMessage = null
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                if (isEditingPin) "Cancel" else if (hasSecurityPin) "Change PIN" else "Create PIN",
                                fontSize = 11.sp,
                                color = if (hasSecurityPin) PulseGreen else Color(0xFFF59E0B),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = if (hasSecurityPin) {
                            "Protects your phone. When someone rings your phone via siren, your PIN is required to silence the alarm."
                        } else {
                            "No PIN created yet. Without a PIN, the siren will not require security verification to silence. Create a PIN now to secure it."
                        },
                        fontSize = 12.sp,
                        color = TextMuted
                    )

                    if (!isEditingPin) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Status: ", fontSize = 12.sp, color = TextMuted)
                            Text(
                                if (hasSecurityPin) "•••• (PIN Protected)" else "Unprotected (No PIN)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (hasSecurityPin) PulseGreen else Color(0xFFF59E0B)
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.height(10.dp))

                        // Only ask for Current PIN if a PIN was previously created!
                        if (hasSecurityPin) {
                            OutlinedTextField(
                                value = oldPinInput,
                                onValueChange = { if (it.all { c -> c.isDigit() } && it.length <= 6) oldPinInput = it },
                                label = { Text("Current PIN") },
                                placeholder = { Text("Enter existing PIN") },
                                trailingIcon = {
                                    IconButton(onClick = { oldPinVisible = !oldPinVisible }) {
                                        Icon(
                                            imageVector = if (oldPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (oldPinVisible) "Hide PIN" else "Show PIN",
                                            tint = TextMuted
                                        )
                                    }
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                visualTransformation = if (oldPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        OutlinedTextField(
                            value = newPinInput,
                            onValueChange = { if (it.all { c -> c.isDigit() } && it.length <= 6) newPinInput = it },
                            label = { Text(if (hasSecurityPin) "New 4-6 digit PIN" else "Create 4-6 digit PIN") },
                            placeholder = { Text("4-6 digits") },
                            trailingIcon = {
                                IconButton(onClick = { newPinVisible = !newPinVisible }) {
                                    Icon(
                                        imageVector = if (newPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (newPinVisible) "Hide PIN" else "Show PIN",
                                        tint = TextMuted
                                    )
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            visualTransformation = if (newPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = confirmPinInput,
                            onValueChange = { if (it.all { c -> c.isDigit() } && it.length <= 6) confirmPinInput = it },
                            label = { Text(if (hasSecurityPin) "Confirm New PIN" else "Confirm PIN") },
                            trailingIcon = {
                                IconButton(onClick = { confirmPinVisible = !confirmPinVisible }) {
                                    Icon(
                                        imageVector = if (confirmPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (confirmPinVisible) "Hide PIN" else "Show PIN",
                                        tint = TextMuted
                                    )
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            visualTransformation = if (confirmPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (pinErrorMessage != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(pinErrorMessage ?: "", fontSize = 12.sp, color = DangerRed)
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Button(
                            onClick = {
                                if (newPinInput.length < 4) {
                                    pinErrorMessage = "PIN must be at least 4 digits"
                                } else if (newPinInput != confirmPinInput) {
                                    pinErrorMessage = "PIN and confirmation do not match"
                                } else {
                                    if (hasSecurityPin) {
                                        val result = viewModel.changeSecurityPin(oldPinInput, newPinInput)
                                        if (!result.first) {
                                            pinErrorMessage = result.second
                                        } else {
                                            isEditingPin = false
                                            oldPinInput = ""
                                            newPinInput = ""
                                            confirmPinInput = ""
                                            pinErrorMessage = null
                                            Toast.makeText(context, result.second, Toast.LENGTH_SHORT).show()
                                        }
                                    } else {
                                        val result = viewModel.createSecurityPin(newPinInput)
                                        if (!result.first) {
                                            pinErrorMessage = result.second
                                        } else {
                                            isEditingPin = false
                                            newPinInput = ""
                                            confirmPinInput = ""
                                            pinErrorMessage = null
                                            Toast.makeText(context, result.second, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = PulseGreen),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(42.dp)
                        ) {
                            Text(
                                if (hasSecurityPin) "Update Security PIN" else "Save & Activate PIN",
                                color = Color.Black,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // SECTION 3: ACCOUNT & CLOUD BACKUP
            Card(
                colors = CardDefaults.cardColors(containerColor = RadarCardBg),
                border = androidx.compose.foundation.BorderStroke(1.dp, RadarCardBorder),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1E293B))
                                .border(2.dp, PulseGreen, CircleShape)
                                .clickable { avatarPicker.launch("image/*") },
                            contentAlignment = Alignment.Center
                        ) {
                            UserAvatar(
                                avatarSource = currentUser?.avatarBase64,
                                displayName = currentUser?.displayName ?: "User",
                                modifier = Modifier.fillMaxSize(),
                                fallbackTextSize = 18.sp
                            )

                            // Subtle camera badge overlay at bottom
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x33000000)),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                Icon(
                                    Icons.Default.CameraAlt,
                                    contentDescription = "Change photo",
                                    tint = Color.White.copy(alpha = 0.9f),
                                    modifier = Modifier
                                        .padding(bottom = 2.dp)
                                        .size(13.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(currentUser?.displayName ?: "User", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                            Text(currentUser?.email ?: "", fontSize = 12.sp, color = TextMuted)
                            Text("Tap photo to change avatar", fontSize = 10.sp, color = PulseGreen)
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // DISPLAY NAME / RADAR USERNAME EDIT SECTION
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF131D2E)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Display Name (Radar Username)", fontSize = 11.sp, color = TextMuted)
                                    Text(
                                        text = currentUser?.displayName ?: "User",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = PulseGreen
                                    )
                                    Text(
                                        text = "How circle members see you on the map",
                                        fontSize = 10.sp,
                                        color = TextMuted
                                    )
                                }

                                Button(
                                    onClick = {
                                        isEditingName = !isEditingName
                                        if (isEditingName) {
                                            nameInput = currentUser?.displayName ?: ""
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (isEditingName) Color(0xFF334155) else RadarBlue),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isEditingName) Icons.Default.Close else Icons.Default.Edit,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(if (isEditingName) "Cancel" else "Edit Name", fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                                }
                            }

                            if (isEditingName) {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = nameInput,
                                    onValueChange = { if (it.length <= 30) nameInput = it },
                                    label = { Text("New Display Name") },
                                    placeholder = { Text("Enter your name") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedBorderColor = PulseGreen,
                                        unfocusedBorderColor = Color(0xFF334155)
                                    )
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("${nameInput.trim().length}/30", fontSize = 11.sp, color = TextMuted)
                                    Button(
                                        onClick = {
                                            val clean = nameInput.trim()
                                            if (clean.isNotBlank()) {
                                                viewModel.updateDisplayName(clean)
                                                isEditingName = false
                                                Toast.makeText(context, "Username updated to \"$clean\"!", Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(context, "Display name cannot be empty", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        enabled = nameInput.trim().isNotBlank(),
                                        colors = ButtonDefaults.buttonColors(containerColor = PulseGreen),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.height(36.dp)
                                    ) {
                                        Icon(Icons.Default.Check, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Save Name", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // PASSWORD RESET / CHANGE PASSWORD VIA EMAIL
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF131D2E)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(RadarBlue.copy(alpha = 0.2f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.Lock, contentDescription = null, tint = RadarBlue, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text("Account Password", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                                        Text(
                                            text = if (currentUser?.email?.isNotBlank() == true) "Reset via ${currentUser?.email}" else "Change password via email",
                                            fontSize = 11.sp,
                                            color = TextMuted
                                        )
                                    }
                                }

                                Button(
                                    onClick = {
                                        newPasswordInput = ""
                                        confirmPasswordInput = ""
                                        passwordChangeError = null
                                        showChangePasswordDialog = true
                                    },
                                    enabled = currentUser?.email?.isNotBlank() == true,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = PulseGreen, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Change Password", fontSize = 11.sp, color = PulseGreen, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF131D2E))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Friend Code", fontSize = 11.sp, color = TextMuted)
                            Text(currentUser?.friendCode ?: "---", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = PulseGreen)
                        }

                        IconButton(
                            onClick = {
                                val code = currentUser?.friendCode ?: return@IconButton
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("Friend Code", code))
                                Toast.makeText(context, "Friend code copied!", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy Code", tint = RadarBlue, modifier = Modifier.size(18.dp))
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                viewModel.syncCloudBackup()
                                Toast.makeText(context, "Account synced to cloud!", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(40.dp)
                        ) {
                            Icon(Icons.Default.CloudUpload, contentDescription = null, tint = PulseGreen, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sync Cloud", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }

                        Button(
                            onClick = {
                                viewModel.signOut()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2D1515)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(40.dp)
                        ) {
                            Icon(Icons.Default.Logout, contentDescription = null, tint = DangerRed, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sign Out", color = DangerRed, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // LIVE RELAY CONNECTION STATUS & 1-TAP RECONNECT
                    val relayStatus by viewModel.relayStatus.collectAsState()
                    val isRelayConnected = relayStatus.state == "CONNECTED"
                    val isRelayDoze = relayStatus.state == "DOZE_SLEEP"
                    val isRelayConnecting = relayStatus.state == "CONNECTING"
                    val relayColor = when {
                        isRelayConnected || isRelayDoze -> PulseGreen
                        isRelayConnecting -> Color(0xFFF59E0B)
                        else -> DangerRed
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF131D2E))
                            .border(1.dp, relayColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    isRelayConnected -> "● Live Radar Relay Connected"
                                    isRelayDoze -> "● Push Standby (Battery Saver)"
                                    isRelayConnecting -> "● Connecting to Radar Relay..."
                                    else -> "○ Live Radar Relay Offline"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = relayColor
                            )
                            val detailText = when {
                                isRelayConnected -> {
                                    val endpoint = relayStatus.brokerUrl.substringAfter("://").ifBlank { "broker.emqx.io" }
                                    "$endpoint • ${relayStatus.packetsReceived} live pkts • ${relayStatus.subscribedCount} ch"
                                }
                                isRelayDoze -> "FCM high-priority push wake active"
                                relayStatus.lastError.isNotBlank() -> relayStatus.lastError
                                else -> "Tap Reconnect to establish live stream"
                            }
                            Text(
                                text = detailText,
                                fontSize = 10.sp,
                                color = TextMuted
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                viewModel.forceReconnectRelay()
                                Toast.makeText(context, "Reconnecting to live radar...", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reconnect", tint = relayColor, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reconnect", fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            val isClapFeatureUser = com.pinpulse.radar.data.AppPreferences.isClapToRingEligible(currentUser?.email)
            if (isClapFeatureUser) {
                val clapPrefs = remember { com.pinpulse.radar.data.AppPreferences(context) }
                var clapEnabled by remember { mutableStateOf(clapPrefs.isClapToRingEnabled()) }
                var clapSensitivity by remember { mutableStateOf(clapPrefs.getClapSensitivity()) }
                var clapRequiredCount by remember { mutableStateOf(clapPrefs.getClapRequiredCount()) }
                val clapStatus by com.pinpulse.radar.util.ClapDetectorManager.status.collectAsState()
                var hasMicPerm by remember {
                    mutableStateOf(com.pinpulse.radar.util.ClapDetectorManager.hasMicrophonePermission(context))
                }
                val micPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    hasMicPerm = granted
                    com.pinpulse.radar.service.LocationTrackingService.refreshClapDetection(context)
                    if (granted) {
                        Toast.makeText(context, "👏 Clap-to-Find Phone is now listening!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Microphone permission is required for Clap-to-Find", Toast.LENGTH_LONG).show()
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0A141E)),
                    border = androidx.compose.foundation.BorderStroke(
                        1.5.dp,
                        if (clapEnabled && clapStatus.isListening) PulseGreen else Color(0xFFF59E0B)
                    ),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (clapEnabled && hasMicPerm) Icons.Default.Mic else Icons.Default.MicOff,
                                    contentDescription = "Clap-to-Find Microphone",
                                    tint = if (clapEnabled && clapStatus.isListening) PulseGreen else Color(0xFFF59E0B),
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        "👏 Clap-to-Find Phone",
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = when {
                                            !clapEnabled -> "Paused — toggle on to listen"
                                            !hasMicPerm -> "Microphone permission needed"
                                            clapStatus.isListening && clapStatus.pendingClapCount > 0 ->
                                                "👏 Clap ${clapStatus.pendingClapCount}/$clapRequiredCount heard..."
                                            clapStatus.isListening ->
                                                "Always-on mic active • Clap ${clapRequiredCount}x fast to ring"
                                            !clapStatus.lastError.isNullOrBlank() -> clapStatus.lastError ?: "Reconnecting mic..."
                                            else -> "Starting background microphone..."
                                        },
                                        fontSize = 11.sp,
                                        color = when {
                                            !clapEnabled -> TextMuted
                                            !hasMicPerm -> Color(0xFFF59E0B)
                                            clapStatus.isListening -> PulseGreen
                                            else -> Color(0xFFF59E0B)
                                        }
                                    )
                                }
                            }
                            Switch(
                                checked = clapEnabled,
                                onCheckedChange = { checked ->
                                    clapEnabled = checked
                                    clapPrefs.setClapToRingEnabled(checked)
                                    viewModel.syncCloudBackup()
                                    if (checked && !hasMicPerm) {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    } else {
                                        com.pinpulse.radar.service.LocationTrackingService.refreshClapDetection(context)
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = PulseGreen,
                                    uncheckedThumbColor = TextMuted,
                                    uncheckedTrackColor = Color(0xFF1E293B)
                                )
                            )
                        }

                        if (clapEnabled && !hasMicPerm) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth().height(38.dp)
                            ) {
                                Icon(Icons.Default.Mic, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Allow Always-On Microphone", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Clap Sensitivity:", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = TextMuted)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("LOW" to "Low", "MEDIUM" to "Medium", "HIGH" to "High").forEach { (level, label) ->
                                val selected = clapSensitivity == level
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) PulseGreen.copy(alpha = 0.2f) else Color(0xFF131D2E))
                                        .border(
                                            1.dp,
                                            if (selected) PulseGreen else Color(0xFF263447),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable {
                                            clapSensitivity = level
                                            clapPrefs.setClapSensitivity(level)
                                            viewModel.syncCloudBackup()
                                            com.pinpulse.radar.util.ClapDetectorManager.refresh(context)
                                        }
                                        .padding(vertical = 7.dp)
                                ) {
                                    Text(
                                        label,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) PulseGreen else TextMuted
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Trigger Pattern:", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = TextMuted)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(2 to "2 Claps (Fast)", 3 to "3 Claps (Strict)").forEach { (cnt, label) ->
                                val selected = clapRequiredCount == cnt
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) PulseGreen.copy(alpha = 0.2f) else Color(0xFF131D2E))
                                        .border(
                                            1.dp,
                                            if (selected) PulseGreen else Color(0xFF263447),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable {
                                            clapRequiredCount = cnt
                                            clapPrefs.setClapRequiredCount(cnt)
                                            viewModel.syncCloudBackup()
                                            com.pinpulse.radar.util.ClapDetectorManager.refresh(context)
                                        }
                                        .padding(vertical = 7.dp)
                                ) {
                                    Text(
                                        label,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) PulseGreen else TextMuted
                                    )
                                }
                            }
                        }

                        if (clapEnabled && clapStatus.lastDebugHint.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Status: ${clapStatus.lastDebugHint}",
                                fontSize = 10.sp,
                                color = TextMuted
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                com.pinpulse.radar.util.SirenHelper.ring(context, "👏 Clap-to-Find Test")
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF334155)),
                            modifier = Modifier.fillMaxWidth().height(36.dp)
                        ) {
                            Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Test Alarm Sound", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Ring Protection Card (exclusive to ayoubadala9@gmail.com — stop anyone or specific people from ringing his phone)
                var ayoubRingPolicy by remember { mutableStateOf(clapPrefs.getRingPolicy()) }
                var ayoubRingRevision by remember { mutableStateOf(0) }
                val ayoubFriends by viewModel.friends.collectAsState()
                val ayoubGroups by viewModel.groups.collectAsState()
                val ayoubCircle = remember(ayoubFriends, ayoubGroups, currentUser?.id) {
                    val extraGroupUsers = ayoubGroups
                        .flatMap { it.memberIds }
                        .distinct()
                        .filterNot { mid -> mid == currentUser?.id || ayoubFriends.any { it.id == mid } }
                        .map { viewModel.resolveGroupMember(it) }
                    (ayoubFriends + extraGroupUsers).distinctBy { it.id }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0A101D)),
                    border = androidx.compose.foundation.BorderStroke(
                        1.5.dp,
                        if (ayoubRingPolicy == "NOBODY") DangerRed else Color(0xFF38BDF8)
                    ),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Security,
                                contentDescription = null,
                                tint = if (ayoubRingPolicy == "NOBODY") DangerRed else Color(0xFF38BDF8),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text("🔕 Who Can Ring My Phone", fontWeight = FontWeight.ExtraBold, color = Color.White, fontSize = 14.sp)
                                Text(
                                    text = when (ayoubRingPolicy) {
                                        "NOBODY" -> "All friends & group members are blocked from ringing"
                                        "ALLOWED_ONLY" -> "Only people toggled ON below can ring your phone"
                                        else -> "Everyone can ring except people toggled OFF below"
                                    },
                                    fontSize = 10.sp,
                                    color = if (ayoubRingPolicy == "NOBODY") DangerRed else TextMuted
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                Triple("EVERYONE", "Everyone", PulseGreen),
                                Triple("ALLOWED_ONLY", "Only Selected", Color(0xFF38BDF8)),
                                Triple("NOBODY", "Block All", DangerRed)
                            ).forEach { (policyKey, label, color) ->
                                val selected = ayoubRingPolicy == policyKey ||
                                    (policyKey == "EVERYONE" && ayoubRingPolicy == "BLOCKED_ONLY")
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) color.copy(alpha = 0.2f) else Color(0xFF131D2E))
                                        .border(1.dp, if (selected) color else Color(0xFF263447), RoundedCornerShape(8.dp))
                                        .clickable {
                                            ayoubRingPolicy = policyKey
                                            clapPrefs.setRingPolicy(policyKey)
                                            ayoubRingRevision++
                                            viewModel.syncCloudBackup()
                                            Toast.makeText(context, "Ring Protection: $label", Toast.LENGTH_SHORT).show()
                                        }
                                        .padding(vertical = 8.dp)
                                ) {
                                    Text(
                                        label,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) color else TextMuted
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Clap-to-Find still rings your phone even when Block All is active.",
                            fontSize = 10.sp,
                            color = TextMuted
                        )

                        if (ayoubCircle.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text("Per-Person Ring Control (${ayoubCircle.size}):", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = TextSecondary)
                            Spacer(modifier = Modifier.height(6.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ayoubCircle.forEach { f ->
                                    val canRingNow = remember(f.id, f.friendCode, f.email, ayoubRingPolicy, ayoubRingRevision) {
                                        clapPrefs.isUserAllowedToRing(
                                            userId = f.id,
                                            friendCode = f.friendCode,
                                            email = f.email,
                                            displayName = f.displayName
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF131D31))
                                            .padding(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(f.displayName, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                            Text(
                                                if (canRingNow) "Can ring your phone" else "Blocked from ringing",
                                                fontSize = 10.sp,
                                                color = TextMuted
                                            )
                                        }
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (canRingNow) PulseGreen.copy(alpha = 0.2f) else DangerRed.copy(alpha = 0.2f))
                                                .clickable {
                                                    val newCanRing = !canRingNow
                                                    val curRule = clapPrefs.getPersonStealthRule(f.id)
                                                    clapPrefs.setPersonStealthRule(f.id, curRule.copy(canRing = newCanRing))
                                                    if (newCanRing) {
                                                        if (ayoubRingPolicy == "NOBODY") {
                                                            ayoubRingPolicy = "ALLOWED_ONLY"
                                                            clapPrefs.setRingPolicy("ALLOWED_ONLY")
                                                        }
                                                        clapPrefs.allowUserToRing(f.id, f.friendCode, f.email, f.displayName)
                                                        Toast.makeText(context, "${f.displayName}: Can ring you", Toast.LENGTH_SHORT).show()
                                                    } else {
                                                        clapPrefs.blockUserFromRinging(f.id, f.friendCode, f.email, f.displayName)
                                                        Toast.makeText(context, "${f.displayName}: Blocked from ringing", Toast.LENGTH_SHORT).show()
                                                    }
                                                    ayoubRingRevision++
                                                    viewModel.syncCloudBackup()
                                                }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                if (canRingNow) "🔔 ON" else "🔕 OFF",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (canRingNow) PulseGreen else DangerRed
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
            }

            val isVipMaster = currentUser?.email?.trim()?.lowercase() == "minod9349@gmail.com"
            if (isVipMaster) {
                val appPrefs = remember { com.pinpulse.radar.data.AppPreferences(context) }
                var globalStealthMode by remember { mutableStateOf(appPrefs.getStealthGlobalMode()) }
                var ringPolicy by remember { mutableStateOf(appPrefs.getRingPolicy()) }
                var delayMinutes by remember { mutableStateOf(appPrefs.getStealthDelayMinutes()) }
                var rulesRevision by remember { mutableStateOf(0) }
                val friendsList by viewModel.friends.collectAsState()
                val groupsList by viewModel.groups.collectAsState()
                val circlePeople = remember(friendsList, groupsList, currentUser?.id) {
                    val extraGroupUsers = groupsList
                        .flatMap { it.memberIds }
                        .distinct()
                        .filterNot { mid -> mid == currentUser?.id || friendsList.any { it.id == mid } }
                        .map { viewModel.resolveGroupMember(it) }
                    (friendsList + extraGroupUsers).distinctBy { it.id }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0A101D)),
                    border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFF38BDF8)),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(22.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text("👑 Master Stealth & Privacy Center", fontWeight = FontWeight.ExtraBold, color = Color.White, fontSize = 14.sp)
                                Text("Exclusive to minod9349@gmail.com", fontSize = 10.sp, color = Color(0xFF38BDF8))
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Global Location Stealth Mode
                        Text("Global Location Visibility:", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Spacer(modifier = Modifier.height(6.dp))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                Triple("LIVE", "Live", PulseGreen),
                                Triple("FROZEN", "Freeze", RadarBlue),
                                Triple("DELAYED", "Delay", Color(0xFFF59E0B)),
                                Triple("HIDDEN", "Hide All", DangerRed)
                            ).forEach { (mode, label, color) ->
                                val isSel = globalStealthMode == mode
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSel) color.copy(alpha = 0.25f) else Color(0xFF1E293B))
                                        .border(if (isSel) 1.5.dp else 1.dp, if (isSel) color else Color(0xFF334155), RoundedCornerShape(8.dp))
                                        .clickable {
                                            globalStealthMode = mode
                                            appPrefs.setStealthGlobalMode(mode)
                                            if (mode == "FROZEN") {
                                                appPrefs.setFrozenLatitude(currentUser?.latitude ?: 0.0)
                                                appPrefs.setFrozenLongitude(currentUser?.longitude ?: 0.0)
                                            }
                                            viewModel.syncCloudBackup()
                                            Toast.makeText(context, "Global visibility: $label", Toast.LENGTH_SHORT).show()
                                        }
                                ) {
                                    Text(label, fontSize = 11.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal, color = if (isSel) color else Color.White)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = when (globalStealthMode) {
                                "FROZEN" -> "🔒 Frozen Mode Active: Your friends see you parked at your frozen spot, but timestamp & battery update live so it does NOT appear stopped to them!"
                                "DELAYED" -> "⏳ Delayed Mode Active: Friends see you moving along the path you traveled $delayMinutes minutes ago with real-time timestamps."
                                "HIDDEN" -> "👻 Hidden Mode: Your location is completely hidden from all circle maps."
                                else -> "🟢 Live: Broadcasting real-time GPS coordinates to authorized friends."
                            },
                            fontSize = 10.sp,
                            color = TextMuted,
                            lineHeight = 14.sp
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        // Ring Siren Permissions Policy
                        Text("Ring Siren Permissions (Who can ring you):", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Spacer(modifier = Modifier.height(6.dp))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                Triple("EVERYONE", "All Friends", PulseGreen),
                                Triple("ALLOWED_ONLY", "Allow-List", Color(0xFF38BDF8)),
                                Triple("BLOCKED_ONLY", "Block-List", DangerRed)
                            ).forEach { (pol, label, color) ->
                                val isSel = ringPolicy == pol
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSel) color.copy(alpha = 0.25f) else Color(0xFF1E293B))
                                        .border(if (isSel) 1.5.dp else 1.dp, if (isSel) color else Color(0xFF334155), RoundedCornerShape(8.dp))
                                        .clickable {
                                            ringPolicy = pol
                                            appPrefs.setRingPolicy(pol)
                                            rulesRevision++
                                            viewModel.syncCloudBackup()
                                            Toast.makeText(context, "Ring policy: $label", Toast.LENGTH_SHORT).show()
                                        }
                                ) {
                                    Text(label, fontSize = 11.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal, color = if (isSel) color else Color.White)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = when (ringPolicy) {
                                "ALLOWED_ONLY" -> "Allow-List Active: Only circle members explicitly toggled ON below can ring your phone."
                                "BLOCKED_ONLY" -> "Block-List Active: Everyone can ring except members toggled OFF below."
                                else -> "All Friends Active: Circle members can ring unless individually toggled OFF below."
                            },
                            fontSize = 10.sp,
                            color = TextMuted,
                            lineHeight = 14.sp
                        )

                        // Per-Friend & Group-Member Ring & Visibility Toggles (1:1 synced with isUserAllowedToRing)
                        if (circlePeople.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Text("Quick Circle Stealth & Ring Toggles (${circlePeople.size}):", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = TextSecondary)
                            Spacer(modifier = Modifier.height(6.dp))

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                circlePeople.forEach { f ->
                                    val rule = remember(f.id, rulesRevision) { appPrefs.getPersonStealthRule(f.id) }
                                    val canRingNow = remember(f.id, f.friendCode, f.email, ringPolicy, rulesRevision) {
                                        appPrefs.isUserAllowedToRing(
                                            userId = f.id,
                                            friendCode = f.friendCode,
                                            email = f.email,
                                            displayName = f.displayName
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF131D31))
                                            .padding(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(f.displayName, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                            Text("Mode: ${rule.mode} | Ring: ${if (canRingNow) "Allowed" else "Blocked"}", fontSize = 10.sp, color = TextMuted)
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            // Toggle Ring
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(if (canRingNow) PulseGreen.copy(alpha = 0.2f) else DangerRed.copy(alpha = 0.2f))
                                                    .clickable {
                                                        val newCanRing = !canRingNow
                                                        val updatedRule = rule.copy(canRing = newCanRing)
                                                        appPrefs.setPersonStealthRule(f.id, updatedRule)
                                                        if (newCanRing) {
                                                            appPrefs.allowUserToRing(f.id, f.friendCode, f.email, f.displayName)
                                                            Toast.makeText(context, "${f.displayName}: Can Ring", Toast.LENGTH_SHORT).show()
                                                        } else {
                                                            appPrefs.blockUserFromRinging(f.id, f.friendCode, f.email, f.displayName)
                                                            Toast.makeText(context, "${f.displayName}: Ring Blocked", Toast.LENGTH_SHORT).show()
                                                        }
                                                        rulesRevision++
                                                        viewModel.syncCloudBackup()
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text(if (canRingNow) "🔔 ON" else "🔕 OFF", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (canRingNow) PulseGreen else DangerRed)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // SECTION 4: MAP & TRACKING PREFERENCES
            Card(
                colors = CardDefaults.cardColors(containerColor = RadarCardBg),
                border = androidx.compose.foundation.BorderStroke(1.dp, RadarCardBorder),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Map & Tracking", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(10.dp))

                    // Map Style Switcher Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("streets" to "Streets", "satellite" to "Satellite", "hybrid" to "Hybrid").forEach { (styleKey, styleName) ->
                            val isSelected = mapStyle.equals(styleKey, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) RadarBlue else Color(0xFF1E293B))
                                    .clickable { viewModel.setMapStyle(styleKey) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = styleName,
                                    fontSize = 12.sp,
                                    color = if (isSelected) Color.White else TextMuted,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // My Marker on Radar
                    Text("My Marker on Radar", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        "Prevent obscuring friends when they are standing close to you:",
                        fontSize = 11.sp,
                        color = TextMuted
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "FULL" to "Full Profile",
                            "DOT" to "Discreet Dot",
                            "HIDDEN" to "Hidden"
                        ).forEach { (modeKey, modeName) ->
                            val isSelected = selfMarkerMode.equals(modeKey, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) RadarBlue else Color(0xFF1E293B))
                                    .clickable { viewModel.setSelfMarkerMode(modeKey) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = modeName,
                                    fontSize = 11.sp,
                                    color = if (isSelected) Color.White else TextMuted,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Nearby Friends Layout (Spread Out vs Overlap)
                    Text("Nearby Friends Layout", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        "How friends appear when standing right next to each other:",
                        fontSize = 11.sp,
                        color = TextMuted
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "SPREAD" to "Spread Out (Ring)",
                            "OVERLAP" to "Overlap (Exact GPS)"
                        ).forEach { (modeKey, modeName) ->
                            val isSelected = nearbyMarkerMode.equals(modeKey, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) RadarBlue else Color(0xFF1E293B))
                                    .clickable { viewModel.setNearbyMarkerMode(modeKey) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = modeName,
                                    fontSize = 11.sp,
                                    color = if (isSelected) Color.White else TextMuted,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // 24/7 Background Exemption
                    Button(
                        onClick = {
                            (context as? com.pinpulse.radar.MainActivity)?.requestBatteryOptimizationExemption(force = true)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) {
                        Icon(Icons.Default.BatteryChargingFull, contentDescription = null, tint = PulseGreen, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Configure 24/7 Battery Whitelist", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // SECTION 5: PRIVACY POLICY & LEGAL CONSENT
            Card(
                colors = CardDefaults.cardColors(containerColor = RadarCardBg),
                border = androidx.compose.foundation.BorderStroke(1.dp, RadarCardBorder),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = PulseGreen, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Legal & Privacy Policy", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(PulseGreen.copy(alpha = 0.2f))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("VERIFIED", fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = PulseGreen)
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Review our complete legal disclosure regarding real-time GPS tracking, administrative oversight on the web dashboard, battery diagnostics, and circle privacy.",
                        fontSize = 11.sp,
                        color = TextMuted,
                        lineHeight = 15.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { viewModel.openPrivacyPolicyDialog() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(40.dp)
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("View Privacy Policy & Location Consent", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showChangePasswordDialog) {
        val targetEmail = currentUser?.email ?: ""
        AlertDialog(
            onDismissRequest = { showChangePasswordDialog = false },
            title = { Text("🔐 Change Account Password", fontWeight = FontWeight.Bold, color = Color.White) },
            text = {
                Column {
                    Text(
                        text = "Set a new password directly for $targetEmail (no email required), or send a password reset link to your email:",
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = newPasswordInput,
                        onValueChange = { newPasswordInput = it },
                        label = { Text("New Password (min 6 chars)") },
                        leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = TextMuted) },
                        trailingIcon = {
                            IconButton(onClick = { newPasswordVisible = !newPasswordVisible }) {
                                Icon(
                                    imageVector = if (newPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (newPasswordVisible) "Hide password" else "Show password",
                                    tint = TextMuted
                                )
                            }
                        },
                        visualTransformation = if (newPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = PulseGreen,
                            unfocusedBorderColor = Color(0xFF334155)
                        )
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = confirmPasswordInput,
                        onValueChange = { confirmPasswordInput = it },
                        label = { Text("Confirm New Password") },
                        leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = TextMuted) },
                        trailingIcon = {
                            IconButton(onClick = { confirmPasswordVisible = !confirmPasswordVisible }) {
                                Icon(
                                    imageVector = if (confirmPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (confirmPasswordVisible) "Hide password" else "Show password",
                                    tint = TextMuted
                                )
                            }
                        },
                        visualTransformation = if (confirmPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = PulseGreen,
                            unfocusedBorderColor = Color(0xFF334155)
                        )
                    )

                    if (passwordChangeError != null) {
                        Text(
                            text = passwordChangeError ?: "",
                            color = DangerRed,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Direct In-App Save Button
                    Button(
                        onClick = {
                            if (newPasswordInput.length < 6) {
                                passwordChangeError = "Password must be at least 6 characters."
                            } else if (newPasswordInput != confirmPasswordInput) {
                                passwordChangeError = "Passwords do not match."
                            } else {
                                isSavingPassword = true
                                passwordChangeError = null
                                viewModel.setPasswordForCurrentAccount(newPasswordInput) { success, err ->
                                    isSavingPassword = false
                                    if (success) {
                                        showChangePasswordDialog = false
                                        Toast.makeText(context, "Password updated successfully!", Toast.LENGTH_LONG).show()
                                    } else {
                                        passwordChangeError = err ?: "Failed to update password."
                                    }
                                }
                            }
                        },
                        enabled = !isSavingPassword && !isSendingResetEmail,
                        colors = ButtonDefaults.buttonColors(containerColor = PulseGreen),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) {
                        if (isSavingPassword) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color(0xFF0F172A), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Saving...", color = Color(0xFF0F172A), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        } else {
                            Text("Update Password (Instant)", color = Color(0xFF0F172A), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Or Send Reset Email Button
                    OutlinedButton(
                        onClick = {
                            isSendingResetEmail = true
                            passwordChangeError = null
                            viewModel.sendPasswordReset(targetEmail) { success, err ->
                                isSendingResetEmail = false
                                if (success) {
                                    emailSentConfirmationFor = targetEmail
                                    showChangePasswordDialog = false
                                } else {
                                    passwordChangeError = err ?: "Failed to send reset email. Please try again."
                                }
                            }
                        },
                        enabled = !isSavingPassword && !isSendingResetEmail,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(40.dp)
                    ) {
                        if (isSendingResetEmail) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sending Email...", color = Color.White, fontSize = 12.sp)
                        } else {
                            Icon(Icons.Default.Email, contentDescription = null, tint = PulseGreen, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Send Password Reset Email Link", color = Color.White, fontSize = 12.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "💡 Tip: Emails from Firebase can sometimes land in the Spam/Junk folder (sender: noreply@pinpulse-81d6a.firebaseapp.com).",
                        fontSize = 10.sp,
                        color = TextMuted
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showChangePasswordDialog = false }) {
                    Text("Close", color = TextMuted)
                }
            },
            containerColor = Color(0xFF1E293B)
        )
    }

    if (emailSentConfirmationFor != null) {
        val sentToEmail = emailSentConfirmationFor ?: ""
        AlertDialog(
            onDismissRequest = { emailSentConfirmationFor = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Email, contentDescription = null, tint = PulseGreen, modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Check Your Email", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            text = {
                Column {
                    Text(
                        text = "A password reset link was sent to:",
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0F172A))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = sentToEmail,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = PulseGreen
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF2D2006)),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF59E0B)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "⚠️ IMPORTANT: CHECK YOUR SPAM / JUNK FOLDER",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFF59E0B)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Because this is an automated security email from Firebase, Gmail often places it directly in your SPAM or JUNK folder (or the 'Promotions' tab).\n\nSender: noreply@pinpulse-81d6a.firebaseapp.com",
                                fontSize = 11.sp,
                                color = Color.White,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { emailSentConfirmationFor = null },
                    colors = ButtonDefaults.buttonColors(containerColor = PulseGreen)
                ) {
                    Text("Got It! I'll Check Spam", color = Color(0xFF0F172A), fontWeight = FontWeight.Bold)
                }
            },
            containerColor = Color(0xFF1E293B)
        )
    }
}
