package com.shilapi.xcertplay.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.carup.car.wireless.ClusterManagedHotspotProvider
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

/**
 * 读一次托管热点。IO 线程里先看 ClusterManagedHotspotProvider.isAvailable —— 它优先认内置的热点自启 +
 * 内置 provider，兜底才看外部 provider；可用再 readOnce(appContext)。两个调用都要过 PackageManager /
 * ContentResolver，所以整段留在 IO 线程里做（由调用方保证）。
 */
internal fun readInstrumentHotspotOnce(appContext: Context?): InstrumentHotspotPrecheck.Raw {
    if (appContext == null) {
        return InstrumentHotspotPrecheck.Raw(
            available = false,
            ok = false,
            answered = false,
            ssid = null,
            reason = InstrumentHotspotPrecheck.Raw.NULL_CONTEXT,
        )
    }
    if (!ClusterManagedHotspotProvider.isAvailable(appContext)) {
        return InstrumentHotspotPrecheck.Raw(
            available = false,
            ok = false,
            answered = false,
            ssid = null,
            reason = null,
        )
    }
    val result = ClusterManagedHotspotProvider.readOnce(appContext)
    return rawOf(result)
}

/**
 * 把 provider 的结果原样搬成预检的输入，这里不做任何判定（判定都在 [InstrumentHotspotPrecheck.resolve]）。
 * 单独拆出来是为了能在 JVM 单测里真的跑：Result 是静态嵌套类，造它不会触发 ClusterManagedHotspotProvider
 * 的静态初始化（那里有 Uri.parse），而 readInstrumentHotspotOnce 要过 PackageManager，JVM 上跑不了。
 */
internal fun rawOf(result: ClusterManagedHotspotProvider.Result): InstrumentHotspotPrecheck.Raw =
    InstrumentHotspotPrecheck.Raw(
        available = true,
        ok = result.ok,
        answered = result.providerPresent,
        ssid = result.ssid,
        reason = result.reason,
    )

/** 参照实现 r10（字节码 107-117）：宿主已销毁或在收尾就别再碰界面。拿不到 Activity 时没有可判定的宿主，不拦。 */
internal fun hostActivityAlive(view: View?): Boolean {
    var context: Context? = view?.context
    repeat(8) {
        context = when (val current = context) {
            is Activity -> return !current.isDestroyed && !current.isFinishing
            is ContextWrapper -> current.baseContext
            else -> return true
        }
    }
    return true
}

/**
 * 「无线热点」区块在界面上时预检：进入区块、热点建好（[ready]）、应用设置后（[mode] 或 [autoAp] 变了）各跑一次。
 * 不按热点来源开关预检：第一句文案是给「没开热点自启」的用户看的，只在仪表热点模式下才预检的话，
 * 这句话永远显示不出来。
 *
 * 热点自启已开、车机热点还在拉起的那几秒（[InstrumentHotspotPrecheck.isStarting]）不读：这时读一定是不就绪，
 * 和主状态行「正在打开车机热点…」对不上。这段时间显示「正在检查 / 启动」；拉起失败（[autoApFailed]）则这一行
 * 不显示，主状态行和重试行已经说明了。等 [ready] 变真再读。
 * 结果只经 [InstrumentHotspotPrecheckSession.run] 带代际与宿主存活守卫回主线程写入。
 */
@Composable
internal fun rememberInstrumentHotspotPrecheck(
    mode: WirelessHotspotMode,
    autoAp: Boolean,
    ready: Boolean,
    autoApFailed: Boolean,
    appContext: Context?,
    view: View?,
): State<InstrumentHotspotState?> {
    val session = remember { InstrumentHotspotPrecheckSession() }
    val state = remember { mutableStateOf<InstrumentHotspotState?>(null) }
    LaunchedEffect(session, mode, autoAp, ready, autoApFailed, appContext) {
        if (InstrumentHotspotPrecheck.isStarting(autoAp, ready)) {
            session.invalidate()
            state.value = if (autoApFailed) null else InstrumentHotspotState.STARTING
        } else {
            session.run(
                hostAlive = { hostActivityAlive(view) },
                read = { readInstrumentHotspotOnce(appContext) },
                publish = { state.value = it },
            )
        }
    }
    DisposableEffect(session) {
        onDispose { session.invalidate() }
    }
    return state
}
