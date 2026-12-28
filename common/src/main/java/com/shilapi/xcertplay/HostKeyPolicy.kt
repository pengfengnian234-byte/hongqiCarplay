package com.shilapi.xcertplay

/**
 * 宿主窗口按键的判定。
 *
 * 参照实现依据是 `l00（字节码 2736-3840）`（case 0，`l00.java:256-420` 这一段工具输出有失真，以字节码为准）：
 * - 取消或重复的事件：键在 `mz.a` / `mz.b` / `mz.c` 之内就吞掉（`:2913-2930`、`:3786-3828`）。
 * - NEXT / PREVIOUS：没进到 CarPlay 画面（`Z2`）或被取消的按下记下 downTime；抬起时记下的值对不上
 *   同一次按下就吞掉不发（`:2801-2877`）。
 * - 电话键（`mz.b`）：只在抬起且未被取消时发；按下只吞（`:2947-3162`）。
 * - Siri 键（219 / 231）：只在抬起时发一次，`i4.java:109-114` 里连发 siriAction=2 与 3（`:3525-3552`）。
 * - 确认键（23 / 66）：只在抬起时连发 `U(true)`、`U(false)`（`:3578-3620`）。
 * - 媒体键集合 `mz.a` 是 126 / 127 / 85 / 87 / 88，没有 `KEYCODE_MEDIA_STOP`。
 *
 * 这里只放纯函数，[CarPlayHostActivity] 负责接线。
 */
internal object HostKeyPolicy {
    /** 参照实现 mz.a。 */
    const val MEDIA_PLAY = 126
    const val MEDIA_PAUSE = 127
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_NEXT = 87
    const val MEDIA_PREVIOUS = 88

    /** 参照实现 mz.b。 */
    const val CALL = 5
    const val ENDCALL = 6
    const val HEADSETHOOK = 79

    /** 参照实现 mz.c 里的确认键。 */
    const val DPAD_CENTER = 23
    const val ENTER = 66

    private const val KEYCODE_BACK = 4
    private const val KEYCODE_HOME = 3
    private const val DPAD_UP = 19
    private const val DPAD_DOWN = 20
    private const val DPAD_LEFT = 21
    private const val DPAD_RIGHT = 22
    private const val ASSIST = 219
    private const val VOICE_ASSIST = 231

    const val PHONE_LONG_PRESS_MS = 600L

    /** 振铃（iAP2 通话状态 2）。 */
    const val CALL_RINGING = 2
    const val TELEPHONY_ANSWER = 1
    const val TELEPHONY_HANG_UP = 3

    val MEDIA_KEYS: Set<Int> = setOf(MEDIA_PLAY, MEDIA_PAUSE, MEDIA_PLAY_PAUSE, MEDIA_NEXT, MEDIA_PREVIOUS)
    val PHONE_KEYS: Set<Int> = setOf(CALL, ENDCALL, HEADSETHOOK)
    val SIRI_KEYS: Set<Int> = setOf(ASSIST, VOICE_ASSIST)
    val SELECT_KEYS: Set<Int> = setOf(DPAD_CENTER, ENTER)

    /**
     * 宿主会处理的全部键。被取消的事件落在其中就吞掉，否则交回系统。
     * 四向键比参照实现的 `mz.c` 多一个 DPAD_DOWN：v2 四向都转发旋钮，取消的事件口径保持一致。
     */
    val HANDLED_KEYS: Set<Int> =
        MEDIA_KEYS + PHONE_KEYS + SIRI_KEYS + SELECT_KEYS +
            setOf(KEYCODE_BACK, KEYCODE_HOME, DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT)

    fun isTrackKey(keyCode: Int): Boolean = keyCode == MEDIA_NEXT || keyCode == MEDIA_PREVIOUS

    /**
     * 按下时要不要记下 downTime：画面未就绪，或事件已被取消（参照实现 `l00，字节码 2806-2833`）。
     * 就绪后的正常按下会清掉旧记录，抬起时查不到记录就照常发送。
     */
    fun rememberTrackDown(ready: Boolean, canceled: Boolean): Boolean = !ready || canceled

    /**
     * 抬起时是否吞掉：记下过一次按下，却对不上同一次按下（参照实现 `l00，字节码 2846-2877`）。
     * 没有记录时返回 false，照常走媒体键。
     */
    fun isOrphanTrackUp(rememberedDownTime: Long?, eventDownTime: Long): Boolean {
        val remembered = rememberedDownTime ?: return false
        return remembered <= 0L || eventDownTime <= 0L || remembered != eventDownTime
    }

    /**
     * 电话键抬起时要发的通话状态报文序号，null 表示只吞不发（参照实现 `l00，字节码 2995-3095`）。
     *
     * @param callState 0 表示空闲；[CALL_RINGING] 表示振铃；1 / 3 / 4 / 5 表示去电、通话中或保持
     * @param holdMs 按住时长（eventTime - downTime）
     */
    fun phoneAction(keyCode: Int, up: Boolean, canceled: Boolean, callState: Int, holdMs: Long): Int? {
        if (!up || canceled) return null
        if (keyCode == ENDCALL) return TELEPHONY_HANG_UP
        if (keyCode != CALL && keyCode != HEADSETHOOK) return null
        return when (callState) {
            CALL_RINGING -> if (holdMs >= PHONE_LONG_PRESS_MS) TELEPHONY_HANG_UP else TELEPHONY_ANSWER
            1, 3, 4, 5 -> TELEPHONY_HANG_UP
            else -> TELEPHONY_ANSWER
        }
    }

    /** Siri 键抬起时连发的 siriAction；按下返回 null（只吞不发）。 */
    fun siriSequence(up: Boolean): IntArray? = if (up) intArrayOf(2, 3) else null

    /** 确认键抬起时连发的按下 / 抬起；按下返回 null（只吞不发）。 */
    fun selectSequence(up: Boolean): BooleanArray? = if (up) booleanArrayOf(true, false) else null
}
