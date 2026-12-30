package com.example.overlay

import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.abs

// [BLOCK: OVERLAY_LIFECYCLE_UTILS]
/**
 * Provides LifecycleOwner, ViewModelStoreOwner, and SavedStateRegistryOwner for ComposeView
 * instances attached directly to WindowManager inside a background/foreground Service.
 */
class OverlayLifecycleOwner : LifecycleRegistryOwnerCompat, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun performRestore(savedState: Bundle? = null) {
        savedStateController.performRestore(savedState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    fun onStart() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }

    fun attachToView(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
    }
}

interface LifecycleRegistryOwnerCompat : androidx.lifecycle.LifecycleOwner

/**
 * Frame-coalesced WindowManager layout updater backed by Choreographer vsync callbacks.
 * Ensures at most ONE `updateViewLayout()` IPC call per vsync frame and skips redundant
 * calls when deltas are below 0.5px and dimensions/flags are unchanged.
 */
class FrameCoalescedLayoutUpdater(
    private val windowManager: WindowManager
) {
    private data class PendingUpdate(
        val view: View,
        val params: WindowManager.LayoutParams
    )

    private val pendingByView = HashMap<Int, PendingUpdate>()
    private var frameScheduled = false
    private val lastApplied = HashMap<Int, LastAppliedSignature>()

    private data class LastAppliedSignature(
        var x: Int,
        var y: Int,
        var width: Int,
        var height: Int,
        var flags: Int
    )

    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        val batch = ArrayList<PendingUpdate>(pendingByView.values)
        pendingByView.clear()
        batch.forEach { item ->
            val v = item.view
            val p = item.params
            if (!v.isAttachedToWindow) return@forEach
            val key = System.identityHashCode(v)
            val prev = lastApplied[key]
            if (prev != null &&
                abs(p.x - prev.x) < 1 &&
                abs(p.y - prev.y) < 1 &&
                p.width == prev.width &&
                p.height == prev.height &&
                p.flags == prev.flags
            ) {
                return@forEach
            }
            runCatching {
                windowManager.updateViewLayout(v, p)
                if (prev != null) {
                    prev.x = p.x
                    prev.y = p.y
                    prev.width = p.width
                    prev.height = p.height
                    prev.flags = p.flags
                } else {
                    lastApplied[key] = LastAppliedSignature(p.x, p.y, p.width, p.height, p.flags)
                }
            }
        }
    }

    fun scheduleUpdate(view: View?, params: WindowManager.LayoutParams?, forceImmediate: Boolean = false) {
        if (view == null || params == null) return
        if (!view.isAttachedToWindow) return
        val key = System.identityHashCode(view)
        if (forceImmediate) {
            pendingByView.remove(key)
            runCatching {
                windowManager.updateViewLayout(view, params)
                lastApplied[key] = LastAppliedSignature(params.x, params.y, params.width, params.height, params.flags)
            }
            return
        }
        val prev = lastApplied[key]
        if (prev != null &&
            abs(params.x - prev.x) < 0.5f &&
            abs(params.y - prev.y) < 0.5f &&
            params.width == prev.width &&
            params.height == prev.height &&
            params.flags == prev.flags
        ) {
            return
        }
        pendingByView[key] = PendingUpdate(view, params)
        if (!frameScheduled) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    fun clearView(view: View?) {
        if (view == null) return
        val key = System.identityHashCode(view)
        pendingByView.remove(key)
        lastApplied.remove(key)
    }

    fun cancelAll() {
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        pendingByView.clear()
        lastApplied.clear()
    }
}

object OverlayWindowFactory {

    fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    fun createNonFocusableParams(
        x: Int = 0,
        y: Int = 0,
        width: Int = WindowManager.LayoutParams.WRAP_CONTENT,
        height: Int = WindowManager.LayoutParams.WRAP_CONTENT,
        touchable: Boolean = true,
        windowAlpha: Float = 1.0f
    ): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            width,
            height,
            overlayWindowType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            this.alpha = windowAlpha.coerceIn(0.1f, 1.0f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    fun dispatchConfigChangeSafe(view: View?, newConfig: Configuration) {
        if (view == null) return
        runCatching {
            if (view.isAttachedToWindow) {
                view.dispatchConfigurationChanged(newConfig)
            }
        }
    }

    fun removeViewSafe(windowManager: WindowManager, view: View?) {
        if (view == null) return
        runCatching {
            if (view.isAttachedToWindow) {
                windowManager.removeViewImmediate(view)
            }
        }
    }
}
