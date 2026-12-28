package com.shilapi.xcertplay.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Binds TCP/UDP sockets to the Android `eth1` Network matching `localAddress` (reference implementation `p8.B()` + `yy`).
 */
class TboxEth1SocketBinder(
    context: Context,
    private val localAddress: InetAddress,
    private val onLog: (String) -> Unit,
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var lastMessage: String? = null

    @Synchronized
    @Suppress("DEPRECATION")
    fun findNetwork(): Network? {
        var matched: Network? = null
        val cm = connectivityManager
        if (cm != null) {
            val all = cm.allNetworks
            outer@ for (network in all) {
                val lp = cm.getLinkProperties(network)
                if (lp?.interfaceName == "eth1") {
                    for (linkAddress in lp.linkAddresses) {
                        if (linkAddress.address == localAddress) {
                            matched = network
                            break@outer
                        }
                    }
                }
            }
        }
        val msg = if (matched == null) {
            "eth1 has no matching Android Network; source-bind=$localAddress only; " +
                "policy return route remains unverified"
        } else {
            "control/discovery use eth1 Android Network=$matched source=$localAddress"
        }
        if (msg != lastMessage) {
            lastMessage = msg
            onLog(msg)
        }
        return matched
    }

    fun bindTcp(socket: Socket) {
        val network = findNetwork()
        network?.bindSocket(socket)
        socket.bind(InetSocketAddress(localAddress, 0))
    }

    fun bindUdp(socket: DatagramSocket) {
        val network = findNetwork()
        network?.bindSocket(socket)
        socket.bind(InetSocketAddress(localAddress, 0))
    }
}

/**
 * Directed unicast `_carplay-ctrl._tcp.local.` discovery for OEM TBOX `eth1` stations.
 * Ported 1:1 from reference implementation `ct3.java` + `t61.e()`.
 *
 * 应答解析与每站点实例表走 [TboxControlDns]（参照实现 `mt3` / `xx.h`）：实例表带 TTL 与上限，
 * 应答只回 PTR 时下一轮补问 SRV / TXT。
 */
class TboxControlDiscovery(
    private val readStations: () -> List<String>,
    private val bindUdp: (DatagramSocket) -> Unit,
    private val onEndpoint: (CarPlayBonjourEndpoint, Inet4Address) -> Unit,
    private val shouldStop: () -> Boolean,
    private val onLog: (String) -> Unit,
    private val budgetMillis: Long = DEFAULT_BUDGET_MILLIS,
    private val pollIntervalMillis: Long = DEFAULT_POLL_INTERVAL_MILLIS,
) : Closeable {
    private val lock = Any()
    private val txId = AtomicInteger((System.nanoTime() and 0x7FFF).toInt())

    @Volatile
    private var closed = false
    private var worker: Thread? = null
    private var activeSocket: DatagramSocket? = null

    fun start() {
        synchronized(lock) {
            check(!closed) { "TBOX discovery is closed" }
            if (worker != null) return
            val thread = Thread(::runLoop, "tbox-control-discovery").apply {
                isDaemon = true
                start()
            }
            worker = thread
        }
    }

    override fun close() {
        val thread: Thread?
        synchronized(lock) {
            closed = true
            runCatching { activeSocket?.close() }
            activeSocket = null
            thread = worker
            worker = null
            thread?.interrupt()
        }
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(500L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun isStopped(): Boolean =
        closed || Thread.currentThread().isInterrupted || shouldStop()

    private fun runLoop() {
        val deadlineMs = System.currentTimeMillis() + budgetMillis
        var lastCandidates: List<String>? = null
        // 参照实现 t61.e()：站点 → mt3 实例表。站点仍在候选名单里，表就一直在；离站即丢。
        val unresolvedByStation = LinkedHashMap<String, TboxControlInstanceTable>()
        while (!isStopped() && System.currentTimeMillis() < deadlineMs) {
            val stations = try {
                sanitizeStations(readStations())
            } catch (e: Exception) {
                onLog("station list unavailable failureClass=${e.javaClass.simpleName}")
                return
            }
            if (isStopped()) return
            if (stations != lastCandidates) {
                val label = if (stations.isEmpty()) "[none]" else stations.toString()
                onLog(
                    "station IPv4 candidates=$label; OEM list is cached and does not identify " +
                        "the selected iPhone",
                )
                for (ip in stations) {
                    val lastOctet = ip.substringAfterLast('.').toIntOrNull()
                    if (lastOctet != null && lastOctet in 150..200) {
                        onLog(
                            "candidate=$ip is in the firmware's isolated DHCP range; " +
                                "directed discovery cannot bypass that rule",
                        )
                    }
                }
                lastCandidates = stations
            }
            unresolvedByStation.keys.retainAll(stations.toSet())
            for (ip in stations) {
                if (isStopped() || System.currentTimeMillis() >= deadlineMs) return
                val addr = try {
                    InetAddress.getByName(ip) as? Inet4Address
                } catch (_: Exception) {
                    null
                } ?: continue
                queryStation(addr, unresolvedByStation, deadlineMs)
            }
            val remaining = deadlineMs - System.currentTimeMillis()
            if (isStopped() || remaining <= 0L) break
            try {
                Thread.sleep(minOf(pollIntervalMillis, remaining))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
        if (!isStopped()) {
            onLog(
                "directed discovery budget expired; no conclusion about firewall, " +
                    "iPhone off-link DNS policy or CarPlay reachability",
            )
        }
    }

    private fun queryStation(
        stationAddr: Inet4Address,
        unresolvedByStation: MutableMap<String, TboxControlInstanceTable>,
        overallDeadlineMs: Long,
    ) {
        val socket = DatagramSocket()
        try {
            synchronized(lock) {
                if (isStopped()) return
                activeSocket = socket
            }
            bindUdp(socket)
            if (isStopped()) return
            val id = (txId.incrementAndGet() and 0xFFFF).let { if (it < 1) 1 else it }
            val key = stationAddr.hostAddress ?: return
            val stationHost = key
            val table = unresolvedByStation.getOrPut(key) { TboxControlInstanceTable() }
            // 参照实现 mt3.c(id)：PTR 问题 + 对已知实例「缺 SRV 才问 SRV、缺 TXT 才问 TXT」
            val query = table.buildQuery(id) ?: return
            socket.connect(InetSocketAddress(stationAddr, MDNS_PORT))
            socket.send(DatagramPacket(query, query.size))
            val deadlineMs = minOf(overallDeadlineMs, System.currentTimeMillis() + QUERY_WINDOW_MILLIS)
            val buffer = ByteArray(MAX_PACKET_BYTES)
            for (i in 0 until MAX_RESPONSE_PACKETS) {
                val remaining = deadlineMs - System.currentTimeMillis()
                if (isStopped() || remaining <= 0L) break
                socket.soTimeout = maxOf(1L, remaining).toInt()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    break
                }
                if (packet.address == stationAddr && packet.port == MDNS_PORT) {
                    // 参照实现 mt3.a(data, len, txId)：严格解析、畸形整包丢弃，建表后列出端点（主机 = 站点地址）
                    val endpoints = table.apply(packet.data, packet.length, id, stationHost)
                    if (endpoints.isNotEmpty()) {
                        for (ep in endpoints) {
                            synchronized(lock) {
                                if (!isStopped()) {
                                    onEndpoint(
                                        CarPlayBonjourEndpoint(
                                            serviceName = ep.serviceName,
                                            host = ep.host,
                                            port = ep.port,
                                            bluetoothId = ep.bluetoothId,
                                        ),
                                        stationAddr,
                                    )
                                }
                            }
                        }
                        break
                    }
                }
            }
        } catch (e: IOException) {
            if (!isStopped()) {
                onLog(
                    "directed DNS candidate=${stationAddr.hostAddress} " +
                        "failureClass=${e.javaClass.simpleName}; not a connectivity verdict",
                )
            }
        } finally {
            synchronized(lock) {
                if (activeSocket === socket) activeSocket = null
            }
            runCatching { socket.close() }
        }
    }

    private fun sanitizeStations(raw: List<String>): List<String> {
        val unique = LinkedHashSet<String>()
        for (entry in raw) {
            val ip = entry.trim()
            if (isValidIpv4(ip)) {
                unique.add(ip)
                if (unique.size >= MAX_STATIONS) break
            }
        }
        return unique.toList()
    }

    private fun isValidIpv4(ip: String): Boolean {
        if (ip.isEmpty() || ip == "0.0.0.0" || ip.startsWith("127.")) return false
        val parts = ip.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val v = part.toIntOrNull()
            part.length in 1..3 && v != null && v in 0..255
        }
    }

    companion object {
        private const val MDNS_PORT = 5353
        private const val MAX_STATIONS = 16
        private const val MAX_PACKET_BYTES = 9_000
        private const val MAX_RESPONSE_PACKETS = 8
        private const val QUERY_WINDOW_MILLIS = 1_000L
        const val DEFAULT_BUDGET_MILLIS = 120_000L
        const val DEFAULT_POLL_INTERVAL_MILLIS = 4_000L
    }
}
