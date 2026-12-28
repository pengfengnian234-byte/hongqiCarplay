package com.shilapi.xcertplay.network

import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 参照实现 `CarPlayVpnService` 的附着簿记，从 Service 里拆出来，JVM 单测可以直接驱动。
 *
 * 字段对应参照实现 `Y`（[active]）、`h0`（[generation]）、`e0`（[listener]）、`g0`（[tunnel]）。
 * 调用方持锁，这里不再加锁。
 *
 * - [releaseBridgeOnly] 是参照实现 `d()`（CarPlayVpnService.java:176-195）在有 tun 时走的那一支：
 *   `h0++`、关桥、关会话；`Y`、监听、tun 都留着，下次有线 attach 直接复用。
 * - [releaseFully] 是参照实现 `h()`（`:256-276`）：`h0++`、`Y` 置 false、关监听（不吞异常）、
 *   关会话、关桥、关 tun。无线 attach 前的替换（`b()`）走的也是它。
 */
internal class VpnAttachmentState<T : Closeable, L : Closeable>(
    private val closeSessions: () -> Unit,
    private val closeBridge: () -> Unit,
) {
    val active = AtomicBoolean(false)

    @Volatile
    var generation: Int = 0
        private set

    @Volatile
    var listener: L? = null

    @Volatile
    var tunnel: T? = null
        private set

    @Volatile
    var tunnelLinkLocal: String? = null
        private set

    /** 附着开始：`Y` 置真并推进 `h0`，返回新的附着代际。 */
    fun beginAttachment(): Int {
        active.set(true)
        generation += 1
        return generation
    }

    /** `establish()` 成功后登记 tun。 */
    fun tunnelEstablished(tunnel: T, linkLocal: String) {
        this.tunnel = tunnel
        tunnelLinkLocal = linkLocal
    }

    fun isCurrent(generation: Int): Boolean = generation == this.generation

    /** 参照实现 `d()`：只关桥与会话（`h0++`），`Y`、监听、tun 都留着。 */
    fun releaseBridgeOnly() {
        generation += 1
        closeBridge()
        closeSessions()
    }

    /**
     * 参照实现 `h()`：整份释放，`Y` 置 false，顺序是监听 → 会话 → 桥 → tun。
     * 关监听 / 关 tun 的异常原样上抛，中断后续清理。
     */
    fun releaseFully() {
        generation += 1
        active.set(false)
        listener?.close()
        listener = null
        closeSessions()
        closeBridge()
        tunnel?.close()
        tunnel = null
        tunnelLinkLocal = null
    }
}

/**
 * 参照实现 `CarPlayVpnService.java:62-77`：tun 与监听 socket 都在，且监听的绑定地址等于本次请求的
 * 链路本地地址（按 [InetAddress] 比较，`fe80::1` 与 `fe80:0:0:0:0:0:0:1` 视为相同）才复用现有 tun；
 * 任一条不成立就整份释放后重新 `establish()`。
 */
internal fun shouldReuseVpnTunnel(
    tunnel: Closeable?,
    listenerBoundTo: InetAddress?,
    requestedLinkLocal: String?,
): Boolean {
    if (tunnel == null || listenerBoundTo == null || requestedLinkLocal == null) return false
    val requested = try {
        InetAddress.getByName(requestedLinkLocal)
    } catch (_: Exception) {
        return false
    }
    return listenerBoundTo == requested
}
