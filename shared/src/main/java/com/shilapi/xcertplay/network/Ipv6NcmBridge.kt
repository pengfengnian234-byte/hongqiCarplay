package com.shilapi.xcertplay.network

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import com.shilapi.xcertplay.transport.EthernetIpv6Codec
import com.shilapi.xcertplay.transport.NcmUsbBridge
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Moves IPv6 packets between an Android VpnService tun and the iPhone NCM Ethernet link.
 *
 * NCM carries Ethernet frames while the tun is a layer-3 device, so this bridge strips and
 * restores the Ethernet II header. Link-local neighbor discovery stays in the Android kernel,
 * mirroring LIVI's reliance on the host kernel for NDP on its TAP interface.
 */
class Ipv6NcmBridge(
    private val ncm: NcmUsbBridge,
    private val tun: ParcelFileDescriptor,
    private val hostMac: ByteArray,
    /**
     * 参照实现 `tp1` 的 `c0.g(error, tunSide)`：第二个实参为 true 表示 tun 读端出错（case 1），
     * false 表示 NCM 读端出错（case 0），由 [CarPlayVpnService] 原样写进 `CarPlay transport stopped` 日志。
     */
    private val onError: (Throwable, Boolean) -> Unit,
) : Closeable {
    init {
        require(hostMac.size == EthernetIpv6Codec.MAC_BYTES) { "hostMac must be 6 bytes" }
    }

    @Volatile
    private var peerMac: ByteArray? = null
    private var loggedInbound = false
    private var loggedOutbound = false
    private var loggedWaitingForPeer = false
    private var inboundLogBudget = 16
    private var outboundLogBudget = 24
    private val running = AtomicBoolean(false)
    private lateinit var ncmToTunThread: Thread
    private lateinit var tunToNcmThread: Thread

    fun start() {
        check(running.compareAndSet(false, true)) { "bridge is already started" }
        ncmToTunThread = Thread(::runNcmToTun, "ncm-ipv6-in").apply {
            isDaemon = true
            start()
        }
        tunToNcmThread = Thread(::runTunToNcm, "ncm-ipv6-out").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        // 参照实现 tp1.close()（tp1.java:428-475）只关 NCM USB 与线程；tun fd 由 CarPlayVpnService.h()/releaseLocked() 关闭。
        // v2 对齐：这里不再关 tun，避免双重关闭。
        ncm.close()
        join(ncmToTunThread)
        join(tunToNcmThread)
    }

    private fun runNcmToTun() {
        // 参照实现 tp1.java:114-119：入向 ncm-ipv6-in 设 AUDIO(-16)，设置失败只忽略
        applyBridgeThreadPriority(inbound = true)
        val output = FileOutputStream(tun.fileDescriptor)
        try {
            while (running.get()) {
                val frame = ncm.recv(READ_TIMEOUT_MILLIS) ?: continue
                val ipv6 = EthernetIpv6Codec.parseIpv6View(frame) ?: continue
                peerMac = ipv6.sourceMac
                if (!loggedInbound) {
                    loggedInbound = true
                    Log.i(
                        TAG,
                        "ncm first inbound ipv6 bytes=${ipv6.payloadLength} " +
                            "peer=${ipv6.sourceMac.macString()}",
                    )
                }
                if (inboundLogBudget > 0) {
                    inboundLogBudget--
                    Log.i(TAG, "ncm inbound ${frame.summary(ipv6.payloadOffset)}")
                }
                output.write(frame, ipv6.payloadOffset, ipv6.payloadLength)
            }
        } catch (error: IOException) {
            reportNcmReadFailure(error)
        } catch (error: RuntimeException) {
            reportNcmReadFailure(error)
        }
    }

    private fun runTunToNcm() {
        // 参照实现 tp1.java:169-173：出向 ncm-ipv6-out 设 -4（THREAD_PRIORITY_DISPLAY），设置失败只忽略
        applyBridgeThreadPriority(inbound = false)
        val input = FileInputStream(tun.fileDescriptor)
        val buffer = ByteArray(TUN_READ_BYTES)
        // 参照实现 tp1.a() case 1（tp1.java:159-259）：Os.poll(fd, 500) 等 POLLIN；POLLERR/POLLHUP → 错误回调并退出。
        val pollFd = StructPollfd().apply {
            fd = tun.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        val pollFds = arrayOf(pollFd)
        try {
            while (running.get()) {
                pollFd.revents = 0.toShort()
                val ready = try {
                    Os.poll(pollFds, TUN_POLL_TIMEOUT_MILLIS)
                } catch (error: ErrnoException) {
                    // 参照实现 tp1.java:249-255：Os.poll 抛出的异常由外层 catch (RuntimeException) 原样回传，不另包 IOException
                    reportTunReadFailure(error)
                    return
                }
                if (!running.get()) break
                if (ready == 0) continue
                val revents = pollFd.revents.toInt()
                if ((revents and OsConstants.POLLERR) != 0 || (revents and OsConstants.POLLHUP) != 0) {
                    Log.w(TAG, "ncm tun poll error revents=0x${Integer.toHexString(revents)} (POLLERR/POLLHUP)")
                    reportTunReadFailure(IOException("NCM IPv6 tunnel poll error"))
                    return
                }
                val length = input.read(buffer)
                if (length == -1) {
                    reportTunReadFailure(IOException("NCM IPv6 tunnel closed"))
                    return
                }
                // Android's TUN fd may transiently report a zero-byte read while its network is
                // being registered. It is neither EOF (-1) nor an IPv6 packet.
                if (length == 0) {
                    LockSupport.parkNanos(ZERO_READ_BACKOFF_NANOS)
                    continue
                }
                val tunPacket = buffer.copyOf(length)
                val ipv6 = EthernetIpv6Codec.addNeighborAdvertisementTargetMac(tunPacket, hostMac)
                if (ipv6.size != tunPacket.size) {
                    Log.i(TAG, "ncm added target-link-layer option to neighbor advertisement")
                }
                if (outboundLogBudget > 0) {
                    outboundLogBudget--
                    Log.i(TAG, "ncm outbound ${ipv6.summary(0)}")
                }
                val multicastMac = EthernetIpv6Codec.multicastDestinationMac(ipv6)
                val mac = multicastMac ?: peerMac
                if (mac == null) {
                    if (!loggedWaitingForPeer) {
                        loggedWaitingForPeer = true
                        Log.i(TAG, "ncm deferred outbound unicast bytes=$length until peer MAC is learned")
                    }
                    continue
                }
                if (!loggedOutbound) {
                    loggedOutbound = true
                    Log.i(
                        TAG,
                        "ncm first outbound ipv6 bytes=$length destination=${mac.macString()} multicast=${multicastMac != null}",
                    )
                }
                val frame = EthernetIpv6Codec.build(hostMac, mac, ipv6)
                ncm.send(frame, WRITE_TIMEOUT_MILLIS)
            }
        } catch (error: IOException) {
            reportTunReadFailure(error)
        } catch (error: RuntimeException) {
            reportTunReadFailure(error)
        }
    }

    /** 参照实现 tp1.java:154-160（case 0，`ncm-ipv6-in`）：`g(e, Boolean.FALSE)`。 */
    private fun reportNcmReadFailure(error: Throwable) {
        if (running.get()) onError(error, TUN_SIDE_NCM_READ)
    }

    /** 参照实现 tp1.java:191-256（case 1，`ncm-ipv6-out`）：`g(e, Boolean.TRUE)`。 */
    private fun reportTunReadFailure(error: Throwable) {
        if (running.get()) onError(error, TUN_SIDE_TUN_READ)
    }

    private fun join(thread: Thread) {
        if (thread === Thread.currentThread()) return
        try {
            thread.join(JOIN_TIMEOUT_MILLIS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (thread.isAlive) thread.interrupt()
    }

    private fun ByteArray.macString(): String =
        joinToString(":") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun ByteArray.summary(offset: Int): String {
        val payloadBytes = size - offset
        if (payloadBytes < 40) return "truncated bytes=$payloadBytes"
        val source = InetAddress.getByAddress(copyOfRange(offset + 8, offset + 24)).hostAddress
        val destination = InetAddress.getByAddress(copyOfRange(offset + 24, offset + 40)).hostAddress
        val nextHeader = this[offset + 6].toInt() and 0xff
        val detail = when {
            nextHeader == 6 && payloadBytes >= 44 -> " tcp=${u16(offset + 40)}->${u16(offset + 42)}"
            nextHeader == 17 && payloadBytes >= 44 -> " udp=${u16(offset + 40)}->${u16(offset + 42)}"
            nextHeader == 58 && payloadBytes >= 41 -> " icmp6=${this[offset + 40].toInt() and 0xff}"
            else -> ""
        }
        return "bytes=$payloadBytes src=$source dst=$destination next=$nextHeader$detail"
    }

    private fun ByteArray.u16(offset: Int): Int =
        ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)

    private companion object {
        const val TAG = "xcertplay-usb"
        const val READ_TIMEOUT_MILLIS = 1_000L
        const val WRITE_TIMEOUT_MILLIS = 2_000
        const val TUN_READ_BYTES = 4_096
        /** 参照实现 tp1.a() case 1：Os.poll(fd, 500)。 */
        const val TUN_POLL_TIMEOUT_MILLIS = 500
        const val ZERO_READ_BACKOFF_NANOS = 1_000_000L
        const val JOIN_TIMEOUT_MILLIS = 2_000L
        const val TUN_SIDE_TUN_READ = true
        const val TUN_SIDE_NCM_READ = false
    }
}

/** 参照实现 tp1.java:114-119 / :169-173：入向 ncm-ipv6-in = -16（AUDIO），出向 ncm-ipv6-out = -4（DISPLAY）。 */
internal fun ncmBridgeThreadPriority(inbound: Boolean): Int =
    if (inbound) {
        android.os.Process.THREAD_PRIORITY_AUDIO
    } else {
        android.os.Process.THREAD_PRIORITY_DISPLAY
    }

/** 参照实现 tp1：Process.setThreadPriority 包在 try/catch(Throwable) 里，设置失败只忽略。 */
private fun applyBridgeThreadPriority(inbound: Boolean) {
    try {
        android.os.Process.setThreadPriority(ncmBridgeThreadPriority(inbound))
    } catch (_: Throwable) {
    }
}
