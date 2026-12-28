package com.carup.car.panel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 开机恢复 / 显示启动两个服务的过程日志整理：参照实现每次检查都写一行
 * 「360 联动暂未就绪：<原因>」，存储是 120 行 / 8000 字符；v2 的 {@link StartupRecoveryLogStore} 只存 50 条，
 * 原样照搬会把启动耗时那几行冲掉。所以同一句话连续出现只落盘第一次，原因变化时补一句上一条重复了几次。
 * 纯 Java、无 Android 依赖；方法都同步，服务线程与看门狗线程可以共用一个实例。
 */
final class StartupProcessLog {

    private String lastDetail;
    private int repeats;

    /**
     * 记一条过程日志。
     *
     * @return 这次真正需要落盘的行（0 到 2 条）；与上一条相同则不重复写，返回空表。
     */
    synchronized List<String> note(String detail) {
        String d = detail == null ? "" : detail;
        if (d.equals(lastDetail)) {
            repeats++;
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>(2);
        if (lastDetail != null && repeats > 0) {
            out.add(lastDetail + "（连续 " + (repeats + 1) + " 次）");
        }
        lastDetail = d;
        repeats = 0;
        out.add(d);
        return out;
    }

    /** 上一条被合并掉的重复次数 + 1（没记过或上一条没重复返回 1 / 0，仅供测试与诊断）。 */
    synchronized int lastRunLength() {
        return lastDetail == null ? 0 : repeats + 1;
    }
}
