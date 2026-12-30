package com.example

import android.app.Application
import com.example.data.GameAssistDatabase
import com.example.data.GameAssistRepository
import com.example.engine.AccessibilityTouchDispatcher
import com.example.engine.DualTouchEngine
import com.example.engine.PermissionManager
import com.example.engine.ShizukuTouchDispatcher
import com.example.engine.SystemControlManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

// [BLOCK: APP_CONTAINER]
class GameAssistApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: GameAssistDatabase by lazy { GameAssistDatabase.getInstance(this) }
    val repository: GameAssistRepository by lazy { GameAssistRepository(database.gameAssistDao()) }

    val shizukuDispatcher: ShizukuTouchDispatcher by lazy { ShizukuTouchDispatcher() }
    val accessibilityDispatcher: AccessibilityTouchDispatcher by lazy { AccessibilityTouchDispatcher() }
    val dualTouchEngine: DualTouchEngine by lazy {
        DualTouchEngine(shizukuDispatcher, accessibilityDispatcher)
    }
    val inputDispatchRouter: com.example.engine.InputDispatchRouter by lazy {
        com.example.engine.InputDispatchRouter(
            shizukuDispatcher = shizukuDispatcher,
            accessibilityDispatcher = accessibilityDispatcher,
            dualTouchEngine = dualTouchEngine
        )
    }

    val systemControlManager: SystemControlManager by lazy { SystemControlManager(this) }
    val permissionManager: PermissionManager by lazy { PermissionManager(this) }

    private val _overlayRunning = MutableStateFlow(false)
    val overlayRunning: StateFlow<Boolean> = _overlayRunning.asStateFlow()

    private fun autoConfigureShizukuUntrustedTouchesIfReady() {
        appScope.launch {
            val status = permissionManager.refresh()
            if (status.shizukuAuthorized && !status.untrustedTouchesAllowed) {
                permissionManager.allowUntrustedTouchesViaShizuku()
            }
        }
    }

    private val binderListener = Shizuku.OnBinderReceivedListener {
        permissionManager.refresh()
        dualTouchEngine.refreshAvailability()
        autoConfigureShizukuUntrustedTouchesIfReady()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        permissionManager.refresh()
        dualTouchEngine.refreshAvailability()
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        permissionManager.refresh()
        dualTouchEngine.refreshAvailability()
        autoConfigureShizukuUntrustedTouchesIfReady()
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            repository.ensureSeededIfEmpty()
        }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
        }
        permissionManager.refresh()
        dualTouchEngine.refreshAvailability()
        autoConfigureShizukuUntrustedTouchesIfReady()
    }

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
    }
}
