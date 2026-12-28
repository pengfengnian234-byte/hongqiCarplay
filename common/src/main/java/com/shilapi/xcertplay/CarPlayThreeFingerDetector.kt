package com.shilapi.xcertplay

import android.view.MotionEvent
import kotlin.math.abs

/**
 * Activity-level three-finger gesture recognizer ported with CarUp v1 (`CarPlayGestures`)
 * centroid semantics:
 * - Runs in [CarPlayHostActivity.dispatchTouchEvent] above Compose overlays & video surfaces.
 * - Arms on 3+ fingers via `ACTION_POINTER_DOWN` OR batched `ACTION_MOVE`.
 * - Uses forgiving pure 3-finger centroid delta.
 * - Reference implementation CarPlayHostActivity.dispatchTouchEvent:2382-2492: the 3-finger tracker is cancelled
 *   when a MOVE/POINTER_UP arrives >= 1501ms after the POINTER_DOWN that reached 3 fingers.
 * - Recovers cleanly if a 4th edge/palm contact briefly lands and lifts back to 3 fingers.
 */
class CarPlayThreeFingerDetector(
    private val swipeDistancePx: Float,
    private val onCancelChildTouches: () -> Unit,
    private val onSwipeDown: () -> Unit,
    private val onSwipeUp: () -> Unit,
) {
    enum class DispatchResult {
        PASSTHROUGH,
        CANCEL_CHILDREN_AND_CONSUME,
        CONSUMED,
    }

    data class Pointer(
        val id: Int,
        val x: Float,
        val y: Float,
    )

    private var active = false
    private var tracking = false
    private var triggered = false
    private var startCentroidX = 0f
    private var startCentroidY = 0f
    /** Event time (ms) of the POINTER_DOWN/MOVE that armed the tracker; -1 = unknown (no timeout check). */
    private var armedAtMs = -1L

    fun reset() {
        active = false
        tracking = false
        triggered = false
        startCentroidX = 0f
        startCentroidY = 0f
        armedAtMs = -1L
    }

    fun onDispatchTouchEvent(event: MotionEvent): DispatchResult {
        val count = event.pointerCount
        val pointers = ArrayList<Pointer>(count)
        for (i in 0 until count) {
            pointers.add(Pointer(event.getPointerId(i), event.getX(i), event.getY(i)))
        }
        return onTouch(event.actionMasked, pointers, event.actionIndex, event.eventTime)
    }

    /**
     * @param eventTimeMs MotionEvent event time in ms, or -1 when unavailable. When the tracker has been
     * armed with a known time, a MOVE/POINTER_UP at >= 1501ms after arming cancels tracking
     * (reference implementation xd1.h + `eventTime >= 1501 -> xd1.g = false`).
     */
    fun onTouch(
        actionMasked: Int,
        pointers: List<Pointer>,
        actionIndex: Int = 0,
        eventTimeMs: Long = -1L,
    ): DispatchResult {
        if (actionMasked == MotionEvent.ACTION_DOWN) {
            reset()
            return DispatchResult.PASSTHROUGH
        }

        val shouldArmFromPointerDown =
            actionMasked == MotionEvent.ACTION_POINTER_DOWN && pointers.size >= 3
        val shouldArmFromBatchedMove =
            !active && actionMasked == MotionEvent.ACTION_MOVE && pointers.size >= 3

        if (shouldArmFromPointerDown || shouldArmFromBatchedMove) {
            if (!active) {
                active = true
                triggered = false
                tracking = (pointers.size == 3)
                if (tracking) {
                    armCentroid(pointers)
                    armedAtMs = eventTimeMs
                }
                onCancelChildTouches()
                return DispatchResult.CANCEL_CHILDREN_AND_CONSUME
            } else {
                tracking = false
                return DispatchResult.CONSUMED
            }
        }

        if (!active) {
            return DispatchResult.PASSTHROUGH
        }

        // Reference implementation: while exactly 3 pointers are down, elapsed = eventTime - armedAt; elapsed >= 1501 cancels.
        if (tracking && armedAtMs >= 0L && eventTimeMs >= 0L &&
            (actionMasked == MotionEvent.ACTION_MOVE || actionMasked == MotionEvent.ACTION_POINTER_UP) &&
            pointers.size == 3 && eventTimeMs - armedAtMs >= THREE_FINGER_TIMEOUT_MS + 1L
        ) {
            tracking = false
        }

        if (!triggered && tracking &&
            (actionMasked == MotionEvent.ACTION_MOVE || actionMasked == MotionEvent.ACTION_POINTER_UP) &&
            pointers.size == 3
        ) {
            evaluateThreeFingerSwipe(pointers)
        }

        when (actionMasked) {
            MotionEvent.ACTION_POINTER_UP -> {
                val remaining = if (actionIndex in pointers.indices) {
                    pointers.filterIndexed { idx, _ -> idx != actionIndex }
                } else {
                    pointers
                }
                if (!triggered && remaining.size == 3) {
                    tracking = true
                    armCentroid(remaining)
                    armedAtMs = eventTimeMs
                } else {
                    tracking = false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!triggered && !tracking && pointers.size == 3) {
                    tracking = true
                    armCentroid(pointers)
                    armedAtMs = eventTimeMs
                } else if (pointers.size != 3) {
                    tracking = false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> reset()
        }

        return DispatchResult.CONSUMED
    }

    private fun armCentroid(pointers: List<Pointer>) {
        if (pointers.isEmpty()) return
        var sumX = 0f
        var sumY = 0f
        for (p in pointers) {
            sumX += p.x
            sumY += p.y
        }
        startCentroidX = sumX / pointers.size
        startCentroidY = sumY / pointers.size
    }

    private fun evaluateThreeFingerSwipe(pointers: List<Pointer>) {
        if (pointers.size != 3) {
            tracking = false
            return
        }
        var sumCurX = 0f
        var sumCurY = 0f
        for (p in pointers) {
            sumCurX += p.x
            sumCurY += p.y
        }
        val dx = (sumCurX / pointers.size) - startCentroidX
        val dy = (sumCurY / pointers.size) - startCentroidY

        if (dy >= swipeDistancePx && dy >= abs(dx) * DIRECTION_RATIO) {
            triggered = true
            tracking = false
            onSwipeDown()
        } else if (-dy >= swipeDistancePx && -dy >= abs(dx) * DIRECTION_RATIO) {
            triggered = true
            tracking = false
            onSwipeUp()
        }
    }

    companion object {
        private const val DIRECTION_RATIO = 1.15f
        /** Reference implementation xd1.h: three-finger tracking is dropped once eventTime - armedAt >= 1501ms. */
        const val THREE_FINGER_TIMEOUT_MS = 1_500L
    }
}
