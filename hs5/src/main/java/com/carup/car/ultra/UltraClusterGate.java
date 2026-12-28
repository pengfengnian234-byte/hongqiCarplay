package com.carup.car.ultra;

import android.content.Context;

import com.carup.car.mode.ConnectionMode;
import com.carup.car.mode.ConnectionModeStore;

/**
 * cluster 注入门控。
 *
 * 终版：自动协商——门控只看会话级标志（sessionUltraActive），
 * 由 negotiateUltra 在手机 proposal 含 uiSync 并被我们接受时置位。
 * 手动模式选择退役（手动切换会导致第一次直连 Ultra 卡死；
 * 手机端切 Ultra，平板自动跟随）。
 *
 * 上一会话的标志自然延续到本次连接初期（cluster 注入发生在 SETUP 前），
 * 手机端 Ultra 状态也是跨连接记忆的——两端记忆语义一致。
 * App 冷启动首连为普通形态，negotiateUltra 收到 uiSync 提议即置位升级，
 * /info（SETUP 之后）立即按 Ultra 注入——第一次直连 Ultra 不再卡死。
 */
public final class UltraClusterGate {
    private UltraClusterGate() {
    }

    private static volatile boolean sessionUltraActive;

    public static void setSessionUltra(boolean active) {
        sessionUltraActive = active;
    }

    public static boolean isSessionUltra() {
        return sessionUltraActive;
    }

    public static int negotiatedRounds(Context context) {
        if (context == null) {
            return 0;
        }
        try {
            return context.getSharedPreferences("diplay", Context.MODE_PRIVATE)
                    .getInt("ultra_negotiated_rounds", 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static void resetNegotiation(Context context) {
        sessionUltraActive = false;
        if (context != null) {
            try {
                context.getSharedPreferences("diplay", Context.MODE_PRIVATE)
                        .edit()
                        .putInt("ultra_negotiated_rounds", 0)
                        .apply();
            } catch (Throwable ignored) {
            }
        }
        try {
            UltraInfoInjector.resetSession();
        } catch (Throwable ignored) {
        }
    }

    public static boolean enabled(Context context) {
        try {
            // 纯会话自动协商。手机 proposal 含 uiSync → negotiateUltra
            // 置位 → 本会话（含后续连接）自动 Ultra；手机切回普通 → 不置位 → 普通。
            // ConnectionModeStore 手动选择不再参与门控。
            return sessionUltraActive;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 「装配态」Ultra 判定——会话级 OR 持久 sticky（diplay/ultra_negotiated_rounds>=1）。
     *
     * v549 平板冷启动实测铁证（tmp_v549_test.log，pid 31667）：UltraClusterConfigPatch
     * 的门禁只认 enabled()（纯会话级，冷启动=false）→ 首连 createAirPlayConfig 不建
     * type=111 集群显示器 → /info displays 仅 110 一个 + displayPanels=2，而 SETUP 已
     * 接受 uiSync/altScreen → RECORD 后 15ms 手机 TEARDOWN(types=all,activeBefore=[])
     * → 全栈重建（session 此时已置位）→ 第二次 /info 含 111 + panels=3 才稳定。
     *
     * 与 UltraInfoInjector.probeEnabled（v548 sessionOrSticky）、forcedClusterSize
     * （v547 rounds>=1）同键同源，作为本地 config 侧所有「装配态」门控的唯一判定，
     * 复刻参照实现 dk.f「装配期决定、全程恒定」语义。rounds=0（全新安装首轮）恒 false，
     * 与 v424 标准握手设计一致，零回归。
     */
    public static boolean stickyOrSession(Context context) {
        if (sessionUltraActive) {
            return true;
        }
        try {
            if (context == null) {
                return false;
            }
            return context.getSharedPreferences("diplay", Context.MODE_PRIVATE)
                    .getInt("ultra_negotiated_rounds", 0) >= 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * createAirPlayConfig 持久化集群门禁（参照实现 dk.f 语义复刻）。
     *
     * 参照实现 22hs5play 的 /info displays 构建是纯函数：111 加不加只看装配期
     * s5.f != null，不查 DisplayManager 运行时在位——displays 全程恒定，
     * 手机从 SETUP 到 RECORD 看到的显示器集合从不跳变，天生没有冷启动
     * 首连 TEARDOWN（v546 平板三次复现：本地 displays 由 findDisplay 运行时
     * 门禁 → 会话中途 1→2 跳变 → iOS 检测配置不一致 9ms TEARDOWN 全栈重建）。
     *
     * CarUp 无车型装配层，用 ultra_negotiated_rounds>=1（SETUP 侧协商成功
     * 即持久化，与 /info stickyUltra 同键同源）等价 s5.f != null：
     * rounds>=1 时 createAirPlayConfig 无视 findDisplay 直接合成 1920x720
     * 集群显示器——本地窗口与 /info 天然同步，全程零跳变。
     *
     * @return 强制合成时返回集群尺寸；null = 维持原 findDisplay 门禁（零影响）
     */
    public static android.graphics.Point forcedClusterSize(Context context) {
        try {
            if (context == null) {
                android.util.Log.w("CARUP-V547", "forcedClusterSize: null context");
                return null;
            }
            android.content.SharedPreferences sp =
                    context.getSharedPreferences("diplay", Context.MODE_PRIVATE);
            boolean on = sp.getBoolean("carup_forced_cluster_display", true);
            int rounds = sp.getInt("ultra_negotiated_rounds", 0);
            android.util.Log.i("CARUP-V547", "forcedClusterSize asked: rounds=" + rounds
                    + " switch=" + on + " session=" + sessionUltraActive);
            // 回退开关（默认开）：紧急止血时可 prefs 置 false 恢复 findDisplay 原门禁
            if (!on) {
                return null;
            }
            // 与 UltraInfoInjector stickyUltra 完全同源判定
            if (rounds < 1) {
                return null;
            }
            // 优先动态读取实际副屏（车机物理仪表或平板模拟副屏）的物理像素，读不到才回退 1920x720
            int[] phys = UltraClusterWindow.candidatePhysicalSize(context);
            if (phys != null && phys[0] > 0 && phys[1] > 0) {
                android.util.Log.i("CARUP-V547", "forcedClusterSize -> dynamic " + phys[0] + "x" + phys[1]);
                return new android.graphics.Point(phys[0], phys[1]);
            }
            android.util.Log.i("CARUP-V547", "forcedClusterSize -> 1920x720");
            return new android.graphics.Point(1920, 720);
        } catch (Throwable t) {
            android.util.Log.w("CARUP-V547", "forcedClusterSize failed: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
            return null;
        }
    }
}
