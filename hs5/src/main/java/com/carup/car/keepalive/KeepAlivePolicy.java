package com.carup.car.keepalive;

/**
 * 保活服务里不依赖 Android 的几个小状态机与判定，抽出来供 JVM 单测。
 * 参照实现依据：
 * <ul>
 *   <li>v10.java:58-67、CarPlayKeepAliveService.java:189-216 —— 灭屏即置 r4，c() 见 r4 就不拉起宿主（{@link ScreenOffGate}）；</li>
 *   <li>t10.java:66-113、u6.java:704-716 —— 唤醒探测的计数、节奏与停止条件（{@link WakeProbe}）；</li>
 *   <li>t10.java:28-65 —— 传输切换轮询只在需要拉起 / 切换（z2）时 3 秒后重排（transportAction / nextTransportPollDelayMs）；</li>
 *   <li>ay.java:82-110、zx.java:48-58 —— USB 拔出 2500 毫秒去抖后才重新起跑传输切换轮询（{@link #USB_DETACH_DEBOUNCE_MS}）；</li>
 *   <li>t10（字节码 271-376）、CarPlayKeepAliveService.java:189-228 —— 有会话时宿主已不在、传输方式与 USB 不符
 *       才把宿主带到前台；带到前台前的确认锁与去重（sessionAction 三参 / launchGate / launchBlockedLogLine）。</li>
 * </ul>
 * 包内可见，供 JVM 单测。
 */
final class KeepAlivePolicy {
    private KeepAlivePolicy() {
    }

    /** USB 拔出后等多久再评估传输切换（参照实现 ay.java:82-110）。 */
    static final long USB_DETACH_DEBOUNCE_MS = 2_500L;
    /** 传输切换轮询重排间隔（t10.java:63 的 postDelayed(this, 3000)）。 */
    static final long TRANSPORT_POLL_MS = 3_000L;
    /** 唤醒探测：快窗口 2 秒一次、40 次，之后 15 秒一次（t10.java:108）。 */
    static final long PROBE_FAST_MS = 2_000L;
    static final long PROBE_SLOW_MS = 15_000L;
    static final int PROBE_FAST_ROUNDS = 40;

    /** 传输切换轮询这一轮的动作。 */
    /** 评估过了、不需要做什么：轮询停下，等 USB 插拔、亮屏、来电重新起跑。 */
    static final int TRANSPORT_NONE = 0;
    /** 没有会话，要把宿主拉起来。 */
    static final int TRANSPORT_LAUNCH = 1;
    /** 有会话，传输方式与 USB 状态不符，需要切换。 */
    static final int TRANSPORT_SWITCH = 2;
    /** 这轮没评估（用户取消 / 退出后、连接进行中）：3 秒后再看。v2 自有，参照实现没有这两个门控。 */
    static final int TRANSPORT_RETRY = 3;

    /** 轮询重排用的最小调度接口（服务里包一层 Handler），JVM 单测给假实现。 */
    interface Scheduler {
        void remove(Runnable task);

        void post(Runnable task);

        void postDelayed(Runnable task, long delayMs);
    }

    /**
     * 灭屏闸门，对应参照实现 r4 里「屏幕灭着」的那一半。
     * v10.java:58-67：收到 SCREEN_OFF，宿主没在前台就立即置位；只有亮屏（v10.java:74）才清。
     * 改前灭屏宽限期内保活服务还会自动拉起宿主（参照实现在灭屏瞬间就抑制）。
     */
    static final class ScreenOffGate {
        private boolean closed;

        /**
         * 屏幕广播到了。
         *
         * @param screenOn     true = ACTION_SCREEN_ON，false = ACTION_SCREEN_OFF
         * @param hostVisible  宿主当前是否在前台（灭屏时在前台就不关闸，等宿主自己的灭屏宽限）
         * @return 闸门现在是否关着
         */
        synchronized boolean onScreen(boolean screenOn, boolean hostVisible) {
            if (screenOn) {
                closed = false;
            } else if (!hostVisible) {
                closed = true;
            }
            return closed;
        }

        /** 保活服务自己的拉起入口（参照实现 c()）：闸门关着就不拉。 */
        synchronized boolean closed() {
            return closed;
        }
    }

    /**
     * 唤醒探测的状态，对应参照实现 i0（计数）、g0（已满足）、k0（上一次的状态串）。
     * t10.java:101-111：计数只在没满足时加一，第 40 次记一条「快窗口结束」，间隔 i0 &lt; 40 ? 2000 : 15000。
     */
    static final class WakeProbe {
        private int attempts;
        private boolean satisfied;
        private boolean fastWindowElapsed;
        private String lastStatus;

        /** 拉起后 3 秒确认（参照实现 u6.case22：p4 宿主在前台 → g0 = true）。 */
        synchronized void confirm(boolean hostInForeground) {
            satisfied = hostInForeground;
        }

        /** 亮屏、来电、传输需切换时 g0 = false（v10.java:80、t10.java:51-53）。 */
        synchronized void reset() {
            satisfied = false;
        }

        /**
         * 探测体跑完一轮后调用。
         * 宿主不是保活服务拉起的（用户自己点开、开机直拉）时，探测体因宿主可见空跑一轮；参照实现探测体不看可见性，
         * c() 在宿主已在前台时等于空操作，3 秒确认后 g0 = true、探测停。这里按净效果直接置位，省掉那一轮。
         *
         * @param launchRequested 探测体这一轮有没有发出拉起
         * @param hostVisible     宿主是否在前台
         * @param btConnected     已配对的蓝牙设备是否有连着的（只在宿主可见时才去查）
         * @return 下一次重排的间隔（毫秒），0 表示探测已满足、不重排
         */
        synchronized long afterRound(boolean launchRequested, boolean hostVisible, boolean btConnected) {
            if (!launchRequested && hostVisible && btConnected) {
                satisfied = true;
            }
            if (satisfied) {
                return 0L;
            }
            attempts++;
            fastWindowElapsed = attempts == PROBE_FAST_ROUNDS;
            return attempts < PROBE_FAST_ROUNDS ? PROBE_FAST_MS : PROBE_SLOW_MS;
        }

        /** 第 40 次探测刚过去、这一条还没记过（参照实现 t10.java:104-106 只记一次）。 */
        synchronized boolean takeFastWindowElapsed() {
            boolean out = fastWindowElapsed;
            fastWindowElapsed = false;
            return out;
        }

        synchronized int attempts() {
            return attempts;
        }

        synchronized boolean satisfied() {
            return satisfied;
        }

        /** 参照实现 d()：状态串变了才记「probe: …」。 */
        synchronized boolean statusChanged(String status) {
            if (status == null ? lastStatus == null : status.equals(lastStatus)) {
                return false;
            }
            lastStatus = status;
            return true;
        }
    }

    /** 没有会话时（参照实现 t10.java:33-46、56-58）：自动模式、开关开、宿主已销毁 → 拉起。 */
    static int standbyAction(boolean standbyAllowedInMode, boolean autoTransportEnabled, boolean hostAlive) {
        return standbyAllowedInMode && CarUpKeepAliveService.shouldLaunchStandby(autoTransportEnabled, hostAlive)
                ? TRANSPORT_LAUNCH : TRANSPORT_NONE;
    }

    /**
     * 有会话时（参照实现 t10，字节码 330-334）：会话的传输方式与「USB 上有没有 Apple 设备」不一致 → 需要切换（z2 为真）；
     * 一致 → 什么都不做、轮询停下。只回答「传输方式对不对」，宿主还在不在由 {@link #sessionAction(boolean, boolean, boolean)} 先判。
     */
    static int sessionAction(boolean usbAttached, boolean wiredActive) {
        return usbAttached == wiredActive ? TRANSPORT_NONE : TRANSPORT_SWITCH;
    }

    /**
     * 有会话时这一轮要不要把宿主带到前台。
     * 参照实现 t10（字节码 271-276）：宿主还活着（WeakReference 没清、没 isDestroyed、用户没点退出）就不评估，z2 = false——
     * 不拉、不复位 g0、不重排，切换由宿主自己的 USB 回调在后台完成。
     * 只有宿主已经不在了，才比较传输方式与 USB 状态（:330-334），不符就拉（:341-376 → c()，不看有没有会话）。
     *
     * @param hostAlive 宿主是否还活着（含退到后台）
     */
    static int sessionAction(boolean hostAlive, boolean usbAttached, boolean wiredActive) {
        return hostAlive ? TRANSPORT_NONE : sessionAction(usbAttached, wiredActive);
    }

    /** 拉起门控的结论，见 {@link #launchGate}。 */
    /** 放行。 */
    static final int LAUNCH_ALLOWED = 0;
    /** 灭屏闸门关着（参照实现 r4）。 */
    static final int LAUNCH_BLOCKED_SCREEN_OFF = 1;
    /** v2 自有的「后台常驻」开关被用户关掉，参照实现没有这一道。 */
    static final int LAUNCH_BLOCKED_USER_DISABLED = 2;
    /** 上一回拉起还在等 3 秒确认（参照实现 h0）。 */
    static final int LAUNCH_BLOCKED_AWAITING_CONFIRM = 3;
    /** 距上一回发出拉起不到 10 秒（参照实现 f0）。 */
    static final int LAUNCH_BLOCKED_DEDUPE = 4;

    /** 上一回拉起之后多久内的再拉起一律压下（参照实现 CarPlayKeepAliveService.java:202 的 10000）。 */
    static final long LAUNCH_DEDUPE_MS = 10_000L;

    /**
     * 把宿主带到前台前的门控，顺序照参照实现 c()（CarPlayKeepAliveService.java:191-206）：
     * 灭屏（r4）→ 确认锁（h0）→ 10 秒去重（f0）。确认锁排在去重前面判，两条日志文案不同。
     * userDisabled 是 v2 自有的「后台常驻」开关，排在灭屏之后、其余之前。
     *
     * @param msSinceLastLaunch 距上一回发出拉起的毫秒数；负数（时钟回拨）参照实现同样压下
     */
    static int launchGate(boolean screenOff, boolean userDisabled, boolean awaitingConfirm,
                          long msSinceLastLaunch) {
        if (screenOff) {
            return LAUNCH_BLOCKED_SCREEN_OFF;
        }
        if (userDisabled) {
            return LAUNCH_BLOCKED_USER_DISABLED;
        }
        if (awaitingConfirm) {
            return LAUNCH_BLOCKED_AWAITING_CONFIRM;
        }
        if (msSinceLastLaunch < LAUNCH_DEDUPE_MS) {
            return LAUNCH_BLOCKED_DEDUPE;
        }
        return LAUNCH_ALLOWED;
    }

    /**
     * 被门控挡下时记的日志行。确认锁、去重两条是参照实现 c() 的原文（:198、:204）；
     * 灭屏一条沿用 v2 现有 triggerAutoLaunchIfEligible 的写法（参照实现记的是 power suspend active）。
     */
    static String launchBlockedLogLine(int gate, String reason) {
        switch (gate) {
            case LAUNCH_BLOCKED_SCREEN_OFF:
                return "host launch skipped (" + reason + "): screen off";
            case LAUNCH_BLOCKED_USER_DISABLED:
                return "host launch skipped (" + reason + "): user disabled";
            case LAUNCH_BLOCKED_AWAITING_CONFIRM:
                return "host launch skipped (" + reason + "): previous launch awaiting confirmation";
            case LAUNCH_BLOCKED_DEDUPE:
                return "host launch suppressed (" + reason + "): dedupe window";
            default:
                return "host launch skipped (" + reason + ")";
        }
    }

    /**
     * 传输切换轮询是事件驱动的。参照实现 t10.java:51-63 只在本轮需要拉起 / 切换（z2 为真）时
     * postDelayed(this, 3000)，否则不重排；重新起跑靠 USB 状态变化、亮屏、来电。
     * 拉起被 10 秒去重或确认锁挡下时也算（参照实现 z2 仍为真，照旧每 3 秒评估，c() 自己去重）。
     * TRANSPORT_RETRY（这一轮没评估）同样 3 秒后再看。
     *
     * @param action 这一轮的动作，见 TRANSPORT_*
     * @return 重排间隔（毫秒），0 表示不重排
     */
    static long nextTransportPollDelayMs(int action) {
        return action == TRANSPORT_NONE ? 0L : TRANSPORT_POLL_MS;
    }

    /** 参照实现 t10.java:57：传输需要拉起 / 切换时唤醒探测的「已满足」标志清掉（g0 = false）。 */
    static boolean resetsWakeProbe(int action) {
        return action == TRANSPORT_LAUNCH || action == TRANSPORT_SWITCH;
    }

    /** USB 接入、亮屏、来电后的重新起跑（参照实现 zx.java:48-58、v10.java:80-83：removeCallbacks(q0) + post(q0)）。 */
    static void restartTransportPoll(Scheduler scheduler, Runnable poll) {
        scheduler.remove(poll);
        scheduler.post(poll);
    }

    /** USB 拔出：2500 毫秒去抖后重新起跑，去抖期内再拔一次就重新计时（参照实现 ay.java:82-110）。 */
    static void onUsbDetached(Scheduler scheduler, Runnable settleTask) {
        scheduler.remove(settleTask);
        scheduler.postDelayed(settleTask, USB_DETACH_DEBOUNCE_MS);
    }

    /** 蓝牙 profile 代理绑定后立即跑一次唤醒探测（参照实现 u10.java:27：p0.post(r0)）。 */
    static void runProbeNow(Scheduler scheduler, Runnable probe) {
        scheduler.remove(probe);
        scheduler.post(probe);
    }

    /**
     * 探测状态串，对应参照实现 CarPlayKeepAliveService.e()（:239-290）：
     * 「adapter=on a2dp=&lt;f(2)&gt; hfp=&lt;f(1)&gt; acl=&lt;a()&gt; bonded=&lt;已配对数&gt; pa2dp=&lt;m0&gt; phfp=&lt;n0&gt;」；
     * m0 / n0 是 A2DP（profile 2）/ HFP（profile 1）的代理，代理没绑上或取值异常都是 -1。适配器没开是参照实现 t10.java:97 的 "adapter=OFF"。
     *
     * @param a2dp   BluetoothAdapter.getProfileConnectionState(A2DP)
     * @param hfp    BluetoothAdapter.getProfileConnectionState(HEADSET)
     * @param acl    适配器上已连接的设备数（参照实现 a()：GATT 已连数，为 0 再看反射 getConnectedDevices）
     * @param bonded 已配对设备数
     * @param pa2dp  A2DP 代理上的已连接设备数
     * @param phfp   HFP 代理上的已连接设备数
     */
    static String btStatusLine(boolean adapterOn, int a2dp, int hfp, int acl, int bonded, int pa2dp, int phfp) {
        if (!adapterOn) {
            return "adapter=OFF";
        }
        return "adapter=on a2dp=" + a2dp + " hfp=" + hfp + " acl=" + acl + " bonded=" + bonded
                + " pa2dp=" + pa2dp + " phfp=" + phfp;
    }
}
