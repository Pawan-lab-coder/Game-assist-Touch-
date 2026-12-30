package com.example

import com.example.core.window.EdgeDockSide
import com.example.core.window.ScreenBoundsMetrics
import com.example.core.window.WindowMetricsHelper
import com.example.data.Converters
import com.example.data.DispatchEnginePreference
import com.example.data.GestureAction
import com.example.data.GestureActionCodec
import com.example.data.GestureActionType
import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import com.example.data.OverlayTriggerEntity
import com.example.data.PresetEntity
import com.example.data.PresetJsonSerializer
import com.example.data.PresetWithDetails
import com.example.data.ReleaseMode
import com.example.data.SimulationSequenceEntity
import com.example.data.SimulationWithSteps
import com.example.data.TouchPolicy
import com.example.data.TriggerMode
import com.example.data.TriggerSource
import com.example.data.VolumeKeyBinding
import com.example.engine.BezierMath
import com.example.engine.ConfigIssueCode
import com.example.engine.EffectiveTriggerAction
import com.example.engine.GesturePathProcessor
import com.example.engine.MultiTouchFrameTracker
import com.example.engine.PointerReleaseCoordinator
import com.example.engine.RawTouchSample
import com.example.engine.TapNodeTimingMode
import com.example.engine.TouchModeContract
import com.example.engine.TriggerBehavior
import com.example.engine.VirtualFingerPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun `clampPosition keeps overlay within landscape screen bounds`() {
        val landscapeMetrics = ScreenBoundsMetrics(
            widthPx = 2400,
            heightPx = 1080,
            density = 3f,
            isLandscape = true,
            scaleFactor = 1f
        )
        val (clampedX, clampedY) = WindowMetricsHelper.clampPosition(
            xPx = 2500,
            yPx = -40,
            overlayWidthPx = 160,
            overlayHeightPx = 160,
            metrics = landscapeMetrics,
            marginPx = 8
        )
        assertEquals(2232, clampedX)
        assertEquals(8, clampedY)
    }

    @Test
    fun `computeEdgeSnapTarget snaps to closest left or right edge cleanly`() {
        val metrics = ScreenBoundsMetrics(
            widthPx = 1080,
            heightPx = 2400,
            density = 3f,
            isLandscape = false,
            scaleFactor = 1f
        )
        val leftSnap = WindowMetricsHelper.computeEdgeSnapTarget(
            currentX = 120,
            currentY = 400,
            currentWidthPx = 200,
            dockedTabWidthPx = 84,
            overlayHeightPx = 180,
            metrics = metrics
        )
        assertEquals(EdgeDockSide.LEFT, leftSnap.side)
        assertEquals(0, leftSnap.targetX)
        assertEquals(400, leftSnap.targetY)

        val rightSnap = WindowMetricsHelper.computeEdgeSnapTarget(
            currentX = 760,
            currentY = 2350,
            currentWidthPx = 200,
            dockedTabWidthPx = 84,
            overlayHeightPx = 180,
            metrics = metrics,
            verticalMarginPx = 16
        )
        assertEquals(EdgeDockSide.RIGHT, rightSnap.side)
        assertEquals(1080 - 84, rightSnap.targetX)
        assertEquals(2400 - 180 - 16, rightSnap.targetY)
    }

    @Test
    fun `bezier cubicPoint hits start and end control points`() {
        val (sx, sy) = BezierMath.cubicPoint(0f, 100f, 200f, 150f, 50f, 350f, 450f, 400f, 300f)
        val (ex, ey) = BezierMath.cubicPoint(1f, 100f, 200f, 150f, 50f, 350f, 450f, 400f, 300f)
        assertEquals(100f, sx, 0.01f)
        assertEquals(200f, sy, 0.01f)
        assertEquals(400f, ex, 0.01f)
        assertEquals(300f, ey, 0.01f)
    }

    @Test
    fun `preset json serializer round-trips v4 fields and parses v1 JSON defaults`() {
        val serializer = PresetJsonSerializer()
        val preset = PresetWithDetails(
            preset = PresetEntity(
                id = 1L,
                name = "FPS Test",
                autoMinimizeToEdge = false,
                recordedWidthPx = 2400,
                recordedHeightPx = 1080,
                isActive = true
            ),
            triggers = listOf(
                OverlayTriggerEntity(
                    id = 10L,
                    presetId = 1L,
                    label = "T1",
                    xPos = 150,
                    yPos = 300,
                    triggerMode = TriggerMode.HOLD_UNTIL_RELEASE,
                    allowTapThrough = true,
                    holdToRelease = true,
                    triggerSource = TriggerSource.TOUCH_AND_VOLUME,
                    volumeKeyBinding = VolumeKeyBinding.VOLUME_DOWN,
                    consumeVolumeKey = true,
                    linkedSimulationId = 20L
                )
            ),
            simulations = listOf(
                SimulationWithSteps(
                    sequence = SimulationSequenceEntity(id = 20L, presetId = 1L, name = "Burst", loopCount = 2),
                    steps = listOf(
                        GestureStepEntity(
                            id = 30L,
                            simulationId = 20L,
                            stepOrder = 0,
                            stepType = GestureStepType.TAP,
                            startX = 10f,
                            startY = 20f,
                            durationMs = 45L,
                            postDelayMs = 40L,
                            executeOnRelease = true,
                            holdUntilRelease = true
                        ),
                        GestureStepEntity(
                            id = 31L,
                            simulationId = 20L,
                            stepOrder = 1,
                            stepType = GestureStepType.LINEAR_SWIPE,
                            startX = 100f,
                            startY = 200f,
                            endX = 400f,
                            endY = 200f,
                            durationMs = 150L,
                            postDelayMs = 50L,
                            holdAtEndUntilRelease = true
                        )
                    )
                )
            )
        )

        val json = serializer.exportPresets(listOf(preset))
        val parsed = serializer.parseBundle(json)
        assertTrue(parsed.isSuccess)
        val bundle = parsed.getOrThrow()
        assertEquals(5, bundle.schemaVersion)
        assertEquals(1, bundle.presets.size)
        val p = bundle.presets.first()
        assertFalse(p.autoMinimizeToEdge)
        assertFalse(p.showConnections)
        assertEquals(2400, p.recordedWidthPx)
        assertEquals(1080, p.recordedHeightPx)
        val trig = p.triggers.first()
        assertTrue(trig.allowTapThrough)
        assertTrue(trig.holdToRelease)
        assertEquals("passThrough", trig.touchPolicy)
        assertEquals("TOUCH_AND_VOLUME", trig.triggerSource)
        assertEquals("VOLUME_DOWN", trig.volumeKeyBinding)
        assertTrue(trig.consumeVolumeKey)
        val step = p.simulations.first().steps.first()
        assertTrue(step.executeOnRelease)
        assertTrue(step.holdUntilRelease)
        assertFalse(step.holdAtEndUntilRelease)
        val swipeStep = p.simulations.first().steps[1]
        assertTrue(swipeStep.holdAtEndUntilRelease)
        assertFalse(swipeStep.holdUntilRelease)

        // Legacy v1 payload without v2/v3/v5 properties
        val legacyV1Json = """
            {
              "schemaVersion": 1,
              "exportedAt": 1700000000,
              "presets": [
                {
                  "name": "Legacy V1",
                  "triggers": [
                    { "label": "T1", "xPos": 100, "yPos": 200 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val legacyParsed = serializer.parseBundle(legacyV1Json).getOrThrow()
        val lp = legacyParsed.presets.first()
        assertTrue(lp.autoMinimizeToEdge)
        assertFalse(lp.showConnections)
        assertEquals(TriggerSource.TOUCH.name, lp.triggers.first().triggerSource)
        assertEquals(TouchPolicy.PASS_THROUGH.jsonKey, lp.triggers.first().touchPolicy)
        assertEquals(ReleaseMode.NONE.jsonKey, lp.triggers.first().releaseMode)
    }

    @Test
    fun `converters and overlay trigger helper flags handle v3 swipe-hold and v2 modes cleanly`() {
        val converters = Converters()
        assertEquals(TriggerMode.LAUNCH_ON_FINGER_LIFT, converters.toTriggerMode(TriggerMode.LAUNCH_ON_FINGER_LIFT.name))
        assertEquals(
            TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE,
            converters.toTriggerMode(TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE.name)
        )
        assertEquals(TriggerMode.ON_CLICK, converters.toTriggerMode("LEGACY_UNKNOWN_MODE"))
        assertEquals(TriggerSource.VOLUME_KEY, converters.toTriggerSource(TriggerSource.VOLUME_KEY.name))
        assertEquals(TriggerSource.TOUCH, converters.toTriggerSource("UNKNOWN_SRC"))
        assertEquals(VolumeKeyBinding.VOLUME_UP, converters.toVolumeKeyBinding(VolumeKeyBinding.VOLUME_UP.name))
        assertEquals(VolumeKeyBinding.NONE, converters.toVolumeKeyBinding("UNKNOWN_KEY"))

        val volTrigger = OverlayTriggerEntity(
            presetId = 1L,
            label = "V1",
            xPos = 50,
            yPos = 50,
            allowTapThrough = true,
            holdToRelease = true,
            triggerSource = TriggerSource.VOLUME_KEY,
            volumeKeyBinding = VolumeKeyBinding.VOLUME_UP
        )
        assertTrue(volTrigger.isEffectiveTapThrough)
        assertTrue(volTrigger.isEffectiveHoldToRelease)
        assertFalse(volTrigger.isSwipeAndHoldMode)
        assertFalse(volTrigger.supportsTouchInput)
        assertTrue(volTrigger.supportsVolumeKeyInput)

        val swipeHoldTrigger = OverlayTriggerEntity(
            presetId = 1L,
            label = "S1",
            xPos = 80,
            yPos = 80,
            triggerMode = TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE
        )
        assertTrue(swipeHoldTrigger.isSwipeAndHoldMode)
        val swipeStep = GestureStepEntity(
            simulationId = 1L,
            stepOrder = 0,
            stepType = GestureStepType.BEZIER_SWIPE,
            startX = 10f,
            startY = 10f,
            endX = 200f,
            endY = 200f,
            holdAtEndUntilRelease = true
        )
        assertTrue(swipeStep.isSwipeStep)
        assertTrue(swipeStep.holdAtEndUntilRelease)
        assertFalse(swipeStep.isTapHoldStep)

        val tapHoldStep = GestureStepEntity(
            simulationId = 1L,
            stepOrder = 1,
            stepType = GestureStepType.TAP,
            startX = 120f,
            startY = 240f,
            holdUntilRelease = true
        )
        assertTrue(tapHoldStep.isTapHoldStep)

        val presetWithRes = PresetEntity(name = "Res Test", recordedWidthPx = 2400, recordedHeightPx = 1080)
        assertFalse(presetWithRes.hasResolutionMismatch(2400, 1080))
        assertTrue(presetWithRes.hasResolutionMismatch(1080, 2400))
        val legacyNoRes = PresetEntity(name = "No Res")
        assertFalse(legacyNoRes.hasResolutionMismatch(1080, 2400))
    }

    @Test
    fun `gesture path processor filters micro-jitter detects dwell holds and fits bezier arcs`() {
        val jitterSamples = listOf(
            RawTouchSample(100f, 100f, 0L),
            RawTouchSample(100.8f, 100.4f, 1L), // dropped (< 2px and < 4ms)
            RawTouchSample(101.2f, 100.9f, 2L), // dropped
            RawTouchSample(115f, 100f, 10L),
            RawTouchSample(140f, 100f, 20L)
        )
        val filtered = GesturePathProcessor.filterNoise(jitterSamples)
        assertEquals(3, filtered.size)

        // Stationary long press -> TAP with holdUntilRelease = true
        val holdSamples = listOf(
            RawTouchSample(300f, 400f, 0L),
            RawTouchSample(303f, 402f, 150L),
            RawTouchSample(302f, 401f, 360L)
        )
        val holdSteps = GesturePathProcessor.processStroke(holdSamples, simulationId = 1L, baseOrder = 0)
        assertEquals(1, holdSteps.size)
        assertEquals(GestureStepType.TAP, holdSteps[0].stepType)
        assertTrue(holdSteps[0].holdUntilRelease)

        // Curved arc -> BEZIER_SWIPE with control points pulled toward arc interior
        val arcSamples = listOf(
            RawTouchSample(100f, 500f, 0L),
            RawTouchSample(200f, 380f, 40L),
            RawTouchSample(320f, 320f, 80L),
            RawTouchSample(450f, 350f, 120L),
            RawTouchSample(560f, 460f, 160L),
            RawTouchSample(620f, 500f, 200L)
        )
        val arcSteps = GesturePathProcessor.processStroke(arcSamples, simulationId = 1L, baseOrder = 0)
        assertEquals(1, arcSteps.size)
        assertEquals(GestureStepType.BEZIER_SWIPE, arcSteps[0].stepType)
        assertTrue(arcSteps[0].controlY1 < 450f)
        assertTrue(arcSteps[0].controlY2 < 450f)

        // Straight noisy line simplifies cleanly to LINEAR_SWIPE
        val lineSamples = listOf(
            RawTouchSample(100f, 200f, 0L),
            RawTouchSample(200f, 202f, 30L),
            RawTouchSample(300f, 198f, 60L),
            RawTouchSample(400f, 201f, 90L),
            RawTouchSample(500f, 200f, 120L)
        )
        val lineSteps = GesturePathProcessor.processStroke(lineSamples, simulationId = 1L, baseOrder = 0)
        assertEquals(1, lineSteps.size)
        assertEquals(GestureStepType.LINEAR_SWIPE, lineSteps[0].stepType)
        val simplified = GesturePathProcessor.simplifyRdp(lineSamples, epsilonPx = 4.5f)
        assertEquals(2, simplified.size)
    }

    @Test
    fun `virtual finger pool allocates sorted collision-free IDs and reuses released slots`() {
        val pool = VirtualFingerPool(maxFingers = 10)
        val assigned = (0 until 10).map { pool.acquire("trigger_$it") }
        assertEquals((0 until 10).toList(), assigned)
        assertEquals(10, pool.activeCount())
        assertEquals(assigned.toSet(), pool.activeIdsSnapshot())

        // Re-acquiring existing key returns the exact same ID
        assertEquals(3, pool.acquire("trigger_3"))

        // Releasing slots returns lowest available ID next
        assertEquals(7, pool.release("trigger_7"))
        assertEquals(2, pool.release("trigger_2"))
        assertNull(pool.peek("trigger_2"))
        assertEquals(8, pool.activeCount())
        assertEquals(2, pool.acquire("new_a"))
        assertEquals(7, pool.acquire("new_b"))

        // Saturation fallback returns a valid slot in 0..9 without throwing
        val overflowId = pool.acquire("overflow_key")
        assertTrue(overflowId in 0 until 10)

        pool.clearAll()
        assertEquals(0, pool.activeCount())
        assertEquals(0, pool.acquire("fresh_key"))
    }

    @Test
    fun `touch mode contract sanitizes contradictions preserves orthogonal tap-through and auto-fixes presets`() {
        // Legacy trigger mixing SWIPE_AND_HOLD + holdToRelease=true gets cleaned
        val contradictory = OverlayTriggerEntity(
            id = 1L,
            presetId = 1L,
            label = "T1",
            xPos = 100,
            yPos = 100,
            triggerMode = TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE,
            holdToRelease = true,
            allowTapThrough = true,
            triggerSource = TriggerSource.TOUCH,
            volumeKeyBinding = VolumeKeyBinding.VOLUME_DOWN,
            consumeVolumeKey = true
        )
        val sanitized = TouchModeContract.sanitizeTrigger(contradictory)
        assertEquals(TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE, sanitized.triggerMode)
        assertFalse(sanitized.holdToRelease)
        assertTrue(sanitized.allowTapThrough)
        assertEquals(VolumeKeyBinding.NONE, sanitized.volumeKeyBinding)
        assertFalse(sanitized.consumeVolumeKey)

        // Switching behavior preserves orthogonal tap-through
        val repeatWithThru = TouchModeContract.applyTriggerBehavior(sanitized, TriggerBehavior.HOLD_REPEAT)
        assertEquals(TriggerBehavior.HOLD_REPEAT, TriggerBehavior.fromTrigger(repeatWithThru))
        assertTrue(repeatWithThru.allowTapThrough)
        val repeatNoThru = TouchModeContract.applyTapThrough(repeatWithThru, false)
        assertEquals(TriggerBehavior.HOLD_REPEAT, TriggerBehavior.fromTrigger(repeatNoThru))
        assertFalse(repeatNoThru.allowTapThrough)

        // TapNodeTimingMode keeps holdUntilRelease and executeOnRelease mutually exclusive
        val rawTap = GestureStepEntity(
            id = 10L,
            simulationId = 2L,
            stepOrder = 0,
            stepType = GestureStepType.TAP,
            startX = 100f,
            startY = 100f,
            holdUntilRelease = true,
            executeOnRelease = true
        )
        val cleanTap = TouchModeContract.sanitizeStep(rawTap)
        assertTrue(cleanTap.holdUntilRelease)
        assertFalse(cleanTap.executeOnRelease)

        val liftTap = TouchModeContract.applyTapNodeTiming(cleanTap, TapNodeTimingMode.EXECUTE_ON_RELEASE)
        assertFalse(liftTap.holdUntilRelease)
        assertTrue(liftTap.executeOnRelease)

        // Step type change initializes valid swipe endpoints and clears holdUntilRelease
        val convertedSwipe = TouchModeContract.applyStepTypeChange(cleanTap, GestureStepType.LINEAR_SWIPE)
        assertEquals(GestureStepType.LINEAR_SWIPE, convertedSwipe.stepType)
        assertFalse(convertedSwipe.holdUntilRelease)
        assertTrue(convertedSwipe.endX > convertedSwipe.startX)

        // Conflict resolution & auto-fix on full preset
        val tapOnlySim = SimulationWithSteps(
            sequence = SimulationSequenceEntity(id = 2L, presetId = 1L, name = "Tap Only", loopCount = 1),
            steps = listOf(rawTap)
        )
        val badSwipeHold = OverlayTriggerEntity(
            id = 1L,
            presetId = 1L,
            label = "S1",
            xPos = 50,
            yPos = 50,
            triggerMode = TriggerMode.SWIPE_AND_HOLD_UNTIL_RELEASE,
            linkedSimulationId = 2L
        )
        val badReleaseVsHold = OverlayTriggerEntity(
            id = 2L,
            presetId = 1L,
            label = "R1",
            xPos = 150,
            yPos = 50,
            triggerMode = TriggerMode.LAUNCH_ON_FINGER_LIFT,
            holdToRelease = true,
            linkedSimulationId = 2L
        )
        val missingVolKey = OverlayTriggerEntity(
            id = 3L,
            presetId = 1L,
            label = "V1",
            xPos = 250,
            yPos = 50,
            touchPolicy = TouchPolicy.BLOCK_TOUCH,
            triggerSource = TriggerSource.VOLUME_KEY,
            volumeKeyBinding = VolumeKeyBinding.NONE,
            linkedSimulationId = null
        )

        val planSwipeErr = TouchModeContract.resolveExecutionPlan(badSwipeHold, tapOnlySim, true)
        assertTrue(planSwipeErr.issues.any { it.code == ConfigIssueCode.SWIPE_HOLD_WITHOUT_SWIPE })

        val planRelErr = TouchModeContract.resolveExecutionPlan(badReleaseVsHold, tapOnlySim, true)
        assertTrue(planRelErr.issues.any { it.code == ConfigIssueCode.RELEASE_TRIGGER_WITH_HOLD_NODE })

        val planVolErr = TouchModeContract.resolveExecutionPlan(missingVolKey, null, true)
        assertTrue(planVolErr.issues.any { it.code == ConfigIssueCode.VOLUME_KEY_MISSING_BINDING })
        assertEquals(EffectiveTriggerAction.UNLINKED_BLOCKED, planVolErr.action)

        val brokenPreset = PresetWithDetails(
            preset = PresetEntity(id = 1L, name = "Broken"),
            triggers = listOf(badSwipeHold, badReleaseVsHold, missingVolKey),
            simulations = listOf(tapOnlySim)
        )
        val auditBefore = TouchModeContract.auditPreset(brokenPreset, accessibilityConnected = true)
        assertTrue(auditBefore.errorCount >= 3)
        assertTrue(auditBefore.canAutoFixAny)

        val fixResult = TouchModeContract.autoFixPreset(brokenPreset)
        assertTrue(fixResult.fixedCount >= 4) // 1 step + 3 triggers

        val fixedTriggers = brokenPreset.triggers.map { orig ->
            fixResult.updatedTriggers.firstOrNull { it.id == orig.id } ?: orig
        }
        val fixedSims = listOf(
            tapOnlySim.copy(steps = listOf(fixResult.updatedSteps.first()))
        )
        val auditAfter = TouchModeContract.auditPreset(
            brokenPreset.copy(triggers = fixedTriggers, simulations = fixedSims),
            accessibilityConnected = true
        )
        assertEquals(0, auditAfter.errorCount)
    }

    @Test
    fun `pointer release coordinator isolates concurrent pointers debounces and cancels on re-press`() {
        var fakeNow = 1000L
        val coordinator = PointerReleaseCoordinator(nowMs = { fakeNow })

        // Hold Trigger 1 (Fire) on pointerId 0 with CLICK_AFTER_RELEASE & 50ms debounce
        val cancelled0 = coordinator.onPointerDown(
            PointerReleaseCoordinator.PointerSession(
                triggerId = "trig_fire",
                pointerId = 0,
                downAtMs = fakeNow,
                releaseMode = ReleaseMode.CLICK_AFTER_RELEASE,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                debounceMs = 50L,
                releaseDelayMs = 20L
            )
        )
        assertFalse(cancelled0)
        assertTrue(coordinator.isTriggerHeld("trig_fire"))

        // Concurrent Trigger 2 / camera pointerId 1 down & up must NOT affect Trigger 1
        coordinator.onPointerDown(
            PointerReleaseCoordinator.PointerSession(
                triggerId = "trig_cam",
                pointerId = 1,
                downAtMs = fakeNow,
                releaseMode = ReleaseMode.NONE,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                debounceMs = 50L,
                releaseDelayMs = 0L
            )
        )
        val (camDec, camTok) = coordinator.onPointerUp("trig_cam", pointerId = 1)
        assertFalse(camDec.shouldScheduleRelease)
        assertNull(camTok)
        assertTrue(coordinator.isTriggerHeld("trig_fire"))

        // Lift Fire pointerId 0 -> schedules release token
        val (relDec1, tok1) = coordinator.onPointerUp("trig_fire", pointerId = 0)
        assertTrue(relDec1.shouldScheduleRelease)
        assertEquals(20L, relDec1.effectiveDelayMs)
        assertFalse(coordinator.isTriggerHeld("trig_fire"))

        // Re-press before token executes -> cancels pending release
        val cancelledOnRepress = coordinator.onPointerDown(
            PointerReleaseCoordinator.PointerSession(
                triggerId = "trig_fire",
                pointerId = 2,
                downAtMs = fakeNow + 10L,
                releaseMode = ReleaseMode.CLICK_AFTER_RELEASE,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                debounceMs = 50L,
                releaseDelayMs = 0L
            )
        )
        assertTrue(cancelledOnRepress)
        assertFalse(coordinator.consumePendingReleaseToken("trig_fire", tok1!!))

        // Lift pointerId 2 -> schedules and consumes token at t=1030
        fakeNow = 1030L
        val (relDec2, tok2) = coordinator.onPointerUp("trig_fire", pointerId = 2)
        assertTrue(relDec2.shouldScheduleRelease)
        assertTrue(coordinator.consumePendingReleaseToken("trig_fire", tok2!!))

        // Rapid second tap within 50ms debounce window (t=1050) -> debounced out
        fakeNow = 1050L
        coordinator.onPointerDown(
            PointerReleaseCoordinator.PointerSession(
                triggerId = "trig_fire",
                pointerId = 3,
                downAtMs = fakeNow,
                releaseMode = ReleaseMode.CLICK_AFTER_RELEASE,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                debounceMs = 50L,
                releaseDelayMs = 0L
            )
        )
        val (debouncedDec, debouncedTok) = coordinator.onPointerUp("trig_fire", pointerId = 3)
        assertFalse(debouncedDec.shouldScheduleRelease)
        assertTrue(debouncedDec.debouncedOut)
        assertNull(debouncedTok)

        // Cancel clears active pointer and any pending release
        fakeNow = 1200L
        coordinator.onPointerDown(
            PointerReleaseCoordinator.PointerSession(
                triggerId = "trig_fire",
                pointerId = 4,
                downAtMs = fakeNow,
                releaseMode = ReleaseMode.CLICK_AFTER_RELEASE,
                touchPolicy = TouchPolicy.PASS_THROUGH,
                debounceMs = 50L,
                releaseDelayMs = 0L
            )
        )
        assertEquals("trig_fire", coordinator.onPointerCancel(pointerId = 4))
        assertFalse(coordinator.isTriggerHeld("trig_fire"))
    }

    @Test
    fun `trigger policy release mode codec and uniqueness checks keep triggers strictly isolated`() {
        val actionA = GestureAction(type = GestureActionType.TAP, x = 760f, y = 820f, durationMs = 35L)
        val jsonA = GestureActionCodec.encode(actionA)
        val decodedA = GestureActionCodec.decode(jsonA)
        assertEquals(actionA, decodedA)

        val trigA = OverlayTriggerEntity(
            id = 1L,
            presetId = 1L,
            triggerUuid = "uuid-alpha-111",
            label = "T1",
            xPos = 100,
            yPos = 200,
            touchPolicy = TouchPolicy.PASS_THROUGH,
            releaseMode = ReleaseMode.CLICK_AFTER_RELEASE,
            releaseActionJson = jsonA,
            dispatchMode = DispatchEnginePreference.SHIZUKU_ONLY
        )
        val trigB = OverlayTriggerEntity(
            id = 2L,
            presetId = 1L,
            triggerUuid = "uuid-beta-222",
            label = "T2",
            xPos = 400,
            yPos = 200,
            touchPolicy = TouchPolicy.BLOCK_TOUCH,
            releaseMode = ReleaseMode.NONE,
            dispatchMode = DispatchEnginePreference.ACCESSIBILITY_ONLY
        )
        assertTrue(TouchModeContract.areTriggerIdsUnique(listOf(trigA, trigB)))
        assertFalse(TouchModeContract.areTriggerIdsUnique(listOf(trigA, trigB.copy(triggerUuid = trigA.triggerUuid))))

        val switchedToBlock = TouchModeContract.applyTouchPolicy(trigA, TouchPolicy.BLOCK_TOUCH)
        assertEquals(TouchPolicy.BLOCK_TOUCH, switchedToBlock.touchPolicy)
        assertFalse(switchedToBlock.allowTapThrough)
        assertEquals(ReleaseMode.CLICK_AFTER_RELEASE, switchedToBlock.releaseMode)
        assertEquals(trigB.touchPolicy, TouchPolicy.BLOCK_TOUCH)

        val inspectJson = PresetJsonSerializer().exportTriggersInspectJson(listOf(trigA, trigB))
        assertTrue(inspectJson.contains("uuid-alpha-111"))
        assertTrue(inspectJson.contains("uuid-beta-222"))
        assertTrue(inspectJson.contains("passThrough"))
        assertTrue(inspectJson.contains("blockTouch"))
        assertTrue(inspectJson.contains("clickAfterRelease"))
    }

    @Test
    fun `multi touch frame tracker merges concurrent pointers without cancelling active holds`() {
        val tracker = MultiTouchFrameTracker()
        assertEquals(0, tracker.activeCount())

        // 1st finger down -> ACTION_DOWN with 1 pointer
        val f1 = tracker.pointerDown(pointerId = 1, x = 200f, y = 400f, eventTime = 1000L)
        assertEquals(MultiTouchFrameTracker.ACTION_DOWN, f1.actionMasked)
        assertEquals(1000L, f1.downTime)
        assertEquals(1, f1.pointers.size)
        assertEquals(1, f1.pointers[0].pointerId)

        // 2nd finger down (lower id 0) -> ACTION_POINTER_DOWN with pointerCount == 2 and shared downTime
        val f2 = tracker.pointerDown(pointerId = 0, x = 800f, y = 300f, eventTime = 1016L)
        assertEquals(MultiTouchFrameTracker.ACTION_POINTER_DOWN, f2.actionMasked)
        assertEquals(1000L, f2.downTime)
        assertEquals(2, f2.pointers.size)
        assertEquals(0, f2.actionIndex) // TreeMap sorts id 0 before id 1
        assertEquals(listOf(0, 1), f2.pointers.map { it.pointerId })

        // Move finger 1 -> ACTION_MOVE preserving BOTH active pointers with updated coords
        val f3 = tracker.pointerMove(pointerId = 1, x = 250f, y = 420f, eventTime = 1032L)!!
        assertEquals(MultiTouchFrameTracker.ACTION_MOVE, f3.actionMasked)
        assertEquals(1000L, f3.downTime)
        assertEquals(2, f3.pointers.size)
        assertEquals(800f, f3.pointers[0].x, 0.01f)
        assertEquals(250f, f3.pointers[1].x, 0.01f)
        assertEquals(420f, f3.pointers[1].y, 0.01f)

        // Lift finger 1 (non-last) -> ACTION_POINTER_UP with pointerCount == 2 (finger 0 stays active!)
        val f4 = tracker.pointerUp(pointerId = 1, x = 250f, y = 420f, eventTime = 1050L)!!
        assertEquals(MultiTouchFrameTracker.ACTION_POINTER_UP, f4.actionMasked)
        assertEquals(1, f4.actionIndex)
        assertEquals(2, f4.pointers.size)
        assertEquals(setOf(0), tracker.activePointerIds())

        // Lift last finger 0 -> ACTION_UP with pointerCount == 1
        val f5 = tracker.pointerUp(pointerId = 0, x = 810f, y = 310f, eventTime = 1080L)!!
        assertEquals(MultiTouchFrameTracker.ACTION_UP, f5.actionMasked)
        assertEquals(1, f5.pointers.size)
        assertEquals(0, tracker.activeCount())

        // releaseAll lifts multiple active pointers in ACTION_POINTER_UP -> ACTION_UP sequence
        tracker.pointerDown(pointerId = 2, x = 10f, y = 20f, eventTime = 2000L)
        tracker.pointerDown(pointerId = 5, x = 30f, y = 40f, eventTime = 2010L)
        val released = tracker.releaseAll(eventTime = 2050L)
        assertEquals(2, released.size)
        assertEquals(MultiTouchFrameTracker.ACTION_POINTER_UP, released[0].actionMasked)
        assertEquals(MultiTouchFrameTracker.ACTION_UP, released[1].actionMasked)
        assertEquals(0, tracker.activeCount())
    }
}
