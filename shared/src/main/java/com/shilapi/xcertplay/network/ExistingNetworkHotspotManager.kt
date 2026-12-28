package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Reuses an already-running AP/Wi-Fi interface by polling for a usable IPv4 address.
 * Ported 1:1 from reference implementation `v01.java`.
 */
class ExistingNetworkHotspotManager(
    private val ssid: String,
    private val passphrase: String,
    private val channel: Int,
    private val interfaceNames: List<String> = DEFAULT_INTERFACES,
) : WirelessHotspotManager {

    @Volatile
    private var closed = false

    override fun close() {
        closed = true
    }

    override fun start(timeoutMillis: Long): WirelessHotspotInfo {
        require(timeoutMillis > 0L) { "timeoutMillis must be positive" }
        val deadlineMillis = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadlineMillis && !closed) {
            for (ifaceName in interfaceNames) {
                val nif = try {
                    NetworkInterface.getByName(ifaceName)
                } catch (_: Throwable) {
                    null
                }
                if (nif != null && nif.isUp) {
                    val ipv4 = nif.inetAddresses
                        .asSequence()
                        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    if (ipv4 != null) {
                        return WirelessHotspotInfo(
                            ssid = ssid,
                            passphrase = passphrase,
                            security = if (passphrase.isEmpty()) {
                                Iap2WirelessSecurity.NONE
                            } else {
                                Iap2WirelessSecurity.WPA_WPA2
                            },
                            channel = channel.coerceIn(0, 233),
                            frequencyMHz = null,
                            bssid = null,
                            interfaceName = ifaceName,
                            hostAddress = ipv4,
                            bandLabel = "unknown",
                            backend = WirelessHotspotBackend.EXISTING,
                        )
                    }
                }
            }
            val remaining = deadlineMillis - System.currentTimeMillis()
            if (remaining <= 0L || closed) break
            try {
                Thread.sleep(minOf(POLL_MILLIS, remaining))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Existing network preparation was interrupted", e)
            }
        }
        throw IOException(
            "Existing network did not become usable within the timeout: " +
                "none of $interfaceNames has an IPv4 address yet",
        )
    }

    companion object {
        val DEFAULT_INTERFACES: List<String> = listOf("wlan1", "wlan0", "ap0", "swlan0")
        private const val POLL_MILLIS = 500L
    }
}
