package com.carup.car.wireless;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 有线蓝牙音频抑制——逐行对齐参照实现 22hs5play：
 *   触发条件：AirPlay 会话 active 且传输为有线（USB iPhone 在位），每次会话一次；
 *   行为：延迟 3s → 通过 profile proxy 读取已连接的 A2DP/HFP 设备（3s latch）→
 *         对每台设备分别请求 A2DP/HEADSET disconnect（各自 3s latch，反射
 *         `disconnect(BluetoothDevice)`）。
 * 参照实现无线路径不做该抑制（qy case1 无线分支无此线程），CarUp 保持一致。
 * 全程反射兜底，失败不打断连接主流程；断开失败按参照实现 ez 分三类打日志。
 */
public final class AudioProfileSuppressor {

    private static final String TAG = "CARUP-WIRED-BT-SUPPRESS";
    private static final long SESSION_THROTTLE_MS = 10_000L;
    private static final long PROFILE_LATCH_MS = 3000L;

    private static volatile long sLastTriggerAtMs;

    private AudioProfileSuppressor() {
    }

    public static void resetSessionState() {
        sLastTriggerAtMs = 0L;
    }

    public static void suppressWirelessHandoff(final Context context) {
        suppressWirelessHandoff(context, null);
    }

    public static void suppressWirelessHandoff(final Context context, final String targetMac) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        final String peerMac = targetMac == null ? "" : targetMac.trim();
        Thread t = new Thread(() -> {
            try {
                suppress(app, peerMac);
            } catch (Throwable ignored) {
            }
        }, "xcertplay-wireless-bt-suppression");
        t.setDaemon(true);
        t.start();
    }

    /** AirPlay 会话 active 回调触发；仅有线生效（参照实现 qg1 同款线程）。 */
    public static void onAirPlaySessionActive(final Context context) {
        if (context == null) {
            return;
        }
        if (!com.carup.car.hs5.Hs5SessionState.isWiredActive()) {
            Log.i(TAG, "Bluetooth audio suppression skipped: wireless session");
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (sLastTriggerAtMs != 0L && (now - sLastTriggerAtMs) < SESSION_THROTTLE_MS) {
            return;
        }
        try {
            if (com.carup.car.hs5.Hs5DevicePolicy.detectUsbIphone(context) == null) {
                return; // 接线为无线会话，参照实现无线不做抑制
            }
        } catch (Throwable t) {
            return;
        }
        sLastTriggerAtMs = now;
        final Context app = context.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(PROFILE_LATCH_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                try {
                    suppress(app, null);
                } catch (Throwable ignored) {
                }
            }
        }, "xcertplay-wired-bt-suppression");
        t.setDaemon(true);
        t.start();
    }

    private static void suppress(Context context, String targetMac) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            return;
        }
        Set<BluetoothDevice> connected = new LinkedHashSet<>();
        connected.addAll(readConnected(adapter, context, BluetoothProfile.A2DP, BluetoothA2dp.class));
        connected.addAll(readConnected(adapter, context, BluetoothProfile.HEADSET, BluetoothHeadset.class));
        if (connected.isEmpty()) {
            Log.i(TAG, "Bluetooth audio suppression: no connected A2DP/HFP device");
            return;
        }
        String normalizedTarget = targetMac == null ? "" : targetMac.trim();
        Log.i(TAG, "Bluetooth audio suppression: " + connected.size() + " connected device(s)"
                + (normalizedTarget.isEmpty() ? "" : ", targetMac=" + normalizedTarget));
        for (BluetoothDevice device : connected) {
            if (device == null) {
                continue;
            }
            if (!normalizedTarget.isEmpty()) {
                String addr = device.getAddress();
                if (addr == null || !addr.equalsIgnoreCase(normalizedTarget)) {
                    continue;
                }
            }
            disconnectProfile(adapter, context, BluetoothProfile.A2DP, BluetoothA2dp.class, device);
            disconnectProfile(adapter, context, BluetoothProfile.HEADSET, BluetoothHeadset.class, device);
        }
    }

    private static List<BluetoothDevice> readConnected(BluetoothAdapter adapter, Context context,
                                                       int profile, Class<?> profileClass) {
        final List<BluetoothDevice> out = new ArrayList<>();
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            boolean ok = adapter.getProfileProxy(context, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int p, BluetoothProfile service) {
                    try {
                        if (profileClass.isInstance(service)) {
                            List<BluetoothDevice> devices = service.getConnectedDevices();
                            if (devices != null) {
                                out.addAll(devices);
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        latch.countDown();
                        try {
                            adapter.closeProfileProxy(p, service);
                        } catch (Throwable ignored) {
                        }
                    }
                }

                @Override
                public void onServiceDisconnected(int p) {
                    latch.countDown();
                }
            }, profile);
            if (!ok) {
                return Collections.emptyList();
            }
            latch.await(PROFILE_LATCH_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void disconnectProfile(BluetoothAdapter adapter, Context context, int profile,
                                          Class<?> profileClass, final BluetoothDevice device) {
        final CountDownLatch latch = new CountDownLatch(1);
        final String deviceAddress = device.getAddress();
        try {
            boolean ok = adapter.getProfileProxy(context, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(final int p, final BluetoothProfile service) {
                    disconnectOnProfile(
                            () -> connectedAddresses(service),
                            service,
                            device,
                            deviceAddress,
                            p,
                            profileClass,
                            BluetoothDevice.class,
                            latch,
                            () -> adapter.closeProfileProxy(p, service));
                }

                @Override
                public void onServiceDisconnected(int p) {
                    latch.countDown();
                }
            }, profile);
            if (!ok) {
                Log.i(TAG, "Bluetooth profile " + profile + " proxy unavailable; cannot disconnect");
                return;
            }
            if (!latch.await(PROFILE_LATCH_MS, TimeUnit.MILLISECONDS)) {
                Log.i(TAG, "Bluetooth profile " + profile + " disconnect timed out");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 代理上已连接设备的地址（元素可能为 null，比较时跳过）。 */
    static List<String> connectedAddresses(BluetoothProfile service) {
        List<BluetoothDevice> devices = service.getConnectedDevices();
        List<String> out = new ArrayList<>();
        if (devices != null) {
            for (BluetoothDevice d : devices) {
                out.add(d == null ? null : d.getAddress());
            }
        }
        return out;
    }

    /**
     * 断开执行体：参照实现 {@code ez.onServiceConnected}（{@code ez，字节码 46-503}）。与 Android 类型解耦，单测用假对象。
     *
     * <p>日志按参照实现分三类（改前这里是 {@code catch (Throwable ignored) {}} 静默）：
     * <ul>
     *   <li>{@link SecurityException}：「disconnect REFUSED for … (SecurityException); audio can still route to Bluetooth」
     *       ——读已连接名单、取地址这类缺权限时直接抛出的；现场「音频还在走蓝牙」时靠这一行定位。
     *       disconnect 本体抛出的任何异常（含 SecurityException）都被反射包成 InvocationTargetException，落到下一类。</li>
     *   <li>反射失败（含 {@code InvocationTargetException}）：「disconnect failed: 异常类名」。</li>
     *   <li>其它 {@link RuntimeException}：同上。</li>
     * </ul>
     * 设备不在这个 profile 的已连接名单里时打「not connected for …」。任何出口都关代理、放行 latch；
     * 参照实现会把异常继续抛出回调，v2 一律吞掉，不影响连接主流程。
     *
     * @param connectedDevices 读代理上的已连接设备地址（线上是 {@code service.getConnectedDevices()}）
     * @param closeProxy       关闭代理（线上是 {@code adapter.closeProfileProxy(p, service)}）
     * @return 本次打出的 info 日志行（单测核对用）
     */
    static List<String> disconnectOnProfile(
            Callable<List<String>> connectedDevices,
            Object service,
            Object device,
            String deviceAddress,
            int profile,
            Class<?> profileClass,
            Class<?> deviceClass,
            CountDownLatch latch,
            Runnable closeProxy) {
        List<String> lines = new ArrayList<>();
        try {
            if (profileClass.isInstance(service)) {
                boolean present = false;
                List<String> connected = connectedDevices.call();
                if (connected != null) {
                    for (String addr : connected) {
                        if (addr != null && deviceAddress != null && addr.equalsIgnoreCase(deviceAddress)) {
                            present = true;
                            break;
                        }
                    }
                }
                if (present) {
                    Method m = profileClass.getMethod("disconnect", deviceClass);
                    m.setAccessible(true);
                    m.invoke(service, device);
                    lines.add("Bluetooth profile " + profile + " disconnect requested for " + deviceAddress);
                } else {
                    lines.add("Bluetooth profile " + profile + " not connected for " + deviceAddress);
                }
            }
        } catch (SecurityException e) {
            lines.add("Bluetooth profile " + profile + " disconnect REFUSED for " + deviceAddress
                    + " (SecurityException); audio can still route to Bluetooth");
            Log.w(TAG, "Not permitted to disconnect Bluetooth profile " + profile, e);
        } catch (ReflectiveOperationException e) {
            lines.add("Bluetooth profile " + profile + " disconnect failed: "
                    + e.getClass().getSimpleName());
            Log.w(TAG, "Could not disconnect Bluetooth profile " + profile, e);
        } catch (RuntimeException e) {
            lines.add("Bluetooth profile " + profile + " disconnect failed: "
                    + e.getClass().getSimpleName());
            Log.w(TAG, "Bluetooth profile " + profile + " disconnect failed", e);
        } catch (Throwable ignored) {
            // Error 一类：参照实现会抛出回调，v2 不让它跑出蓝牙线程
        } finally {
            try {
                closeProxy.run();
            } catch (Throwable ignored) {
            }
            latch.countDown();
            for (String line : lines) {
                Log.i(TAG, line);
            }
        }
        return lines;
    }
}
