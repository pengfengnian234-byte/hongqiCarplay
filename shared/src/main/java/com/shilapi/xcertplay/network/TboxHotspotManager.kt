package com.shilapi.xcertplay.network

import android.util.Log
import com.carup.car.wireless.AlfusTboxCredentialSource
import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Prepares the OEM TBOX `eth1` CarPlay hotspot connection (ported from reference implementation rt3.java:120-283).
 */
class TboxHotspotManager : WirelessHotspotManager {
    private val closed = AtomicBoolean(false)

    override fun start(timeoutMillis: Long): WirelessHotspotInfo {
        require(timeoutMillis > 0L) { "timeoutMillis must be positive" }
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        var statusMessage = "OEM TBOX hotspot is off; enable it manually in the factory settings"
        var lastLoggedStatus = ""
        while (true) {
            checkNotCancelled()
            // 参照实现 rt3.e() 逐行同构：off 检查 → OEM 实读作门禁 → eth1 → 复读配置+复检开启
            // → 凭据工厂优先/OEM 兜底（rt3.a()）。服务 binder 缺失映射 "service is not ready"。
            try {
                if (!AlfusTboxCredentialSource.isHotspotEnabledStrict()) {
                    statusMessage = "OEM TBOX hotspot is off; enable it manually in the factory settings"
                } else {
                    statusMessage = "OEM TBOX hotspot configuration is not ready"
                    val oemCfg = AlfusTboxCredentialSource.readConfigStrict()
                    if (oemCfg != null) {
                        val ipv4 = findEth1Ipv4Address()
                        if (ipv4 == null) {
                            statusMessage =
                                "TBOX eth1 has no usable IPv4 address; check the Android-to-TBOX Ethernet link"
                        } else {
                            statusMessage = "OEM TBOX hotspot configuration is not ready"
                            val confirmedCfg = AlfusTboxCredentialSource.readConfigStrict()
                            statusMessage = "OEM TBOX hotspot did not remain enabled"
                            if (confirmedCfg != null && AlfusTboxCredentialSource.isHotspotEnabledStrict()) {
                                val factory = AlfusTboxCredentialSource.factoryCredentials()
                                val creds = factory ?: confirmedCfg
                                Log.i(
                                    TAG,
                                    (if (factory != null) "credentials source=factory" else "credentials source=oem") +
                                        " ssid='" + creds.ssid + "'",
                                )
                                val security = if (creds.encrypt == 0) {
                                    Iap2WirelessSecurity.NONE
                                } else {
                                    Iap2WirelessSecurity.WPA_WPA2
                                }
                                Log.i(
                                    TAG,
                                    "selected iface=$TBOX_INTERFACE host=${ipv4.hostAddress} channel=0 " +
                                        "security=$security; TBOX radio channel is unknown",
                                )
                                return WirelessHotspotInfo(
                                    ssid = creds.ssid,
                                    passphrase = creds.passphrase,
                                    security = security,
                                    channel = 0,
                                    frequencyMHz = null,
                                    bssid = null,
                                    interfaceName = TBOX_INTERFACE,
                                    hostAddress = ipv4,
                                    bandLabel = "unknown",
                                    backend = WirelessHotspotBackend.TBOX,
                                )
                            }
                        }
                    }
                }
            } catch (e: AlfusTboxCredentialSource.ServiceNotReadyException) {
                statusMessage = "OEM TBOX hotspot service is not ready"
            }
            if (statusMessage != lastLoggedStatus) {
                lastLoggedStatus = statusMessage
                Log.i(TAG, "waiting: $statusMessage")
            }
            val remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
            if (remainingMillis <= 0L) {
                throw IOException("$statusMessage after ${timeoutMillis}ms")
            }
            try {
                Thread.sleep(minOf(POLL_STEP_MILLIS, remainingMillis))
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("TBOX hotspot preparation is cancelled", ie)
            }
        }
    }

    override fun close() {
        closed.set(true)
    }

    private fun checkNotCancelled() {
        if (closed.get() || Thread.currentThread().isInterrupted) {
            throw IOException("TBOX hotspot preparation is cancelled")
        }
    }

    private fun findEth1Ipv4Address(): Inet4Address? {
        return try {
            val nif = NetworkInterface.getByName(TBOX_INTERFACE) ?: return null
            if (!nif.isUp || nif.isLoopback || nif.isVirtual) return null
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address &&
                    !addr.isAnyLocalAddress &&
                    !addr.isLoopbackAddress &&
                    !addr.isLinkLocalAddress &&
                    !addr.isMulticastAddress
                ) {
                    return addr
                }
            }
            null
        } catch (_: SocketException) {
            null
        }
    }

    private companion object {
        const val TAG = "xcertplay-tbox"
        const val TBOX_INTERFACE = "eth1"
        const val POLL_STEP_MILLIS = 500L
    }
}
