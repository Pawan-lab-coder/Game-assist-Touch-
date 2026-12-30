package com.example.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.GameAssistApp
import com.example.data.DispatchEnginePreference
import com.example.data.GestureAction
import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import com.example.data.OverlayTriggerEntity
import com.example.data.PresetJsonSerializer
import com.example.data.PresetWithDetails
import com.example.data.SimulationSequenceEntity
import com.example.data.SimulationWithSteps
import com.example.engine.DispatchRouterSnapshot
import com.example.engine.EngineRuntimeState
import com.example.engine.PermissionDiagnosticStatus
import com.example.engine.TouchModeContract
import com.example.overlay.GameAssistOverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// [BLOCK: MAIN_VIEWMODEL]
data class GameAssistUiState(
    val presets: List<PresetWithDetails> = emptyList(),
    val activePreset: PresetWithDetails? = null,
    val selectedSimulationId: Long? = null,
    val permissionStatus: PermissionDiagnosticStatus = PermissionDiagnosticStatus(),
    val engineState: EngineRuntimeState = EngineRuntimeState(),
    val routerState: DispatchRouterSnapshot = DispatchRouterSnapshot(),
    val overlayRunning: Boolean = false,
    val statusBanner: String? = null
) {
    val selectedSimulation: SimulationWithSteps?
        get() = activePreset?.simulations?.firstOrNull { it.sequence.id == selectedSimulationId }
            ?: activePreset?.simulations?.firstOrNull()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as GameAssistApp
    private val repository = app.repository
    val permissionManager = app.permissionManager
    val systemControlManager = app.systemControlManager
    private val dualTouchEngine = app.dualTouchEngine
    private val inputDispatchRouter = app.inputDispatchRouter
    private val inspectSerializer = PresetJsonSerializer()

    private val _selectedSimulationId = MutableStateFlow<Long?>(null)
    private val _statusBanner = MutableStateFlow<String?>(null)

    private val dataFlow = combine(
        repository.allPresets,
        repository.activePreset,
        _selectedSimulationId
    ) { presets, active, selectedSimId ->
        Triple(presets, active, selectedSimId)
    }

    private val runtimeFlow = combine(
        permissionManager.status,
        dualTouchEngine.state,
        inputDispatchRouter.routerState,
        app.overlayRunning,
        _statusBanner
    ) { perms, engine, router, running, banner ->
        Quintuple(perms, engine, router, running, banner)
    }

    val uiState: StateFlow<GameAssistUiState> = combine(
        dataFlow,
        runtimeFlow
    ) { (presets, activeRaw, selectedSimId), (perms, engine, router, running, banner) ->
        val active = activeRaw ?: presets.firstOrNull()
        GameAssistUiState(
            presets = presets,
            activePreset = active,
            selectedSimulationId = selectedSimId ?: active?.simulations?.firstOrNull()?.sequence?.id,
            permissionStatus = perms,
            engineState = engine,
            routerState = router,
            overlayRunning = running,
            statusBanner = banner
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = GameAssistUiState()
    )

    private data class Quintuple<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)

    init {
        refreshDiagnostics()
    }

    fun refreshDiagnostics() {
        permissionManager.refresh()
        val pref = uiState.value.activePreset?.preset?.defaultDispatchEngine
            ?: DispatchEnginePreference.AUTO
        dualTouchEngine.refreshAvailability(pref)
    }

    fun showBanner(message: String) {
        _statusBanner.value = message
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun selectSimulation(simulationId: Long) {
        _selectedSimulationId.value = simulationId
    }

    fun switchActivePreset(presetId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.switchActivePreset(presetId)
            _selectedSimulationId.value = null
        }
    }

    fun toggleMasterEnabled(enabled: Boolean) {
        val presetId = uiState.value.activePreset?.preset?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repository.setMasterEnabled(presetId, enabled)
        }
    }

    fun setShowConnections(enabled: Boolean) {
        val presetId = uiState.value.activePreset?.preset?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repository.setShowConnections(presetId, enabled)
        }
    }

    fun setDispatchEnginePreference(pref: DispatchEnginePreference) {
        val presetId = uiState.value.activePreset?.preset?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repository.setDispatchEngine(presetId, pref)
            dualTouchEngine.refreshAvailability(pref)
        }
    }

    fun createPreset(name: String, targetPkg: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.createPreset(name, targetPkg)
            _statusBanner.value = "Preset '$name' created & armed."
        }
    }

    fun deletePreset(presetId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deletePreset(presetId)
            _statusBanner.value = "Preset removed."
        }
    }

    fun spawnTriggerOnActivePreset() {
        val active = uiState.value.activePreset ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val offset = (active.triggers.size % 4) * 90
            repository.createTrigger(
                presetId = active.preset.id,
                xPos = 180 + offset,
                yPos = 380 + (active.triggers.size / 4) * 90,
                countExisting = active.triggers.size
            )
            _statusBanner.value = "Trigger spawned on active preset."
        }
    }

    fun updateTrigger(trigger: OverlayTriggerEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateTrigger(trigger)
        }
    }

    fun deleteTrigger(triggerId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteTrigger(triggerId)
        }
    }

    fun relinkTrigger(triggerId: Long, simulationId: Long?) {
        val active = uiState.value.activePreset ?: return
        val existing = active.triggers.firstOrNull { it.id == triggerId } ?: return
        dualTouchEngine.invalidateTrigger(triggerId)
        val sanitized = TouchModeContract.sanitizeTrigger(existing.copy(linkedSimulationId = simulationId))
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateTrigger(sanitized)
            val simName = active.simulations.firstOrNull { it.sequence.id == simulationId }?.sequence?.name ?: "Unlinked"
            _statusBanner.value = "Trigger [${existing.label}] linked to $simName."
        }
    }

    fun autoFixActivePreset() {
        val active = uiState.value.activePreset ?: return
        dualTouchEngine.releaseAllTouches()
        val result = TouchModeContract.autoFixPreset(active)
        if (result.fixedCount == 0) {
            _statusBanner.value = "No auto-fixable mode conflicts found."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            result.updatedSteps.forEach { repository.updateStep(it) }
            result.updatedTriggers.forEach { repository.updateTrigger(it) }
            _statusBanner.value = "Auto-fixed ${result.fixedCount} trigger/node conflict(s)."
        }
    }

    fun fixUntrustedTouchesViaShizuku() {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = permissionManager.allowUntrustedTouchesViaShizuku()
            refreshDiagnostics()
            _statusBanner.value = if (ok) {
                "Set block_untrusted_touches = 0 via Shizuku."
            } else {
                "Unable to update block_untrusted_touches via Shizuku."
            }
        }
    }

    fun createSimulation(name: String) {
        val presetId = uiState.value.activePreset?.preset?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val id = repository.createSimulation(presetId, name)
            _selectedSimulationId.value = id
            _statusBanner.value = "Macro '$name' initialized."
        }
    }

    fun updateSimulationLoopCount(sequence: SimulationSequenceEntity, loopCount: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateSimulation(sequence.copy(loopCount = loopCount.coerceAtLeast(0)))
        }
    }

    fun deleteSimulation(simulationId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteSimulation(simulationId)
            if (_selectedSimulationId.value == simulationId) {
                _selectedSimulationId.value = null
            }
        }
    }

    fun addStepToSelectedSimulation(stepType: GestureStepType) {
        val sim = uiState.value.selectedSimulation ?: return
        val order = sim.orderedSteps.size
        val step = when (stepType) {
            GestureStepType.TAP -> GestureStepEntity(
                simulationId = sim.sequence.id,
                stepOrder = order,
                stepType = GestureStepType.TAP,
                startX = 520f,
                startY = 520f,
                durationMs = 40L,
                postDelayMs = 60L
            )
            GestureStepType.LINEAR_SWIPE -> GestureStepEntity(
                simulationId = sim.sequence.id,
                stepOrder = order,
                stepType = GestureStepType.LINEAR_SWIPE,
                startX = 320f,
                startY = 600f,
                endX = 760f,
                endY = 380f,
                durationMs = 140L,
                postDelayMs = 60L
            )
            GestureStepType.BEZIER_SWIPE -> GestureStepEntity(
                simulationId = sim.sequence.id,
                stepOrder = order,
                stepType = GestureStepType.BEZIER_SWIPE,
                startX = 280f,
                startY = 640f,
                endX = 800f,
                endY = 340f,
                controlX1 = 380f,
                controlY1 = 360f,
                controlX2 = 680f,
                controlY2 = 620f,
                durationMs = 180L,
                postDelayMs = 60L
            )
            GestureStepType.DELAY -> GestureStepEntity(
                simulationId = sim.sequence.id,
                stepOrder = order,
                stepType = GestureStepType.DELAY,
                startX = 0f,
                startY = 0f,
                durationMs = 200L,
                postDelayMs = 0L
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            repository.addStep(step)
        }
    }

    fun updateStep(step: GestureStepEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateStep(step)
        }
    }

    fun deleteStep(stepId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteStep(stepId)
        }
    }

    fun saveRecordedStepsToSelectedOrNew(steps: List<GestureStepEntity>) {
        val activePreset = uiState.value.activePreset ?: return
        val selected = uiState.value.selectedSimulation
        viewModelScope.launch(Dispatchers.IO) {
            if (selected != null) {
                repository.replaceSteps(selected.sequence.id, steps)
                _statusBanner.value = "Recorded ${steps.size} steps into '${selected.sequence.name}'."
            } else {
                val id = repository.saveRecordedSteps(
                    presetId = activePreset.preset.id,
                    sequenceName = "Recorded Macro",
                    recordedSteps = steps
                )
                _selectedSimulationId.value = id
                _statusBanner.value = "Saved new recorded macro (${steps.size} steps)."
            }
        }
    }

    fun testSelectedSimulation() {
        val sim = uiState.value.selectedSimulation ?: return
        refreshDiagnostics()
        if (!uiState.value.permissionStatus.hasTouchDispatcher) {
            _statusBanner.value = "Enable Shizuku or AccessibilityService in Engine & Perms before testing."
            return
        }
        dualTouchEngine.executeSequenceOnce("manual_test_${sim.sequence.id}", sim)
        _statusBanner.value = "Dispatched '${sim.sequence.name}' via ${uiState.value.engineState.activeEngine.name}."
    }

    fun toggleOverlayService() {
        val perms = permissionManager.refresh()
        if (!perms.overlayGranted) {
            _statusBanner.value = "Grant 'Display over other apps' permission first."
            return
        }
        if (uiState.value.overlayRunning) {
            GameAssistOverlayService.stop(app)
        } else {
            GameAssistOverlayService.start(app)
        }
    }

    fun openOnScreenCanvasOverlay() {
        val perms = permissionManager.refresh()
        if (!perms.overlayGranted) {
            _statusBanner.value = "Grant 'Display over other apps' permission to open the screen canvas."
            return
        }
        GameAssistOverlayService.start(app, GameAssistOverlayService.ACTION_OPEN_CANVAS)
    }

    fun exportAllPresetsJson(): String = repository.exportAllPresetsToJson(uiState.value.presets)

    fun exportTriggersInspectJson(): String {
        val triggers = uiState.value.activePreset?.triggers ?: emptyList()
        return inspectSerializer.exportTriggersInspectJson(triggers)
    }

    fun runLabReleaseDispatch(
        triggerId: String,
        label: String,
        action: GestureAction,
        dispatchMode: DispatchEnginePreference,
        reason: String
    ) {
        inputDispatchRouter.dispatchLabTestAction(
            triggerId = triggerId,
            label = label,
            action = action,
            dispatchMode = dispatchMode,
            reason = reason
        )
    }

    fun releaseAllRouterPointers() {
        inputDispatchRouter.releaseAll()
        _statusBanner.value = "All synthetic pointers & pending releases cleared."
    }

    fun importPresetsJson(rawJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = repository.importPresetsFromJson(rawJson)
            _statusBanner.value = result.fold(
                onSuccess = { count -> "Imported $count preset(s) into Room database." },
                onFailure = { err -> "JSON import failed: ${err.message}" }
            )
        }
    }

    fun launchSystemIntent(intent: Intent) {
        runCatching { app.startActivity(intent) }
            .onFailure { _statusBanner.value = "Unable to open system settings screen." }
    }
}
