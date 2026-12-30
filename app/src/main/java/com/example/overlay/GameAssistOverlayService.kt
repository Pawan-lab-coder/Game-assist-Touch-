package com.example.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.example.GameAssistApp
import com.example.MainActivity
import com.example.R
import com.example.core.window.WindowMetricsHelper
import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import com.example.data.OverlayTriggerEntity
import com.example.data.PresetWithDetails
import com.example.data.SimulationSequenceEntity
import com.example.data.SimulationWithSteps
import com.example.engine.TouchAssistAccessibilityService
import com.example.engine.TouchModeContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// [BLOCK: OVERLAY_TRIGGER_ENGINE]
@OptIn(FlowPreview::class)
class GameAssistOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private lateinit var app: GameAssistApp

    private var capsuleController: CapsuleOverlayController? = null
    private var triggerController: TriggerOverlayController? = null
    private var canvasController: CanvasOverlayController? = null

    private var isEditMode = false
    private var isCanvasVisible = false
    private var latestPreset: PresetWithDetails? = null
    private var latestPresetsList: List<PresetWithDetails> = emptyList()

    // Tracks triggers currently held down by a physical Volume key (triggerId -> (keyCode, consume))
    private val activeVolumePressedTriggers = mutableMapOf<Long, Pair<Int, Boolean>>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app = application as GameAssistApp
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        startForegroundOverlayNotification()
        app.setOverlayRunning(true)

        capsuleController = CapsuleOverlayController(
            context = this,
            windowManager = windowManager,
            systemControlManager = app.systemControlManager,
            onToggleMasterPower = { enabled ->
                val presetId = latestPreset?.preset?.id ?: return@CapsuleOverlayController
                if (!enabled) {
                    app.inputDispatchRouter.releaseAll()
                }
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.setMasterEnabled(presetId, enabled)
                }
            },
            onToggleEditMode = {
                isEditMode = !isEditMode
                if (isEditMode) {
                    isCanvasVisible = true
                    canvasController?.show(latestPreset, startInRecording = false)
                } else {
                    isCanvasVisible = false
                    canvasController?.dismiss()
                    triggerController?.dismissPopover()
                    invalidateAllPresetTriggers()
                }
                syncAllControllers(reorderLayers = true)
            },
            onToggleCanvasRecorder = {
                isCanvasVisible = !isCanvasVisible
                if (isCanvasVisible) {
                    isEditMode = true
                    canvasController?.show(latestPreset, startInRecording = true)
                } else {
                    isEditMode = false
                    canvasController?.dismiss()
                    invalidateAllPresetTriggers()
                }
                syncAllControllers(reorderLayers = true)
            },
            onToggleAutoMinimizeToEdge = { enabled ->
                val presetId = latestPreset?.preset?.id ?: return@CapsuleOverlayController
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.setAutoMinimizeToEdge(presetId, enabled)
                }
            },
            onSelectPreset = { presetId ->
                app.dualTouchEngine.releaseAllTouches()
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.switchActivePreset(presetId)
                }
            },
            onCreatePresetQuick = {
                serviceScope.launch(Dispatchers.IO) {
                    val nextNum = latestPresetsList.size + 1
                    app.repository.createPreset("Profile #$nextNum", "")
                }
            },
            onDeleteActivePreset = { presetId ->
                app.dualTouchEngine.releaseAllTouches()
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.deletePreset(presetId)
                }
            },
            onSpawnTrigger = {
                val active = latestPreset ?: return@CapsuleOverlayController
                val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(this)
                val offset = (active.triggers.size % 4) * 90
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.createTrigger(
                        presetId = active.preset.id,
                        xPos = (metrics.widthPx / 3 + offset).coerceAtMost(metrics.widthPx - 160),
                        yPos = (metrics.heightPx / 3 + (active.triggers.size / 4) * 90).coerceAtMost(metrics.heightPx - 160),
                        countExisting = active.triggers.size
                    )
                }
            },
            onSavePosition = { x, y ->
                val presetId = latestPreset?.preset?.id ?: return@CapsuleOverlayController
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.saveCapsulePosition(presetId, x, y)
                }
            },
            onReleaseAllTouches = {
                app.dualTouchEngine.releaseAllTouches()
            },
            onCloseService = {
                stopSelf()
            }
        )

        triggerController = TriggerOverlayController(
            context = this,
            windowManager = windowManager,
            dualTouchEngine = app.dualTouchEngine,
            inputDispatchRouter = app.inputDispatchRouter,
            serviceScope = serviceScope,
            onUpdateTrigger = { updated: OverlayTriggerEntity ->
                app.dualTouchEngine.invalidateTrigger(updated.id)
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.updateTrigger(updated)
                }
            },
            onDeleteTrigger = { triggerId: Long ->
                app.dualTouchEngine.invalidateTrigger(triggerId)
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.deleteTrigger(triggerId)
                }
            },
            onCreateQuickSimulation = {
                val presetId = latestPreset?.preset?.id ?: return@TriggerOverlayController
                val nextIdx = (latestPreset?.simulations?.size ?: 0) + 1
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.createSimulation(presetId, "Macro #$nextIdx")
                }
            }
        )

        canvasController = CanvasOverlayController(
            context = this,
            windowManager = windowManager,
            onAddStep = { simId: Long, stepType: GestureStepType, cx: Float, cy: Float ->
                invalidateTriggersForSimulation(simId)
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.addStepToSimulation(simId, stepType, cx, cy)
                }
            },
            onUpdateStep = { step: GestureStepEntity ->
                invalidateTriggersForSimulation(step.simulationId)
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.updateStep(step)
                }
            },
            onDeleteStep = { stepId: Long ->
                app.dualTouchEngine.releaseAllTouches()
                invalidateAllPresetTriggers()
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.deleteStep(stepId)
                }
            },
            onUpdateSimulation = { seq: SimulationSequenceEntity ->
                invalidateTriggersForSimulation(seq.id)
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.updateSimulation(seq)
                }
            },
            onSaveRecordedSequence = { targetSimId: Long?, steps: List<GestureStepEntity> ->
                val presetId = latestPreset?.preset?.id ?: return@CanvasOverlayController
                val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(this)
                if (targetSimId != null) {
                    invalidateTriggersForSimulation(targetSimId)
                } else {
                    invalidateAllPresetTriggers()
                }
                serviceScope.launch(Dispatchers.IO) {
                    if (targetSimId != null) {
                        app.repository.replaceSteps(targetSimId, steps)
                    } else {
                        val count = latestPreset?.simulations?.size ?: 0
                        app.repository.saveRecordedSteps(
                            presetId = presetId,
                            sequenceName = "Recorded Macro #${count + 1}",
                            recordedSteps = steps
                        )
                    }
                    app.repository.setRecordedResolution(presetId, metrics.widthPx, metrics.heightPx)
                }
            },
            onTestSimulation = { sim: SimulationWithSteps ->
                app.dualTouchEngine.executeSequenceOnce("overlay_test_${sim.sequence.id}", sim)
            },
            onToggleShowConnections = { enabled: Boolean ->
                val presetId = latestPreset?.preset?.id ?: return@CanvasOverlayController
                serviceScope.launch(Dispatchers.IO) {
                    app.repository.setShowConnections(presetId, enabled)
                }
            },
            onCloseCanvas = {
                isCanvasVisible = false
                isEditMode = false
                canvasController?.dismiss()
                triggerController?.dismissPopover()
                invalidateAllPresetTriggers()
                syncAllControllers(reorderLayers = false)
            }
        )

        capsuleController?.show(initialX = 36, initialY = 180)

        TouchAssistAccessibilityService.registerVolumeKeyInterceptor { keyCode, action, repeatCount ->
            handleHardwareVolumeKey(keyCode, action, repeatCount)
        }

        serviceScope.launch {
            combine(app.repository.allPresets, app.repository.activePreset) { all, active ->
                all to (active ?: all.firstOrNull())
            }
                .distinctUntilChanged()
                .debounce(40L)
                .collect { (all, active) ->
                    latestPresetsList = all
                    latestPreset = active
                    if (active != null) {
                        app.dualTouchEngine.refreshAvailability(active.preset.defaultDispatchEngine)
                    }
                    syncAllControllers(reorderLayers = false)
                }
        }

        serviceScope.launch {
            app.dualTouchEngine.state
                .distinctUntilChanged { old, new ->
                    old.activeEngine == new.activeEngine &&
                        old.activePointerIds == new.activePointerIds &&
                        old.loopGuardTrips == new.loopGuardTrips &&
                        old.watchdogTrips == new.watchdogTrips &&
                        old.activeLoopsCount == new.activeLoopsCount
                }
                .collect { runtimeState ->
                    capsuleController?.updateEngineState(runtimeState)
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_OVERLAY -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_OPEN_CANVAS -> {
                isEditMode = true
                isCanvasVisible = true
                canvasController?.show(latestPreset, startInRecording = false)
                syncAllControllers(reorderLayers = true)
            }
            ACTION_TOGGLE_EDIT_MODE -> {
                isEditMode = !isEditMode
                isCanvasVisible = isEditMode
                if (isEditMode) {
                    canvasController?.show(latestPreset, startInRecording = false)
                } else {
                    canvasController?.dismiss()
                    triggerController?.dismissPopover()
                    invalidateAllPresetTriggers()
                }
                syncAllControllers(reorderLayers = true)
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        capsuleController?.onConfigurationChanged(newConfig)
        triggerController?.onConfigurationChanged(newConfig)
        canvasController?.onConfigurationChanged(newConfig)
    }

    override fun onDestroy() {
        TouchAssistAccessibilityService.registerVolumeKeyInterceptor(null)
        synchronized(activeVolumePressedTriggers) { activeVolumePressedTriggers.clear() }
        app.inputDispatchRouter.releaseAll()
        capsuleController?.dismiss()
        triggerController?.dismissAll()
        canvasController?.dismiss()
        app.setOverlayRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun invalidateTriggersForSimulation(simulationId: Long) {
        latestPreset?.triggers
            ?.filter { it.linkedSimulationId == simulationId }
            ?.forEach { app.dualTouchEngine.invalidateTrigger(it.id) }
    }

    private fun invalidateAllPresetTriggers() {
        latestPreset?.triggers?.forEach { app.dualTouchEngine.invalidateTrigger(it.id) }
    }

    private fun handleHardwareVolumeKey(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        val preset = latestPreset ?: return false
        if (!preset.preset.masterEnabled || isEditMode) return false

        val synthPointerId = 100 + keyCode
        val matchingTriggers = preset.triggers.filter {
            it.isEnabled && it.supportsVolumeKeyInput && it.volumeKeyBinding.keyCode == keyCode
        }
        if (matchingTriggers.isEmpty()) {
            if (action == KeyEvent.ACTION_UP) {
                var consumed = false
                val toRelease = synchronized(activeVolumePressedTriggers) {
                    val entries = activeVolumePressedTriggers.filterValues { it.first == keyCode }.keys.toList()
                    entries.mapNotNull { id -> activeVolumePressedTriggers.remove(id)?.let { id to it } }
                }
                toRelease.forEach { (id, info) ->
                    consumed = consumed || info.second
                    preset.triggers.firstOrNull { it.id == id }?.let { trig ->
                        app.inputDispatchRouter.onTriggerPointerCancel(trig, synthPointerId, trig.xPos.toFloat(), trig.yPos.toFloat())
                    }
                    triggerController?.setVolumeVisualState(id, pressed = false, armed = false)
                }
                return consumed
            }
            return false
        }

        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount > 0) {
                return matchingTriggers.any { it.consumeVolumeKey }
            }
            matchingTriggers.forEach { trigger ->
                val linkedSim = preset.simulations.firstOrNull { it.sequence.id == trigger.linkedSimulationId }
                synchronized(activeVolumePressedTriggers) {
                    activeVolumePressedTriggers[trigger.id] = keyCode to trigger.consumeVolumeKey
                }
                triggerController?.setVolumeVisualState(
                    triggerId = trigger.id,
                    pressed = true,
                    armed = trigger.isEffectiveHoldToRelease
                )
                app.inputDispatchRouter.onTriggerPointerDown(
                    trigger = trigger,
                    pointerId = synthPointerId,
                    rawX = trigger.xPos.toFloat(),
                    rawY = trigger.yPos.toFloat(),
                    linkedSim = linkedSim
                )
            }
            return matchingTriggers.any { it.consumeVolumeKey }
        }

        if (action == KeyEvent.ACTION_UP) {
            var consumed = matchingTriggers.any { it.consumeVolumeKey }
            matchingTriggers.forEach { trigger ->
                val prev = synchronized(activeVolumePressedTriggers) {
                    activeVolumePressedTriggers.remove(trigger.id)
                }
                if (prev != null) {
                    consumed = consumed || prev.second
                }
                val linkedSim = preset.simulations.firstOrNull { it.sequence.id == trigger.linkedSimulationId }
                app.inputDispatchRouter.onTriggerPointerUp(
                    trigger = trigger,
                    pointerId = synthPointerId,
                    rawX = trigger.xPos.toFloat(),
                    rawY = trigger.yPos.toFloat(),
                    linkedSim = linkedSim
                )
                triggerController?.setVolumeVisualState(trigger.id, pressed = false, armed = false)
            }
            return consumed
        }

        return false
    }

    private fun syncAllControllers(reorderLayers: Boolean) {
        capsuleController?.updateState(
            presets = latestPresetsList,
            activePreset = latestPreset,
            editMode = isEditMode,
            canvasVisible = isCanvasVisible,
            runtimeEngineState = app.dualTouchEngine.state.value
        )
        triggerController?.syncPreset(latestPreset, isEditMode)
        if (isCanvasVisible) {
            canvasController?.updatePreset(latestPreset)
            if (reorderLayers) {
                triggerController?.bringTriggersToFront()
                canvasController?.bringHudAndPopoversToFront()
            }
        }
    }

    private fun startForegroundOverlayNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val launchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, GameAssistOverlayService::class.java).apply { action = ACTION_STOP_OVERLAY },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(launchIntent)
            .addAction(0, "Stop Overlay", stopIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "game_assist_overlay_channel"
        private const val NOTIFICATION_ID = 4096

        const val ACTION_START_OVERLAY = "com.example.action.START_OVERLAY"
        const val ACTION_STOP_OVERLAY = "com.example.action.STOP_OVERLAY"
        const val ACTION_OPEN_CANVAS = "com.example.action.OPEN_CANVAS"
        const val ACTION_TOGGLE_EDIT_MODE = "com.example.action.TOGGLE_EDIT_MODE"

        fun start(context: Context, action: String = ACTION_START_OVERLAY) {
            val intent = Intent(context, GameAssistOverlayService::class.java).apply {
                this.action = action
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GameAssistOverlayService::class.java))
        }
    }
}
