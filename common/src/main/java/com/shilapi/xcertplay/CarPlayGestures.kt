package com.shilapi.xcertplay

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Unified host touch & gesture state machine ported cleanly from CarUp v1 (`CarPlayGestures`):
 * - `HOLD_BACK`: briefly holds top-zone single-finger presses (100 ms) so 2-finger top swipes don't leak taps.
 * - `EDGE_HOLD`: holds top-edge presses (24 dp) and opens settings if held 1500 ms without dragging.
 * - `TWO_TOP`: 2-finger downward swipe from top zone (`topZonePx = height / 6`) opens settings, or flushes on pinch/side move.
 * - `THREE`: 3-finger downward centroid swipe opens settings cleanly without brittle per-finger thresholds or timeout drops.
 */
class CarPlayGestures(
    var metrics: Metrics,
) {
    data class Metrics(
        val topZonePx: Float,
        val edgePx: Float,
        val swipePx: Float,
        val threeFingerSwipePx: Float,
        val pinchPx: Float,
        val slopPx: Float,
    )

    data class Finger(
        val id: Int,
        val x: Float,
        val y: Float,
    )

    enum class Phase {
        DOWN,
        MOVE,
        POINTER_DOWN,
        POINTER_UP,
        UP,
        CANCEL,
    }

    enum class State {
        IDLE,
        HOLD_BACK,
        EDGE_HOLD,
        TWO_TOP,
        PASS,
        THREE,
        SWALLOW,
    }

    enum class Action {
        FORWARD,
        HOLD,
        FLUSH_AND_FORWARD,
        FLUSH,
        DROP,
        RELEASE_CARPLAY,
        OPEN_MENU,
    }

    data class Decision(
        val action: Action,
        val why: String? = null,
    )

    var state: State = State.IDLE
        private set
    var deadline: Long = 0L
        private set

    private var edgeStart: Finger? = null
    private var startSpread: Float = 0f
    private var startX: Float = 0f
    private var startY: Float = 0f
    private var starts: Map<Int, Finger> = emptyMap()
    private var threeTracking: Boolean = false

    fun reset() {
        state = State.IDLE
        deadline = 0L
        edgeStart = null
        startSpread = 0f
        startX = 0f
        startY = 0f
        starts = emptyMap()
        threeTracking = false
    }

    fun nextDeadlineMs(): Long? =
        if (state == State.HOLD_BACK || state == State.EDGE_HOLD) deadline else null

    fun onTimer(nowMs: Long): Decision? {
        if (nowMs < deadline) return null
        return when (state) {
            State.EDGE_HOLD -> {
                state = State.SWALLOW
                Decision(Action.OPEN_MENU, "top-edge hold")
            }
            State.HOLD_BACK -> {
                state = State.PASS
                Decision(Action.FLUSH, "no second finger within 100 ms")
            }
            else -> null
        }
    }

    fun decide(phase: Phase, fingers: List<Finger>, eventTimeMs: Long): Decision {
        if (phase == Phase.DOWN) {
            val first = fingers.firstOrNull() ?: return Decision(Action.DROP, null)
            threeTracking = false
            starts = emptyMap()
            return when {
                first.y <= metrics.edgePx -> {
                    state = State.EDGE_HOLD
                    edgeStart = first
                    deadline = eventTimeMs + EDGE_HOLD_MS
                    Decision(Action.HOLD, "top edge")
                }
                first.y <= metrics.topZonePx -> {
                    state = State.HOLD_BACK
                    edgeStart = first
                    deadline = eventTimeMs + TOP_ZONE_HOLD_MS
                    Decision(Action.HOLD, "top zone")
                }
                else -> {
                    state = State.PASS
                    edgeStart = null
                    Decision(Action.FORWARD, null)
                }
            }
        }

        if (phase == Phase.POINTER_DOWN && fingers.size >= 3 && state != State.THREE && state != State.SWALLOW) {
            state = State.THREE
            threeTracking = (fingers.size == 3)
            startX = meanX(fingers)
            startY = meanY(fingers)
            return Decision(Action.RELEASE_CARPLAY, "three fingers")
        }

        var upgradeForwardToFlush = false
        if (state == State.HOLD_BACK && eventTimeMs >= deadline) {
            state = State.PASS
            upgradeForwardToFlush = true
        }

        val isEnd = phase == Phase.UP || phase == Phase.CANCEL
        val decision = when (state) {
            State.IDLE -> Decision(Action.DROP, null)
            State.PASS -> {
                if (isEnd) state = State.IDLE
                Decision(Action.FORWARD, null)
            }
            State.SWALLOW -> {
                if (isEnd) state = State.IDLE
                Decision(Action.DROP, null)
            }
            State.THREE -> decideThree(phase, fingers)
            State.HOLD_BACK, State.EDGE_HOLD -> decideTopHold(phase, fingers)
            State.TWO_TOP -> decideTwoTop(phase, fingers)
        }

        if (upgradeForwardToFlush && decision.action == Action.FORWARD) {
            return Decision(Action.FLUSH_AND_FORWARD, "held press was due")
        }
        return decision
    }

    private fun decideTopHold(phase: Phase, fingers: List<Finger>): Decision {
        return when (phase) {
            Phase.UP -> {
                state = State.IDLE
                Decision(Action.FLUSH_AND_FORWARD, "tap")
            }
            Phase.CANCEL -> {
                state = State.IDLE
                Decision(Action.DROP, null)
            }
            Phase.POINTER_DOWN -> {
                if (fingers.size == 2 && fingers.all { it.y <= metrics.topZonePx }) {
                    state = State.TWO_TOP
                    starts = fingers.associateBy { it.id }
                    startSpread = spread(fingers)
                    startX = meanX(fingers)
                    startY = meanY(fingers)
                    Decision(Action.HOLD, "two fingers at the top")
                } else {
                    state = State.PASS
                    Decision(Action.FLUSH_AND_FORWARD, "second finger outside the top zone")
                }
            }
            Phase.MOVE -> {
                val anchor = edgeStart
                val movedPastSlop = anchor != null &&
                    fingers.firstOrNull { it.id == anchor.id }?.let { cur ->
                        abs(cur.x - anchor.x) > metrics.slopPx || abs(cur.y - anchor.y) > metrics.slopPx
                    } == true
                if (state == State.EDGE_HOLD && movedPastSlop) {
                    state = State.PASS
                    Decision(Action.FLUSH_AND_FORWARD, "edge drag")
                } else {
                    Decision(Action.HOLD, null)
                }
            }
            Phase.POINTER_UP, Phase.DOWN -> Decision(Action.HOLD, null)
        }
    }

    private fun decideTwoTop(phase: Phase, fingers: List<Finger>): Decision {
        return when (phase) {
            Phase.MOVE -> {
                val dys = fingers.mapNotNull { cur -> starts[cur.id]?.let { cur.y - it.y } }
                val allMovedDown = dys.size == 2 && dys.all { it >= metrics.swipePx * FINGER_MIN_PROGRESS_RATIO }
                val dx = abs(meanX(fingers) - startX)
                val dy = meanY(fingers) - startY
                when {
                    allMovedDown && dy >= metrics.swipePx && dy >= dx * DIRECTION_RATIO -> {
                        state = State.SWALLOW
                        Decision(Action.OPEN_MENU, "two fingers swiped down from the top")
                    }
                    !allMovedDown && abs(spread(fingers) - startSpread) > metrics.pinchPx -> {
                        state = State.PASS
                        Decision(Action.FLUSH_AND_FORWARD, "pinch at the top")
                    }
                    hypot(dx.toDouble(), dy.toDouble()) >= metrics.swipePx && dy < dx * DIRECTION_RATIO -> {
                        state = State.PASS
                        Decision(Action.FLUSH_AND_FORWARD, "two fingers moved another way")
                    }
                    else -> Decision(Action.HOLD, null)
                }
            }
            Phase.UP, Phase.CANCEL -> {
                state = State.IDLE
                Decision(Action.FLUSH_AND_FORWARD, "two-finger tap")
            }
            Phase.POINTER_DOWN, Phase.POINTER_UP -> {
                state = State.PASS
                Decision(Action.FLUSH_AND_FORWARD, "two-finger tap")
            }
            Phase.DOWN -> Decision(Action.HOLD, null)
        }
    }

    private fun decideThree(phase: Phase, fingers: List<Finger>): Decision {
        if (phase == Phase.UP || phase == Phase.CANCEL) {
            state = State.IDLE
            threeTracking = false
            return Decision(Action.DROP, null)
        }
        if (threeTracking && fingers.size == 3 && (phase == Phase.MOVE || phase == Phase.POINTER_UP)) {
            val dx = abs(meanX(fingers) - startX)
            val dy = meanY(fingers) - startY
            if (dy >= metrics.threeFingerSwipePx && dy >= dx * DIRECTION_RATIO) {
                state = State.SWALLOW
                threeTracking = false
                return Decision(Action.OPEN_MENU, "three-finger swipe")
            }
        }
        if (phase == Phase.POINTER_UP || fingers.size != 3) {
            threeTracking = false
        }
        return Decision(Action.DROP, null)
    }

    private fun meanX(fingers: List<Finger>): Float {
        if (fingers.isEmpty()) return 0f
        var sum = 0f
        for (f in fingers) sum += f.x
        return sum / fingers.size
    }

    private fun meanY(fingers: List<Finger>): Float {
        if (fingers.isEmpty()) return 0f
        var sum = 0f
        for (f in fingers) sum += f.y
        return sum / fingers.size
    }

    companion object {
        const val DIRECTION_RATIO = 1.15f
        private const val FINGER_MIN_PROGRESS_RATIO = 0.6f
        private const val EDGE_HOLD_MS = 1500L
        private const val TOP_ZONE_HOLD_MS = 100L

        fun spread(fingers: List<Finger>): Float {
            if (fingers.size < 2) return 0f
            return hypot(
                (fingers[0].x - fingers[1].x).toDouble(),
                (fingers[0].y - fingers[1].y).toDouble(),
            ).toFloat()
        }
    }
}

/** 左侧顶部 1/8×1/4 区域单指边缘下滑打开设置的起点判定。 */
internal fun shouldCaptureLeftEdgeSettingsGesture(
    moreGesturesEnabled: Boolean,
    x: Float,
    y: Float,
    width: Int,
    height: Int,
): Boolean {
    if (!moreGesturesEnabled || width <= 0 || height <= 0) return false
    return x in 0f..(width / 8f) && y in 0f..(height / 4f)
}

/** 仅当单指沿左侧边缘从顶部滑到底部 3/4 以下抬手才打开设置；轻点（如左侧温控快捷键）回放给 CarPlay。 */
internal fun shouldOpenMenuOnLeftEdgeUp(
    eligible: Boolean,
    x: Float,
    y: Float,
    width: Int,
    height: Int,
): Boolean {
    if (!eligible || width <= 0 || height <= 0) return false
    return x in 0f..(width / 8f) && y in (height * 3f / 4f)..height.toFloat()
}
