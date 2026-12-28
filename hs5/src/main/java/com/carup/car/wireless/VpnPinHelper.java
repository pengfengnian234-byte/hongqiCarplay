package com.carup.car.wireless;

import android.app.Service;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import android.util.Log;

/**
 * CarPlayVpnService 热重连（复用现存合法 tun0，不重复建立 VPN 隧道）与 self-pin（防解绑被杀）。
 */
public final class VpnPinHelper {
    private static final String TAG = "CarUpVpn";

    private VpnPinHelper() {
    }

    /**
     * 对齐参照实现 CarPlayVpnService.a()/h()：
     * 当现存 tun0 有效且 link-local 地址一致时返回 false（保留隧道、仅重挂 NCM 桥），否则返回 true（重建）。
     */
    public static boolean shouldCloseTunOnReattach(
            ParcelFileDescriptor tun, String tunLinkLocal, String requestedLinkLocal) {
        if (tun != null && tunLinkLocal != null && tunLinkLocal.equals(requestedLinkLocal)) {
            try {
                if (tun.getFileDescriptor() != null && tun.getFileDescriptor().valid()) {
                    Log.i(TAG, "re-attaching NCM bridge onto live VPN tunnel (no re-establish)");
                    return false;
                }
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    public static void selfPin(Service vpnService) {
        if (vpnService == null) {
            return;
        }
        try {
            vpnService.startService(new Intent(vpnService, vpnService.getClass()));
        } catch (Throwable t) {
            Log.w(TAG, "vpn service self-pin failed (falling back to bound lifetime): "
                    + t.getClass().getSimpleName());
        }
    }
}
