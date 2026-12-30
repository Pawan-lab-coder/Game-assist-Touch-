package com.example.ui

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ReleaseMode
import com.example.data.TouchPolicy
import com.example.engine.ActiveEngineType
import com.example.engine.ConfigSeverity
import com.example.engine.DispatchBackendTag
import com.example.engine.TouchModeContract
import com.example.engine.TriggerDispatchBadge
import com.example.ui.theme.AssistPanel
import com.example.ui.theme.AssistSectionHeader
import com.example.ui.theme.AssistStatusBadge
import com.example.ui.theme.MonoTypography
import com.example.ui.theme.MonospaceReadout

// [BLOCK: COMMAND_HUB_DASHBOARD]
@Composable
fun CommandHubScreen(
    uiState: GameAssistUiState,
    onToggleOverlay: () -> Unit,
    onOpenVisualCanvas: () -> Unit,
    onSpawnTrigger: () -> Unit,
    onToggleMasterEnabled: (Boolean) -> Unit,
    onTestMacro: () -> Unit,
    onExportJsonClick: () -> Unit,
    onImportJsonClick: () -> Unit,
    onNavigatePermissions: () -> Unit,
    onRelinkTrigger: (Long, Long?) -> Unit = { _, _ -> },
    onAutoFixPreset: () -> Unit = {},
    onToggleShowConnections: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val activePreset = uiState.activePreset
    val engineType = uiState.engineState.activeEngine
    val colors = MaterialTheme.colorScheme
    val presetAudit = remember(activePreset, uiState.permissionStatus.accessibilityServiceBound) {
        activePreset?.let {
            TouchModeContract.auditPreset(it, uiState.permissionStatus.accessibilityServiceBound)
        }
    }

    val (engineContainer, engineContent) = when (engineType) {
        ActiveEngineType.SHIZUKU_BINDER -> colors.tertiaryContainer to colors.onTertiaryContainer
        ActiveEngineType.ACCESSIBILITY_GESTURE -> colors.primaryContainer to colors.onPrimaryContainer
        ActiveEngineType.UNAVAILABLE -> colors.errorContainer to colors.onErrorContainer
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero Header Card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(18.dp))
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_cyber_hero_banner_1795879882266),
                    contentDescription = "Game Assist Touch tactical banner",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    colors.surface.copy(alpha = 0.42f),
                                    colors.surface.copy(alpha = 0.94f)
                                )
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AssistStatusBadge(
                            label = if (uiState.overlayRunning) "Overlay Live" else "Standby",
                            containerColor = if (uiState.overlayRunning) colors.tertiaryContainer else colors.surfaceContainerHigh,
                            contentColor = if (uiState.overlayRunning) colors.onTertiaryContainer else colors.onSurfaceVariant
                        )
                        AssistStatusBadge(
                            label = when (engineType) {
                                ActiveEngineType.SHIZUKU_BINDER -> "Shizuku Binder"
                                ActiveEngineType.ACCESSIBILITY_GESTURE -> "Accessibility"
                                ActiveEngineType.UNAVAILABLE -> "No Engine"
                            },
                            containerColor = engineContainer,
                            contentColor = engineContent,
                            modifier = Modifier.clickable { onNavigatePermissions() }
                        )
                    }

                    Column {
                        Text(
                            text = "Game Assist Touch",
                            style = MaterialTheme.typography.displaySmall,
                            color = colors.onSurface
                        )
                        Text(
                            text = engineType.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = engineContent
                        )
                    }
                }
            }
        }

        // Primary Overlay Service Launch Controls
        item {
            AssistPanel(
                containerColor = colors.surfaceContainerLow,
                borderColor = if (uiState.overlayRunning) colors.tertiary.copy(alpha = 0.45f) else colors.outlineVariant
            ) {
                AssistSectionHeader(
                    subtitleTag = "Floating Overlay Core",
                    title = "Capsule & HUD Editor",
                    trailing = {
                        AssistStatusBadge(
                            label = if (uiState.permissionStatus.overlayGranted) "Perm OK" else "Perm Req",
                            containerColor = if (uiState.permissionStatus.overlayGranted) colors.tertiaryContainer else colors.errorContainer,
                            contentColor = if (uiState.permissionStatus.overlayGranted) colors.onTertiaryContainer else colors.onErrorContainer
                        )
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Switch presets, customize triggers, and edit macro nodes directly over your active game using the floating Capsule Mini-Bar and HUD Visual Editor.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onToggleOverlay,
                        colors = if (uiState.overlayRunning) {
                            ButtonDefaults.buttonColors(
                                containerColor = colors.errorContainer,
                                contentColor = colors.onErrorContainer
                            )
                        } else {
                            ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("toggle_overlay_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.overlayRunning) Icons.Default.Stop else Icons.Default.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (uiState.overlayRunning) "Stop Overlay" else "Launch Capsule",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    FilledTonalButton(
                        onClick = onOpenVisualCanvas,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("open_canvas_overlay_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.TouchApp,
                            contentDescription = "Launch on-screen visual editor",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "HUD Edit",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }

        // Active Preset Telemetry & Quick Actions
        item {
            AssistPanel(containerColor = colors.surfaceContainerLow) {
                AssistSectionHeader(
                    subtitleTag = "Active Preset",
                    title = activePreset?.preset?.name ?: "No Preset Selected",
                    trailing = {
                        Switch(
                            checked = activePreset?.preset?.masterEnabled ?: false,
                            onCheckedChange = onToggleMasterEnabled,
                            modifier = Modifier.testTag("master_power_switch")
                        )
                    }
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MonospaceReadout(
                        label = "Triggers",
                        value = "${activePreset?.triggers?.size ?: 0}",
                        accentColor = colors.primary,
                        modifier = Modifier.weight(1f)
                    )
                    MonospaceReadout(
                        label = "Macros",
                        value = "${activePreset?.simulations?.size ?: 0}",
                        accentColor = colors.tertiary,
                        modifier = Modifier.weight(1f)
                    )
                    MonospaceReadout(
                        label = "Live Loops",
                        value = "${uiState.engineState.activeLoopsCount}",
                        accentColor = colors.secondary,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onSpawnTrigger,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("spawn_trigger_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AddCircleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Spawn Trigger", style = MaterialTheme.typography.labelLarge)
                    }
                    FilledTonalButton(
                        onClick = onTestMacro,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("test_active_macro_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Test Macro", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // GG Game Space Trigger Group Linking & Conflict Audit Card
        if (activePreset != null && presetAudit != null) {
            item {
                val badgeLabel = when {
                    presetAudit.errorCount > 0 -> "${presetAudit.errorCount} Conflict${if (presetAudit.errorCount == 1) "" else "s"}"
                    presetAudit.warningCount > 0 -> "${presetAudit.warningCount} Warning${if (presetAudit.warningCount == 1) "" else "s"}"
                    else -> "All Clear"
                }
                val (badgeBg, badgeFg) = when {
                    presetAudit.errorCount > 0 -> colors.errorContainer to colors.onErrorContainer
                    presetAudit.warningCount > 0 -> colors.secondaryContainer to colors.onSecondaryContainer
                    else -> colors.tertiaryContainer to colors.onTertiaryContainer
                }
                AssistPanel(
                    containerColor = colors.surfaceContainerLow,
                    borderColor = when {
                        presetAudit.errorCount > 0 -> colors.error.copy(alpha = 0.65f)
                        presetAudit.warningCount > 0 -> colors.secondary.copy(alpha = 0.55f)
                        else -> colors.outlineVariant
                    }
                ) {
                    AssistSectionHeader(
                        subtitleTag = "Trigger Group Linking",
                        title = "Link & Mode Audit",
                        trailing = {
                            AssistStatusBadge(
                                label = badgeLabel,
                                containerColor = badgeBg,
                                contentColor = badgeFg
                            )
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceContainerHigh)
                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                            .clickable {
                                onToggleShowConnections(!activePreset.preset.showConnections)
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Show Connections",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.onSurface
                            )
                            Text(
                                text = "Draw overlay connector lines (OFF by default)",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = activePreset.preset.showConnections,
                            onCheckedChange = onToggleShowConnections,
                            modifier = Modifier.testTag("show_connections_switch")
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))

                    if (presetAudit.canAutoFixAny) {
                        Button(
                            onClick = onAutoFixPreset,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("auto_fix_preset_button")
                        ) {
                            Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Auto-Fix Mode Conflicts", style = MaterialTheme.typography.labelLarge)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    if (presetAudit.plans.isEmpty()) {
                        Text(
                            text = "No triggers configured on this preset yet. Tap Spawn Trigger to add one.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            presetAudit.plans.forEach { plan ->
                                var menuExpanded by remember(plan.trigger.id) { mutableStateOf(false) }
                                val primaryIssue = plan.issues.firstOrNull {
                                    it.severity == ConfigSeverity.ERROR || it.severity == ConfigSeverity.WARNING
                                }
                                val sourceBadge = when {
                                    plan.trigger.supportsTouchInput && plan.trigger.supportsVolumeKeyInput -> "BOTH"
                                    plan.trigger.supportsVolumeKeyInput -> plan.trigger.volumeKeyBinding.shortCode
                                    else -> "TOUCH"
                                }

                                val liveBadge = uiState.routerState.badgesByTriggerId[plan.trigger.stableTriggerId]
                                    ?: TriggerDispatchBadge(triggerId = plan.trigger.stableTriggerId)
                                val (rtBg, rtFg) = when (liveBadge.backend) {
                                    DispatchBackendTag.SHZ -> colors.tertiaryContainer to colors.onTertiaryContainer
                                    DispatchBackendTag.A11Y -> colors.primaryContainer to colors.onPrimaryContainer
                                    DispatchBackendTag.ERR -> colors.errorContainer to colors.onErrorContainer
                                    DispatchBackendTag.IDLE -> colors.surfaceContainerLow to colors.onSurfaceVariant
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(colors.surfaceContainerHigh)
                                        .border(
                                            1.dp,
                                            when {
                                                plan.hasError -> colors.error.copy(alpha = 0.7f)
                                                plan.hasWarning -> colors.secondary.copy(alpha = 0.6f)
                                                else -> colors.outlineVariant
                                            },
                                            RoundedCornerShape(12.dp)
                                        )
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = "[${plan.trigger.label}]",
                                                style = MonoTypography.readoutMedium,
                                                color = colors.primary,
                                                fontWeight = FontWeight.Bold
                                            )
                                            AssistStatusBadge(
                                                label = plan.trigger.shortUuid,
                                                containerColor = colors.surfaceContainerLow,
                                                contentColor = colors.onSurfaceVariant,
                                                useMonospace = true
                                            )
                                            AssistStatusBadge(
                                                label = sourceBadge,
                                                containerColor = colors.surfaceContainerLow,
                                                contentColor = colors.onSurfaceVariant,
                                                useMonospace = true
                                            )
                                        }
                                        AssistStatusBadge(
                                            label = liveBadge.badgeText,
                                            containerColor = rtBg,
                                            contentColor = rtFg,
                                            useMonospace = true
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        AssistStatusBadge(
                                            label = plan.trigger.touchPolicy.shortCode,
                                            containerColor = if (plan.trigger.touchPolicy == TouchPolicy.PASS_THROUGH) {
                                                colors.tertiaryContainer
                                            } else {
                                                colors.secondaryContainer
                                            },
                                            contentColor = if (plan.trigger.touchPolicy == TouchPolicy.PASS_THROUGH) {
                                                colors.onTertiaryContainer
                                            } else {
                                                colors.onSecondaryContainer
                                            },
                                            useMonospace = true
                                        )
                                        AssistStatusBadge(
                                            label = plan.trigger.releaseMode.shortCode,
                                            containerColor = if (plan.trigger.releaseMode != ReleaseMode.NONE) {
                                                colors.secondaryContainer
                                            } else {
                                                colors.surfaceContainerLow
                                            },
                                            contentColor = if (plan.trigger.releaseMode != ReleaseMode.NONE) {
                                                colors.onSecondaryContainer
                                            } else {
                                                colors.onSurfaceVariant
                                            },
                                            useMonospace = true
                                        )
                                        AssistStatusBadge(
                                            label = plan.trigger.dispatchMode.shortCode,
                                            containerColor = colors.primaryContainer,
                                            contentColor = colors.onPrimaryContainer,
                                            useMonospace = true
                                        )
                                    }

                                    Box(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(48.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(colors.surfaceContainerLow)
                                                .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp))
                                                .clickable { menuExpanded = true }
                                                .padding(horizontal = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = plan.linkedSimulation?.sequence?.name ?: "Unlinked (None)",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Icon(
                                                imageVector = Icons.Default.ArrowDropDown,
                                                contentDescription = "Change linked macro for ${plan.trigger.label}",
                                                tint = colors.primary
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = menuExpanded,
                                            onDismissRequest = { menuExpanded = false }
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Unlinked (None)") },
                                                onClick = {
                                                    menuExpanded = false
                                                    onRelinkTrigger(plan.trigger.id, null)
                                                }
                                            )
                                            activePreset.simulations.forEach { sim ->
                                                DropdownMenuItem(
                                                    text = { Text("${sim.sequence.name} (${sim.orderedSteps.size} steps)") },
                                                    onClick = {
                                                        menuExpanded = false
                                                        onRelinkTrigger(plan.trigger.id, sim.sequence.id)
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    if (primaryIssue != null) {
                                        Text(
                                            text = "• ${primaryIssue.message}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (primaryIssue.severity == ConfigSeverity.ERROR) colors.error else colors.secondary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (presetAudit.stepIssues.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        presetAudit.stepIssues.forEach { stepIssue ->
                            Text(
                                text = "• ${stepIssue.message}",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.error
                            )
                        }
                    }
                }
            }
        }

        // Global Backup & Preset Import/Export
        item {
            AssistPanel(containerColor = colors.surfaceContainerLow) {
                AssistSectionHeader(
                    subtitleTag = "Preset Storage",
                    title = "Backup & Restore (${uiState.presets.size})"
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onExportJsonClick,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("export_json_button")
                    ) {
                        Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export JSON", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = onImportJsonClick,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("import_json_button")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import JSON", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // Real-time Dispatch Telemetry Stream
        item {
            AssistSectionHeader(
                subtitleTag = "Dispatch Telemetry",
                title = "Execution Log"
            )
        }

        if (uiState.engineState.recentLogs.isEmpty()) {
            item {
                AssistPanel(containerColor = colors.surfaceContainerLow) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Layers,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant
                        )
                        Text(
                            text = "No gesture dispatches recorded yet. Trigger an overlay button or run Test Macro to inspect live latency.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(uiState.engineState.recentLogs.take(8)) { log ->
                AssistPanel(
                    containerColor = colors.surfaceContainerLow,
                    borderColor = if (log.success) colors.outlineVariant else colors.error.copy(alpha = 0.6f),
                    contentPadding = 12.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = log.actionSummary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = log.engineLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        AssistStatusBadge(
                            label = "${log.latencyMs}ms",
                            containerColor = if (log.success) colors.tertiaryContainer else colors.errorContainer,
                            contentColor = if (log.success) colors.onTertiaryContainer else colors.onErrorContainer,
                            useMonospace = true
                        )
                    }
                }
            }
        }
    }
}
