package com.carup.car.wireless;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 连接/重连提速：把 v2 自加的「固定睡眠轮询」改成「事件唤醒 + 短超时兜底」。
 * 只收 v2 自己加的等待，不改参照实现常量（RFCOMM 15s / 热点 60s / iAP tunnel 15s / 普通 2s 退避 / 握手 5min）。
 *
 * 两个信号量（ permits=0，release 累积）：
 *  - AP ready：{@link Hs5LocalApCoordinator#notifyReady} 释放；控制器等热点就绪时 await(≤500ms)，ready 立即继续，否则按原 500ms 节奏再查。
 *  - Bluetooth：宿主 ACL 广播（HostFix 已保留的接收器刷清单）释放；控制器等 BT/配对 iPhone 时 await(1s)，广播来了立即醒。
 */
public final class ConnectWakeup {
    private static final Semaphore AP_READY = new Semaphore(0);
    private static final Semaphore BLUETOOTH = new Semaphore(0);

    private ConnectWakeup() {}

    /** 热点已就绪：唤醒所有在等热点 ready 的连接线程。 */
    public static void signalApReady() {
        AP_READY.release();
    }

    /** 蓝牙清单/ACL 状态变化：唤醒在等 BT 或配对 iPhone 的连接线程。 */
    public static void signalBluetoothChanged() {
        BLUETOOTH.release();
    }

    /** 开始一轮新的等待前清掉陈旧的累积信号，避免被上一轮的 release 立刻假唤醒。 */
    public static void drain() {
        AP_READY.drainPermits();
        BLUETOOTH.drainPermits();
    }

    /** 等热点 ready；ready 返回 true，超时返回 false（调用方按原节奏再查一次状态）。 */
    public static boolean awaitApReady(long timeoutMillis) {
        return await(AP_READY, timeoutMillis);
    }

    /** 等 BT 变化；有变化返回 true，超时返回 false（调用方按 1s 节奏再查）。 */
    public static boolean awaitBluetooth(long timeoutMillis) {
        return await(BLUETOOTH, timeoutMillis);
    }

    private static boolean await(Semaphore s, long timeoutMillis) {
        try {
            return s.tryAcquire(Math.max(0L, timeoutMillis), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
