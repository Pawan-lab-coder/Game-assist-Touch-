package com.example.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.DispatchEnginePreference
import com.example.engine.PermissionManager
import com.example.engine.SystemControlManager
import com.example.ui.theme.AssistPanel
import com.example.ui.theme.AssistSectionHeader
import com.example.ui.theme.AssistStatusBadge
import com.example.ui.theme.MonoTypography
import kotlin.math.roundToInt

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]
@Composable
fun PermissionDashboardScreen(
    uiState: GameAssistUiState,
    permissionManager: PermissionManager,
    systemControlManager: SystemControlManager,
    onRefresh: () -> Unit,
    onSelectEnginePreference: (DispatchEnginePreference) -> Unit,
    onLaunchIntent: (android.content.Intent) -> Unit,
    onRequestShizuku: () -> Unit,
    onFixUntrustedTouches: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val perms = uiState.permissionStatus
    val colors = MaterialTheme.colorScheme
    var brightness by remember(perms.writeSettingsGranted) {
        mutableIntStateOf(systemControlManager.getBrightnessPercent())
    }
    var mediaVol by remember {
        mutableIntStateOf(systemControlManager.getMediaVolumePercent())
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            AssistSectionHeader(
                subtitleTag = "Touch Injection & Access",
                title = "Engine & Permissions",
                trailing = {
                    FilledTonalButton(
                        onClick = onRefresh,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("refresh_permissions_button")
                    ) {
                        Text("Scan", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
            )
        }

        // Dual Execution Engine Priority Matrix
        item {
            AssistPanel(
                containerColor = colors.surfaceContainerLow,
                borderColor = colors.primary.copy(alpha = 0.45f)
            ) {
                Text(
                    text = "Dual Execution Engine Priority",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Primary: Shizuku Binder IPC (zero-latency MotionEvent) • Fallback: Android AccessibilityService (dispatchGesture)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                val currentPref = uiState.activePreset?.preset?.defaultDispatchEngine ?: DispatchEnginePreference.AUTO
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DispatchEnginePreference.entries.forEach { pref ->
                        val selected = pref == currentPref
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
                                .border(
                                    1.dp,
                                    if (selected) colors.primary else colors.outlineVariant,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectEnginePreference(pref) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = pref.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) colors.onPrimaryContainer else colors.onSurface
                            )
                            if (selected) {
                                AssistStatusBadge(
                                    label = "Selected",
                                    containerColor = colors.primary,
                                    contentColor = colors.onPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1. SYSTEM_ALERT_WINDOW
        item {
            PermissionRowCard(
                title = "Display Over Other Apps",
                codeName = "SYSTEM_ALERT_WINDOW",
                description = "Required for floating Capsule Mini-Bar, Trigger Buttons, and HUD Visual Canvas.",
                granted = perms.overlayGranted,
                actionLabel = if (perms.overlayGranted) "Configured" else "Grant Overlay",
                testTag = "perm_overlay_button",
                onAction = { onLaunchIntent(permissionManager.buildOverlayPermissionIntent()) }
            )
        }

        // 2. Shizuku API
        item {
            val shizukuStatusText = when {
                perms.shizukuAuthorized -> "Authorized"
                perms.shizukuBinderAlive -> "Binder Alive"
                perms.shizukuInstalled -> "Stopped"
                else -> "Not Installed"
            }
            PermissionRowCard(
                title = "Shizuku Binder Service",
                codeName = "rikka.shizuku",
                description = "Primary zero-latency touch injector via IInputManager Binder IPC.",
                granted = perms.shizukuAuthorized,
                statusOverride = shizukuStatusText,
                actionLabel = if (perms.shizukuBinderAlive) "Authorize" else "Open Shizuku",
                testTag = "perm_shizuku_button",
                onAction = {
                    if (perms.shizukuBinderAlive) {
                        onRequestShizuku()
                    } else {
                        onLaunchIntent(permissionManager.openShizukuAppOrStoreIntent())
                    }
                }
            )
        }

        // 2b. Android 12+ Untrusted Touch Guard (GG Game Space compatibility check)
        item {
            val isApi31Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val touchGuardStatus = when {
                !isApi31Plus -> "N/A (< API 31)"
                perms.blockUntrustedTouchesMode == 0 -> "Allowed (0)"
                perms.blockUntrustedTouchesMode == 1 -> "Warning (1)"
                else -> "Blocked (${perms.blockUntrustedTouchesMode})"
            }
            val canFixWithShizuku = isApi31Plus && !perms.untrustedTouchesAllowed && perms.shizukuAuthorized
            PermissionRowCard(
                title = "Untrusted Touch Guard",
                codeName = "global.block_untrusted_touches",
                description = if (isApi31Plus) {
                    "Android 12+ can block touches passing through floating overlays. Setting this to 0 ensures seamless multi-touch in games."
                } else {
                    "Android 11 and below do not enforce global block_untrusted_touches restrictions."
                },
                granted = !isApi31Plus || perms.untrustedTouchesAllowed,
                statusOverride = touchGuardStatus,
                actionLabel = when {
                    !isApi31Plus -> "Not Needed"
                    perms.untrustedTouchesAllowed -> "Re-Scan"
                    canFixWithShizuku -> "Allow via Shizuku"
                    else -> "Authorize Shizuku"
                },
                testTag = "perm_untrusted_touches_button",
                onAction = {
                    when {
                        canFixWithShizuku -> onFixUntrustedTouches()
                        isApi31Plus && !perms.untrustedTouchesAllowed && perms.shizukuBinderAlive -> onRequestShizuku()
                        isApi31Plus && !perms.untrustedTouchesAllowed -> onLaunchIntent(permissionManager.openShizukuAppOrStoreIntent())
                        else -> onRefresh()
                    }
                }
            )
        }

        // 3. AccessibilityService (Gesture Fallback + Hardware Volume Key Interception)
        item {
            val volHint = if (!perms.accessibilityServiceBound && perms.shizukuAuthorized) {
                " • Enable Accessibility if using Physical Volume Key triggers."
            } else if (perms.accessibilityServiceBound) {
                " • Hardware Volume Key interception ready."
            } else {
                ""
            }
            PermissionRowCard(
                title = "Touch Assist Accessibility",
                codeName = "BIND_ACCESSIBILITY_SERVICE • FILTER_KEY_EVENTS",
                description = "Gesture fallback via dispatchGesture() + intercepts hardware Volume Up/Down key events.$volHint",
                granted = perms.accessibilityServiceBound,
                statusOverride = when {
                    perms.accessibilityServiceBound -> "Bound • Vol Keys OK"
                    perms.accessibilityEnabled -> "Rebind Needed"
                    else -> "Disabled"
                },
                actionLabel = if (perms.accessibilityServiceBound) "Settings" else "Enable Service",
                testTag = "perm_accessibility_button",
                onAction = { onLaunchIntent(permissionManager.buildAccessibilitySettingsIntent()) }
            )
        }

        // 4. WRITE_SETTINGS
        item {
            PermissionRowCard(
                title = "Modify System Settings",
                codeName = "WRITE_SETTINGS",
                description = "Enables continuous real-time Screen Brightness swipe strip in the Capsule Quick-Panel.",
                granted = perms.writeSettingsGranted,
                actionLabel = if (perms.writeSettingsGranted) "Granted" else "Grant Write",
                testTag = "perm_write_settings_button",
                onAction = { onLaunchIntent(permissionManager.buildWriteSettingsIntent()) }
            )
        }

        // 5. MODIFY_AUDIO_SETTINGS
        item {
            PermissionRowCard(
                title = "Audio Stream Control",
                codeName = "MODIFY_AUDIO_SETTINGS",
                description = "Drives real-time Media Volume adjustment inside the Capsule Quick-Panel.",
                granted = perms.modifyAudioReady,
                actionLabel = "Audio Panel",
                testTag = "perm_audio_button",
                onAction = { onLaunchIntent(permissionManager.buildAudioSettingsIntent()) }
            )
        }

        // 6. REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        item {
            PermissionRowCard(
                title = "Battery Optimization Exemption",
                codeName = "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
                description = "Prevents OS background throttling of the overlay service during long gaming sessions.",
                granted = perms.batteryOptimizationIgnored,
                actionLabel = if (perms.batteryOptimizationIgnored) "Unrestricted" else "Exempt App",
                testTag = "perm_battery_button",
                onAction = { onLaunchIntent(permissionManager.buildBatteryOptimizationIntent()) }
            )
        }

        // Live Brightness & Media Volume Diagnostic Strips
        item {
            AssistPanel(containerColor = colors.surfaceContainerLow) {
                Text(
                    text = "Live System Strip Diagnostic",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.tertiary
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Screen Brightness" + if (!perms.writeSettingsGranted) " (Grant WRITE_SETTINGS)" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant
                    )
                    Text(
                        text = "$brightness%",
                        style = MonoTypography.readoutMedium,
                        color = colors.primary
                    )
                }
                Slider(
                    value = brightness.toFloat(),
                    onValueChange = {
                        val next = it.roundToInt().coerceIn(1, 100)
                        brightness = next
                        systemControlManager.setBrightnessPercent(next)
                    },
                    valueRange = 1f..100f
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Media Volume",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant
                    )
                    Text(
                        text = "$mediaVol%",
                        style = MonoTypography.readoutMedium,
                        color = colors.tertiary
                    )
                }
                Slider(
                    value = mediaVol.toFloat(),
                    onValueChange = {
                        val next = it.roundToInt().coerceIn(0, 100)
                        mediaVol = next
                        systemControlManager.setMediaVolumePercent(next)
                    },
                    valueRange = 0f..100f
                )
            }
        }
    }
}

@Composable
private fun PermissionRowCard(
    title: String,
    codeName: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit,
    statusOverride: String? = null
) {
    val colors = MaterialTheme.colorScheme
    AssistPanel(
        containerColor = colors.surfaceContainerLow,
        borderColor = if (granted) colors.tertiary.copy(alpha = 0.45f) else colors.outlineVariant
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Text(text = codeName, style = MonoTypography.readoutSmall, color = colors.primary)
            }
            Spacer(Modifier.width(8.dp))
            AssistStatusBadge(
                label = statusOverride ?: if (granted) "Granted" else "Required",
                containerColor = if (granted) colors.tertiaryContainer else colors.errorContainer,
                contentColor = if (granted) colors.onTertiaryContainer else colors.onErrorContainer
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(text = description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Button(
                onClick = onAction,
                colors = if (granted) {
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceContainerHigh,
                        contentColor = colors.onSurface
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary
                    )
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag(testTag)
            ) {
                Text(text = actionLabel, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
