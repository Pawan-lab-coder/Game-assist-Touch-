package com.example.engine

import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import com.example.data.OverlayTriggerEntity
import com.example.data.PresetWithDetails
import com.example.data.ReleaseMode
import com.example.data.SimulationWithSteps
import com.example.data.TouchPolicy
import com.example.data.TriggerMode
import com.example.data.TriggerSource
import com.example.data.VolumeKeyBinding
import java.util.TreeSet
import java.util.UUID

// [BLOCK: TOUCH_MODE_AND_LINKING_CONTRACT]
/**
 * Inspired by GG Game Space (com.zjx.gamebox) TouchManager `fingerIdSet`:
 * Tracks up to 10 concurrent virtual finger IDs (0..9) using a sorted set so
 * simultaneous overlay triggers never collide onto the same pointer ID.
 */
class VirtualFingerPool(private val maxFingers: Int = MAX_CONCURRENT_FINGERS) {
    private val freeIds = TreeSet<Int>().apply {
        for (id in 0 until maxFingers.coerceIn(1, 16)) {
            add(id)
        }
    }
    private val keyToId = HashMap<String, Int>()

    @Synchronized
    fun acquire(key: String): Int {
        keyToId[key]?.let { return it }
        val id = if (freeIds.isNotEmpty()) {
            freeIds.pollFirst()!!
        } else {
            // Saturated pool: deterministically fold onto a valid slot instead of crashing
            (key.hashCode() and 0x7FFFFFFF) % maxFingers.coerceIn(1, 16)
        }
        keyToId[key] = id
        return id
    }

    @Synchronized
    fun peek(key: String): Int? = keyToId[key]

    @Synchronized
    fun release(key: String): Int? {
        val id = keyToId.remove(key) ?: return null
        if (id in 0 until maxFingers && !keyToId.values.contains(id)) {
            freeIds.add(id)
        }
        return id
    }

    @Synchronized
    fun activeIdsSnapshot(): Set<Int> = keyToId.values.toSet()

    @Synchronized
    fun activeCount(): Int = keyToId.size

    @Synchronized
    fun clearAll() {
        keyToId.clear()
        freeIds.clear()
        for (id in 0 until maxFingers.coerceIn(1, 16)) {
            freeIds.add(id)
        }
    }

    companion object {
        const val MAX_CONCURRENT_FINGERS = 10
    }
}

/**
 * Clean user-facing Trigger Behavior choices (mutually exclusive 1-of-4).
 * Maps cleanly onto the existing persisted [TriggerMode] enum without needing
 * a destructive Room migration.
 */
enum class TriggerBehavior(
    val displayName: String,
    val shortCode: String,
    val mappedMode: TriggerMode,
    val description: String
) {
    TAP_ONCE(
        displayName = "Tap",
        shortCode = "TAP",
        mappedMode = TriggerMode.ON_CLICK,
        description = "Runs linked macro once immediately on press."
    ),
    HOLD_REPEAT(
        displayName = "Repeat",
        shortCode = "REPEAT",
        mappedMode = TriggerMode.HOLD_UNTIL_RELEASE,
        description = "Loops linked macro continuously while held down."
    ),
    FIRE_ON_RELEASE(
        displayName = "On Lift",
        shortCode = "ON_LIFT",
        mappedMode = TriggerMode.LAUNCH_ON_FINGER_LIFT,
        description = "Arms on press down, fires when finger/key lifts."
    ),
    SWIPE_AND_HOLD(
        displayName = "Swipe+Hold",
        shortCode = "SWP•HLD",
        mappedMode = TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE,
        description = "Swipes on press and holds finger at endpoint until lift."
    );

    companion object {
        fun fromTrigger(trigger: OverlayTriggerEntity): TriggerBehavior {
            return when (trigger.triggerMode) {
                TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE -> SWIPE_AND_HOLD
                TriggerMode.HOLD_UNTIL_RELEASE -> HOLD_REPEAT
                TriggerMode.LAUNCH_ON_FINGER_LIFT -> FIRE_ON_RELEASE
                TriggerMode.CLICK_AND_TAP_THROUGH -> TAP_ONCE
                TriggerMode.ON_CLICK -> if (trigger.holdToRelease) FIRE_ON_RELEASE else TAP_ONCE
            }
        }
    }
}

/**
 * Mutually exclusive timing mode for individual TAP nodes inside a macro.
 */
enum class TapNodeTimingMode(val label: String, val badge: String?) {
    NORMAL("Normal", null),
    HOLD_UNTIL_RELEASE("Hold", "HOLD"),
    EXECUTE_ON_RELEASE("On Lift", "ON_RELEASE");

    companion object {
        fun fromStep(step: GestureStepEntity): TapNodeTimingMode {
            return when {
                step.holdUntilRelease -> HOLD_UNTIL_RELEASE
                step.executeOnRelease -> EXECUTE_ON_RELEASE
                else -> NORMAL
            }
        }
    }
}

/**
 * Single deterministic runtime action computed identically for touch triggers,
 * hardware volume triggers, UI badges, and validation audits.
 */
enum class EffectiveTriggerAction(val badgeLabel: String, val summary: String) {
    SINGLE_RUN("TAP", "Runs linked macro once on press"),
    SINGLE_RUN_TAP_THROUGH("THRU", "Passes touch to game + runs macro once"),
    FIRE_ON_RELEASE("ON_LIFT", "Arms on press, fires macro on finger/key lift"),
    FIRE_ON_RELEASE_TAP_THROUGH("THRU•LIFT", "Arms on press, passes touch + fires on lift"),
    HOLD_REPEAT_LOOP("REPEAT", "Repeats linked macro continuously while held"),
    HOLD_ACTIVE_NODE("HOLD", "Presses & holds virtual finger until release"),
    HOLD_SWIPE_ENDPOINT("SWP•HLD", "Swipes & holds finger at endpoint until release"),
    UNLINKED_TAP_THROUGH("PASSTHRU", "No macro linked — passes touch straight to game"),
    UNLINKED_BLOCKED("UNLINKED", "No macro linked — assign a macro to activate")
}

enum class ConfigSeverity { ERROR, WARNING, INFO }

enum class ConfigIssueCode {
    UNLINKED_MACRO,
    SWIPE_HOLD_WITHOUT_SWIPE,
    RELEASE_TRIGGER_WITH_HOLD_NODE,
    HOLD_TRIGGER_WITH_RELEASE_FLAG,
    NODE_BOTH_HOLD_AND_ON_RELEASE,
    VOLUME_KEY_MISSING_BINDING,
    VOLUME_KEY_NEEDS_ACCESSIBILITY,
    MULTIPLE_HOLD_NODES_IN_SEQUENCE,
    INFINITE_MACRO_ON_SINGLE_CLICK,
    TRIGGER_OVERRIDDEN_BY_HOLD_NODE
}

data class ConfigIssue(
    val code: ConfigIssueCode,
    val severity: ConfigSeverity,
    val message: String,
    val triggerId: Long? = null,
    val stepId: Long? = null,
    val canAutoFix: Boolean = false
)

data class TriggerExecutionPlan(
    val trigger: OverlayTriggerEntity,
    val linkedSimulation: SimulationWithSteps?,
    val action: EffectiveTriggerAction,
    val useTapThrough: Boolean,
    val useReleaseGate: Boolean,
    val useNodeHold: Boolean,
    val forceHoldSwipe: Boolean,
    val hasReleaseNodes: Boolean,
    val hasHoldNodes: Boolean,
    val hasTapHoldNodes: Boolean,
    val hasSwipeHoldNodes: Boolean,
    val issues: List<ConfigIssue>
) {
    val hasError: Boolean get() = issues.any { it.severity == ConfigSeverity.ERROR }
    val hasWarning: Boolean get() = issues.any { it.severity == ConfigSeverity.WARNING }
    val canAutoFix: Boolean get() = issues.any { it.canAutoFix }
}

data class PresetAuditResult(
    val plans: List<TriggerExecutionPlan>,
    val stepIssues: List<ConfigIssue>
) {
    val allIssues: List<ConfigIssue> = plans.flatMap { it.issues } + stepIssues
    val errorCount: Int get() = allIssues.count { it.severity == ConfigSeverity.ERROR }
    val warningCount: Int get() = allIssues.count { it.severity == ConfigSeverity.WARNING }
    val canAutoFixAny: Boolean get() = allIssues.any { it.canAutoFix }
}

data class PresetAutoFixResult(
    val updatedTriggers: List<OverlayTriggerEntity>,
    val updatedSteps: List<GestureStepEntity>,
    val fixedCount: Int
)

/**
 * Single source of truth for trigger-to-macro linking, touch-mode sanitization,
 * and conflict detection so users cannot mix incompatible modes.
 */
object TouchModeContract {

    /**
     * Normalizes an [OverlayTriggerEntity] so legacy flags never contradict
     * the selected [TriggerMode] or [TriggerSource].
     */
    fun sanitizeTrigger(trigger: OverlayTriggerEntity): OverlayTriggerEntity {
        val behavior = TriggerBehavior.fromTrigger(trigger)
        val cleanPolicy = trigger.touchPolicy
        val wantsTapThrough = cleanPolicy == TouchPolicy.PASS_THROUGH
        val normalizedSource = trigger.triggerSource
        val normalizedBinding = when {
            normalizedSource == TriggerSource.TOUCH -> VolumeKeyBinding.NONE
            trigger.volumeKeyBinding == VolumeKeyBinding.NONE -> VolumeKeyBinding.VOLUME_UP
            else -> trigger.volumeKeyBinding
        }
        val normalizedMode = when (behavior) {
            TriggerBehavior.TAP_ONCE -> if (wantsTapThrough && trigger.triggerMode == TriggerMode.CLICK_AND_TAP_THROUGH) {
                TriggerMode.CLICK_AND_TAP_THROUGH
            } else {
                TriggerMode.ON_CLICK
            }
            TriggerBehavior.HOLD_REPEAT -> TriggerMode.HOLD_UNTIL_RELEASE
            TriggerBehavior.FIRE_ON_RELEASE -> TriggerMode.LAUNCH_ON_FINGER_LIFT
            TriggerBehavior.SWIPE_AND_HOLD -> TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE
        }
        val normalizedHoldToRelease = behavior == TriggerBehavior.FIRE_ON_RELEASE || trigger.releaseMode != ReleaseMode.NONE
        val normalizedConsumeVol = if (normalizedSource == TriggerSource.TOUCH) false else trigger.consumeVolumeKey
        val cleanUuid = trigger.triggerUuid.ifBlank { UUID.randomUUID().toString() }

        return trigger.copy(
            triggerUuid = cleanUuid,
            triggerMode = normalizedMode,
            touchPolicy = cleanPolicy,
            allowTapThrough = wantsTapThrough,
            holdToRelease = normalizedHoldToRelease,
            triggerSource = normalizedSource,
            volumeKeyBinding = normalizedBinding,
            consumeVolumeKey = normalizedConsumeVol,
            releaseDelayMs = trigger.releaseDelayMs.coerceIn(0L, 2000L),
            debounceMs = trigger.debounceMs.coerceIn(0L, 500L)
        )
    }

    /**
     * Explicit touchPolicy switcher replacing legacy "Tap Throw" / "Tap Through".
     */
    fun applyTouchPolicy(
        trigger: OverlayTriggerEntity,
        policy: TouchPolicy
    ): OverlayTriggerEntity {
        val currentBehavior = TriggerBehavior.fromTrigger(trigger)
        val nextMode = if (currentBehavior == TriggerBehavior.TAP_ONCE) {
            if (policy == TouchPolicy.PASS_THROUGH) TriggerMode.CLICK_AND_TAP_THROUGH else TriggerMode.ON_CLICK
        } else {
            trigger.triggerMode
        }
        return sanitizeTrigger(
            trigger.copy(
                touchPolicy = policy,
                allowTapThrough = policy == TouchPolicy.PASS_THROUGH,
                triggerMode = nextMode
            )
        )
    }

    fun applyReleaseMode(
        trigger: OverlayTriggerEntity,
        releaseMode: ReleaseMode
    ): OverlayTriggerEntity {
        return sanitizeTrigger(
            trigger.copy(
                releaseMode = releaseMode,
                holdToRelease = releaseMode != ReleaseMode.NONE
            )
        )
    }

    /**
     * Cleanly applies a single mutually exclusive [TriggerBehavior] while preserving
     * the orthogonal [TouchPolicy] option.
     */
    fun applyTriggerBehavior(
        trigger: OverlayTriggerEntity,
        behavior: TriggerBehavior
    ): OverlayTriggerEntity {
        val nextMode = when (behavior) {
            TriggerBehavior.TAP_ONCE -> if (trigger.touchPolicy == TouchPolicy.PASS_THROUGH) TriggerMode.CLICK_AND_TAP_THROUGH else TriggerMode.ON_CLICK
            TriggerBehavior.HOLD_REPEAT -> TriggerMode.HOLD_UNTIL_RELEASE
            TriggerBehavior.FIRE_ON_RELEASE -> TriggerMode.LAUNCH_ON_FINGER_LIFT
            TriggerBehavior.SWIPE_AND_HOLD -> TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE
        }
        return sanitizeTrigger(
            trigger.copy(
                triggerMode = nextMode,
                holdToRelease = behavior == TriggerBehavior.FIRE_ON_RELEASE
            )
        )
    }

    /**
     * Cleanly toggles the orthogonal Overlay Pass-Through option without
     * clobbering `REPEAT`, `ON_LIFT`, or `SWIPE+HOLD` behaviors.
     */
    fun applyTapThrough(
        trigger: OverlayTriggerEntity,
        enabled: Boolean
    ): OverlayTriggerEntity {
        return applyTouchPolicy(trigger, if (enabled) TouchPolicy.PASS_THROUGH else TouchPolicy.BLOCK_TOUCH)
    }

    fun areTriggerIdsUnique(triggers: List<OverlayTriggerEntity>): Boolean {
        val ids = triggers.map { it.stableTriggerId }
        return ids.size == ids.toSet().size
    }

    /**
     * Normalizes a [GestureStepEntity] so mutually exclusive flags are never combined.
     */
    fun sanitizeStep(step: GestureStepEntity): GestureStepEntity {
        return when (step.stepType) {
            GestureStepType.TAP -> {
                // Hold-until-release and Execute-on-release cannot both be active on one tap
                val cleanHold = step.holdUntilRelease
                val cleanOnRelease = if (cleanHold) false else step.executeOnRelease
                step.copy(
                    holdUntilRelease = cleanHold,
                    executeOnRelease = cleanOnRelease,
                    holdAtEndUntilRelease = false
                )
            }
            GestureStepType.LINEAR_SWIPE, GestureStepType.BEZIER_SWIPE -> {
                step.copy(
                    holdUntilRelease = false
                )
            }
            GestureStepType.DELAY -> {
                step.copy(
                    executeOnRelease = false,
                    holdAtEndUntilRelease = false,
                    holdUntilRelease = false
                )
            }
        }
    }

    fun applyStepTypeChange(step: GestureStepEntity, newType: GestureStepType): GestureStepEntity {
        val adjustedEnd = if (newType != GestureStepType.TAP && step.startX == step.endX && step.startY == step.endY) {
            step.copy(
                stepType = newType,
                endX = step.startX + 180f,
                endY = step.startY,
                controlX1 = step.startX + 60f,
                controlY1 = (step.startY - 90f).coerceAtLeast(24f),
                controlX2 = step.startX + 120f,
                controlY2 = step.startY + 90f
            )
        } else {
            step.copy(stepType = newType)
        }
        return sanitizeStep(adjustedEnd)
    }

    fun applyTapNodeTiming(step: GestureStepEntity, timing: TapNodeTimingMode): GestureStepEntity {
        if (step.stepType != GestureStepType.TAP) return sanitizeStep(step)
        return when (timing) {
            TapNodeTimingMode.NORMAL -> step.copy(holdUntilRelease = false, executeOnRelease = false)
            TapNodeTimingMode.HOLD_UNTIL_RELEASE -> step.copy(holdUntilRelease = true, executeOnRelease = false)
            TapNodeTimingMode.EXECUTE_ON_RELEASE -> step.copy(holdUntilRelease = false, executeOnRelease = true)
        }
    }

    /**
     * Resolves a deterministic [TriggerExecutionPlan] shared by Touch Triggers,
     * Volume Key Triggers, UI Popovers, and the Command Hub Trigger Group audit card.
     */
    fun resolveExecutionPlan(
        rawTrigger: OverlayTriggerEntity,
        linkedSim: SimulationWithSteps?,
        accessibilityConnected: Boolean = true
    ): TriggerExecutionPlan {
        val trigger = sanitizeTrigger(rawTrigger)
        val behavior = TriggerBehavior.fromTrigger(trigger)
        val steps = linkedSim?.orderedSteps ?: emptyList()
        val hasTapHoldNodes = steps.any { it.isTapHoldStep }
        val hasSwipeHoldNodes = steps.any { it.isSwipeStep && it.holdAtEndUntilRelease }
        val hasAnyHoldNodes = hasTapHoldNodes || hasSwipeHoldNodes
        val hasSwipeStep = steps.any { it.isSwipeStep }
        val hasReleaseNodes = steps.any { it.executeOnRelease }
        val useTapThrough = trigger.allowTapThrough || trigger.triggerMode == TriggerMode.CLICK_AND_TAP_THROUGH

        val issues = mutableListOf<ConfigIssue>()

        // Detect raw trigger legacy contradiction before sanitization
        if ((rawTrigger.triggerMode == TriggerMode.HOLD_UNTIL_RELEASE ||
                rawTrigger.triggerMode == TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE) &&
            rawTrigger.holdToRelease
        ) {
            issues.add(
                ConfigIssue(
                    code = ConfigIssueCode.HOLD_TRIGGER_WITH_RELEASE_FLAG,
                    severity = ConfigSeverity.WARNING,
                    message = "Hold-down mode conflicts with 'Fire on Lift' flag — will auto-clean.",
                    triggerId = trigger.id,
                    canAutoFix = true
                )
            )
        }

        if (rawTrigger.triggerSource != TriggerSource.TOUCH) {
            if (rawTrigger.volumeKeyBinding == VolumeKeyBinding.NONE) {
                issues.add(
                    ConfigIssue(
                        code = ConfigIssueCode.VOLUME_KEY_MISSING_BINDING,
                        severity = ConfigSeverity.ERROR,
                        message = "Volume input selected with no hardware key bound.",
                        triggerId = trigger.id,
                        canAutoFix = true
                    )
                )
            }
            if (!accessibilityConnected) {
                issues.add(
                    ConfigIssue(
                        code = ConfigIssueCode.VOLUME_KEY_NEEDS_ACCESSIBILITY,
                        severity = ConfigSeverity.WARNING,
                        message = "Enable Accessibility Service to detect hardware Volume keys.",
                        triggerId = trigger.id,
                        canAutoFix = false
                    )
                )
            }
        }

        if (linkedSim == null || steps.isEmpty()) {
            issues.add(
                ConfigIssue(
                    code = ConfigIssueCode.UNLINKED_MACRO,
                    severity = if (useTapThrough) ConfigSeverity.INFO else ConfigSeverity.WARNING,
                    message = if (useTapThrough) {
                        "No macro linked — button passes touch straight to game."
                    } else {
                        "No macro linked — link a macro sequence for this trigger."
                    },
                    triggerId = trigger.id,
                    canAutoFix = false
                )
            )
            return TriggerExecutionPlan(
                trigger = trigger,
                linkedSimulation = null,
                action = if (useTapThrough) EffectiveTriggerAction.UNLINKED_TAP_THROUGH else EffectiveTriggerAction.UNLINKED_BLOCKED,
                useTapThrough = useTapThrough,
                useReleaseGate = false,
                useNodeHold = false,
                forceHoldSwipe = false,
                hasReleaseNodes = false,
                hasHoldNodes = false,
                hasTapHoldNodes = false,
                hasSwipeHoldNodes = false,
                issues = issues
            )
        }

        // Check incompatible Trigger <-> Node combinations
        if (behavior == TriggerBehavior.SWIPE_AND_HOLD && !hasSwipeStep) {
            issues.add(
                ConfigIssue(
                    code = ConfigIssueCode.SWIPE_HOLD_WITHOUT_SWIPE,
                    severity = ConfigSeverity.ERROR,
                    message = "Swipe+Hold selected, but '${linkedSim.sequence.name}' has no Swipe/Bezier step.",
                    triggerId = trigger.id,
                    canAutoFix = true
                )
            )
        }

        if (behavior == TriggerBehavior.FIRE_ON_RELEASE && hasAnyHoldNodes) {
            issues.add(
                ConfigIssue(
                    code = ConfigIssueCode.RELEASE_TRIGGER_WITH_HOLD_NODE,
                    severity = ConfigSeverity.ERROR,
                    message = "'On Lift' conflicts with a HOLD node in '${linkedSim.sequence.name}'. Switch trigger to Hold/Swipe+Hold.",
                    triggerId = trigger.id,
                    canAutoFix = true
                )
            )
        } else if (behavior == TriggerBehavior.TAP_ONCE && hasAnyHoldNodes) {
            issues.add(
                ConfigIssue(
                    code = ConfigIssueCode.TRIGGER_OVERRIDDEN_BY_HOLD_NODE,
                    severity = ConfigSeverity.INFO,
                    message = "Linked macro has a HOLD node — holding this trigger keeps the virtual finger pressed.",
                    triggerId = trigger.id,
                    canAutoFix = true
                )
            )
        }

        if (behavior == TriggerBehavior.TAP_ONCE && !hasAnyHoldNodes && linkedSim.sequence.loopCount <= 0) {
            issues.add(
                ConfigIssue(
                    code = ConfigIssueCode.INFINITE_MACRO_ON_SINGLE_CLICK,
                    severity = ConfigSeverity.WARNING,
                    message = "'${linkedSim.sequence.name}' is set to ∞ loop. Use 'Repeat' mode so releasing stops it.",
                    triggerId = trigger.id,
                    canAutoFix = true
                )
            )
        }

        val holdNodeCount = steps.count { it.isTapHoldStep || (it.isSwipeStep && it.holdAtEndUntilRelease) }
        if (holdNodeCount > 1) {
            issues.add(
                ConfigIssue(
                    code = ConfigIssueCode.MULTIPLE_HOLD_NODES_IN_SEQUENCE,
                    severity = ConfigSeverity.INFO,
                    message = "$holdNodeCount hold nodes found — trigger hold binds to the first hold node.",
                    triggerId = trigger.id,
                    canAutoFix = false
                )
            )
        }

        // Resolve single deterministic runtime action
        val forceHoldSwipe = behavior == TriggerBehavior.SWIPE_AND_HOLD && hasSwipeStep
        val useNodeHold = hasAnyHoldNodes || forceHoldSwipe
        val useReleaseGate = !useNodeHold && behavior != TriggerBehavior.HOLD_REPEAT &&
            (behavior == TriggerBehavior.FIRE_ON_RELEASE || hasReleaseNodes)

        val action = when {
            hasSwipeHoldNodes || forceHoldSwipe -> EffectiveTriggerAction.HOLD_SWIPE_ENDPOINT
            hasTapHoldNodes -> EffectiveTriggerAction.HOLD_ACTIVE_NODE
            behavior == TriggerBehavior.HOLD_REPEAT -> EffectiveTriggerAction.HOLD_REPEAT_LOOP
            useReleaseGate && useTapThrough -> EffectiveTriggerAction.FIRE_ON_RELEASE_TAP_THROUGH
            useReleaseGate -> EffectiveTriggerAction.FIRE_ON_RELEASE
            useTapThrough -> EffectiveTriggerAction.SINGLE_RUN_TAP_THROUGH
            else -> EffectiveTriggerAction.SINGLE_RUN
        }

        return TriggerExecutionPlan(
            trigger = trigger,
            linkedSimulation = linkedSim,
            action = action,
            useTapThrough = useTapThrough,
            useReleaseGate = useReleaseGate,
            useNodeHold = useNodeHold,
            forceHoldSwipe = forceHoldSwipe,
            hasReleaseNodes = hasReleaseNodes,
            hasHoldNodes = hasAnyHoldNodes,
            hasTapHoldNodes = hasTapHoldNodes,
            hasSwipeHoldNodes = hasSwipeHoldNodes,
            issues = issues
        )
    }

    /**
     * Audits an entire preset (GG Game Space Trigger Group view).
     */
    fun auditPreset(
        preset: PresetWithDetails,
        accessibilityConnected: Boolean
    ): PresetAuditResult {
        val plans = preset.triggers.map { trigger ->
            val sim = preset.simulations.firstOrNull { it.sequence.id == trigger.linkedSimulationId }
            resolveExecutionPlan(trigger, sim, accessibilityConnected)
        }
        val stepIssues = mutableListOf<ConfigIssue>()
        preset.simulations.forEach { sim ->
            sim.orderedSteps.forEach { step ->
                if (step.stepType == GestureStepType.TAP && step.holdUntilRelease && step.executeOnRelease) {
                    stepIssues.add(
                        ConfigIssue(
                            code = ConfigIssueCode.NODE_BOTH_HOLD_AND_ON_RELEASE,
                            severity = ConfigSeverity.ERROR,
                            message = "${sim.sequence.name} #${step.stepOrder + 1} has both HOLD and ON_RELEASE enabled.",
                            stepId = step.id,
                            canAutoFix = true
                        )
                    )
                }
            }
        }
        return PresetAuditResult(plans = plans, stepIssues = stepIssues)
    }

    /**
     * Repairs every auto-fixable mode mismatch on a single trigger cleanly.
     */
    fun autoFixTrigger(
        rawTrigger: OverlayTriggerEntity,
        linkedSim: SimulationWithSteps?
    ): OverlayTriggerEntity {
        var next = sanitizeTrigger(rawTrigger)
        val steps = linkedSim?.orderedSteps ?: return next
        val hasTapHold = steps.any { it.isTapHoldStep }
        val hasSwipeHold = steps.any { it.isSwipeStep && it.holdAtEndUntilRelease }
        val hasSwipe = steps.any { it.isSwipeStep }
        val behavior = TriggerBehavior.fromTrigger(next)

        next = when {
            behavior == TriggerBehavior.SWIPE_AND_HOLD && !hasSwipe -> {
                applyTriggerBehavior(next, if (hasTapHold) TriggerBehavior.HOLD_REPEAT else TriggerBehavior.TAP_ONCE)
            }
            behavior == TriggerBehavior.FIRE_ON_RELEASE && (hasTapHold || hasSwipeHold) -> {
                applyTriggerBehavior(next, if (hasSwipeHold) TriggerBehavior.SWIPE_AND_HOLD else TriggerBehavior.HOLD_REPEAT)
            }
            behavior == TriggerBehavior.TAP_ONCE && hasSwipeHold -> {
                applyTriggerBehavior(next, TriggerBehavior.SWIPE_AND_HOLD)
            }
            behavior == TriggerBehavior.TAP_ONCE && hasTapHold -> {
                applyTriggerBehavior(next, TriggerBehavior.HOLD_REPEAT)
            }
            behavior == TriggerBehavior.TAP_ONCE && linkedSim.sequence.loopCount <= 0 -> {
                applyTriggerBehavior(next, TriggerBehavior.HOLD_REPEAT)
            }
            else -> next
        }
        return sanitizeTrigger(next)
    }

    /**
     * Repairs every auto-fixable trigger & step conflict in a preset.
     */
    fun autoFixPreset(preset: PresetWithDetails): PresetAutoFixResult {
        val updatedSteps = mutableListOf<GestureStepEntity>()
        val sanitizedSims = preset.simulations.map { sim ->
            val fixedSteps = sim.steps.map { raw ->
                val clean = sanitizeStep(raw)
                if (clean != raw) {
                    updatedSteps.add(clean)
                }
                clean
            }
            sim.copy(steps = fixedSteps)
        }
        val updatedTriggers = mutableListOf<OverlayTriggerEntity>()
        preset.triggers.forEach { rawTrig ->
            val sim = sanitizedSims.firstOrNull { it.sequence.id == rawTrig.linkedSimulationId }
            val fixed = autoFixTrigger(rawTrig, sim)
            if (fixed != rawTrig) {
                updatedTriggers.add(fixed)
            }
        }
        return PresetAutoFixResult(
            updatedTriggers = updatedTriggers,
            updatedSteps = updatedSteps,
            fixedCount = updatedTriggers.size + updatedSteps.size
        )
    }
}
