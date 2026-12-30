package com.shilapi.xcertplay.ui.settings

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

internal data class BtDeviceItem(
    val name: String,
    val address: String,
    val bondState: Int,
    val deviceClass: Int = BluetoothClass.Device.PHONE_SMART,
    val hasAppleCarPlayUuid: Boolean = false,
)

internal object InAppBluetoothPairingLogic {
    const val APPLE_IAP2_ACCESSORY_UUID = "00000000-deca-fade-deca-deafdecacafe"
    const val APPLE_IAP2_DEVICE_UUID = "00000000-deca-fade-deca-deafdecacaff"

    fun hasAppleUuid(uuids: Iterable<String>): Boolean =
        uuids.any { u ->
            val low = u.trim().lowercase()
            low == APPLE_IAP2_ACCESSORY_UUID || low == APPLE_IAP2_DEVICE_UUID
        }

    fun isPhoneDevice(item: BtDeviceItem): Boolean =
        item.deviceClass == BluetoothClass.Device.PHONE_SMART || item.hasAppleCarPlayUuid

    fun isIphoneCandidate(item: BtDeviceItem): Boolean =
        item.hasAppleCarPlayUuid || isLikelyIphone(item.name)

    fun filterAndSort(
        items: List<BtDeviceItem>,
        onlyIphone: Boolean,
        preferredBtMac: String = "",
    ): List<BtDeviceItem> {
        val pref = preferredBtMac.trim().uppercase()
        val byMac = LinkedHashMap<String, BtDeviceItem>()
        for (item in items) {
            val mac = item.address.trim().uppercase()
            val name = item.name.trim()
            if (mac.isEmpty() || name.isEmpty()) continue
            val keepAsPreferred = pref.isNotEmpty() && mac == pref
            if (!isPhoneDevice(item) && !keepAsPreferred) continue
            if (onlyIphone && !isIphoneCandidate(item) && !keepAsPreferred) continue
            val existing = byMac[mac]
            if (existing == null || item.bondState == BluetoothDevice.BOND_BONDED || item.hasAppleCarPlayUuid) {
                byMac[mac] = item.copy(
                    name = name,
                    address = mac,
                    hasAppleCarPlayUuid = item.hasAppleCarPlayUuid || (existing?.hasAppleCarPlayUuid == true),
                )
            }
        }
        return byMac.values.sortedWith(
            compareByDescending<BtDeviceItem> { pref.isNotEmpty() && it.address == pref }
                .thenByDescending { it.hasAppleCarPlayUuid }
                .thenByDescending { isLikelyIphone(it.name) }
                .thenBy { it.name.lowercase() },
        )
    }

    fun isLikelyIphone(name: String): Boolean {
        val low = name.lowercase()
        return low.contains("iphone") || low.contains("apple") || low.contains("ios") || low.contains("苹果")
    }
}

@SuppressLint("MissingPermission")
@Composable
fun InAppBluetoothPairingDialog(
    darkMode: Boolean,
    preferredBtMac: String,
    onSelectAndConnect: (String) -> Unit,
    onBondedListChanged: () -> Unit,
    onOpenSystemBluetooth: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val adapter = remember(ctx) {
        runCatching {
            val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
        }.getOrNull()
    }
    var onlyIphone by remember { mutableStateOf(true) }
    var btEnabled by remember { mutableStateOf(adapter?.isEnabled == true) }
    var btEnableFailed by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var discoverableReady by remember { mutableStateOf(false) }
    var pendingRemoveItem by remember { mutableStateOf<BtDeviceItem?>(null) }
    var statusMsg by remember { mutableStateOf("正在准备车机蓝牙…") }
    var localName by remember { mutableStateOf(runCatching { adapter?.name }.getOrNull().orEmpty().ifBlank { "红旗车机" }) }
    val rawBonded = remember { mutableStateListOf<BtDeviceItem>() }
    val rawDiscovered = remember { mutableStateListOf<BtDeviceItem>() }

    fun toBtItem(dev: BluetoothDevice, bondOverride: Int? = null): BtDeviceItem? {
        val mac = dev.address?.uppercase().orEmpty()
        val name = runCatching { dev.name }.getOrNull().orEmpty().trim()
        if (mac.isEmpty() || name.isEmpty()) return null
        val devClass = runCatching { dev.bluetoothClass?.deviceClass ?: 0 }.getOrDefault(0)
        val uuids = runCatching { dev.uuids?.map { it.uuid.toString() }.orEmpty() }.getOrDefault(emptyList())
        val bond = bondOverride ?: runCatching { dev.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
        return BtDeviceItem(
            name = name,
            address = mac,
            bondState = bond,
            deviceClass = devClass,
            hasAppleCarPlayUuid = InAppBluetoothPairingLogic.hasAppleUuid(uuids),
        )
    }

    fun reloadBonded() {
        val raw = runCatching {
            adapter?.bondedDevices.orEmpty().mapNotNull { dev ->
                toBtItem(dev, BluetoothDevice.BOND_BONDED)
            }
        }.getOrDefault(emptyList())
        rawBonded.clear()
        rawBonded.addAll(raw)
        val bondedMacs = raw.map { it.address }.toSet()
        rawDiscovered.removeAll { it.address in bondedMacs }
        onBondedListChanged()
    }

    fun enableDiscoverableAndScan() {
        val a = adapter ?: run {
            statusMsg = "当前设备不支持蓝牙适配器"
            return
        }
        if (!a.isEnabled) {
            statusMsg = "正在自动打开车机蓝牙…"
            @Suppress("DEPRECATION")
            val ok = runCatching { a.enable() }.getOrDefault(false)
            btEnableFailed = !ok
            if (!ok) {
                statusMsg = "系统限制自动开蓝牙，请点击下方「系统蓝牙」手动开启"
            }
            return
        }
        btEnabled = true
        btEnableFailed = false
        localName = runCatching { a.name }.getOrNull().orEmpty().ifBlank { "红旗车机" }
        // Android 9 车机直接通过 BLUETOOTH_ADMIN 设为 120 秒可被手机发现，无需跳出系统界面
        val setScanOk = runCatching {
            val m = a.javaClass.getMethod("setScanMode", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            m.invoke(a, BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE, 120) as? Boolean ?: true
        }.getOrElse {
            runCatching {
                val m = a.javaClass.getMethod("setScanMode", Int::class.javaPrimitiveType)
                m.invoke(a, BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE) as? Boolean ?: true
            }.getOrDefault(false)
        }
        discoverableReady = setScanOk
        reloadBonded()
        runCatching {
            if (a.isDiscovering) a.cancelDiscovery()
            scanning = a.startDiscovery()
        }.onFailure {
            Log.w("InAppBtPairing", "startDiscovery failed: ${it.message}")
            scanning = false
        }
        statusMsg = if (scanning) {
            "正在扫描附近 iPhone（也可在手机蓝牙中直接搜索「$localName」配对）"
        } else {
            "请在 iPhone 蓝牙中搜索「$localName」进行配对"
        }
    }

    DisposableEffect(ctx, adapter) {
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        val st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                        btEnabled = (st == BluetoothAdapter.STATE_ON)
                        if (st == BluetoothAdapter.STATE_ON) {
                            enableDiscoverableAndScan()
                        } else if (st == BluetoothAdapter.STATE_OFF) {
                            scanning = false
                            statusMsg = "车机蓝牙已关闭"
                        }
                    }
                    BluetoothDevice.ACTION_FOUND -> {
                        val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        } ?: return
                        val item = toBtItem(dev) ?: return
                        if (rawBonded.any { it.address == item.address }) return
                        val updated = rawDiscovered.filterNot { it.address == item.address } + item
                        rawDiscovered.clear()
                        rawDiscovered.addAll(updated)
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        scanning = false
                        statusMsg = "扫描完成，点击设备即可发起配对"
                    }
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        } ?: return
                        val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                        val mac = dev.address?.uppercase().orEmpty()
                        val name = runCatching { dev.name }.getOrNull().orEmpty().ifBlank { mac }
                        when (state) {
                            BluetoothDevice.BOND_BONDING -> {
                                statusMsg = "正在与「$name」配对，请在弹窗确认配对码…"
                                val updated = rawDiscovered.map {
                                    if (it.address == mac) it.copy(bondState = BluetoothDevice.BOND_BONDING) else it
                                }
                                rawDiscovered.clear()
                                rawDiscovered.addAll(updated)
                            }
                            BluetoothDevice.BOND_BONDED -> {
                                statusMsg = "「$name」配对成功，正在自动连接 CarPlay…"
                                reloadBonded()
                                onSelectAndConnect(mac)
                                onDismiss()
                            }
                            BluetoothDevice.BOND_NONE -> {
                                statusMsg = "配对未完成或已取消，可重新点击设备重试"
                                reloadBonded()
                            }
                        }
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, filter)
        }
        onDispose {
            runCatching { ctx.unregisterReceiver(receiver) }
            runCatching {
                if (adapter?.isDiscovering == true) adapter.cancelDiscovery()
            }
        }
    }

    LaunchedEffect(Unit) {
        enableDiscoverableAndScan()
        if (adapter != null && !adapter.isEnabled) {
            delay(1500L)
            if (adapter.isEnabled) {
                enableDiscoverableAndScan()
            }
        }
    }

    val bondedList = InAppBluetoothPairingLogic.filterAndSort(rawBonded, onlyIphone, preferredBtMac)
    val discoveredList = InAppBluetoothPairingLogic.filterAndSort(rawDiscovered, onlyIphone, preferredBtMac)

    val bg = if (darkMode) Color(0xFF1A1922) else Color(0xFFFAF9FD)
    val cardBg = if (darkMode) Color(0xFF252431) else Color(0xFFF2F0F8)
    val border = if (darkMode) Color(0xFF39374A) else Color(0xFFE1DCEB)
    val textPrimary = if (darkMode) Color(0xFFF4F3F8) else Color(0xFF1B1924)
    val textMuted = if (darkMode) Color(0xFFA29FB3) else Color(0xFF6B667A)
    val accent = if (darkMode) Color(0xFFA78BFA) else Color(0xFF6D28D9)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = bg,
        title = {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("蓝牙配对与设备选择", color = textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(cardBg)
                            .border(1.dp, border, RoundedCornerShape(16.dp))
                            .padding(2.dp),
                    ) {
                        listOf(true to "仅看 iPhone", false to "全部手机").forEach { (flag, label) ->
                            val active = (onlyIphone == flag)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (active) accent else Color.Transparent)
                                    .clickable { onlyIphone = flag }
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = label,
                                    color = if (active) Color.White else textMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "车机蓝牙名：$localName" + if (discoverableReady) "（已开启可被发现）" else "",
                    color = accent,
                    fontSize = 12.5.sp,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(statusMsg, color = textMuted, fontSize = 12.5.sp, lineHeight = 17.sp)
                if (scanning || (!btEnabled && !btEnableFailed)) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                        color = accent,
                        trackColor = border,
                    )
                }
                val hiddenPhoneCount = if (onlyIphone) {
                    InAppBluetoothPairingLogic.filterAndSort(rawDiscovered, onlyIphone = false, preferredBtMac = preferredBtMac).size - discoveredList.size
                } else {
                    0
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (bondedList.isNotEmpty()) {
                        item {
                            Text(
                                text = if (onlyIphone) "已配对 iPhone（点击立即连接）" else "已配对手机（点击立即连接）",
                                color = textMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        items(bondedList, key = { "b_${it.address}" }) { item ->
                            val isSelected = preferredBtMac.equals(item.address, ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(cardBg)
                                    .border(1.dp, if (isSelected) accent else border, RoundedCornerShape(10.dp))
                                    .clickable {
                                        onSelectAndConnect(item.address)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.name, color = textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(if (isSelected) "当前首选 · 点击连接" else "点击设为首选并连接", color = if (isSelected) accent else textMuted, fontSize = 11.5.sp)
                                }
                                TextButton(
                                    onClick = { pendingRemoveItem = item },
                                ) {
                                    Text("移除", color = textMuted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    item {
                        HorizontalDivider(color = border, modifier = Modifier.padding(vertical = 2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (onlyIphone) "附近可配对 iPhone" else "附近可配对手机",
                                color = textMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (hiddenPhoneCount > 0) {
                                Text(
                                    text = "已隐藏 $hiddenPhoneCount 台其他手机 · 点击显示",
                                    color = accent,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.clickable { onlyIphone = false },
                                )
                            }
                        }
                    }
                    if (discoveredList.isEmpty()) {
                        item {
                            Text(
                                text = when {
                                    scanning -> "正在搜索附近手机…"
                                    onlyIphone -> "暂未搜到新 iPhone；若手机改过不含 iPhone 的名字，可点右上角「全部手机」"
                                    else -> "暂未搜到新手机，请确认 iPhone 已打开「设置 → 蓝牙」页面"
                                },
                                color = textMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    } else {
                        items(discoveredList, key = { "d_${it.address}" }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(cardBg)
                                    .border(1.dp, border, RoundedCornerShape(10.dp))
                                    .clickable {
                                        val a = adapter ?: return@clickable
                                        runCatching {
                                            if (a.isDiscovering) a.cancelDiscovery()
                                            scanning = false
                                            val dev = a.getRemoteDevice(item.address)
                                            val started = dev.createBond()
                                            statusMsg = if (started) "正在向「${item.name}」发起配对…" else "发起配对失败，请重试"
                                        }.onFailure {
                                            statusMsg = "发起配对异常：${it.message}"
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.name, color = textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(item.address, color = textMuted, fontSize = 11.sp)
                                }
                                Text(
                                    text = if (item.bondState == BluetoothDevice.BOND_BONDING) "配对中…" else "配对",
                                    color = accent,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    onDismiss()
                    onOpenSystemBluetooth()
                }) {
                    Text("系统蓝牙", color = textMuted)
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = textMuted)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { enableDiscoverableAndScan() }) {
                Text(if (scanning) "重新扫描" else "扫描设备", color = accent, fontWeight = FontWeight.Bold)
            }
        },
    )

    pendingRemoveItem?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingRemoveItem = null },
            containerColor = bg,
            title = { Text("移除已配对设备？", color = textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Text(
                    "确定取消「${target.name}」的蓝牙配对吗？移除后下次需重新配对才能无线连接。",
                    color = textMuted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveItem = null }) {
                    Text("取消", color = textMuted)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoveItem = null
                        val removedOk = runCatching {
                            val dev = adapter?.getRemoteDevice(target.address)
                            dev?.javaClass?.getMethod("removeBond")?.invoke(dev) as? Boolean ?: true
                        }.getOrDefault(false)
                        if (preferredBtMac.equals(target.address, ignoreCase = true)) {
                            com.carup.car.hs5.Hs5DevicePolicy.savePreferredBtMac(ctx, "")
                        }
                        statusMsg = if (removedOk) "已移除「${target.name}」的蓝牙配对" else "移除失败，请在系统蓝牙中取消配对"
                        reloadBonded()
                    },
                ) {
                    Text("确认移除", color = accent, fontWeight = FontWeight.Bold)
                }
            },
        )
    }
}
