# Google AI App Studio - GG Game Space Overlay Trigger & Gesture Macro System

## Research Summary: GG Game Space (com.zjx.gamebox) Mechanism

### 1. OVERVIEW TYPE & TRIGGER
- **Package**: com.zjx.gamebox (GG Game Space 1-3-1)
- **Activation Modes**: Wireless, Wired, Root, Shizuku
- **Overlay Permissions Required**: 
  - `android.permission.SYSTEM_ALERT_WINDOW`
  - `android.permission.SYSTEM_OVERLAY_WINDOW`
- **Shizuku Mode**: Requires `moe.shizuku.manager.permission.API_V23` and running Shizuku server
- **Activation Process**: `ActivationManager.startActivationProcess(ActivationType)` with types: WIRELESS, WIRED, ROOT, SHIZUKU

### 2. VIEW TYPE & OVERLAY MECHANISM
- **BaseFloatingWindow** (`com.zjx.jysdk.uicomponent.BaseFloatingWindow`):
  - Extends `ConstraintLayout`
  - Managed by `WindowManager` with `WindowManager.LayoutParams`
  - Key methods: `dispatchTouchEvent`, `getFrame`, `setFrame`, `setWindowManager`
  - Draggable with boundary constraints (`draggableMinX`, `draggableMaxX`, `draggableMinY`, `draggableMaxY`)
  
- **FloatingWindowManager** (`com.zjx.gamebox.core.FloatingWindowManager`):
  - Creates and manages floating overlay windows
  - Instance created via `FloatingWindowManagerImpl.createInstance(Context)`

### 3. TOUCH SIMULATION MECHANISM
- **TouchManager** (`com.zjx.gamebox.adb.app.TouchManager`):
  - Singleton pattern with `sharedInstance()`
  - Tracks `fingerIdSet` (SortedSet of Integers, max 10 fingers)
  - `randomNumberGenerator` for simulated touch variations
  
- **Touch Event Methods**:
  - `touchDown(x, y)` - simulates finger down
  - `touchMove(x, y)` - simulates finger movement  
  - `touchUp(x, y)` - simulates finger up
  
- **Event Transmission**:
  - Events encoded and sent to shell via `EventBridge.sendRawData()`
  - Format: button(1 byte) + x(1 byte) + y(1 byte) + pressure(1 byte) + size(1 byte) + timestamp bytes
  - Thread pool: `notifyTouchGeneratedThreadPool` (single thread executor)

### 4. GESTURE MACRO RECORDING & PLAYBACK
- **MacroManager** (`com.zjx.gamebox.plugin.macro.MacroManager`):
  - Singleton pattern with `sharedInstance()` and `createInstance()`
  - `createMacro(name)` - creates new macro
  - Supports trigger group components for activation
  
- **Macro Structure**:
  - `Macro` class stores recorded gesture sequences
  - `DefaultMacroRepository` stores macro definitions
  - `MacroActionNode` - individual action nodes in macro sequence
  - `MacroCellViewHolder` - UI display for macros
  
- **Recording Flow**:
  1. Start recording via UI or API
  2. Touch events captured via `TouchManager.touchDown/Move/Up`
  3. Events stored in macro sequence with timing
  4. Macro saved via `DefaultMacroRepository`
  5. Playback triggered through trigger groups

### 5. EXECUTION FLOW FOR OVERLAY TRIGGER
```
1. User activates app (Wireless/Shizuku mode)
2. ActivationManager starts activation process
3. FloatingWindowManager creates overlay view (BaseFloatingWindow)
4. TouchListener attached to overlay for user interaction
5. Touch events processed and either:
   - Pass through to underlying app
   - Recorded as macro gestures
   - Sent as simulated touches to other apps
6. Macro can be played back via MacroManager
```

### 6. GOOGLE AI APP STUDIO IMPLEMENTATION

#### Prerequisites
1. Android Manifest permissions:
   - `android.permission.SYSTEM_ALERT_WINDOW` (user grants at runtime)
   - `android.permission.SYSTEM_OVERLAY_WINDOW`
   - `android.permission.FOREGROUND_SERVICE`
   - `moe.shizuku.manager.permission.API_V23` (for Shizuku mode)

2. Dependencies:
   - ConstraintLayout for overlay views
   - WindowManager for system overlay management
   - GreenRobot EventBus for event handling

#### Core Implementation Steps

**Step 1: Create Overlay View (FloatingWindow)**
```kotlin
class FloatingOverlayView : ConstraintLayout(context) {
    private var windowManager: WindowManager? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    
    init {
        // Setup layout params for system overlay
        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            setFitSystemWindows(true)
        }
        
        // Inflate custom layout
        inflate(context, R.layout.overlay_view, this)
        
        // Make draggable
        setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = event.rawX
                    initialY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    if (windowManager != null) {
                        params.x = initialX - event.rawX
                        params.y = initialY - event.rawY
                        windowManager!!.updateViewLayout(v, params!!)
                    }
                }
            }
            false
        }
    }
}
```

**Step 2: Touch Simulation System**
```kotlin
class TouchSimulator {
    private val touchManager: TouchManager = TouchManager.sharedInstance()
    private val random = Random()
    
    fun touchDown(x: Float, y: Float): Int {
        return touchManager.touchDown(x, y, 0f, 0f)
    }
    
    fun touchMove(x: Float, y: Float): Unit {
        touchManager.touchMove(x, y, 0f, 0f)
    }
    
    fun touchUp(x: Float, y: Float): Unit {
        touchManager.touchUp(x, y, 0f, 0f)
    }
    
    fun simulateGesture(path: List<PointF>): Unit {
        if (path.isEmpty()) return
        
        // First touch down
        touchDown(path[0].x, path[0].y)
        
        // Move through points
        for (i in path.indices.dropLast(1)) {
            touchMove(path[i].x, path[i].y)
            // Small delay for realistic gesture
            Thread.sleep(16) 
        }
        
        // Final touch up
        touchUp(path.last().x, path.last().y)
    }
}
```

**Step 3: Gesture Macro Recording & Playback**
```kotlin
class GestureMacroManager {
    private val macroManager: MacroManager = MacroManager.sharedInstance()
    private val macros = mutableMapOf<String, List<GesturePoint>>()
    
    fun recordGesture(name: String, path: List<GesturePoint>) {
        macros[name] = path
        // Save to macro repository
        macroManager.createMacro(name).apply {
            // Store gesture points with timing
            // ... implementation depends on Macro API
        }
    }
    
    fun playGesture(name: String): Boolean {
        val path = macros[name] ?: return false
        val simulator = TouchSimulator()
        
        for (point in path) {
            simulator.touchDown(point.x, point.y)
            // Wait between points
            Thread.sleep(point.delay ?: 100)
            simulator.touchMove(point.x, point.y)
            Thread.sleep(16)
        }
        simulator.touchUp(path.last().x, path.last().y)
        
        return true
    }
    
    data class GesturePoint(
        val x: Float,
        val y: Float,
        val delay: Int? = 100
    )
}
```

**Step 4: Shizuku Integration (Optional)**
```kotlin
class ShizukuActivation(
    private val shizukuApi: ShizukuAPI
) {
    fun activateShizukuMode(): Boolean {
        // Requires: shizuku_server running, API_V23 permission granted
        return shizukuApi.connect().also { connected ->
            if (connected) {
                // Floating window can now intercept touches
                // block_untrusted_touches = 0
                FloatingWindowManager.sharedInstance().showMainMenu()
            }
        }
    }
}
```

**Step 5: Trigger Group Configuration**
```xml
<!-- res/xml/trigger_group.xml -->
<trigger-group>
    <child-components>
        <macro-trigger name="recorded_gesture_1"/>
        <overlay-trigger name="floating_window"/>
        <touch-simulator-trigger name="simulated_touches"/>
    </child-components>
</trigger-group>
```

#### Google AI App Studio Prompt Template

```
name: "GG Game Space Overlay & Gesture System"
description: "Implement system overlay windows, touch simulation, and gesture macro recording inspired by GG Game Space 1-3-1"
package: "com.ai.studio.overlaygesture"
api_level: 33

permissions:
  - android.permission.SYSTEM_ALERT_WINDOW
  - android.permission.SYSTEM_OVERLAY_WINDOW
  - android.permission.FOREGROUND_SERVICE
  - android.permission.INTERNET

activities:
  - name: "MainActivity"
    intent-filter:
      - action: "android.intent.action.MAIN"
      - category: "android.intent.category.LAUNCHER"

services:
  - name: "OverlayService"
    foregroundServiceType: ["specialUse"]
    export: false

  - name: "MacroService"
    foregroundServiceType: ["specialUse"]
    export: false

  - name: "TouchSimulationService"
    foregroundServiceType: ["specialUse"]
    export: false

components:
  - class: "FloatingOverlayView"
    extends: "ConstraintLayout"
    description: "System overlay window managed by WindowManager"
    
  - class: "TouchSimulator"
    description: "Simulates touch events via TouchManager pattern"
    
  - class: "GestureMacroManager"
    description: "Records and plays back gesture macros"

  - class: "ActivationManager"
    description: "Handles activation modes (Wireless, Shizuku, Root, Wired)"

triggers:
  - type: "overlay_activation"
    condition: "SYSTEM_ALERT_WINDOW permission granted"
    action: "show_floating_window"
    
  - type: "gesture_trigger"
    condition: "macro name selected"
    action: "play_recorded_gesture"
    
  - type: "shizuku_trigger"
    condition: "shizuku_server connected"
    action: "enable_touch_interception"
```

#### Key Considerations for App Studio

1. **Permission Handling**: SYSTEM_ALERT_WINDOW requires explicit user permission at runtime (system settings)
2. **Window Management**: Must handle configuration changes (rotation, etc.) properly
3. **Touch Event Blocking**: When using Shizuku mode, need to set `block_untrusted_touches = 0`
4. **Macro Timing**: Record actual touch timings for realistic playback
5. **Multi-touch**: Support up to 10 concurrent finger IDs (fingerIdSet pattern)
6. **Event Bridge**: Events sent via ADB shell or direct API calls
7. **Battery Optimization**: Add to ignore list for foreground services
8. **Testing**: Use `adb shell dumpsys window` to verify overlay window types

#### Output Format for App Studio
The above configuration can be uploaded to Google AI App Studio as:
- AndroidManifest.xml with required permissions
- Kotlin/Java source files for overlay, touch, and macro functionality
- XML layout files for floating windows
- Trigger group configurations