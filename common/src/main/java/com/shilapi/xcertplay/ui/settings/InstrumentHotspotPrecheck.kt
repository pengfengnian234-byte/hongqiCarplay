package com.shilapi.xcertplay.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * 托管热点预检的五种判定结果，外加一个过渡态。v2 是单 APK、自带内置热点 provider，不走参照实现双 APK 的
 * 「另装一个 App」那套提示。[STARTING] 是热点自启已开、车机热点还在拉起的那几秒。
 */
internal enum class InstrumentHotspotState { STARTING, AUTO_AP_OFF, CHECKING, READY, NOT_ENABLED, FAILED }

/**
 * 统一设置页「无线热点」区块的托管热点后台预检。纯逻辑，JVM 单测可测。
 *
 * 只收 [Raw] 这种原始值，不引用 ClusterManagedHotspotProvider.Result（它的类初始化带 android.net.Uri，
 * JVM 单测里加载不了）；读取与线程切换在 [InstrumentHotspotPrecheckSession] 和 Compose 适配层。
 */
internal object InstrumentHotspotPrecheck {

    /** 五句固定文案。 */
    const val TEXT_AUTO_AP_OFF = "热点自启未开启；开启后将在连接前自动同步热点配置，无需填写名称和密码。"
    const val TEXT_CHECKING = "正在检查托管热点；热点配置将在连接前自动同步…"
    const val TEXT_READY = "托管热点已就绪，连接前自动同步，无需填写名称和密码。"
    const val TEXT_NOT_ENABLED = "托管热点尚未启用，请确认车机 Wi-Fi / 热点自启已开启后重试连接。"
    const val TEXT_FAILED = "无法确认托管热点已就绪，请检查车机 Wi-Fi / 热点设置后重试连接。"

    /** 热点自启已开、车机热点还在拉起：这一行和主状态行「正在打开车机热点…」说的是同一件事。 */
    const val TEXT_STARTING = "正在检查 / 启动车机热点；就绪后连接前自动同步热点配置，无需填写名称和密码。"

    /**
     * 热点自启已开、车机热点还没建好。这段时间不去读托管热点：现在读一定是不就绪，
     * 显示成「托管热点尚未启用，请确认热点自启已开启」会和主状态行对不上。
     */
    fun isStarting(autoAp: Boolean, ready: Boolean): Boolean = autoAp && !ready

    /**
     * 一次预检拿到的原始值。[available] 是 ClusterManagedHotspotProvider.isAvailable(ctx)
     * （热点自启开着且内置 provider 在，或兜底到外部 provider）；其余三个同 readOnce(ctx) 的 Result。
     * [answered] 是 Result.providerPresent：provider 应答了（不是缺失或不可信）。
     */
    data class Raw(
        val available: Boolean,
        val ok: Boolean,
        val answered: Boolean,
        val ssid: String?,
        val reason: String?,
    ) {
        companion object {
            /** 没拿到 Context 时的 reason。 */
            const val NULL_CONTEXT = "null_context"

            /** 预检自己抛了异常时的 reason 前缀。 */
            const val PRECHECK_FAILED_PREFIX = "precheck_failed:"
        }
    }

    /**
     * provider 应答了、但热点还没就绪或名字是空的：「成功但为空」。
     * v2 的 readOnce 在这种情况下回的不是 ok=true + 空 ssid，而是 ok=false + providerPresent=true + 这两个 reason
     * （ClusterManagedHotspotProvider.parseManagedBundle）。
     */
    private val EMPTY_ANSWERS = setOf("not_ready", "empty_ssid")

    /**
     * 四种结果：
     *  - isAvailable 为假（热点自启未开且无外部 provider）→ [InstrumentHotspotState.AUTO_AP_OFF]
     *  - 成功且非空 → READY；成功但为空 → NOT_ENABLED；读取失败 → FAILED
     * 预检自己没读成（Context 为空、调用抛异常）排在最前面判成 FAILED：那不是「自启未开」，不能引导用户去开开关。
     */
    fun resolve(raw: Raw): InstrumentHotspotState = when {
        raw.reason == Raw.NULL_CONTEXT -> InstrumentHotspotState.FAILED
        raw.reason?.startsWith(Raw.PRECHECK_FAILED_PREFIX) == true -> InstrumentHotspotState.FAILED
        !raw.available -> InstrumentHotspotState.AUTO_AP_OFF
        raw.ok && !raw.ssid.isNullOrBlank() -> InstrumentHotspotState.READY
        raw.ok -> InstrumentHotspotState.NOT_ENABLED
        raw.answered && raw.reason in EMPTY_ANSWERS -> InstrumentHotspotState.NOT_ENABLED
        else -> InstrumentHotspotState.FAILED
    }

    fun text(state: InstrumentHotspotState): String = when (state) {
        InstrumentHotspotState.STARTING -> TEXT_STARTING
        InstrumentHotspotState.AUTO_AP_OFF -> TEXT_AUTO_AP_OFF
        InstrumentHotspotState.CHECKING -> TEXT_CHECKING
        InstrumentHotspotState.READY -> TEXT_READY
        InstrumentHotspotState.NOT_ENABLED -> TEXT_NOT_ENABLED
        InstrumentHotspotState.FAILED -> TEXT_FAILED
    }
}

/**
 * 一张设置界面生命周期内的预检会话：每跑一次换一代，上一代的结果回来时直接丢弃
 * （参照实现 r10，字节码 123-125 的 `gen == R2`）；宿主已销毁或在收尾也丢弃（r10，字节码 107-117）。
 * [run] 的状态读写都在调用线程上（主线程），只有 [read] 在 [io] 上执行，读完回到调用线程再发布。
 */
internal class InstrumentHotspotPrecheckSession(
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private var generation = 0

    /** 作废在途的读取（界面离开时调）。 */
    fun invalidate() {
        generation++
    }

    /**
     * 预检一次：先发「检查中」，IO 线程读托管热点，带代际与宿主存活守卫回到调用线程发布结果。
     * 读的过程抛了异常按「无法确认」发布；协程被取消则原样抛出，不发布。
     */
    suspend fun run(
        hostAlive: () -> Boolean,
        read: () -> InstrumentHotspotPrecheck.Raw,
        publish: (InstrumentHotspotState) -> Unit,
    ) {
        val ticket = ++generation
        publish(InstrumentHotspotState.CHECKING)
        val raw = try {
            runInterruptible(io) { read() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            InstrumentHotspotPrecheck.Raw(
                available = true,
                ok = false,
                answered = true,
                ssid = null,
                reason = InstrumentHotspotPrecheck.Raw.PRECHECK_FAILED_PREFIX + t.javaClass.simpleName,
            )
        }
        if (ticket != generation || !runCatching { hostAlive() }.getOrDefault(false)) {
            return
        }
        publish(InstrumentHotspotPrecheck.resolve(raw))
    }
}
