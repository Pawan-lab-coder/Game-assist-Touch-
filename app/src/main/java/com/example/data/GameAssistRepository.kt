package com.example.data

import com.example.engine.TouchModeContract
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import java.util.UUID

// [BLOCK: DATA_PERSISTENCE_ROOM_DB]
class GameAssistRepository(
    private val dao: GameAssistDao,
    private val jsonSerializer: PresetJsonSerializer = PresetJsonSerializer()
) {

    val allPresets: Flow<List<PresetWithDetails>> =
        dao.observeAllPresetsWithDetails().catch { emit(emptyList()) }

    val activePreset: Flow<PresetWithDetails?> =
        dao.observeActivePreset().catch { emit(null) }

    /**
     * Ensures at least one valid tactical preset exists on first launch or
     * after corrupted-state recovery so the app never launches into an empty crash state.
     */
    suspend fun ensureSeededIfEmpty() {
        val existing = runCatching { dao.getAllPresets() }.getOrDefault(emptyList())
        if (existing.isNotEmpty()) {
            if (existing.none { it.isActive }) {
                dao.setActivePreset(existing.first().id)
            }
            return
        }

        val fpsId = dao.insertPreset(
            PresetEntity(
                name = "FPS Rapid Tactical",
                targetPackageName = "com.activision.callofduty.shooter",
                masterEnabled = true,
                defaultDispatchEngine = DispatchEnginePreference.AUTO,
                capsuleX = 36,
                capsuleY = 180,
                isActive = true
            )
        )

        val burstSimId = dao.insertSimulation(
            SimulationSequenceEntity(
                presetId = fpsId,
                name = "Burst Recoil Curve",
                loopCount = 1
            )
        )
        dao.insertSteps(
            listOf(
                GestureStepEntity(
                    simulationId = burstSimId,
                    stepOrder = 0,
                    stepType = GestureStepType.TAP,
                    startX = 820f,
                    startY = 540f,
                    endX = 820f,
                    endY = 540f,
                    durationMs = 35L,
                    postDelayMs = 25L
                ),
                GestureStepEntity(
                    simulationId = burstSimId,
                    stepOrder = 1,
                    stepType = GestureStepType.BEZIER_SWIPE,
                    startX = 640f,
                    startY = 460f,
                    endX = 665f,
                    endY = 560f,
                    controlX1 = 645f,
                    controlY1 = 500f,
                    controlX2 = 660f,
                    controlY2 = 535f,
                    durationMs = 120L,
                    postDelayMs = 30L
                )
            )
        )

        val quickPeekSimId = dao.insertSimulation(
            SimulationSequenceEntity(
                presetId = fpsId,
                name = "Quick Lean Tap",
                loopCount = 1
            )
        )
        dao.insertSteps(
            listOf(
                GestureStepEntity(
                    simulationId = quickPeekSimId,
                    stepOrder = 0,
                    stepType = GestureStepType.TAP,
                    startX = 280f,
                    startY = 390f,
                    durationMs = 30L,
                    postDelayMs = 40L
                )
            )
        )

        dao.insertTrigger(
            OverlayTriggerEntity(
                presetId = fpsId,
                triggerUuid = UUID.randomUUID().toString(),
                label = "T1",
                xPos = 180,
                yPos = 420,
                sizeDp = 58f,
                alpha = 0.88f,
                triggerMode = TriggerMode.ON_CLICK,
                allowTapThrough = true,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                releaseMode = ReleaseMode.CLICK_AFTER_RELEASE,
                releaseDelayMs = 0L,
                debounceMs = 50L,
                dispatchMode = DispatchEnginePreference.AUTO,
                releaseActionJson = GestureActionCodec.encode(
                    GestureAction(
                        type = GestureActionType.TAP,
                        x = 760f,
                        y = 820f,
                        durationMs = 35L
                    )
                ),
                linkedSimulationId = null,
                isEnabled = true
            )
        )
        dao.insertTrigger(
            OverlayTriggerEntity(
                presetId = fpsId,
                triggerUuid = UUID.randomUUID().toString(),
                label = "T2",
                xPos = 310,
                yPos = 420,
                sizeDp = 54f,
                alpha = 0.88f,
                triggerMode = TriggerMode.ON_CLICK,
                allowTapThrough = true,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                releaseMode = ReleaseMode.NONE,
                debounceMs = 50L,
                dispatchMode = DispatchEnginePreference.AUTO,
                linkedSimulationId = null,
                isEnabled = true
            )
        )

        // Second preset for fast horizontal capsule switching
        val mobaId = dao.insertPreset(
            PresetEntity(
                name = "MOBA Combo Chain",
                targetPackageName = "com.mobile.legends",
                masterEnabled = true,
                defaultDispatchEngine = DispatchEnginePreference.AUTO,
                capsuleX = 36,
                capsuleY = 180,
                isActive = false
            )
        )
        val comboSimId = dao.insertSimulation(
            SimulationSequenceEntity(
                presetId = mobaId,
                name = "Skill 1-2-3 Flick",
                loopCount = 1
            )
        )
        dao.insertSteps(
            listOf(
                GestureStepEntity(
                    simulationId = comboSimId,
                    stepOrder = 0,
                    stepType = GestureStepType.LINEAR_SWIPE,
                    startX = 760f,
                    startY = 620f,
                    endX = 830f,
                    endY = 540f,
                    durationMs = 80L,
                    postDelayMs = 40L
                ),
                GestureStepEntity(
                    simulationId = comboSimId,
                    stepOrder = 1,
                    stepType = GestureStepType.TAP,
                    startX = 850f,
                    startY = 480f,
                    durationMs = 35L,
                    postDelayMs = 20L
                )
            )
        )
        dao.insertTrigger(
            OverlayTriggerEntity(
                presetId = mobaId,
                label = "C1",
                xPos = 220,
                yPos = 460,
                sizeDp = 58f,
                alpha = 0.9f,
                triggerMode = TriggerMode.ON_CLICK,
                linkedSimulationId = comboSimId,
                isEnabled = true
            )
        )
    }

    suspend fun switchActivePreset(presetId: Long) = dao.setActivePreset(presetId)

    suspend fun setMasterEnabled(presetId: Long, enabled: Boolean) =
        dao.updateMasterEnabled(presetId, enabled)

    suspend fun saveCapsulePosition(presetId: Long, x: Int, y: Int) =
        dao.updateCapsulePosition(presetId, x, y)

    suspend fun setDispatchEngine(presetId: Long, pref: DispatchEnginePreference) =
        dao.updateDispatchEngine(presetId, pref)

    suspend fun setAutoMinimizeToEdge(presetId: Long, enabled: Boolean) =
        dao.updateAutoMinimizeToEdge(presetId, enabled)

    suspend fun setRecordedResolution(presetId: Long, widthPx: Int, heightPx: Int) =
        dao.updateRecordedResolution(presetId, widthPx, heightPx)

    suspend fun setShowConnections(presetId: Long, showConnections: Boolean) =
        dao.updateShowConnections(presetId, showConnections)

    suspend fun createPreset(name: String, targetPackage: String): Long {
        val id = dao.insertPreset(
            PresetEntity(
                name = name.trim().ifEmpty { "New Tactical Profile" },
                targetPackageName = targetPackage.trim(),
                masterEnabled = true,
                isActive = false
            )
        )
        val defaultSimId = dao.insertSimulation(
            SimulationSequenceEntity(
                presetId = id,
                name = "Primary Tap Macro",
                loopCount = 1
            )
        )
        dao.insertStep(
            GestureStepEntity(
                simulationId = defaultSimId,
                stepOrder = 0,
                stepType = GestureStepType.TAP,
                startX = 500f,
                startY = 500f,
                durationMs = 40L,
                postDelayMs = 50L
            )
        )
        dao.setActivePreset(id)
        return id
    }

    suspend fun deletePreset(presetId: Long) {
        val all = dao.getAllPresets()
        if (all.size <= 1) return
        val wasActive = all.firstOrNull { it.id == presetId }?.isActive == true
        dao.deletePresetById(presetId)
        if (wasActive) {
            val remaining = dao.getAllPresets()
            remaining.firstOrNull()?.let { dao.setActivePreset(it.id) }
        }
    }

    /**
     * Strictly isolated trigger creation:
     * NEVER auto-links to a previous trigger's simulation, coordinates, or gesture type.
     * Each new trigger gets a fresh UUID, defaults to [TouchPolicy.PASS_THROUGH], and starts unlinked.
     */
    suspend fun createTrigger(presetId: Long, xPos: Int, yPos: Int, countExisting: Int): Long {
        val freshUuid = UUID.randomUUID().toString()
        return dao.insertTrigger(
            OverlayTriggerEntity(
                presetId = presetId,
                triggerUuid = freshUuid,
                label = "T${countExisting + 1}",
                xPos = xPos,
                yPos = yPos,
                sizeDp = 56f,
                alpha = 0.88f,
                triggerMode = TriggerMode.ON_CLICK,
                allowTapThrough = true,
                holdToRelease = false,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                releaseMode = ReleaseMode.NONE,
                releaseDelayMs = 0L,
                debounceMs = 50L,
                dispatchMode = DispatchEnginePreference.AUTO,
                pressActionJson = null,
                releaseActionJson = null,
                linkedSimulationId = null,
                isEnabled = true
            )
        )
    }

    suspend fun updateTrigger(trigger: OverlayTriggerEntity) =
        dao.updateTrigger(TouchModeContract.sanitizeTrigger(trigger))

    suspend fun deleteTrigger(triggerId: Long) = dao.deleteTriggerById(triggerId)

    suspend fun createSimulation(presetId: Long, name: String, loopCount: Int = 1): Long {
        val simId = dao.insertSimulation(
            SimulationSequenceEntity(
                presetId = presetId,
                name = name.trim().ifEmpty { "Macro Sequence" },
                loopCount = loopCount.coerceAtLeast(0)
            )
        )
        dao.insertStep(
            GestureStepEntity(
                simulationId = simId,
                stepOrder = 0,
                stepType = GestureStepType.TAP,
                startX = 540f,
                startY = 540f,
                durationMs = 40L,
                postDelayMs = 50L
            )
        )
        return simId
    }

    suspend fun updateSimulation(sequence: SimulationSequenceEntity) = dao.updateSimulation(sequence)

    suspend fun deleteSimulation(simulationId: Long) = dao.deleteSimulationById(simulationId)

    suspend fun saveRecordedSteps(
        presetId: Long,
        sequenceName: String,
        recordedSteps: List<GestureStepEntity>
    ): Long {
        val simId = dao.insertSimulation(
            SimulationSequenceEntity(
                presetId = presetId,
                name = sequenceName,
                loopCount = 1
            )
        )
        dao.replaceSimulationSteps(simId, recordedSteps)
        return simId
    }

    suspend fun replaceSteps(simulationId: Long, steps: List<GestureStepEntity>) =
        dao.replaceSimulationSteps(simulationId, steps.map { TouchModeContract.sanitizeStep(it) })

    suspend fun addStep(step: GestureStepEntity): Long = dao.insertStep(TouchModeContract.sanitizeStep(step))

    suspend fun addStepToSimulation(simulationId: Long, stepType: GestureStepType, centerX: Float, centerY: Float): Long {
        val existing = dao.getSimulationWithSteps(simulationId)?.orderedSteps ?: emptyList()
        val order = existing.size
        val step = when (stepType) {
            GestureStepType.TAP -> GestureStepEntity(
                simulationId = simulationId,
                stepOrder = order,
                stepType = GestureStepType.TAP,
                startX = centerX,
                startY = centerY,
                endX = centerX,
                endY = centerY,
                durationMs = 40L,
                postDelayMs = 60L
            )
            GestureStepType.LINEAR_SWIPE -> GestureStepEntity(
                simulationId = simulationId,
                stepOrder = order,
                stepType = GestureStepType.LINEAR_SWIPE,
                startX = (centerX - 140f).coerceAtLeast(40f),
                startY = centerY + 80f,
                endX = centerX + 140f,
                endY = (centerY - 80f).coerceAtLeast(40f),
                durationMs = 140L,
                postDelayMs = 60L
            )
            GestureStepType.BEZIER_SWIPE -> GestureStepEntity(
                simulationId = simulationId,
                stepOrder = order,
                stepType = GestureStepType.BEZIER_SWIPE,
                startX = (centerX - 160f).coerceAtLeast(40f),
                startY = centerY + 90f,
                endX = centerX + 160f,
                endY = (centerY - 90f).coerceAtLeast(40f),
                controlX1 = centerX - 70f,
                controlY1 = (centerY - 120f).coerceAtLeast(40f),
                controlX2 = centerX + 70f,
                controlY2 = centerY + 120f,
                durationMs = 180L,
                postDelayMs = 60L
            )
            GestureStepType.DELAY -> GestureStepEntity(
                simulationId = simulationId,
                stepOrder = order,
                stepType = GestureStepType.DELAY,
                startX = centerX,
                startY = centerY,
                durationMs = 200L,
                postDelayMs = 0L
            )
        }
        return dao.insertStep(step)
    }

    suspend fun updateStep(step: GestureStepEntity) = dao.updateStep(TouchModeContract.sanitizeStep(step))

    suspend fun deleteStep(stepId: Long) = dao.deleteStepById(stepId)

    suspend fun getSimulationWithSteps(simulationId: Long): SimulationWithSteps? =
        dao.getSimulationWithSteps(simulationId)

    fun exportAllPresetsToJson(presets: List<PresetWithDetails>): String =
        jsonSerializer.exportPresets(presets)

    suspend fun importPresetsFromJson(rawJson: String): Result<Int> {
        val parsed = jsonSerializer.parseBundle(rawJson)
        return parsed.mapCatching { bundle ->
            require(bundle.presets.isNotEmpty()) { "No presets found in JSON bundle." }
            var importedCount = 0
            bundle.presets.forEach { exp ->
                val newPresetId = dao.insertPreset(
                    PresetEntity(
                        name = exp.name.ifBlank { "Imported Preset" },
                        targetPackageName = exp.targetPackageName,
                        masterEnabled = exp.masterEnabled,
                        defaultDispatchEngine = runCatching {
                            DispatchEnginePreference.valueOf(exp.defaultDispatchEngine)
                        }.getOrDefault(DispatchEnginePreference.AUTO),
                        capsuleX = exp.capsuleX,
                        capsuleY = exp.capsuleY,
                        autoMinimizeToEdge = exp.autoMinimizeToEdge,
                        recordedWidthPx = exp.recordedWidthPx,
                        recordedHeightPx = exp.recordedHeightPx,
                        showConnections = exp.showConnections,
                        isActive = false
                    )
                )

                val keyToSimId = mutableMapOf<String, Long>()
                exp.simulations.forEach { sim ->
                    val newSimId = dao.insertSimulation(
                        SimulationSequenceEntity(
                            presetId = newPresetId,
                            name = sim.name.ifBlank { "Imported Sequence" },
                            loopCount = sim.loopCount.coerceAtLeast(0)
                        )
                    )
                    keyToSimId[sim.tempKey] = newSimId
                    val mappedSteps = sim.steps.mapIndexed { idx, s ->
                        TouchModeContract.sanitizeStep(
                            GestureStepEntity(
                                simulationId = newSimId,
                                stepOrder = idx,
                                stepType = runCatching { GestureStepType.valueOf(s.stepType) }
                                    .getOrDefault(GestureStepType.TAP),
                                startX = s.startX,
                                startY = s.startY,
                                endX = s.endX,
                                endY = s.endY,
                                controlX1 = s.controlX1,
                                controlY1 = s.controlY1,
                                controlX2 = s.controlX2,
                                controlY2 = s.controlY2,
                                durationMs = s.durationMs.coerceAtLeast(10L),
                                postDelayMs = s.postDelayMs.coerceAtLeast(0L),
                                executeOnRelease = s.executeOnRelease,
                                holdAtEndUntilRelease = s.holdAtEndUntilRelease,
                                holdUntilRelease = s.holdUntilRelease
                            )
                        )
                    }
                    dao.insertSteps(mappedSteps)
                }

                val seenUuids = mutableSetOf<String>()
                exp.triggers.forEach { trig ->
                    val candidateUuid = trig.id?.takeIf { it.isNotBlank() && seenUuids.add(it) }
                        ?: UUID.randomUUID().toString().also { seenUuids.add(it) }
                    val pressActionEncoded = trig.pressAction?.let {
                        GestureActionCodec.encode(
                            GestureAction(
                                type = runCatching { GestureActionType.valueOf(it.type) }
                                    .getOrDefault(GestureActionType.TAP),
                                x = it.x,
                                y = it.y,
                                endX = it.endX,
                                endY = it.endY,
                                durationMs = it.durationMs,
                                macroId = it.macroId
                            )
                        )
                    }
                    val releaseActionEncoded = trig.releaseAction?.let {
                        GestureActionCodec.encode(
                            GestureAction(
                                type = runCatching { GestureActionType.valueOf(it.type) }
                                    .getOrDefault(GestureActionType.TAP),
                                x = it.x,
                                y = it.y,
                                endX = it.endX,
                                endY = it.endY,
                                durationMs = it.durationMs,
                                macroId = it.macroId
                            )
                        )
                    }
                    val policy = TouchPolicy.fromWire(trig.touchPolicy)
                    val rawTrigger = OverlayTriggerEntity(
                        presetId = newPresetId,
                        triggerUuid = candidateUuid,
                        label = trig.label.ifBlank { "T" },
                        xPos = trig.xPos,
                        yPos = trig.yPos,
                        sizeDp = trig.sizeDp.coerceIn(24f, 96f),
                        alpha = trig.alpha.coerceIn(0.1f, 1f),
                        triggerMode = runCatching { TriggerMode.valueOf(trig.triggerMode) }
                            .getOrDefault(TriggerMode.ON_CLICK),
                        allowTapThrough = policy == TouchPolicy.PASS_THROUGH,
                        holdToRelease = trig.holdToRelease,
                        triggerSource = runCatching { TriggerSource.valueOf(trig.triggerSource) }
                            .getOrDefault(TriggerSource.TOUCH),
                        volumeKeyBinding = runCatching { VolumeKeyBinding.valueOf(trig.volumeKeyBinding) }
                            .getOrDefault(VolumeKeyBinding.NONE),
                        consumeVolumeKey = trig.consumeVolumeKey,
                        linkedSimulationId = trig.linkedSimulationTempKey?.let { keyToSimId[it] },
                        isEnabled = trig.isEnabled,
                        touchPolicy = policy,
                        releaseMode = ReleaseMode.fromWire(trig.releaseMode),
                        releaseDelayMs = trig.releaseDelayMs.coerceIn(0L, 2000L),
                        debounceMs = trig.debounceMs.coerceIn(0L, 500L),
                        dispatchMode = runCatching { DispatchEnginePreference.valueOf(trig.dispatchMode) }
                            .getOrDefault(DispatchEnginePreference.AUTO),
                        pressActionJson = pressActionEncoded,
                        releaseActionJson = releaseActionEncoded
                    )
                    dao.insertTrigger(TouchModeContract.sanitizeTrigger(rawTrigger))
                }
                importedCount++
            }
            importedCount
        }
    }
}
