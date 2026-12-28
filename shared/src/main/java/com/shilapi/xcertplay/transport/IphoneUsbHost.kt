package com.shilapi.xcertplay.transport

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Exact Apple USB identities allowed by the deployment configuration. */
class IphoneUsbMatcher private constructor(
    private val allowedDevices: Set<UsbDeviceId>?,
    private val allowAnyAppleProduct: Boolean,
) {
    constructor(allowedDevices: Collection<UsbDeviceId>) : this(
        allowedDevices.toSet(),
        allowAnyAppleProduct = false,
    )

    init {
        require(allowedDevices == null || allowedDevices.isNotEmpty()) {
            "At least one iPhone USB identity is required when not using Apple-vendor discovery"
        }
        require(allowedDevices == null || allowedDevices.all { it.vendorId == APPLE_VENDOR_ID }) {
            "iPhone USB identities must use Apple vendor ID 0x${APPLE_VENDOR_ID.toString(16)}"
        }
    }

    fun matches(vendorId: Int, productId: Int): Boolean =
        if (allowAnyAppleProduct) vendorId == APPLE_VENDOR_ID
        else UsbDeviceId(vendorId, productId) in allowedDevices.orEmpty()

    companion object {
        /** Apple VID used by LIVI commit 0a3dcaa0bf30d5319506d0e47c7b0d46bc942ec3. */
        const val APPLE_VENDOR_ID = 0x05ac

        /** Discovers every Apple device, matching only the vendor ID confirmed by LIVI. */
        fun appleVendor(): IphoneUsbMatcher = IphoneUsbMatcher(null, allowAnyAppleProduct = true)
    }
}

/**
 * Android USB Host bring-up boundary for a configured iPhone identity.
 *
 * LIVI's fixed commit uses Apple vendor request `0x52`, value `0`, index `4`, and then selects
 * configuration `6`. The vendor request can make the iPhone re-enumerate. Android does not offer
 * Linux sysfs configuration control or a synchronous re-enumeration primitive, so this class
 * closes the first connection and requires the caller to receive, re-authorize, and pass the new
 * [UsbDevice] to [selectCarPlayConfigurationAsync]. All opens run on the supplied executor.
 */
class IphoneUsbHost(
    context: Context,
    private val usbManager: UsbManager,
    private val matcher: IphoneUsbMatcher,
    private val permissionAction: String = "${context.packageName}.IPHONE_USB_PERMISSION",
) {
    private val appContext = context.applicationContext

    sealed class PermissionRequest {
        data class AlreadyGranted(val device: UsbDevice) : PermissionRequest()
        data class Requested(val device: UsbDevice) : PermissionRequest()
    }

    sealed class PermissionResult {
        data class Granted(val device: UsbDevice) : PermissionResult()
        data class Denied(val device: UsbDevice) : PermissionResult()
    }

    sealed class TransitionResult {
        /** The connection was closed; wait for a new matching attached device before continuing. */
        data object ReenumerationRequested : TransitionResult()

        data class Failed(val error: IphoneUsbException) : TransitionResult()
    }

    sealed class Iap2SessionResult {
        data class Connected(val session: Iap2UsbSession) : Iap2SessionResult()
        data class Failed(val error: IphoneUsbException) : Iap2SessionResult()
    }

    private val inventorySignature = java.util.concurrent.atomic.AtomicReference<String>("")

    /**
     * 参照实现 rp1.a()（rp1.java:79-111）：设备清单签名变化时逐个打 "USB inventory name=… vid=0x… pid=0x…
     * interfaces=N [ids] matched=…"；清单为空打 "USB inventory empty"。仅在签名变化时记一次。
     */
    fun discover(): List<UsbDevice> {
        val all = usbManager.deviceList.values.toList()
        val signature = all.joinToString("|") { "${it.vendorId}:${it.productId}" }
        if (inventorySignature.getAndSet(signature) != signature) {
            if (all.isEmpty()) {
                Log.i("xcertplay-usb", "USB inventory empty")
            } else {
                for (device in all) {
                    val interfaces = (0 until device.interfaceCount).joinToString(",") { device.getInterface(it).id.toString() }
                    Log.i(
                        "xcertplay-usb",
                        "USB inventory name=${device.deviceName} vid=0x${Integer.toHexString(device.vendorId)} " +
                            "pid=0x${Integer.toHexString(device.productId)} interfaces=${device.interfaceCount} [$interfaces] " +
                            "matched=${matcher.matches(device.vendorId, device.productId)}",
                    )
                }
            }
        }
        return all.filter { matcher.matches(it.vendorId, it.productId) }
    }

    @Throws(IphoneUsbException::class)
    fun requestPermission(device: UsbDevice): PermissionRequest {
        requireConfiguredDevice(device)
        if (usbManager.hasPermission(device)) return PermissionRequest.AlreadyGranted(device)

        runCatching { com.carup.car.wireless.UsbMuxRetryHelper.armUsbAutoConfirm() }
        usbManager.requestPermission(device, permissionPendingIntent())
        return PermissionRequest.Requested(device)
    }

    /** Returns null for unrelated broadcasts, malformed results, or non-configured devices. */
    fun parsePermissionResult(intent: Intent): PermissionResult? {
        if (intent.action != permissionAction) return null
        val device = intent.usbDevice() ?: return null
        if (!matcher.matches(device.vendorId, device.productId)) return null
        return if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
            PermissionResult.Granted(device)
        } else {
            PermissionResult.Denied(device)
        }
    }

    /** Returns the new matching device after the vendor request caused Android USB re-enumeration. */
    fun parseAttachedDevice(intent: Intent): UsbDevice? {
        if (intent.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return null
        val device = intent.usbDevice() ?: return null
        return device.takeIf { matcher.matches(it.vendorId, it.productId) }
    }

    /** Register once for this host instance and close the returned handle to unregister it. */
    fun registerPermissionReceiver(onResult: (PermissionResult) -> Unit): Closeable =
        registerReceiver(IntentFilter(permissionAction), exported = false) {
            parsePermissionResult(it)?.let(onResult)
        }

    /** Register once for this host instance and close the returned handle to unregister it. */
    fun registerAttachReceiver(onAttached: (UsbDevice) -> Unit): Closeable =
        registerReceiver(IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED), exported = true) {
            parseAttachedDevice(it)?.let(onAttached)
        }

    /** Register once for this host instance and close the returned handle to unregister it. */
    fun registerDetachReceiver(onDetached: (UsbDevice) -> Unit): Closeable =
        registerReceiver(IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED), exported = true) { intent ->
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                val device = intent.usbDevice()
                if (device != null && matcher.matches(device.vendorId, device.productId)) {
                    onDetached(device)
                }
            }
        }

    /**
     * Sends the LIVI-evidenced vendor request then closes the connection before re-enumeration.
     * The callback is invoked from [executor].
     */
    fun requestCarPlayReenumerationAsync(
        device: UsbDevice,
        executor: Executor,
        callback: (TransitionResult) -> Unit,
    ) {
        executor.execute {
            callback(runTransition(device) { connection ->
                val response = ByteArray(VENDOR_RESPONSE_LENGTH)
                val transferred = connection.controlTransfer(
                    USB_VENDOR_DEVICE_IN,
                    CARPLAY_CONFIGURATION_REQUEST,
                    0,
                    CARPLAY_CONFIGURATION_INDEX,
                    response,
                    response.size,
                    CONTROL_TRANSFER_TIMEOUT_MILLIS,
                )
                if (transferred != response.size) {
                    throw IphoneUsbException.Protocol(
                        "CarPlay configuration request transferred $transferred of ${response.size} bytes",
                    )
                }
                TransitionResult.ReenumerationRequested
            })
        }
    }

    /**
     * Opens LIVI's USBMUX bulk pipe on the re-enumerated iPhone.
     *
     * This repeats CarPlay configuration selection on the newly opened Android connection and
     * claims the Apple USB Multiplexor interface, preferring the LIVI bulk pair 0x04/0x85.
     * After a successful callback, it owns the returned session and must close it. If the callback
     * throws, this method closes the session before propagating the callback failure.
     */
    fun openIap2UsbSessionAsync(
        device: UsbDevice,
        executor: Executor,
        callback: (Iap2SessionResult) -> Unit,
    ) {
        executor.execute {
            val result = try {
                Iap2SessionResult.Connected(openIap2UsbSession(device))
            } catch (error: IphoneUsbException) {
                Iap2SessionResult.Failed(error)
            } catch (error: SecurityException) {
                Iap2SessionResult.Failed(
                    IphoneUsbException.PermissionDenied("USB permission was denied", error),
                )
            } catch (error: RuntimeException) {
                Iap2SessionResult.Failed(
                    IphoneUsbException.DeviceUnavailable("iPhone USBMUX operation failed", error),
                )
            }
            try {
                callback(result)
            } catch (error: Throwable) {
                if (result is Iap2SessionResult.Connected) {
                    try {
                        result.session.close()
                    } catch (closeError: Throwable) {
                        error.addSuppressed(closeError)
                    }
                }
                throw error
            }
        }
    }

    private fun runTransition(
        device: UsbDevice,
        operation: (UsbDeviceConnection) -> TransitionResult,
    ): TransitionResult = try {
        requireConfiguredDevice(device)
        if (!usbManager.hasPermission(device)) {
            throw IphoneUsbException.PermissionDenied("USB permission has not been granted")
        }
        val connection = usbManager.openDevice(device)
            ?: throw IphoneUsbException.DeviceUnavailable("UsbManager could not open the iPhone")
        try {
            operation(connection)
        } finally {
            connection.close()
        }
    } catch (error: IphoneUsbException) {
        TransitionResult.Failed(error)
    } catch (error: SecurityException) {
        TransitionResult.Failed(IphoneUsbException.PermissionDenied("USB permission was denied", error))
    } catch (error: RuntimeException) {
        TransitionResult.Failed(IphoneUsbException.DeviceUnavailable("iPhone USB operation failed", error))
    }

    private fun openIap2UsbSession(device: UsbDevice): Iap2UsbSession {
        requireConfiguredDevice(device)
        if (!usbManager.hasPermission(device)) {
            throw IphoneUsbException.PermissionDenied("USB permission has not been granted")
        }
        var connection = usbManager.openDevice(device)
            ?: throw IphoneUsbException.DeviceUnavailable("UsbManager could not open the iPhone")
        var claimedInterface: UsbInterface? = null
        try {
            val configuration = IphoneCarPlayConfiguration.find(device)
                ?: throw IphoneUsbException.Protocol(
                    "Re-enumerated iPhone exposes no USBMUX CarPlay configuration",
                )
            connection = selectConfiguration(device, connection, configuration)
            val usbMux = IphoneCarPlayConfiguration.usbMuxInterface(configuration)
                ?: throw IphoneUsbException.Protocol("CarPlay configuration exposes no USBMUX interface")
            val endpoints = IphoneCarPlayConfiguration.usbMuxEndpoints(usbMux)
                ?: throw IphoneUsbException.Protocol("USBMUX interface exposes no bulk endpoint pair")
            Log.i(
                IphoneCarPlayConfiguration.TAG,
                "usbmux iface=${usbMux.id} alt=${usbMux.alternateSetting} " +
                    "out=0x${endpoints.first.address.toString(16)} in=0x${endpoints.second.address.toString(16)}",
            )
            // 参照实现 rp1（rp1.java:213-226）：claimInterface(force) 最多 5 次、间隔 60ms，仍失败直接抛错，
            // 不关闭再重开设备重试。
            if (!claimInterfaceWithRetry(connection, usbMux)) {
                throw IphoneUsbException.DeviceUnavailable("Android could not claim USBMUX interface ${usbMux.id}")
            }
            claimedInterface = usbMux
            return Iap2UsbSession(connection, endpoints.first, endpoints.second)
        } catch (error: Throwable) {
            if (claimedInterface != null) connection.releaseInterface(claimedInterface)
            connection.close()
            throw error
        }
    }

    /**
     * 参照实现 rp1.java:60-72,121-137：
     * 先 GET_CONFIGURATION（bmRequestType=0x80, bRequest=0x08）读当前配置号；
     * 已经等于目标配置就跳过 setConfiguration，避免每次有线连接都让 iPhone 重枚举。
     */
    private fun currentConfiguration(connection: UsbDeviceConnection): Int? {
        return try {
            val buf = ByteArray(1)
            val n = connection.controlTransfer(0x80, 0x08, 0, 0, buf, 1, CONTROL_TRANSFER_TIMEOUT_MILLIS)
            if (n == 1) buf[0].toInt() and 0xFF else null
        } catch (t: RuntimeException) {
            null
        }
    }

    /**
     * 参照实现 rp1.c() + eo2.o()：
     *  1) GET_CONFIGURATION 已是目标配置 → 跳过 setConfiguration；
     *  2) setConfiguration 成功 → 结束；
     *  3) 失败后若 GET_CONFIGURATION 仍 != 目标：对设备全部配置的全部接口 claimInterface(force=true)
     *     驱逐内核驱动（cdc_ncm/cdcether 等），有成功者则 close + openDevice 重开，再 setConfiguration，
     *     最后复查 GET_CONFIGURATION：仍不匹配且非空 → "Android could not select CarPlay USB configuration N; actual=M"。
     * 可能返回重开后的新 connection，调用方必须使用返回值。
     */
    private fun selectConfiguration(
        device: UsbDevice,
        connectionIn: UsbDeviceConnection,
        configuration: UsbConfiguration,
    ): UsbDeviceConnection {
        var connection = connectionIn
        val target = configuration.id
        val current = currentConfiguration(connection)
        if (current != null && current == target) {
            Log.i(
                IphoneCarPlayConfiguration.TAG,
                "iPhone already in CarPlay configuration $target; skipping setConfiguration",
            )
            return connection
        }
        if (connection.setConfiguration(configuration)) {
            Log.i(
                IphoneCarPlayConfiguration.TAG,
                "wired USB configuration select target=$target ok=true before=${current ?: "unknown"}",
            )
            return connection
        }
        val before = currentConfiguration(connection)
        if (before == null || before != target) {
            val detached = ArrayList<Int>()
            val seen = HashSet<Int>()
            try {
                for (ci in 0 until device.configurationCount) {
                    val cfg = device.getConfiguration(ci)
                    for (ii in 0 until cfg.interfaceCount) {
                        val iface = cfg.getInterface(ii)
                        if (seen.add(iface.id) && connection.claimInterface(iface, true)) {
                            detached.add(iface.id)
                        }
                    }
                }
            } catch (error: RuntimeException) {
                Log.w(IphoneCarPlayConfiguration.TAG, "USB interface claim for kernel driver detach failed", error)
            }
            if (detached.isNotEmpty()) {
                Log.i(
                    IphoneCarPlayConfiguration.TAG,
                    "wired USB configuration detached kernel drivers interfaces=" + detached.joinToString(","),
                )
                connection.close()
                connection = usbManager.openDevice(device)
                    ?: throw IphoneUsbException.DeviceUnavailable("UsbManager could not reopen the iPhone")
            }
            val ok = connection.setConfiguration(configuration)
            val after = currentConfiguration(connection)
            Log.i(
                IphoneCarPlayConfiguration.TAG,
                "wired USB configuration select target=$target ok=$ok before=${before ?: "unknown"} " +
                    "detached=${if (detached.isEmpty()) "none" else detached.joinToString(",")} " +
                    "after=${after ?: "unknown"}",
            )
            if (!ok && after != null && after != target) {
                throw IphoneUsbException.Protocol(
                    "Android could not select CarPlay USB configuration $target; actual=$after",
                )
            }
            return connection
        }
        Log.i(
            IphoneCarPlayConfiguration.TAG,
            "wired USB configuration select target=$target ok=false before=$before (already at target)",
        )
        return connection
    }

    private fun claimInterfaceWithRetry(connection: UsbDeviceConnection, usbInterface: UsbInterface): Boolean {
        repeat(USBMUX_CLAIM_ATTEMPTS) { attempt ->
            if (connection.claimInterface(usbInterface, true)) return true
            if (attempt + 1 < USBMUX_CLAIM_ATTEMPTS) {
                try {
                    Thread.sleep(USBMUX_CLAIM_RETRY_DELAY_MILLIS)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
        return false
    }

    private fun requireConfiguredDevice(device: UsbDevice) {
        if (!matcher.matches(device.vendorId, device.productId)) {
            throw IphoneUsbException.DeviceUnavailable("USB device is not a configured iPhone identity")
        }
    }

    private fun permissionPendingIntent(): PendingIntent {
        val intent = Intent(permissionAction).setPackage(appContext.packageName)
        return PendingIntent.getBroadcast(
            appContext,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun registerReceiver(filter: IntentFilter, exported: Boolean, onReceive: (Intent) -> Unit): Closeable {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onReceive(intent)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // 参照实现 rp1.e()：显式授权广播用 NOT_EXPORTED(4)，USB ATTACHED/DETACHED 用 EXPORTED(2)
            appContext.registerReceiver(
                receiver,
                filter,
                if (exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED,
            )
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        val registered = AtomicBoolean(true)
        return Closeable {
            if (registered.compareAndSet(true, false)) appContext.unregisterReceiver(receiver)
        }
    }

    private fun Intent.usbDevice(): UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }

    companion object {
        private const val USB_VENDOR_DEVICE_IN = 0xc0
        private const val CARPLAY_CONFIGURATION_REQUEST = 0x52
        private const val CARPLAY_CONFIGURATION_INDEX = 0x0004
        private const val VENDOR_RESPONSE_LENGTH = 1
        private const val CONTROL_TRANSFER_TIMEOUT_MILLIS = 1_000
    }

}

/**
 * A blocking, full-duplex USBMUX pipe. A null [read] result means only that its timeout elapsed.
 *
 * All operations must run off the Android main thread. The session does not parse iAP2 frames.
 */
class Iap2UsbSession internal constructor(
    private val connection: UsbDeviceConnection,
    private val outEndpoint: UsbEndpoint,
    private val inEndpoint: UsbEndpoint,
) : Closeable {
    private val stateLock = Any()
    private val readLock = Any()
    private val writeLock = Any()
    private var closed = false
    private var failure: IphoneUsbException? = null
    private var pendingRead: UsbRequest? = null
    private var preferredReadBytes: Int? = null

    fun write(data: ByteArray, timeoutMillis: Int) = synchronized(writeLock) {
        checkOpen()
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        if (data.isEmpty()) return@synchronized
        val transferred = connection.bulkTransfer(outEndpoint, data, data.size, timeoutMillis)
        if (transferred != data.size) {
            throw IphoneUsbException.DeviceUnavailable(
                "USBMUX write transferred $transferred of ${data.size} bytes",
            )
        }
    }

    /** Returns null only when no completed USB request arrives before [timeoutMillis]. */
    fun read(timeoutMillis: Long): ByteArray? {
        synchronized(readLock) {
            checkOpen()
            require(timeoutMillis > 0) { "timeoutMillis must be positive" }
            // 参照实现 yh1.f() + lm3.o()：每次读新建 UsbRequest；排队失败（lm3 内部按偏好尺寸逐级 16K→2K 回退）
            // 最多重建 2 次，第 3 次仍失败才抛 "Android could not queue USBMUX read request (...)"。
            var rebuilds = 0
            while (true) {
                val request = UsbRequest()
                var initialized = false
                var pending = false
                try {
                    if (!request.initialize(connection, inEndpoint)) {
                        throw IphoneUsbException.DeviceUnavailable(
                            "Android could not initialize USBMUX read request",
                        )
                    }
                    initialized = true
                    val buffer = ByteBuffer.allocateDirect(USB_READ_BUFFER_BYTES)
                    val outcome = synchronized(stateLock) {
                        checkOpenLocked()
                        pendingRead = request
                        pending = true
                        queueWithFallback(request, buffer)
                    }
                    if (!outcome.queued) {
                        if (pending) {
                            synchronized(stateLock) {
                                if (pendingRead === request) pendingRead = null
                            }
                            pending = false
                        }
                        if (rebuilds >= MAX_READ_REQUEST_REBUILDS) {
                            throw IphoneUsbException.DeviceUnavailable(
                                "Android could not queue USBMUX read request (api=${Build.VERSION.SDK_INT} " +
                                    "endpoint=${endpointHex(inEndpoint)} firstBytes=${outcome.firstBytes} " +
                                    "fallbackBytes=${outcome.fallbackBytes?.toString() ?: "not_attempted"})",
                            )
                        }
                        rebuilds++
                        Log.w(
                            IphoneCarPlayConfiguration.TAG,
                            "USBMUX read request rebuilt, USB/iAP2 link kept open (rebuilds=$rebuilds)",
                        )
                        continue
                    }
                    if (outcome.fallbackBytes != null) {
                        Log.w(
                            IphoneCarPlayConfiguration.TAG,
                            "USBMUX read queue compatibility fallback api=${Build.VERSION.SDK_INT} " +
                                "endpoint=${endpointHex(inEndpoint)} firstBytes=${outcome.firstBytes} " +
                                "fallbackBytes=${outcome.fallbackBytes}",
                        )
                    }
                    val data: ByteArray? = try {
                        val completed = connection.requestWait(timeoutMillis)
                        if (completed == null) {
                            throw failSession("Android returned no USBMUX read request")
                        }
                        if (completed !== request) {
                            throw failSession("Android completed an unexpected USB request")
                        }
                        readCompletedBytes(buffer)
                    } catch (_: TimeoutException) {
                        // 参照实现 yh1.b()：cancel 后短等排空；期间若已完成且有数据则返回迟到数据，否则 null（不判失败）
                        drainAfterTimeout(request, buffer)
                    }
                    return data
                } catch (error: IphoneUsbException) {
                    throw error
                } catch (error: RuntimeException) {
                    throw failSession("USBMUX read failed", error)
                } finally {
                    if (pending) {
                        synchronized(stateLock) {
                            if (pendingRead === request) pendingRead = null
                        }
                    }
                    if (initialized) runCatching { request.cancel() }
                    runCatching { request.close() }
                }
            }
        }
    }

    private class QueueOutcome(val queued: Boolean, val firstBytes: Int, val fallbackBytes: Int?)

    /**
     * 参照实现 lm3.o()：首选 min(剩余容量, 上次成功尺寸)；失败且容量>16K 且首试>2K 时
     * 从 16K（或首试的一半，最小 2K）逐级减半到 2K 重试，成功则记住该尺寸。
     */
    private fun queueWithFallback(request: UsbRequest, buffer: ByteBuffer): QueueOutcome {
        val capacity = buffer.capacity()
        val preferred = preferredReadBytes
        val first = if (preferred != null) minOf(capacity, preferred) else capacity
        buffer.limit(first)
        if (request.queue(buffer)) return QueueOutcome(true, first, null)
        if (capacity <= 16_384 || first <= 2_048) {
            buffer.limit(capacity)
            return QueueOutcome(false, first, null)
        }
        var fallback = if (first <= 16_384) maxOf(2_048, first / 2) else 16_384
        var lastTried = first
        while (fallback >= 2_048) {
            buffer.limit(fallback)
            if (request.queue(buffer)) {
                preferredReadBytes = fallback
                return QueueOutcome(true, first, fallback)
            }
            lastTried = fallback
            fallback /= 2
        }
        buffer.limit(capacity)
        return QueueOutcome(false, first, lastTried)
    }

    private fun readCompletedBytes(buffer: ByteBuffer): ByteArray {
        val length = buffer.position()
        val out = ByteArray(length)
        buffer.flip()
        buffer.get(out)
        return out
    }

    private fun drainAfterTimeout(request: UsbRequest, buffer: ByteBuffer): ByteArray? {
        val cancelled = runCatching { request.cancel() }.getOrDefault(false)
        val completed = try {
            connection.requestWait(if (!cancelled) 1_000L else 50L)
        } catch (_: TimeoutException) {
            return null
        }
        if (completed !== request || buffer.position() <= 0) return null
        return readCompletedBytes(buffer)
    }

    private fun endpointHex(endpoint: UsbEndpoint): String =
        "0x" + endpoint.address.toString(16)

    override fun close() {
        val requestToCancel = synchronized(stateLock) {
            if (closed) return
            closed = true
            pendingRead
        }
        requestToCancel?.cancel()
        connection.close()
    }

    private fun checkOpen() {
        synchronized(stateLock) { checkOpenLocked() }
    }

    private fun checkOpenLocked() {
        failure?.let { throw it }
        if (closed) throw IphoneUsbException.DeviceUnavailable("USBMUX session is closed")
    }

    private fun failSession(message: String, cause: Throwable? = null): IphoneUsbException.DeviceUnavailable {
        val error = IphoneUsbException.DeviceUnavailable(message, cause)
        synchronized(stateLock) {
            if (failure == null) failure = error
        }
        return error
    }

    private companion object {
        const val USB_READ_BUFFER_BYTES = 65_536
        const val MAX_READ_REQUEST_REBUILDS = 2
    }
}

/**
 * 参照实现 rp1.java:213-226：claimInterface(interface, true) 最多 5 次，前 4 次失败后各等 60ms；
 * 只有一轮，仍失败直接抛错，不关闭再重开设备重试。
 */
internal const val USBMUX_CLAIM_ATTEMPTS = 5
internal const val USBMUX_CLAIM_RETRY_DELAY_MILLIS = 60L

/** USB bring-up failures that precede iAP2 and are distinct from MFi I2C failures. */
sealed class IphoneUsbException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    class PermissionDenied(message: String, cause: Throwable? = null) : IphoneUsbException(message, cause)
    class DeviceUnavailable(message: String, cause: Throwable? = null) : IphoneUsbException(message, cause)
    class TimedOut(message: String, cause: Throwable? = null) : IphoneUsbException(message, cause)
    class Protocol(message: String) : IphoneUsbException(message)
}
