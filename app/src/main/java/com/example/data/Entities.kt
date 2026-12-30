package com.example.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

import java.util.UUID

// [BLOCK: DATA_PERSISTENCE_ROOM_DB]

enum class TriggerMode(val displayName: String, val shortCode: String) {
    ON_CLICK("On Click", "CLICK"),
    CLICK_AND_TAP_THROUGH("Click + Tap-Through", "THROUGH"),
    HOLD_UNTIL_RELEASE("Hold Until Release", "HOLD"),
    LAUNCH_ON_FINGER_LIFT("On Finger Lift", "ON_RELEASE"),
    SWIPE_AND_HOLD_UNTIL_RELEASE("Swipe & Hold Until Release", "SWIPE_HOLD")
}

/**
 * Explicit overlay touch handling policy replacing legacy "Tap Throw" / "Tap Through":
 * - [PASS_THROUGH]: Default for combat triggers. Never freezes or blocks underlying game touches;
 *   forwards the trigger's own pointer stream on a separate synthetic pointer ID while keeping
 *   other fingers (e.g., camera swipe) completely uninterrupted.
 * - [BLOCK_TOUCH]: Explicitly consumes touches landing on the trigger region only and executes
 *   only the configured press/release action.
 */
enum class TouchPolicy(val displayName: String, val shortCode: String, val jsonKey: String) {
    PASS_THROUGH("Pass-Through", "PASS", "passThrough"),
    BLOCK_TOUCH("Block Touch", "BLOCK", "blockTouch");

    companion object {
        fun fromWire(raw: String?): TouchPolicy = when (raw?.trim()) {
            "BLOCK_TOUCH", "blockTouch" -> BLOCK_TOUCH
            else -> PASS_THROUGH
        }
    }
}

/**
 * Per-trigger release behavior executed only when THAT trigger's own pointerId lifts.
 */
enum class ReleaseMode(val displayName: String, val shortCode: String, val jsonKey: String) {
    NONE("None", "NONE", "none"),
    CLICK_AFTER_RELEASE("Click on Release", "CLK•REL", "clickAfterRelease"),
    SWIPE_AFTER_RELEASE("Swipe on Release", "SWP•REL", "swipeAfterRelease"),
    MACRO_ON_RELEASE("Macro on Release", "MAC•REL", "macroOnRelease");

    companion object {
        fun fromWire(raw: String?): ReleaseMode = when (raw?.trim()) {
            "CLICK_AFTER_RELEASE", "clickAfterRelease" -> CLICK_AFTER_RELEASE
            "SWIPE_AFTER_RELEASE", "swipeAfterRelease" -> SWIPE_AFTER_RELEASE
            "MACRO_ON_RELEASE", "macroOnRelease" -> MACRO_ON_RELEASE
            else -> NONE
        }
    }
}

enum class GestureActionType(val label: String) {
    TAP("Tap"),
    SWIPE("Swipe"),
    MACRO("Macro")
}

data class TriggerPosition(
    val x: Float,
    val y: Float
)

data class GestureAction(
    val type: GestureActionType = GestureActionType.TAP,
    val x: Float = 540f,
    val y: Float = 540f,
    val endX: Float = 540f,
    val endY: Float = 540f,
    val durationMs: Long = 35L,
    val macroId: Long? = null
)

/**
 * Clean, strictly isolated per-trigger configuration domain model.
 */
data class TriggerConfig(
    val id: String,
    val label: String,
    val position: TriggerPosition,
    val radius: Float,
    val touchPolicy: TouchPolicy,
    val releaseMode: ReleaseMode,
    val pressAction: GestureAction?,
    val releaseAction: GestureAction?,
    val releaseDelayMs: Long,
    val debounceMs: Long,
    val dispatchMode: DispatchEnginePreference
)

enum class TriggerSource(val displayName: String, val shortCode: String) {
    TOUCH("Touch Button", "TOUCH"),
    VOLUME_KEY("Volume Key", "VOL_KEY"),
    TOUCH_AND_VOLUME("Touch + Volume", "BOTH")
}

enum class VolumeKeyBinding(val displayName: String, val shortCode: String, val keyCode: Int) {
    NONE("Unbound", "NONE", -1),
    VOLUME_UP("Volume Up (+)", "VOL+", 24),   // KeyEvent.KEYCODE_VOLUME_UP
    VOLUME_DOWN("Volume Down (-)", "VOL-", 25) // KeyEvent.KEYCODE_VOLUME_DOWN
}

enum class GestureStepType(val displayName: String) {
    TAP("Tap"),
    LINEAR_SWIPE("Linear Swipe"),
    BEZIER_SWIPE("Bezier Curve"),
    DELAY("Delay Pause")
}

enum class DispatchEnginePreference(val label: String, val shortCode: String) {
    AUTO("Auto (Shizuku -> Accessibility)", "AUTO"),
    SHIZUKU_ONLY("Shizuku Low-Latency", "SHZ"),
    ACCESSIBILITY_ONLY("Accessibility Service", "A11Y")
}

@Entity(tableName = "presets")
data class PresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val targetPackageName: String = "",
    val masterEnabled: Boolean = true,
    val defaultDispatchEngine: DispatchEnginePreference = DispatchEnginePreference.AUTO,
    val capsuleX: Int = 48,
    val capsuleY: Int = 220,
    val autoMinimizeToEdge: Boolean = true,
    val recordedWidthPx: Int = 0,
    val recordedHeightPx: Int = 0,
    val showConnections: Boolean = false, // OFF by default when adding/editing triggers
    val isActive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun hasResolutionMismatch(currentWidthPx: Int, currentHeightPx: Int): Boolean {
        if (recordedWidthPx <= 0 || recordedHeightPx <= 0) return false
        return recordedWidthPx != currentWidthPx || recordedHeightPx != currentHeightPx
    }
}

@Entity(
    tableName = "overlay_triggers",
    foreignKeys = [
        ForeignKey(
            entity = PresetEntity::class,
            parentColumns = ["id"],
            childColumns = ["presetId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("presetId"), Index("linkedSimulationId")]
)
data class OverlayTriggerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val presetId: Long,
    val triggerUuid: String = UUID.randomUUID().toString(),
    val label: String,
    val xPos: Int,
    val yPos: Int,
    val sizeDp: Float = 56f,
    val alpha: Float = 0.88f,
    val triggerMode: TriggerMode = TriggerMode.ON_CLICK,
    val allowTapThrough: Boolean = true,
    val holdToRelease: Boolean = false,
    val triggerSource: TriggerSource = TriggerSource.TOUCH,
    val volumeKeyBinding: VolumeKeyBinding = VolumeKeyBinding.NONE,
    val consumeVolumeKey: Boolean = false,
    val linkedSimulationId: Long? = null,
    val isEnabled: Boolean = true,
    val touchPolicy: TouchPolicy = TouchPolicy.PASS_THROUGH,
    val releaseMode: ReleaseMode = ReleaseMode.NONE,
    val releaseDelayMs: Long = 0L,
    val debounceMs: Long = 50L,
    val dispatchMode: DispatchEnginePreference = DispatchEnginePreference.AUTO,
    val pressActionJson: String? = null,
    val releaseActionJson: String? = null
) {
    val isEffectiveTapThrough: Boolean
        get() = touchPolicy == TouchPolicy.PASS_THROUGH

    val isEffectiveHoldToRelease: Boolean
        get() = releaseMode != ReleaseMode.NONE || holdToRelease || triggerMode == TriggerMode.LAUNCH_ON_FINGER_LIFT

    val isSwipeAndHoldMode: Boolean
        get() = triggerMode == TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE

    val supportsTouchInput: Boolean
        get() = triggerSource == TriggerSource.TOUCH || triggerSource == TriggerSource.TOUCH_AND_VOLUME

    val supportsVolumeKeyInput: Boolean
        get() = (triggerSource == TriggerSource.VOLUME_KEY || triggerSource == TriggerSource.TOUCH_AND_VOLUME) &&
            volumeKeyBinding != VolumeKeyBinding.NONE

    val stableTriggerId: String
        get() = triggerUuid.ifBlank { "legacy_trig_$id" }

    val shortUuid: String
        get() = stableTriggerId.take(6).uppercase()

    val radiusPxHint: Float
        get() = sizeDp / 2f

    val pressAction: GestureAction?
        get() = GestureActionCodec.decode(pressActionJson)

    val releaseAction: GestureAction?
        get() = GestureActionCodec.decode(releaseActionJson)

    fun toTriggerConfig(): TriggerConfig = TriggerConfig(
        id = stableTriggerId,
        label = label,
        position = TriggerPosition(xPos.toFloat(), yPos.toFloat()),
        radius = radiusPxHint,
        touchPolicy = touchPolicy,
        releaseMode = releaseMode,
        pressAction = pressAction,
        releaseAction = releaseAction,
        releaseDelayMs = releaseDelayMs.coerceIn(0L, 2000L),
        debounceMs = debounceMs.coerceIn(0L, 500L),
        dispatchMode = dispatchMode
    )
}

@Entity(
    tableName = "simulation_sequences",
    foreignKeys = [
        ForeignKey(
            entity = PresetEntity::class,
            parentColumns = ["id"],
            childColumns = ["presetId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("presetId")]
)
data class SimulationSequenceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val presetId: Long,
    val name: String,
    val loopCount: Int = 1, // 0 = infinite until released/stopped (bounded by watchdog)
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "gesture_steps",
    foreignKeys = [
        ForeignKey(
            entity = SimulationSequenceEntity::class,
            parentColumns = ["id"],
            childColumns = ["simulationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("simulationId")]
)
data class GestureStepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val simulationId: Long,
    val stepOrder: Int,
    val stepType: GestureStepType,
    val startX: Float,
    val startY: Float,
    val endX: Float = startX,
    val endY: Float = startY,
    val controlX1: Float = startX,
    val controlY1: Float = startY,
    val controlX2: Float = endX,
    val controlY2: Float = endY,
    val durationMs: Long = 45L,
    val postDelayMs: Long = 60L,
    val executeOnRelease: Boolean = false,
    val holdAtEndUntilRelease: Boolean = false,
    val holdUntilRelease: Boolean = false
) {
    val isSwipeStep: Boolean
        get() = stepType == GestureStepType.LINEAR_SWIPE || stepType == GestureStepType.BEZIER_SWIPE

    val isTapHoldStep: Boolean
        get() = stepType == GestureStepType.TAP && holdUntilRelease
}

data class SimulationWithSteps(
    @Embedded val sequence: SimulationSequenceEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "simulationId"
    )
    val steps: List<GestureStepEntity>
) {
    val orderedSteps: List<GestureStepEntity>
        get() = steps.sortedBy { it.stepOrder }

    val totalDurationMs: Long
        get() = orderedSteps.sumOf { it.durationMs + it.postDelayMs }
}

data class PresetWithDetails(
    @Embedded val preset: PresetEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "presetId"
    )
    val triggers: List<OverlayTriggerEntity>,
    @Relation(
        entity = SimulationSequenceEntity::class,
        parentColumn = "id",
        entityColumn = "presetId"
    )
    val simulations: List<SimulationWithSteps>
)
