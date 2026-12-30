package com.shilapi.xcertplay.ui.settings

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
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
)

internal object InAppBluetoothPairingLogic {
    fun normalizeAndSort(items: List<BtDeviceItem>): List<BtDeviceItem> {
        val byMac = LinkedHashMap<String, BtDeviceItem>()
        for (item in items) {
            val mac = item.address.trim().uppercase()
            val name = item.name.trim()
            if (mac.isEmpty() || name.isEmpty()) continue
            val existing = byMac[mac]
            if (existing == null || item.bondState == BluetoothDevice.BOND_BONDED) {
                byMac[mac] = item.copy(name = name, address = mac)
            }
        }
        return byMac.values.sortedWith(
            compareByDescending<BtDeviceItem> { isLikelyIphone(it.name) }
                .thenBy { it.name.lowercase() },
        )
    }

    fun isLikelyIphone(name: String): Boolean {
        val low = name.lowercase()
        return low.contains("iphone") || low.contains("apple") || low.contains("ios")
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
    var btEnabled by remember { mutableStateOf(adapter?.isEnabled == true) }
    var scanning by remember { mutableStateOf(false) }
    var discoverableReady by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("正在准备车机蓝牙…") }
    var localName by remember { mutableStateOf(runCatching { adapter?.name }.getOrNull().orEmpty().ifBlank { "红旗车机" }) }
    val bondedList = remember { mutableStateListOf<BtDeviceItem>() }
    val discoveredList = remember { mutableStateListOf<BtDeviceItem>() }

    fun reloadBonded() {
        val raw = runCatching {
            adapter?.bondedDevices.orEmpty().map { dev ->
                BtDeviceItem(
                    name = runCatching { dev.name }.getOrNull().orEmpty().ifBlank { dev.address },
                    address = dev.address,
                    bondState = BluetoothDevice.BOND_BONDED,
                )
            }
        }.getOrDefault(emptyList())
        bondedList.clear()
        bondedList.addAll(InAppBluetoothPairingLogic.normalizeAndSort(raw))
        val bondedMacs = bondedList.map { it.address }.toSet()
        discoveredList.removeAll { it.address in bondedMacs }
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
            if (!ok) {
                statusMsg = "系统限制自动开蓝牙，请点击下方「系统蓝牙」手动开启"
            }
            return
        }
        btEnabled = true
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
            "正在扫描附近手机（iPhone 也可直接搜索「$localName」配对）"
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
                        val name = runCatching { dev.name }.getOrNull().orEmpty().trim()
                        val mac = dev.address?.uppercase().orEmpty()
                        if (name.isEmpty() || mac.isEmpty()) return
                        if (bondedList.any { it.address == mac }) return
                        val bond = runCatching { dev.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
                        val updated = InAppBluetoothPairingLogic.normalizeAndSort(
                            discoveredList.filterNot { it.address == mac } + BtDeviceItem(name, mac, bond),
                        )
                        discoveredList.clear()
                        discoveredList.addAll(updated)
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        scanning = false
                        statusMsg = if (discoveredList.isEmpty()) {
                            "未发现新的附近设备，可在 iPhone 蓝牙中直接搜索「$localName」"
                        } else {
                            "扫描完成，点击设备即可发起配对"
                        }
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
                                val updated = discoveredList.map {
                                    if (it.address == mac) it.copy(bondState = BluetoothDevice.BOND_BONDING) else it
                                }
                                discoveredList.clear()
                                discoveredList.addAll(updated)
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
                Text("蓝牙配对与设备选择", color = textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Spacer(Modifier.height(2.dp))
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
                if (scanning || !btEnabled) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                        color = accent,
                        trackColor = border,
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (bondedList.isNotEmpty()) {
                        item {
                            Text("已配对设备（点击立即连接）", color = textMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
                                    onClick = {
                                        runCatching {
                                            val dev = adapter?.getRemoteDevice(item.address)
                                            dev?.javaClass?.getMethod("removeBond")?.invoke(dev)
                                        }
                                        reloadBonded()
                                    },
                                ) {
                                    Text("移除", color = textMuted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    item {
                        HorizontalDivider(color = border, modifier = Modifier.padding(vertical = 2.dp))
                        Text("附近可配对设备", color = textMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (discoveredList.isEmpty()) {
                        item {
                            Text(
                                text = if (scanning) "正在搜索附近蓝牙设备…" else "暂未搜到新设备，请确认 iPhone 已打开「设置 → 蓝牙」页面",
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
}
