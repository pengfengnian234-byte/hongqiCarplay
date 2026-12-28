package com.shilapi.xcertplay

import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.isManualHotspotChannelCompatible

/**
 * Pure, JVM-testable policies driving zero-config ("无脑连接") CarPlay behavior
 * while preserving every reference implementation lifecycle and session guard.
 */
object ZeroConfigConnectionPolicy {
    enum class UsbAction { IGNORE, SWITCH, START, RETRY }

    fun usbAttachAction(
        modeAllowsWired: Boolean, blocked: Boolean, wireless: Boolean,
        hasController: Boolean, retryPending: Boolean,
    ): UsbAction = when {
        !modeAllowsWired || blocked -> UsbAction.IGNORE
        wireless -> UsbAction.SWITCH
        !hasController -> UsbAction.START
        retryPending -> UsbAction.RETRY
        else -> UsbAction.IGNORE
    }

    fun resolveDefaultWirelessHotspotMode(
        sdkInt: Int,
        autoApEnabled: Boolean,
        clusterManagedAvailable: Boolean,
    ): WirelessHotspotMode = when {
        autoApEnabled || clusterManagedAvailable -> WirelessHotspotMode.EXISTING
        sdkInt < 29 -> WirelessHotspotMode.LOCAL_ONLY_HOTSPOT
        else -> WirelessHotspotMode.WIFI_P2P
    }

    /**
     * Reference implementation CarPlayHostActivity never re-pulls CarPlay from Bluetooth / hotspot broadcasts:
     * its only BT receiver (h00，字节码 951-991, field m4, filter ACL_CONNECTED/DISCONNECTED at
     * CarPlayHostActivity（字节码 11284-11292）) just sets k4=true and cancels the boot-grace
     * "retreat to background" runnable l4; the sole start entry G() (CarPlayHostActivity.java:1034)
     * is only reached from onResume / onWindowFocusChanged / permission callbacks / power resume,
     * and the hotspot is a synchronous backend inside startCarPlay (hz.c0, hz.java:1489-1539), never
     * a broadcast that re-enters the start path. The host asks this policy for every BT/hotspot
     * broadcast; it always answers "no" so the receivers can never spin the controller.
     */
    fun shouldStartCarPlayFromBluetoothBroadcast(): Boolean = false

    fun shouldStartCarPlayFromHotspotBroadcast(): Boolean = false

    fun normalizeManualHotspotChannelForBand(
        band: ManualHotspotBand,
        channelText: String,
    ): String {
        if (band == ManualHotspotBand.AUTO) return "0"
        val parsed = channelText.trim().toIntOrNull() ?: return "0"
        if (parsed == 0 || !isManualHotspotChannelCompatible(band, parsed)) return "0"
        return parsed.toString()
    }
}
