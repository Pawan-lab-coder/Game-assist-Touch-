package com.example.engine

import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import kotlin.math.hypot

// [BLOCK: TOUCH_SIMULATION_EDITOR]
data class RawTouchSample(
    val x: Float,
    val y: Float,
    val timestampMs: Long
)

/**
 * Pure JVM-testable processor for live gesture recordings:
 * 1. Filters micro-jitter (< 2px within < 4ms) while preserving corners & pauses.
 * 2. Detects stationary dwell/hold segments and emits explicit TAP/HOLD steps.
 * 3. Simplifies jagged finger paths via Ramer-Douglas-Peucker (RDP).
 * 4. Fits smooth cubic Bezier control points matching real recorded finger arcs.
 */
object GesturePathProcessor {

    const val DEFAULT_MIN_DIST_PX = 2.0f
    const val DEFAULT_MIN_TIME_MS = 4L
    const val DEFAULT_TAP_RADIUS_PX = 18.0f
    const val DEFAULT_DWELL_RADIUS_PX = 11.0f
    const val DEFAULT_DWELL_TIME_MS = 220L
    const val DEFAULT_RDP_EPSILON_PX = 4.5f

    /**
     * Drops high-frequency micro-jitter samples while always keeping start, end,
     * corners, and time pauses.
     */
    fun filterNoise(
        rawSamples: List<RawTouchSample>,
        minDistancePx: Float = DEFAULT_MIN_DIST_PX,
        minTimeDeltaMs: Long = DEFAULT_MIN_TIME_MS
    ): List<RawTouchSample> {
        if (rawSamples.size <= 2) return rawSamples
        val result = ArrayList<RawTouchSample>(rawSamples.size)
        result.add(rawSamples.first())
        for (i in 1 until rawSamples.lastIndex) {
            val prev = result.last()
            val cur = rawSamples[i]
            val dist = hypot(cur.x - prev.x, cur.y - prev.y)
            val dt = cur.timestampMs - prev.timestampMs
            if (dist >= minDistancePx || dt >= minTimeDeltaMs) {
                result.add(cur)
            }
        }
        val last = rawSamples.last()
        if (result.last() !== last) {
            result.add(last)
        }
        return result
    }

    /**
     * Ramer–Douglas–Peucker polyline simplification preserving corners and true arc shape.
     */
    fun simplifyRdp(
        points: List<RawTouchSample>,
        epsilonPx: Float = DEFAULT_RDP_EPSILON_PX
    ): List<RawTouchSample> {
        if (points.size <= 2) return points
        var maxDist = -1f
        var maxIdx = 0
        val start = points.first()
        val end = points.last()

        for (i in 1 until points.lastIndex) {
            val d = perpendicularDistance(points[i], start, end)
            if (d > maxDist) {
                maxDist = d
                maxIdx = i
            }
        }

        return if (maxDist > epsilonPx) {
            val left = simplifyRdp(points.subList(0, maxIdx + 1), epsilonPx)
            val right = simplifyRdp(points.subList(maxIdx, points.size), epsilonPx)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    /**
     * Converts a single raw stroke (from ACTION_DOWN to ACTION_UP) into 1 or more clean
     * GestureStepEntity items:
     * - Short tap (< 18px) -> TAP (with `holdUntilRelease = true` if held >= dwell threshold)
     * - Dwell pause inside a stroke -> explicit TAP hold step
     * - Movement arc -> simplified BEZIER_SWIPE (or LINEAR_SWIPE if straight)
     */
    fun processStroke(
        rawSamples: List<RawTouchSample>,
        simulationId: Long,
        baseOrder: Int,
        dwellRadiusPx: Float = DEFAULT_DWELL_RADIUS_PX,
        dwellTimeMs: Long = DEFAULT_DWELL_TIME_MS,
        rdpEpsilonPx: Float = DEFAULT_RDP_EPSILON_PX
    ): List<GestureStepEntity> {
        if (rawSamples.isEmpty()) return emptyList()
        val filtered = filterNoise(rawSamples)
        val first = filtered.first()
        val last = filtered.last()
        val totalDuration = (last.timestampMs - first.timestampMs).coerceAtLeast(25L)

        // Check total displacement from start point to classify pure tap vs pure hold vs swipe
        val maxDispFromStart = filtered.maxOf { hypot(it.x - first.x, it.y - first.y) }
        if (maxDispFromStart < DEFAULT_TAP_RADIUS_PX) {
            val isHold = totalDuration >= dwellTimeMs
            return listOf(
                GestureStepEntity(
                    simulationId = simulationId,
                    stepOrder = baseOrder,
                    stepType = GestureStepType.TAP,
                    startX = first.x,
                    startY = first.y,
                    endX = first.x,
                    endY = first.y,
                    durationMs = totalDuration.coerceAtMost(2000L),
                    postDelayMs = 50L,
                    holdUntilRelease = isHold
                )
            )
        }

        // Segment out stationary dwell pauses inside the stroke
        val segments = splitByDwellSegments(filtered, dwellRadiusPx, dwellTimeMs)
        val steps = ArrayList<GestureStepEntity>(segments.size)
        var order = baseOrder

        segments.forEach { seg ->
            val segStart = seg.samples.first()
            val segEnd = seg.samples.last()
            val segDur = (segEnd.timestampMs - segStart.timestampMs).coerceAtLeast(25L)

            if (seg.isDwell) {
                steps.add(
                    GestureStepEntity(
                        simulationId = simulationId,
                        stepOrder = order++,
                        stepType = GestureStepType.TAP,
                        startX = segStart.x,
                        startY = segStart.y,
                        endX = segStart.x,
                        endY = segStart.y,
                        durationMs = segDur.coerceAtMost(5000L),
                        postDelayMs = 16L,
                        holdUntilRelease = true
                    )
                )
            } else {
                val simplified = simplifyRdp(seg.samples, rdpEpsilonPx)
                val maxDev = if (simplified.size > 2) {
                    simplified.maxOf { perpendicularDistance(it, segStart, segEnd) }
                } else {
                    0f
                }

                if (maxDev < 10f) {
                    steps.add(
                        GestureStepEntity(
                            simulationId = simulationId,
                            stepOrder = order++,
                            stepType = GestureStepType.LINEAR_SWIPE,
                            startX = segStart.x,
                            startY = segStart.y,
                            endX = segEnd.x,
                            endY = segEnd.y,
                            durationMs = segDur,
                            postDelayMs = 16L
                        )
                    )
                } else {
                    val (c1x, c1y, c2x, c2y) = fitCubicBezierControls(simplified)
                    steps.add(
                        GestureStepEntity(
                            simulationId = simulationId,
                            stepOrder = order++,
                            stepType = GestureStepType.BEZIER_SWIPE,
                            startX = segStart.x,
                            startY = segStart.y,
                            endX = segEnd.x,
                            endY = segEnd.y,
                            controlX1 = c1x,
                            controlY1 = c1y,
                            controlX2 = c2x,
                            controlY2 = c2y,
                            durationMs = segDur,
                            postDelayMs = 16L
                        )
                    )
                }
            }
        }

        if (steps.isNotEmpty()) {
            val lastIdx = steps.lastIndex
            steps[lastIdx] = steps[lastIdx].copy(postDelayMs = 50L)
        }
        return steps
    }

    private data class StrokeSegment(
        val samples: List<RawTouchSample>,
        val isDwell: Boolean
    )

    private fun splitByDwellSegments(
        samples: List<RawTouchSample>,
        dwellRadiusPx: Float,
        dwellTimeMs: Long
    ): List<StrokeSegment> {
        if (samples.size < 3) return listOf(StrokeSegment(samples, isDwell = false))
        val segments = mutableListOf<StrokeSegment>()
        var anchorIdx = 0
        var moveStartIdx = 0
        var i = 1

        while (i < samples.size) {
            val dist = hypot(samples[i].x - samples[anchorIdx].x, samples[i].y - samples[anchorIdx].y)
            if (dist <= dwellRadiusPx) {
                i++
                continue
            }
            val dwellDur = samples[i - 1].timestampMs - samples[anchorIdx].timestampMs
            if (dwellDur >= dwellTimeMs && i - anchorIdx >= 2) {
                if (anchorIdx > moveStartIdx) {
                    segments.add(StrokeSegment(samples.subList(moveStartIdx, anchorIdx + 1), isDwell = false))
                }
                segments.add(StrokeSegment(samples.subList(anchorIdx, i), isDwell = true))
                moveStartIdx = i - 1
            }
            anchorIdx = i
            i++
        }

        val tailDwellDur = samples.last().timestampMs - samples[anchorIdx].timestampMs
        if (tailDwellDur >= dwellTimeMs && samples.lastIndex - anchorIdx >= 1) {
            if (anchorIdx > moveStartIdx) {
                segments.add(StrokeSegment(samples.subList(moveStartIdx, anchorIdx + 1), isDwell = false))
            }
            segments.add(StrokeSegment(samples.subList(anchorIdx, samples.size), isDwell = true))
        } else if (moveStartIdx < samples.lastIndex) {
            segments.add(StrokeSegment(samples.subList(moveStartIdx, samples.size), isDwell = false))
        }

        return if (segments.isEmpty()) listOf(StrokeSegment(samples, isDwell = false)) else segments
    }

    /**
     * Fits cubic Bezier control points (C1, C2) through the interior simplified arc samples
     * using weighted chord-length interpolation so curves track real finger trajectories.
     */
    private fun fitCubicBezierControls(simplified: List<RawTouchSample>): List<Float> {
        val p0 = simplified.first()
        val p3 = simplified.last()
        if (simplified.size < 3) {
            return listOf(
                p0.x + (p3.x - p0.x) * 0.33f,
                p0.y + (p3.y - p0.y) * 0.33f,
                p0.x + (p3.x - p0.x) * 0.66f,
                p0.y + (p3.y - p0.y) * 0.66f
            )
        }
        val m1 = simplified[(simplified.size * 0.33f).toInt().coerceIn(1, simplified.lastIndex - 1)]
        val m2 = simplified[(simplified.size * 0.66f).toInt().coerceIn(1, simplified.lastIndex - 1)]

        // Amplify slight curve pull toward interior samples for faithful quadratic/cubic matching
        val base1x = p0.x + (p3.x - p0.x) * 0.33f
        val base1y = p0.y + (p3.y - p0.y) * 0.33f
        val base2x = p0.x + (p3.x - p0.x) * 0.66f
        val base2y = p0.y + (p3.y - p0.y) * 0.66f

        val c1x = base1x + (m1.x - base1x) * 1.45f
        val c1y = base1y + (m1.y - base1y) * 1.45f
        val c2x = base2x + (m2.x - base2x) * 1.45f
        val c2y = base2y + (m2.y - base2y) * 1.45f
        return listOf(c1x, c1y, c2x, c2y)
    }

    private fun perpendicularDistance(
        pt: RawTouchSample,
        lineStart: RawTouchSample,
        lineEnd: RawTouchSample
    ): Float {
        val dx = lineEnd.x - lineStart.x
        val dy = lineEnd.y - lineStart.y
        val len = hypot(dx, dy)
        if (len < 0.001f) return hypot(pt.x - lineStart.x, pt.y - lineStart.y)
        val cross = kotlin.math.abs(dy * pt.x - dx * pt.y + lineEnd.x * lineStart.y - lineEnd.y * lineStart.x)
        return cross / len
    }
}
