package com.example.data

import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

// [BLOCK: DATA_PERSISTENCE_ROOM_DB]
@JsonClass(generateAdapter = true)
data class ExportedGestureAction(
    val type: String = GestureActionType.TAP.name,
    val x: Float = 540f,
    val y: Float = 540f,
    val endX: Float = 540f,
    val endY: Float = 540f,
    val durationMs: Long = 35L,
    val macroId: Long? = null
)

object GestureActionCodec {
    private val moshi: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }
    private val adapter by lazy { moshi.adapter(ExportedGestureAction::class.java) }

    fun encode(action: GestureAction?): String? {
        if (action == null) return null
        return runCatching {
            adapter.toJson(
                ExportedGestureAction(
                    type = action.type.name,
                    x = action.x,
                    y = action.y,
                    endX = action.endX,
                    endY = action.endY,
                    durationMs = action.durationMs,
                    macroId = action.macroId
                )
            )
        }.getOrNull()
    }

    fun decode(json: String?): GestureAction? {
        if (json.isNullOrBlank()) return null
        return runCatching {
            val dto = adapter.fromJson(json) ?: return null
            GestureAction(
                type = runCatching { GestureActionType.valueOf(dto.type) }
                    .getOrDefault(GestureActionType.TAP),
                x = dto.x,
                y = dto.y,
                endX = dto.endX,
                endY = dto.endY,
                durationMs = dto.durationMs.coerceIn(12L, 5000L),
                macroId = dto.macroId
            )
        }.getOrNull()
    }
}

@JsonClass(generateAdapter = true)
data class PresetExportBundle(
    val schemaVersion: Int = 5,
    val exportedAt: Long = System.currentTimeMillis(),
    val presets: List<ExportedPreset>
)

@JsonClass(generateAdapter = true)
data class ExportedPreset(
    val name: String,
    val targetPackageName: String = "",
    val masterEnabled: Boolean = true,
    val defaultDispatchEngine: String = DispatchEnginePreference.AUTO.name,
    val capsuleX: Int = 48,
    val capsuleY: Int = 220,
    val autoMinimizeToEdge: Boolean = true,
    val recordedWidthPx: Int = 0,
    val recordedHeightPx: Int = 0,
    val showConnections: Boolean = false,
    val simulations: List<ExportedSimulation> = emptyList(),
    val triggers: List<ExportedTrigger> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ExportedSimulation(
    val tempKey: String,
    val name: String,
    val loopCount: Int = 1,
    val steps: List<ExportedGestureStep> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ExportedGestureStep(
    val stepOrder: Int,
    val stepType: String,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val controlX1: Float,
    val controlY1: Float,
    val controlX2: Float,
    val controlY2: Float,
    val durationMs: Long,
    val postDelayMs: Long,
    val executeOnRelease: Boolean = false,
    val holdAtEndUntilRelease: Boolean = false,
    val holdUntilRelease: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ExportedTrigger(
    val id: String? = null,
    val label: String,
    val xPos: Int,
    val yPos: Int,
    val sizeDp: Float = 56f,
    val alpha: Float = 0.88f,
    val triggerMode: String = TriggerMode.ON_CLICK.name,
    val allowTapThrough: Boolean = true,
    val holdToRelease: Boolean = false,
    val triggerSource: String = TriggerSource.TOUCH.name,
    val volumeKeyBinding: String = VolumeKeyBinding.NONE.name,
    val consumeVolumeKey: Boolean = false,
    val linkedSimulationTempKey: String? = null,
    val isEnabled: Boolean = true,
    val touchPolicy: String = TouchPolicy.PASS_THROUGH.jsonKey,
    val releaseMode: String = ReleaseMode.NONE.jsonKey,
    val releaseDelayMs: Long = 0L,
    val debounceMs: Long = 50L,
    val dispatchMode: String = DispatchEnginePreference.AUTO.name,
    val pressAction: ExportedGestureAction? = null,
    val releaseAction: ExportedGestureAction? = null
)

@JsonClass(generateAdapter = true)
data class InspectTriggerPosition(val x: Int, val y: Int)

@JsonClass(generateAdapter = true)
data class InspectTriggerConfig(
    val id: String,
    val label: String,
    val position: InspectTriggerPosition,
    val radius: Float,
    val touchPolicy: String,
    val releaseMode: String,
    val pressAction: ExportedGestureAction?,
    val releaseAction: ExportedGestureAction?,
    val releaseDelayMs: Long,
    val debounceMs: Long,
    val dispatchMode: String,
    val linkedMacroId: Long?
)

class PresetJsonSerializer {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val bundleAdapter = moshi.adapter(PresetExportBundle::class.java).indent("  ")
    private val inspectListType = com.squareup.moshi.Types.newParameterizedType(
        List::class.java,
        InspectTriggerConfig::class.java
    )
    private val inspectAdapter = moshi.adapter<List<InspectTriggerConfig>>(inspectListType).indent("  ")

    fun exportPresets(presets: List<PresetWithDetails>): String {
        val exported = presets.map { item ->
            val sims = item.simulations.map { sim ->
                val tempKey = "sim_${sim.sequence.id}"
                ExportedSimulation(
                    tempKey = tempKey,
                    name = sim.sequence.name,
                    loopCount = sim.sequence.loopCount,
                    steps = sim.orderedSteps.map { step ->
                        ExportedGestureStep(
                            stepOrder = step.stepOrder,
                            stepType = step.stepType.name,
                            startX = step.startX,
                            startY = step.startY,
                            endX = step.endX,
                            endY = step.endY,
                            controlX1 = step.controlX1,
                            controlY1 = step.controlY1,
                            controlX2 = step.controlX2,
                            controlY2 = step.controlY2,
                            durationMs = step.durationMs,
                            postDelayMs = step.postDelayMs,
                            executeOnRelease = step.executeOnRelease,
                            holdAtEndUntilRelease = step.holdAtEndUntilRelease,
                            holdUntilRelease = step.holdUntilRelease
                        )
                    }
                )
            }

            val triggers = item.triggers.map { trig ->
                ExportedTrigger(
                    id = trig.stableTriggerId,
                    label = trig.label,
                    xPos = trig.xPos,
                    yPos = trig.yPos,
                    sizeDp = trig.sizeDp,
                    alpha = trig.alpha,
                    triggerMode = trig.triggerMode.name,
                    allowTapThrough = trig.touchPolicy == TouchPolicy.PASS_THROUGH,
                    holdToRelease = trig.holdToRelease,
                    triggerSource = trig.triggerSource.name,
                    volumeKeyBinding = trig.volumeKeyBinding.name,
                    consumeVolumeKey = trig.consumeVolumeKey,
                    linkedSimulationTempKey = trig.linkedSimulationId?.let { "sim_$it" },
                    isEnabled = trig.isEnabled,
                    touchPolicy = trig.touchPolicy.jsonKey,
                    releaseMode = trig.releaseMode.jsonKey,
                    releaseDelayMs = trig.releaseDelayMs,
                    debounceMs = trig.debounceMs,
                    dispatchMode = trig.dispatchMode.name,
                    pressAction = trig.pressAction?.let {
                        ExportedGestureAction(
                            type = it.type.name,
                            x = it.x,
                            y = it.y,
                            endX = it.endX,
                            endY = it.endY,
                            durationMs = it.durationMs,
                            macroId = it.macroId
                        )
                    },
                    releaseAction = trig.releaseAction?.let {
                        ExportedGestureAction(
                            type = it.type.name,
                            x = it.x,
                            y = it.y,
                            endX = it.endX,
                            endY = it.endY,
                            durationMs = it.durationMs,
                            macroId = it.macroId
                        )
                    }
                )
            }

            ExportedPreset(
                name = item.preset.name,
                targetPackageName = item.preset.targetPackageName,
                masterEnabled = item.preset.masterEnabled,
                defaultDispatchEngine = item.preset.defaultDispatchEngine.name,
                capsuleX = item.preset.capsuleX,
                capsuleY = item.preset.capsuleY,
                autoMinimizeToEdge = item.preset.autoMinimizeToEdge,
                recordedWidthPx = item.preset.recordedWidthPx,
                recordedHeightPx = item.preset.recordedHeightPx,
                showConnections = item.preset.showConnections,
                simulations = sims,
                triggers = triggers
            )
        }

        return bundleAdapter.toJson(PresetExportBundle(presets = exported))
    }

    /**
     * Produces a focused JSON array of isolated [TriggerConfig] objects for the
     * Multi-Touch & Release Lab JSON inspect drawer.
     */
    fun exportTriggersInspectJson(triggers: List<OverlayTriggerEntity>): String {
        val list = triggers.map { trig ->
            InspectTriggerConfig(
                id = trig.stableTriggerId,
                label = trig.label,
                position = InspectTriggerPosition(trig.xPos, trig.yPos),
                radius = trig.radiusPxHint,
                touchPolicy = trig.touchPolicy.jsonKey,
                releaseMode = trig.releaseMode.jsonKey,
                pressAction = trig.pressAction?.let {
                    ExportedGestureAction(
                        type = it.type.name,
                        x = it.x,
                        y = it.y,
                        endX = it.endX,
                        endY = it.endY,
                        durationMs = it.durationMs,
                        macroId = it.macroId
                    )
                },
                releaseAction = trig.releaseAction?.let {
                    ExportedGestureAction(
                        type = it.type.name,
                        x = it.x,
                        y = it.y,
                        endX = it.endX,
                        endY = it.endY,
                        durationMs = it.durationMs,
                        macroId = it.macroId
                    )
                },
                releaseDelayMs = trig.releaseDelayMs,
                debounceMs = trig.debounceMs,
                dispatchMode = trig.dispatchMode.name,
                linkedMacroId = trig.linkedSimulationId
            )
        }
        return inspectAdapter.toJson(list)
    }

    fun parseBundle(rawJson: String): Result<PresetExportBundle> {
        return runCatching {
            val trimmed = rawJson.trim()
            require(trimmed.isNotEmpty()) { "JSON payload is empty." }
            bundleAdapter.fromJson(trimmed)
                ?: throw IllegalArgumentException("Invalid preset JSON structure.")
        }
    }
}
