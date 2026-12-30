package com.example.ui

import android.view.MotionEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.DispatchEnginePreference
import com.example.data.GestureAction
import com.example.data.GestureActionType
import com.example.engine.DispatchBackendTag
import com.example.engine.TouchModeContract
import com.example.ui.theme.AssistPanel
import com.example.ui.theme.AssistSectionHeader
import com.example.ui.theme.AssistStatusBadge
import com.example.ui.theme.GameAssistOverlayTheme
import com.example.ui.theme.MonoTypography
import com.example.ui.theme.MonospaceReadout
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// [BLOCK: MULTITOUCH_LAB_SCREEN]
/**
 * Built-in pure-black holographic Multi-Touch & Release Lab:
 * 1. Live concurrent multi-touch test pad with Fire Hold (PASS_THROUGH + CLICK_AFTER_RELEASE)
 *    + free Camera Swipe region using real Android pointerId tracking and neon reticles.
 * 2. Cancellable 50ms debounce countdown on Fire release -> dispatches Switch tap on a separate
 *    synthetic pointer pool (IDs 6..13) without disrupting active camera swipe pointers.
 * 3. JSON Inspect / Export bottom sheet verifying every trigger has a unique UUID, explicit
 *    touchPolicy, and independent releaseAction payload.
 * 4. Scrollable Router Dispatch Log (SHZ vs A11Y vs ERR, queue depth, dropped/cancelled counts).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun MultiTouchLabScreen(
    uiState: GameAssistUiState,
    inspectJsonProvider: () -> String,
    onLabDispatchRelease: (String, String, GestureAction, DispatchEnginePreference, String) -> Unit,
    onReleaseAll: () -> Unit,
    onExportJsonClick: () -> Unit,
    onNotify: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    GameAssistOverlayTheme {
        val colors = MaterialTheme.colorScheme
        val scope = rememberCoroutineScope()
        val clipboard = LocalClipboardManager.current

        val router = uiState.routerState
        val activePresetTriggers = uiState.activePreset?.triggers ?: emptyList()
        val idsUnique = remember(activePresetTriggers) {
            TouchModeContract.areTriggerIdsUnique(activePresetTriggers)
        }

        // Real physical pointerId tracking inside the lab pad
        val livePointers = remember { mutableStateMapOf<Int, Offset>() }
        var firePointerId by remember { mutableStateOf<Int?>(null) }
        var cameraPointerCount by remember { mutableIntStateOf(0) }
        var releaseCount by remember { mutableIntStateOf(0) }
        var cancelledReleaseCount by remember { mutableIntStateOf(0) }
        var pendingDebounceMs by remember { mutableIntStateOf(0) }
        var pendingReleaseJob by remember { mutableStateOf<Job?>(null) }
        var showInspectSheet by remember { mutableStateOf(false) }

        val fireZoneFractionX = 0.34f
        val debounceTargetMs = 50L
        val switchAction = remember {
            GestureAction(
                type = GestureActionType.TAP,
                x = 760f,
                y = 820f,
                durationMs = 35L
            )
        }

        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .background(colors.background),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header + Actions
            item {
                AssistPanel(
                    containerColor = colors.surfaceContainerLow,
                    borderColor = colors.primary.copy(alpha = 0.45f)
                ) {
                    AssistSectionHeader(
                        subtitleTag = "Diagnostic Sandbox",
                        title = "Multi-Touch & Release Lab",
                        trailing = {
                            AssistStatusBadge(
                                label = if (idsUnique) "IDs Unique" else "ID Conflict",
                                containerColor = if (idsUnique) colors.tertiaryContainer else colors.errorContainer,
                                contentColor = if (idsUnique) colors.onTertiaryContainer else colors.onErrorContainer,
                                useMonospace = true
                            )
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Hold the Fire zone (p#1) while dragging across Camera Swipe (p#2+). Lift Fire to watch the 50ms cancellable debounce fire Switch on a separate synthetic stream.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { showInspectSheet = true },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("open_json_inspect_button")
                        ) {
                            Icon(Icons.Default.Code, contentDescription = "Inspect trigger JSON", modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("JSON Inspect", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                pendingReleaseJob?.cancel()
                                pendingReleaseJob = null
                                pendingDebounceMs = 0
                                livePointers.clear()
                                firePointerId = null
                                cameraPointerCount = 0
                                onReleaseAll()
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("lab_reset_pointers_button")
                        ) {
                            Icon(Icons.Default.LayersClear, contentDescription = "Release all synthetic pointers", modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reset", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            // Live Simultaneous Multi-Touch Test Pad
            item {
                var padWidthPx by remember { mutableIntStateOf(1) }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .testTag("multitouch_lab_pad"),
                    color = colors.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(
                        1.5.dp,
                        when {
                            pendingDebounceMs > 0 -> colors.secondary
                            firePointerId != null -> colors.tertiary
                            else -> colors.outlineVariant
                        }
                    )
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInteropFilter { event ->
                                val w = padWidthPx.coerceAtLeast(1).toFloat()
                                val splitX = w * fireZoneFractionX
                                val idx = event.actionIndex
                                val pid = event.getPointerId(idx)

                                when (event.actionMasked) {
                                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                                        val pt = Offset(event.getX(idx), event.getY(idx))
                                        livePointers[pid] = pt
                                        if (pt.x <= splitX && firePointerId == null) {
                                            firePointerId = pid
                                            if (pendingReleaseJob?.isActive == true) {
                                                pendingReleaseJob?.cancel()
                                                pendingReleaseJob = null
                                                pendingDebounceMs = 0
                                                cancelledReleaseCount++
                                            }
                                        }
                                        cameraPointerCount = livePointers.keys.count { it != firePointerId }
                                        true
                                    }
                                    MotionEvent.ACTION_MOVE -> {
                                        for (i in 0 until event.pointerCount) {
                                            val mPid = event.getPointerId(i)
                                            livePointers[mPid] = Offset(event.getX(i), event.getY(i))
                                        }
                                        cameraPointerCount = livePointers.keys.count { it != firePointerId }
                                        true
                                    }
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                                        livePointers.remove(pid)
                                        if (pid == firePointerId) {
                                            firePointerId = null
                                            pendingReleaseJob?.cancel()
                                            pendingReleaseJob = scope.launch {
                                                var remaining = debounceTargetMs.toInt()
                                                while (remaining > 0) {
                                                    pendingDebounceMs = remaining
                                                    delay(10L)
                                                    remaining -= 10
                                                }
                                                pendingDebounceMs = 0
                                                releaseCount++
                                                val mode = uiState.activePreset?.preset?.defaultDispatchEngine
                                                    ?: DispatchEnginePreference.AUTO
                                                onLabDispatchRelease(
                                                    "lab_fire_t1",
                                                    "LAB-T1",
                                                    switchAction,
                                                    mode,
                                                    "LAB_REL"
                                                )
                                            }
                                        }
                                        cameraPointerCount = livePointers.keys.count { it != firePointerId }
                                        true
                                    }
                                    MotionEvent.ACTION_CANCEL -> {
                                        livePointers.clear()
                                        firePointerId = null
                                        cameraPointerCount = 0
                                        pendingReleaseJob?.cancel()
                                        pendingReleaseJob = null
                                        pendingDebounceMs = 0
                                        cancelledReleaseCount++
                                        true
                                    }
                                    else -> false
                                }
                            }
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            padWidthPx = size.width.toInt()
                            val splitX = size.width * fireZoneFractionX

                            // Fire Hold zone highlight
                            if (firePointerId != null) {
                                drawRect(
                                    color = colors.tertiary.copy(alpha = 0.14f),
                                    topLeft = Offset.Zero,
                                    size = androidx.compose.ui.geometry.Size(splitX, size.height)
                                )
                            } else if (pendingDebounceMs > 0) {
                                drawRect(
                                    color = colors.secondary.copy(alpha = 0.16f),
                                    topLeft = Offset.Zero,
                                    size = androidx.compose.ui.geometry.Size(splitX, size.height)
                                )
                            }

                            // Divider line
                            drawLine(
                                color = colors.outline,
                                start = Offset(splitX, 0f),
                                end = Offset(splitX, size.height),
                                strokeWidth = 2f
                            )

                            // Live neon reticles for every physical finger
                            livePointers.forEach { (pid, pos) ->
                                val isFire = pid == firePointerId
                                val ringColor = if (isFire) colors.tertiary else colors.primary
                                drawCircle(
                                    color = ringColor.copy(alpha = 0.22f),
                                    radius = 44f,
                                    center = pos
                                )
                                drawCircle(
                                    color = ringColor,
                                    radius = 30f,
                                    center = pos,
                                    style = Stroke(width = 3f)
                                )
                                drawCircle(
                                    color = colors.onSurface,
                                    radius = 5f,
                                    center = pos
                                )
                            }
                        }

                        // Labels overlay
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(fireZoneFractionX),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                AssistStatusBadge(
                                    label = "FIRE • PASS",
                                    containerColor = if (firePointerId != null) colors.tertiaryContainer else colors.surfaceContainerHigh,
                                    contentColor = if (firePointerId != null) colors.onTertiaryContainer else colors.primary,
                                    useMonospace = true
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = when {
                                        pendingDebounceMs > 0 -> "ARMED ${pendingDebounceMs}ms"
                                        firePointerId != null -> "HELD p#$firePointerId"
                                        else -> "Hold here"
                                    },
                                    style = MonoTypography.readoutSmall,
                                    color = when {
                                        pendingDebounceMs > 0 -> colors.secondary
                                        firePointerId != null -> colors.tertiary
                                        else -> colors.onSurfaceVariant
                                    }
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f - fireZoneFractionX)
                                    .padding(start = 12.dp),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    AssistStatusBadge(
                                        label = "CAMERA SWIPE",
                                        containerColor = colors.surfaceContainerHigh,
                                        contentColor = colors.primary,
                                        useMonospace = true
                                    )
                                    if (cameraPointerCount > 0) {
                                        AssistStatusBadge(
                                            label = "$cameraPointerCount live",
                                            containerColor = colors.primaryContainer,
                                            contentColor = colors.onPrimaryContainer,
                                            useMonospace = true
                                        )
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = "Drag freely with 1+ other fingers while Fire is held",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Live Stream & Counter Readouts
            item {
                AssistPanel(containerColor = colors.surfaceContainerLow) {
                    AssistSectionHeader(
                        subtitleTag = "Isolated Streams",
                        title = "Pointer Pools & Counters"
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MonospaceReadout(
                            label = "Phys Ptrs",
                            value = "${livePointers.size}",
                            accentColor = colors.primary,
                            modifier = Modifier.weight(1f)
                        )
                        MonospaceReadout(
                            label = "Fwd (2..5)",
                            value = "${router.activeForwardPointerIds.size}",
                            accentColor = colors.tertiary,
                            modifier = Modifier.weight(1f)
                        )
                        MonospaceReadout(
                            label = "Mac (6..13)",
                            value = "${router.activeMacroPointerIds.size}",
                            accentColor = colors.secondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MonospaceReadout(
                            label = "Queue",
                            value = "${router.totalQueueDepth}",
                            accentColor = colors.primary,
                            modifier = Modifier.weight(1f)
                        )
                        MonospaceReadout(
                            label = "Dropped",
                            value = "${router.totalDropped}",
                            accentColor = colors.error,
                            modifier = Modifier.weight(1f)
                        )
                        MonospaceReadout(
                            label = "Cancelled",
                            value = "${router.totalCancelled + cancelledReleaseCount}",
                            accentColor = colors.secondary,
                            modifier = Modifier.weight(1f)
                        )
                        MonospaceReadout(
                            label = "Lab Fired",
                            value = "$releaseCount",
                            accentColor = colors.tertiary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Live Router Dispatch Log
            item {
                AssistSectionHeader(
                    subtitleTag = "Real-Time Router Stream",
                    title = "Backend Log (SHZ / A11Y / ERR)"
                )
            }

            if (router.recentLogs.isEmpty()) {
                item {
                    AssistPanel(containerColor = colors.surfaceContainerLow) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.TouchApp,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant
                            )
                            Text(
                                text = "Hold and lift the Fire zone above to record live backend routing, latency, and synthetic pointer IDs.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(router.recentLogs.take(18)) { entry ->
                    val (tagBg, tagFg) = when (entry.backend) {
                        DispatchBackendTag.SHZ -> colors.tertiaryContainer to colors.onTertiaryContainer
                        DispatchBackendTag.A11Y -> colors.primaryContainer to colors.onPrimaryContainer
                        DispatchBackendTag.ERR -> colors.errorContainer to colors.onErrorContainer
                        DispatchBackendTag.IDLE -> colors.surfaceContainerHigh to colors.onSurfaceVariant
                    }
                    AssistPanel(
                        containerColor = colors.surfaceContainerLow,
                        borderColor = if (entry.status == "ERROR" || entry.status == "DROPPED") {
                            colors.error.copy(alpha = 0.65f)
                        } else {
                            colors.outlineVariant
                        },
                        contentPadding = 10.dp
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    AssistStatusBadge(
                                        label = entry.backend.label,
                                        containerColor = tagBg,
                                        contentColor = tagFg,
                                        useMonospace = true
                                    )
                                    Text(
                                        text = "[${entry.triggerLabel}] ${entry.status}",
                                        style = MonoTypography.readoutSmall,
                                        color = colors.onSurface,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${entry.eventSummary} • Q:${entry.queueDepth}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "${entry.latencyMs}ms",
                                style = MonoTypography.readoutSmall,
                                color = tagFg,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        if (showInspectSheet) {
            val inspectJson = remember(activePresetTriggers) { inspectJsonProvider() }
            ModalBottomSheet(
                onDismissRequest = { showInspectSheet = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = colors.surfaceContainerHigh,
                contentColor = colors.onSurface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Trigger Config JSON",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.primary
                            )
                            Text(
                                text = "${activePresetTriggers.size} isolated trigger(s) • IDs unique: $idsUnique",
                                style = MonoTypography.readoutSmall,
                                color = if (idsUnique) colors.tertiary else colors.error
                            )
                        }
                        AssistStatusBadge(
                            label = "v5",
                            containerColor = colors.primaryContainer,
                            contentColor = colors.onPrimaryContainer,
                            useMonospace = true
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.background)
                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Text(
                            text = inspectJson,
                            style = MonoTypography.readoutSmall,
                            color = colors.tertiary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                clipboard.setText(AnnotatedString(inspectJson))
                                onNotify("Copied trigger JSON to clipboard.")
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("copy_inspect_json_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy JSON", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy JSON", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                showInspectSheet = false
                                onExportJsonClick()
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.Default.Upload, contentDescription = "Export backup file", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export File", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}
