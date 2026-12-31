package com.shilapi.xcertplay.ui.home

import com.shilapi.xcertplay.HandshakeTimeline
import java.util.Locale

/**
 * Legacy CarUp (`phase59-wireless`) connection step progress and structured error-code mapping.
 * Translates raw controller/transport/AP strings and [HandshakeTimeline] snapshots into
 * user-friendly Chinese step diagnostics (`WD-*`, `WL-*`, `HS-*`, `BT-*`, `AU-*`, `CX-LOST`).
 */
object CarUpConnectionErrorMapper {

    enum class TransportKind {
        WIRED,
        WIRELESS,
    }

    data class StepSpec(
        val index: Int,
        val id: String,
        val title: String,
        val detail: String,
    )

    data class StepProgress(
        val transport: TransportKind,
        val currentStep: Int,
        val totalSteps: Int,
        val stepId: String,
        val stepTitle: String,
        val stepDetail: String,
    )

    data class MappedConnectionError(
        val code: String,
        val title: String,
        val reason: String,
        val nextHint: String,
        val stepNumber: Int,
        val totalSteps: Int,
        val transport: TransportKind,
        val rawDetail: String,
    )

    data class HomeConnectionSummary(
        val headline: String,
        val subtitle: String,
        val nextHint: String?,
        val errorCode: String?,
        val isError: Boolean,
        val stepProgress: StepProgress?,
        val mappedError: MappedConnectionError?,
    )

    private data class ErrorSpec(
        val code: String,
        val title: String,
        val reason: String,
        val nextHint: String,
        val stepNumber: Int,
        val transport: TransportKind,
    )

    val WIRED_STEPS: List<StepSpec> = listOf(
        StepSpec(1, "wd_usb", "USB 口已就绪", "USB 主机可用，能列出 USB 设备"),
        StepSpec(2, "wd_mfi", "MFi 认证源就绪", "认证模块可用"),
        StepSpec(3, "wd_found", "已搜到 iPhone", "iPhone 已出现在 USB 上"),
        StepSpec(4, "wd_prompt", "USB 授权框已出现", "系统授权框已弹出（之前已允许则不需要）"),
        StepSpec(5, "wd_allowed", "USB 已允许", "在弹框点「确定」（可勾选默认）"),
        StepSpec(6, "wd_permission", "USB 权限已生效", "系统已确认权限，能读取 iPhone 的 USB 配置"),
        StepSpec(7, "wd_switch", "切换指令已被 iPhone 接受", "iPhone 已接受切换到 CarPlay USB 配置"),
        StepSpec(8, "wd_carplay", "iPhone 已以 CarPlay 模式接入", "iPhone 以 CarPlay 配置出现"),
        StepSpec(9, "wd_config", "配置完整", "iAP2 与 NCM 接口齐全并已打开"),
        StepSpec(10, "wd_unlocked", "iPhone 已解锁", "解锁后自动继续"),
        StepSpec(11, "wd_trusted", "iPhone 已点信任", "首次连接需在 iPhone 上点「信任」"),
        StepSpec(12, "wd_trust_saved", "信任已保存", "配对结果已保存或已核对"),
        StepSpec(13, "wd_control", "控制通道已就绪", "iAP2 已打开，链路协商完成"),
        StepSpec(14, "wd_transport", "画面传输通道就绪", "NCM/VPN 已启用"),
        StepSpec(15, "wd_address", "网络地址就绪", "链路地址已配置"),
        StepSpec(16, "wd_identified", "能力声明完成", "iPhone 已确认能力声明"),
        StepSpec(17, "wd_cert", "证书已交换", "iPhone 已收到证书并发来挑战"),
        StepSpec(18, "wd_identity", "身份已确认", "签名应答已到位，身份已核验"),
        StepSpec(19, "wd_auth", "认证已通过", "iPhone 已接受认证"),
        StepSpec(20, "wd_discoverable", "可被发现", "服务已在监听，并已告诉 iPhone"),
        StepSpec(21, "wd_session", "会话已启动", "CarPlay 会话已建立"),
        StepSpec(22, "wd_data", "已收到画面", "画面数据已到达"),
        StepSpec(23, "wd_picture", "画面已显示", "已解码并上屏"),
    )

    val WIRELESS_STEPS: List<StepSpec> = listOf(
        StepSpec(1, "wl_mfi", "MFi 认证源就绪", "认证模块可用"),
        StepSpec(2, "wl_wifi", "Wi-Fi 可用", "车机 Wi-Fi 能开热点或 Wi-Fi Direct"),
        StepSpec(3, "wl_hotspot", "车机 Wi-Fi 已就绪", "热点或 Wi-Fi Direct 已就绪"),
        StepSpec(4, "wl_car_bt", "车机自带蓝牙可用", "车机自带蓝牙已验证"),
        StepSpec(5, "wl_usb_switch", "已改用外置蓝牙", "必选外置蓝牙路线"),
        StepSpec(6, "wl_usb_port", "USB 口已就绪", "USB 可用（外置蓝牙路线）"),
        StepSpec(7, "wl_dongle", "已认出接收器", "外置蓝牙接收器已找到"),
        StepSpec(8, "wl_dongle_prompt", "接收器授权框已出现", "系统授权框已弹出"),
        StepSpec(9, "wl_dongle_allowed", "接收器已允许", "在弹框点「确定」"),
        StepSpec(10, "wl_dongle_permission", "接收器权限已生效", "系统已确认，接收器已打开"),
        StepSpec(11, "wl_dongle_io", "接收器可收发", "控制器应答正常"),
        StepSpec(12, "wl_port", "CarPlay 入口就绪", "AirPlay 端口已在监听"),
        StepSpec(13, "wl_bonjour", "已公布服务", "Bonjour 已在车机 Wi-Fi 上广播"),
        StepSpec(14, "wl_pair_prompt", "配对码已出现", "首次配对时 iPhone 和车机显示同一配对码"),
        StepSpec(15, "wl_pair_confirmed", "iPhone 已确认配对", "在 iPhone 上点「配对」"),
        StepSpec(16, "wl_paired", "配对成功", "已记住这台 iPhone"),
        StepSpec(17, "wl_target", "已选定 iPhone", "要呼叫的是已配对的这台 iPhone"),
        StepSpec(18, "wl_answered", "iPhone 已应答", "蓝牙链路已建立"),
        StepSpec(19, "wl_recognised", "已认出 iPhone", "支持 CarPlay · 设备已核验"),
        StepSpec(20, "wl_bt_channel", "CarPlay 蓝牙通道已通", "RFCOMM / iAP2 已连通"),
        StepSpec(21, "wl_link", "链路协商完成", "iPhone 已完成 iAP2 链路同步"),
        StepSpec(22, "wl_id_request", "iPhone 已请求能力声明", "收到 iPhone 的 StartIdentification"),
        StepSpec(23, "wl_identified", "能力声明已确认", "iPhone 已确认能力声明"),
        StepSpec(24, "wl_cert_request", "iPhone 已请求证书", "收到 iPhone 的证书请求"),
        StepSpec(25, "wl_cert_received", "iPhone 已收到证书", "iPhone 已发来质询"),
        StepSpec(26, "wl_identity", "身份已确认", "签名应答已到位，身份已核验"),
        StepSpec(27, "wl_auth", "认证已通过", "iPhone 已接受认证"),
        StepSpec(28, "wl_car_confirmed", "车机已确认可用", "车机已就绪并订阅"),
        StepSpec(29, "wl_asked", "iPhone 已询问无线 CarPlay", "iPhone 上会问是否使用无线 CarPlay"),
        StepSpec(30, "wl_allowed", "已在 iPhone 上允许", "已在 iPhone 上允许无线 CarPlay"),
        StepSpec(31, "wl_wifi_request", "iPhone 已请求 Wi-Fi 信息", "收到 0x5702 请求，准备发送热点凭据"),
        StepSpec(32, "wl_join_ready", "加入通道已就绪", "热点名称和密码已发给 iPhone"),
        StepSpec(33, "wl_wifi_received", "iPhone 已收到 Wi-Fi 信息", "iPhone 已准备接入车机网络"),
        StepSpec(34, "wl_joined", "iPhone 已加入本网", "iPhone 已连上车机 Wi-Fi"),
        StepSpec(35, "wl_dti", "已记住设备标识", "已匹配 DeviceTransportIdentifier"),
        StepSpec(36, "wl_found_car", "iPhone 已找到车机", "iPhone 已连接 AirPlay 入口"),
        StepSpec(37, "wl_picture", "画面已显示", "会话已起，画面已上屏"),
    )

    private val ERROR_CATALOG: Map<String, ErrorSpec> = listOf(
        // Wired errors
        ErrorSpec(
            "WD-02-MFI-PERM", "认证模块的 USB 弹框没有回应",
            "系统询问是否允许红旗车联使用 USB 认证模块，但超时没有回应或认证读取失败。",
            "检查 MFi 认证模块或本地证书设置，拔插后重试。", 2, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-03-ABSENT", "USB 口上还没有发现 iPhone",
            "未检测到苹果设备接入 USB 接口。",
            "请使用支持数据传输的 USB 线连接 iPhone，或更换另一个 USB 口。", 3, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-05-PERM-WAIT", "请在车机上允许 USB",
            "iPhone 已接上，Android 正等待你确认红旗车联可以使用该 USB 设备。",
            "在弹框里勾选「默认情况下用于该 USB 设备」，再点「确定」。", 5, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-05-PERM-DENY", "没有允许 USB 权限",
            "系统 USB 授权弹框被拒绝或取消，红旗车联无法读取 iPhone。",
            "拔下 iPhone 再插上，或在弹框中点「确定」授予 USB 权限。", 5, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-05-PERM-NOANSWER", "USB 授权弹框没有回应",
            "USB 授权弹框长时间未响应，系统已取消本次等待。",
            "弹框如果还在请点「确定」；否则拔下 iPhone 重新插上。", 5, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-06-USB-HELD", "别的应用正在占用 iPhone 的 USB",
            "车机自带互联或其他应用占用了 iPhone USB 接口，红旗车联未能接管。",
            "关闭车机自带互联等占用 USB 的应用，然后拔下 iPhone 重插。", 6, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-08-MODE", "iPhone 没有切换到 CarPlay 模式",
            "iPhone 停在普通 USB 模式，可能被访问限制拦截或线材接触不稳。",
            "解锁 iPhone，检查「设置 › 通用 › CarPlay」与屏幕使用时间限制后重插。", 8, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-09-CFG-HELD", "iPhone 的 CarPlay 接口被占用或未完整打开",
            "USB 数据通道未能同时打开 iAP2 与 NCM 接口。",
            "关闭其他互联应用后拔下数据线重新插入。", 9, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-10-LOCKED", "iPhone 处于锁屏状态",
            "iPhone 在锁屏状态下不允许建立新的有线 CarPlay 信任与数据通道。",
            "请先解锁 iPhone 屏幕。", 10, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-11-TRUST-WAIT", "请在 iPhone 上点「信任」",
            "这台 iPhone 首次连接本车，需要用户在手机屏幕上确认信任。",
            "解锁 iPhone，在弹出的提示里点「信任」并输入锁屏密码。", 11, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-11-TRUST-DENY", "iPhone 没有信任这台车",
            "iPhone 上的「信任」提示被拒绝，或配对记录失效。",
            "拔下 iPhone 再插上，在手机提示里点「信任」。", 11, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-14-NCM", "USB 网络（NCM）没有建立",
            "iPhone 已接通控制通道，但用于传画面的 USB 网卡未能起来。",
            "等待自动重试；若持续失败请拔下 iPhone 换一根原装数据线重插。", 14, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-14-VPN-WAIT", "请允许有线投屏的本地 VPN 授权",
            "有线 CarPlay 借用 Android 本地 VPN 虚拟网卡转发画面，不连外网。",
            "在系统弹出的 VPN 连接请求中点「确定」。", 14, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-14-VPN-DENY", "没有允许 VPN 连接",
            "VPN 授权被拒绝，有线 CarPlay 无法建立 NCM 画面传输通道。",
            "点击重连，并在系统弹出的 VPN 授权框中点「确定」。", 14, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-14-VPN-GRANT", "有线授权没有开启成功",
            "本地 VPN 通道未能建立，或没有系统 ADB/授权权限自动通过 VPN。",
            "在连接时批准系统 VPN 授权框，或开启网络 ADB 后重试；也可改用无线模式。", 14, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-14-TUN-STUCK", "上次连接的画面通道还没释放",
            "Android 系统还没释放上一次有线 VPN/TUN 通道，新通道暂时打不开。",
            "等待数秒重试；如仍卡住可重启车机后重新连接。", 14, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-21-NO-TCP", "iPhone 没有发起有线 CarPlay 连接",
            "USB、信任和传输通道已就绪，但 iPhone 迟迟未向 7000 端口发起连接。",
            "拔下 iPhone 再插一次，并确认 iPhone 已允许本车使用 CarPlay。", 21, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-23-NODATA", "有线会话已建，但一直没有收到画面数据",
            "AirPlay 会话已启动，但 iPhone 尚未发送视频帧或编码推流卡住。",
            "关闭重连一次，或在「高级设置 → 画面显示」中关闭 H.265 尝试 30fps。", 23, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-23-DECODE", "收到了有线画面数据，但解码器未能出帧",
            "车机硬件解码器无法正常解出当前格式的画面流。",
            "请在「高级设置 → 画面显示」里关闭「H.265 高效视频」改用 H.264，并设 30fps。", 23, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-23-NOSURFACE", "系统未给画面分配显示图层",
            "CarPlay 解码数据已到，但投屏视图表面尚未就绪。",
            "请返回前台投屏界面后重试。", 23, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-USB-LEFT", "iPhone 已从 USB 断开",
            "USB 口上已检测不到 iPhone 设备。",
            "重新插好数据线即会自动重连。", 3, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-USB-FLAP", "USB 连接反复断开（接触不稳）",
            "iPhone 在 USB 上频繁掉线重连，多为线材供电不足或接口松动。",
            "更换原装数据线或换一个车机 USB 口，可在连接设置下调供电申报值。", 3, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-USB-DROP-FAST", "iPhone 接入后立刻掉线",
            "iPhone 切换到 CarPlay 配置后立刻断开，可能是车机自带互联抢占或供电不稳。",
            "关闭车机自带互联，换一根短一点的原装数据线重试。", 8, TransportKind.WIRED,
        ),
        ErrorSpec(
            "WD-RETRY-STOP", "有线 CarPlay 多次重试后已暂停",
            "连续重连未成功，为防止反复弹出授权框，已暂停自动重试。",
            "请拔下 iPhone 重新插上，或点击下方按钮手动重连。", 21, TransportKind.WIRED,
        ),

        // Wireless errors
        ErrorSpec(
            "WL-02-PERM", "缺少无线连接所需权限",
            "Android 需要精确位置或附近设备权限，才能启用蓝牙扫描、Wi-Fi Direct 与广播。",
            "请授予「位置信息」和「附近设备」权限后重试。", 2, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-03-MODE-LOCK", "系统热点已开启，无法并发启用 Wi-Fi Direct",
            "Android 系统热点正占着无线网卡，应用无法读取或并行创建 P2P 通道。",
            "关闭系统热点后重试，或切换为「车机自启 / 手动热点」并保存名称密码。", 3, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-03-MODE-INCOMPAT", "当前 Wi-Fi 模式或 P2P 通道繁忙",
            "Wi-Fi P2P（直连热点）被系统占用或当前无线模式与本机不兼容。",
            "先在「设置 → 无线热点」开启车机热点自启，或关闭系统热点与 Wi-Fi 重开一次后再连。", 3, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-04-NO-RFCOMM", "蓝牙握手通道（RFCOMM）打不开",
            "车机蓝牙没能连上 iPhone 的 CarPlay 蓝牙通道，或系统蓝牙被占用/端口耗尽。",
            "请先确认 iPhone 已与车机蓝牙配对并打开手机蓝牙，或在手机上忽略重配。", 20, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-04-ROUTE-CAR", "车机自带蓝牙未开启或不可用",
            "检测到车机蓝牙开关关闭，无线 CarPlay 无法通过蓝牙呼叫 iPhone。",
            "打开车机系统蓝牙并配对 iPhone，然后点下方重连。", 4, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-07-ROUTE-NODONGLE", "未检测到外置蓝牙接收器",
            "USB 口上没有插好外置蓝牙接收器。",
            "插好外置蓝牙接收器，或使用车机自带蓝牙连接。", 7, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-09-ROUTE-PERM", "未授予外置蓝牙接收器 USB 权限",
            "系统 USB 权限未允许，无法访问外置蓝牙。",
            "在弹框点「确定」授予权限后再连。", 9, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-09-PERM-REPEAT", "系统重复请求 USB 权限",
            "上次没有勾选「默认情况下用于该 USB 设备」。",
            "弹框时请勾选默认选项后点「确定」。", 9, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-09-GRANT-FAIL", "无法自动设置 USB 默认权限",
            "当前车机未给予自动授权权限。",
            "请在系统弹框时手动勾选默认使用并确认。", 9, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-11-ROUTE-FAIL", "外置蓝牙接收器通信无应答",
            "外置接收器未在规定时间内返回 HCI 应答。",
            "拔下接收器重插后再点连接。", 11, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-31-NO-5702", "iPhone 没有请求车机 Wi-Fi 信息（缺 0x5702）",
            "蓝牙与认证都已通过，但 iPhone 始终未向车机索要无线热点名称与密码。",
            "确认 iPhone 的 Wi-Fi 已开，并在 iPhone「设置 › 通用 › CarPlay」中允许本车无线连接。", 31, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-32-CHANNEL", "热点信道信息缺失或未广播成功",
            "发给 iPhone 的 Wi-Fi 信息里信道异常，或 5GHz 信道未就绪。",
            "请在「设置 → 无线热点」尝试更换 5GHz 信道（如 149/36）或关闭系统热点冲突。", 32, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-34-JOIN-WAIT", "正在等待 iPhone 加入车机 Wi-Fi",
            "车机已发出热点名称与密码，正等待 iPhone 关联此网络。",
            "保持 iPhone 的 Wi-Fi 开关开启；若久未加入可进入手机 Wi-Fi 列表手动点选车机热点。", 34, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-34-NEVER-JOIN", "iPhone 没有加入车机 Wi-Fi",
            "热点信息已发给 iPhone，但超时仍未连上车机无线网络。",
            "确认 iPhone Wi-Fi 已打开且「设置 › 通用 › CarPlay」中已允许本车，可在手机 Wi-Fi 列表里手动连上车机热点。", 34, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-36-JOINED-NO-CP", "iPhone 已连上热点，但未开启 CarPlay",
            "手机已加入车机 Wi-Fi，但车机侧尚未收到 CarPlay 服务接入请求。",
            "保持 iPhone 解锁，在「设置 › 通用 › CarPlay」中点选本车触发连接。", 36, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-36-NO-CARPLAY", "iPhone 已连上 Wi-Fi，但没有打开 CarPlay",
            "iPhone 加入车机网络后持续未发起 CarPlay 会话。",
            "解锁 iPhone，进入「设置 › 通用 › CarPlay」选定本车后重试。", 36, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-36-SETUP-TEARDOWN", "iPhone 在投屏握手阶段主动断开",
            "蓝牙、热点与 AirPlay 初始握手均已通过，但 iPhone 等待约 5 秒后主动断开（常见于锁屏未授权、重配蓝牙后待确认，或手机 Wi-Fi 守护进程卡住），已自动放缓重连节奏。",
            "请解锁 iPhone，进入「设置 › 通用 › CarPlay 车载 › 红旗车联」确认已开启「锁定时允许使用 CarPlay 车载」；若已开启仍断开，请在 iPhone 上关闭再打开一次 Wi-Fi。", 36, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-36-NO-TCP", "iPhone 没有向车机发起无线投屏连接",
            "热点与 AirPlay 监听都已就绪，但车机 7000 端口迟迟未收到 iPhone 的连接请求。",
            "可在 iPhone 上关闭再打开一次蜂窝数据与 Wi-Fi，然后点重连。", 36, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-37-NODATA", "无线会话已建，但未收到 CarPlay 画面",
            "AirPlay 控制通道已接通，但对端 iPhone 超过 18 秒未推送画面（常见于该 iPhone 未开启 Siri、锁屏未授权，或被车内另一台 iPhone 抢连）。",
            "请确认手机「设置 › Siri」已开启，并在「设置 › 通用 › CarPlay 车载」允许本车；多台 iPhone 同车时建议在连接设置中指定首选设备。", 37, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-37-DECODE", "收到无线画面，但解码器没有出帧",
            "车机对当前 H.265 或高帧率画面解码异常。",
            "到「高级设置 → 画面显示」关闭「H.265 高效视频」并选 30fps，返回后重新连接。", 37, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-37-NOSURFACE", "画面涂层未就绪（处于后台或被遮挡）",
            "收到了视频数据，但投屏 Surface 还没准备好。",
            "回到前台界面后重试。", 37, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "WL-RETRY-STOP", "无线 CarPlay 多次重试后已暂停",
            "连续多次无线握手未完成，已停止后台反复尝试。",
            "检查蓝牙配对和 5GHz 热点状态，准备好后点击下方「重连 CarPlay」。", 36, TransportKind.WIRELESS,
        ),

        // Hotspot (HS-*)
        ErrorSpec(
            "HS-01-DENIED", "系统拒绝操作热点",
            "当前车机未赋予应用开启系统热点的权限。",
            "到「设置 → 无线热点」打开车机热点自启，或手动开启系统热点。", 3, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "HS-02-PW", "热点密码格式不符合要求",
            "WPA2/WPA3 热点密码长度不足 8 位或超出 63 位，导致校验失败。",
            "进入「设置 → 无线热点」填写 8～63 位热点密码（或自动自启热点）。", 3, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "HS-03-NAME", "尚未设置有效的热点名称 (SSID)",
            "手动热点模式下热点名称为空或格式无效，无法启动无线通道。",
            "到「设置 → 无线热点」填写热点名称，或开启车机热点自启。", 3, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "HS-04-ROOT", "车机自启热点（dropbear SSH）未通过",
            "车机底座 SSH 自启认证失败或当前设备不是 3110/3090/3092 自启热点固件。",
            "在「设置 → 无线热点」检查热点模式，或改用手动系统热点。", 3, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "HS-05-TIMEOUT", "车机开启 5GHz 热点超时",
            "热点指令下发后未能在限定时间内拉起 5GHz 接口。",
            "点击「重试开启」，或在热点设置里手动开启 5GHz 热点后再连接。", 3, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "HS-06-WRITE", "热点凭据写入配置失败",
            "未能将车机生成的热点名称与密码同步生效。",
            "请打开「设置 → 无线热点」核对热点信息并点击保存。", 3, TransportKind.WIRELESS,
        ),

        // Bluetooth (BT-*)
        ErrorSpec(
            "BT-01-NODONGLE", "没检测到外置蓝牙接收器",
            "USB 未插入外置蓝牙接收器。",
            "插好接收器后重试，或使用车机自带蓝牙。", 7, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "BT-02-OFF", "车机蓝牙已关闭",
            "车机蓝牙开关处于关闭状态，无法发现和唤醒 iPhone。",
            "打开车机系统蓝牙后再点击连接。", 4, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "BT-03-NOPERM", "缺少蓝牙连接权限",
            "系统尚未授予「附近设备 / 蓝牙连接」权限。",
            "在弹框允许蓝牙连接权限，或前往应用设置中打开。", 4, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "BT-04-NOREPLY", "iPhone 蓝牙呼叫无应答",
            "向已配对 iPhone 发起 RFCOMM 连接超时（iPhone 蓝牙未开、不在车内或未解锁）。",
            "确认 iPhone 在附近且蓝牙已打开；如果曾删过配对，请重新配对。", 18, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "BT-05-NAME", "蓝牙设备名称为空或异常",
            "无法读取本地或对端蓝牙名称。",
            "检查车机蓝牙开关并在系统蓝牙中重命名或重配。", 4, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "BT-06-SELFTEST", "蓝牙控制器复位或自检无回应",
            "蓝牙硬件未能响应初始化命令。",
            "关闭并重开蓝牙，必要时重启车机。", 11, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "BT-07-KERNEL", "外置蓝牙接收器已被系统内核占用",
            "系统自带蓝牙驱动占用了外置模块。",
            "使用车机自带蓝牙路线，或用数据线进行有线连接。", 5, TransportKind.WIRELESS,
        ),

        // Audio (AU-*)
        ErrorSpec(
            "AU-OUT-DECODER", "音频解码器启动失败",
            "AAC/Opus/PCM 音频解码组件初始化失败。",
            "进入「高级设置 → 音频通话」切换音质档位后重连。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-OUT-TRACK", "音频输出通道创建失败",
            "Android AudioTrack 创建或声道配置被车机拒绝。",
            "请检查「高级设置 → 音频通话」的高级声道映射设置并关闭其他音频占用应用。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-OUT-STREAM-FALLBACK", "音频输出路由已回退默认",
            "指定音频流在此车机上不可用，已自动切回兼容流。",
            "若有杂音或静音，可在「高级设置 → 音频通话」调节声道输出。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-OUT-WRITE", "音频写入车机扬声器异常",
            "音频缓冲向底层写入连续报错或被车机静音抢占。",
            "建议到「高级设置 → 音频通话」开关「请求音频焦点」后再试。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-MIC-NONE", "未检测到车机麦克风",
            "车机未开放麦克风录音设备或没有录音权限。",
            "授予麦克风权限；若车机无麦克风，Siri 将使用 iPhone 自带麦克风。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-MIC-INIT", "车机麦克风初始化失败",
            "AudioRecord 以当前采样率初始化失败。",
            "到「高级设置 → 音频通话」切换采样率或关闭车机内置录音通道后再试。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-MIC-BUSY", "车机麦克风正被其他应用占用",
            "语音助手或通话应用正在独占录音设备。",
            "关闭正在用麦的语音应用后重连 CarPlay。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-MIC-ENCODER", "麦克风语音编码器启动失败",
            "Siri / 通话上行编码器初始化异常。",
            "重连 CarPlay 后再唤醒 Siri 测试。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-MIC-SOCKET", "麦克风语音上行通道已断开",
            "Siri/通话音频上行网络通路关闭或报错。",
            "重新唤醒 Siri 或检查网络稳定性。", 22, TransportKind.WIRELESS,
        ),
        ErrorSpec(
            "AU-MIC-READ", "麦克风读取无数据",
            "系统允许录音但未能采集到有效声音样本。",
            "查看「高级设置 → 音频通话」中的麦克风增益测试读数。", 22, TransportKind.WIRELESS,
        ),

        // General / Lost
        ErrorSpec(
            "CX-LOST", "CarPlay 连接中断",
            "和 iPhone 的 AirPlay 或控制连接中途断开。",
            "保持 iPhone 处于解锁状态或靠近车机，系统会自动尝试重连。", 21, TransportKind.WIRELESS,
        ),
    ).associateBy { it.code }

    fun getErrorSpecByCode(code: String): MappedConnectionError? {
        val spec = ERROR_CATALOG[code] ?: return null
        val total = if (spec.transport == TransportKind.WIRED) WIRED_STEPS.size else WIRELESS_STEPS.size
        return MappedConnectionError(
            code = spec.code,
            title = spec.title,
            reason = spec.reason,
            nextHint = spec.nextHint,
            stepNumber = spec.stepNumber.coerceIn(1, total),
            totalSteps = total,
            transport = spec.transport,
            rawDetail = "",
        )
    }

    fun inferStepProgress(
        timeline: HandshakeTimeline?,
        statusText: String,
        wired: Boolean,
    ): StepProgress {
        val transport = if (wired) TransportKind.WIRED else TransportKind.WIRELESS
        val steps = if (wired) WIRED_STEPS else WIRELESS_STEPS
        val fromStatus = inferStepFromStatusText(statusText, wired)
        val fromTimeline = inferStepFromTimeline(timeline, wired)
        val stepIndex = maxOf(fromStatus, fromTimeline).coerceIn(1, steps.size)
        val spec = steps[stepIndex - 1]
        return StepProgress(
            transport = transport,
            currentStep = spec.index,
            totalSteps = steps.size,
            stepId = spec.id,
            stepTitle = spec.title,
            stepDetail = spec.detail,
        )
    }

    fun mapAutoApError(rawError: String): String {
        val raw = rawError.trim()
        if (raw.isEmpty()) return "车机 5GHz 热点启动失败，请重试"
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            lower.contains("dropbear") || lower.contains("ssh") || lower.contains("publickey") ||
                lower.contains("auth fail") || lower.contains("nosuchmethod") || lower.contains("lorg/b") ->
                "HS-04-ROOT · 车机底座 SSH 自启认证未通过（当前固件不支持或密钥不匹配），可检查车机固件或改用手动热点。"
            lower.contains("timeout") || lower.contains("timed out") ->
                "HS-05-TIMEOUT · 车机 5GHz 热点开启超时，请点「重试开启」或打开系统热点。"
            lower.contains("passphrase") || lower.contains("password") ->
                "HS-02-PW · 热点密码需为 8～63 位字符。"
            lower.contains("ssid") || lower.contains("name") ->
                "HS-03-NAME · 热点名称无效或尚未配置。"
            lower.contains("denied") || lower.contains("permission") ->
                "HS-01-DENIED · 系统拒绝应用开启车机热点，请手动开启系统热点。"
            raw.any { it.code in 0x4E00..0x9FFF } -> raw
            else -> "HS-05-TIMEOUT · 车机热点未能正常开启（$raw），请重试或在连接设置切换热点模式。"
        }
    }

    fun mapError(
        rawMessage: String,
        timeline: HandshakeTimeline?,
        wired: Boolean,
        reconnectExhausted: Boolean = false,
    ): MappedConnectionError {
        val combined = listOfNotNull(
            rawMessage.takeIf { it.isNotBlank() },
            timeline?.failure?.let { "${it.title}: ${it.detail}" },
            timeline?.previousFailure,
        ).joinToString(" | ")
        val lower = combined.lowercase(Locale.ROOT)
        val transport = if (wired) TransportKind.WIRED else TransportKind.WIRELESS
        val inferredStep = inferStepProgress(timeline, rawMessage, wired)

        val matchedCode: String? = when {
            // Explicit CarUp code already embedded
            ERROR_CATALOG.keys.any { combined.contains(it) } ->
                ERROR_CATALOG.keys.first { combined.contains(it) }

            // Manual / Auto AP / Configuration validation
            lower.contains("manualhotspotssid") || lower.contains("manual hotspot ssid") || lower.contains("hotspot ssid is required") ->
                "HS-03-NAME"
            lower.contains("manualhotspotpassphrase") || lower.contains("passphrase") || lower.contains("hotspot password") ->
                "HS-02-PW"
            lower.contains("manualhotspotchannel") || lower.contains("not valid for the selected band") ->
                "WL-32-CHANNEL"
            lower.contains("dropbear") || (lower.contains("auth fail") && lower.contains("ssh")) ||
                lower.contains("getencoded") || lower.contains("lorg/b") ->
                "HS-04-ROOT"

            // Permissions
            lower.contains("wireless startup permissions") || lower.contains("location permission") ||
                lower.contains("fine_location") || lower.contains("nearby_wifi") ->
                "WL-02-PERM"
            lower.contains("bluetooth permission") || lower.contains("bluetooth_connect") ->
                "BT-03-NOPERM"

            // Wi-Fi Direct / Hotspot bring-up failures
            lower.contains("wi-fi p2p is busy") || lower.contains("p2p") && lower.contains("busy") ||
                lower.contains("creategroup failed") || lower.contains("could not establish wifi_p2p") ->
                "WL-03-MODE-INCOMPAT"
            lower.contains("local-only hotspot") || lower.contains("localonlyhotspot") ||
                lower.contains("could not establish local_only_hotspot") || lower.contains("system hotspot") ->
                "WL-03-MODE-LOCK"
            lower.contains("manual hotspot is not running") ->
                "HS-05-TIMEOUT"

            // Bluetooth / RFCOMM failures
            lower.contains("rfcomm") -> "WL-04-NO-RFCOMM"
            lower.contains("bluetooth") && (lower.contains("disabled") || lower.contains("turned off") || lower.contains("is off")) ->
                "BT-02-OFF"
            lower.contains("paired iphone") && lower.contains("timeout") ->
                "BT-04-NOREPLY"

            // MFi auth（任何 MFi/CH341/内置证书阶段的失败都归到认证源错误，不再落到泛化 WL-01-FAIL）
            lower.contains("ch341 usb permission") || lower.contains("mfi usb permission") -> "WD-02-MFI-PERM"
            lower.contains("mfi") || lower.contains("ch341") || lower.contains("op_mfi") || lower.contains("pkcs") ->
                if (wired) "WD-02-MFI-PERM" else "BT-06-SELFTEST"

            // Wired USB & VPN
            // 状态行改成参照实现原文「VPN 授权被拒绝」，中英文关键字都认（繁体表是「被拒絕」）
            lower.contains("vpn consent was denied") || lower.contains("vpn") &&
                (lower.contains("denied") || lower.contains("被拒绝") || lower.contains("被拒絕")) ->
                "WD-14-VPN-DENY"
            lower.contains("establish returned null") || lower.contains("tun") && lower.contains("stuck") ||
                lower.contains("already active") && lower.contains("vpn") ->
                "WD-14-TUN-STUCK"
            lower.contains("ncm/vpn") || lower.contains("vpn service disconnected") || lower.contains("vpn") ->
                "WD-14-VPN-GRANT"
            lower.contains("iphone usb permission was denied") || lower.contains("usb permission") && lower.contains("denied") ->
                "WD-05-PERM-DENY"
            lower.contains("usb permission") ->
                "WD-05-PERM-WAIT"
            lower.contains("held by another") || lower.contains("could not claim interface") ->
                "WD-06-USB-HELD"
            lower.contains("carplay usb configuration") || lower.contains("0x52") || lower.contains("re-enumerat") ->
                "WD-08-MODE"
            lower.contains("usb") && (lower.contains("not present") || lower.contains("no iphone")) ->
                "WD-03-ABSENT"
            lower.contains("usb") && lower.contains("closed") || lower.contains("detached") ->
                "WD-USB-LEFT"
            lower.contains("lockdown") && (lower.contains("rejected") || lower.contains("untrusted") || lower.contains("pair")) ->
                "WD-11-TRUST-DENY"
            lower.contains("trust") ->
                "WD-11-TRUST-WAIT"

            // iAP2 / Wi-Fi credentials / AirPlay / Media
            lower.contains("0x5702") || lower.contains("wi-fi information") ->
                "WL-31-NO-5702"
            lower.contains("never joined") || lower.contains("join the hotspot") ->
                "WL-34-NEVER-JOIN"
            lower.contains("setup 阶段主动断开") || lower.contains("pre-active airplay") ->
                "WL-36-SETUP-TEARDOWN"
            lower.contains("no tcp") || lower.contains("waiting for iphone to connect to airplay") ->
                if (wired) "WD-21-NO-TCP" else "WL-36-NO-TCP"
            lower.contains("decode") || lower.contains("codec") || lower.contains("hevc") ->
                if (wired) "WD-23-DECODE" else "WL-37-DECODE"
            lower.contains("surface") ->
                if (wired) "WD-23-NOSURFACE" else "WL-37-NOSURFACE"
            lower.contains("audio") && lower.contains("mic") ->
                "AU-MIC-INIT"
            lower.contains("audio") ->
                "AU-OUT-TRACK"
            lower.contains("session ended") || lower.contains("airplay session") || lower.contains("tunnel closed") ||
                lower.contains("control channel closed") || lower.contains("transport error") || lower.contains("econnreset") ->
                "CX-LOST"

            // Reconnect exhausted (only if no more specific root cause matched)
            reconnectExhausted || (lower.contains("stopped after") && lower.contains("attempt")) ->
                if (wired) "WD-RETRY-STOP" else "WL-RETRY-STOP"
            else -> null
        }

        if (matchedCode != null) {
            val spec = ERROR_CATALOG.getValue(matchedCode)
            val total = if (wired) WIRED_STEPS.size else WIRELESS_STEPS.size
            val isGenericRetryStop = matchedCode == "WL-RETRY-STOP" || matchedCode == "WD-RETRY-STOP"
            val effectiveStep = when {
                isGenericRetryStop -> inferredStep.currentStep.coerceIn(1, total)
                spec.transport == transport -> maxOf(spec.stepNumber, inferredStep.currentStep).coerceIn(1, total)
                else -> inferredStep.currentStep.coerceIn(1, total)
            }
            val nextHint = if (reconnectExhausted && !isGenericRetryStop) {
                "${spec.nextHint}（自动重试已暂停，请点击重连）"
            } else {
                spec.nextHint
            }
            return MappedConnectionError(
                code = spec.code,
                title = spec.title,
                reason = spec.reason,
                nextHint = nextHint,
                stepNumber = effectiveStep,
                totalSteps = total,
                transport = transport,
                rawDetail = combined,
            )
        }

        // Fallback cleanly mapped via step progress (never expose raw English on Home card)
        val total = inferredStep.totalSteps
        val fallbackCode = if (wired) {
            "WD-${inferredStep.currentStep.toString().padStart(2, '0')}-FAIL"
        } else {
            "WL-${inferredStep.currentStep.toString().padStart(2, '0')}-FAIL"
        }
        val rawShort = rawMessage.trim().replace('\n', ' ').take(160)
        return MappedConnectionError(
            code = fallbackCode,
            title = "${inferredStep.stepTitle}未能完成",
            reason = "在「${inferredStep.stepTitle}」阶段连接中断或等待超时" +
                (if (rawShort.isNotEmpty()) "（$rawShort）" else "") +
                "，可在「连不上？排查」查看完整日志。",
            nextHint = (if (wired) "确认 iPhone 已解锁，拔下数据线重新插入或点击重连。" else "请确认车机蓝牙、Wi-Fi 和 iPhone 无线 CarPlay 已打开，然后点击重连。") +
                (if (rawShort.isNotEmpty()) " 原始错误：$rawShort" else ""),
            stepNumber = inferredStep.currentStep,
            totalSteps = total,
            transport = transport,
            rawDetail = combined,
        )
    }

    fun summarizeForHome(
        timeline: HandshakeTimeline?,
        statusText: String,
        isConnecting: Boolean,
        isSessionActive: Boolean,
        reconnectExhausted: Boolean,
        isWiredActive: Boolean,
        normMode: String,
        detectedUsbIphoneName: String?,
        preferredName: String?,
        bondedCount: Int,
        autoApStarting: Boolean,
        autoApError: String?,
        lastAttemptFailure: String? = null,
    ): HomeConnectionSummary {
        if (isSessionActive) {
            val total = if (isWiredActive) WIRED_STEPS.size else WIRELESS_STEPS.size
            val done = (if (isWiredActive) WIRED_STEPS else WIRELESS_STEPS).last()
            return HomeConnectionSummary(
                headline = "CarPlay 已连接",
                subtitle = "CarPlay 投屏会话运行中 · 第 $total / $total 步",
                nextHint = null,
                errorCode = null,
                isError = false,
                stepProgress = StepProgress(
                    transport = if (isWiredActive) TransportKind.WIRED else TransportKind.WIRELESS,
                    currentStep = done.index,
                    totalSteps = total,
                    stepId = done.id,
                    stepTitle = done.title,
                    stepDetail = done.detail,
                ),
                mappedError = null,
            )
        }

        val trimmed = statusText.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val rawFailureCandidate = when {
            timeline?.failure != null -> "${timeline.failure!!.title}: ${timeline.failure!!.detail}"
            isFailureLikeStatus(lower) -> trimmed
            reconnectExhausted -> lastAttemptFailure?.takeIf { it.isNotBlank() }
                ?: trimmed.ifBlank { "stopped after attempts" }
            !autoApError.isNullOrBlank() && !isWiredActive -> autoApError
            else -> null
        }

        if (rawFailureCandidate != null) {
            val mapped = mapError(
                rawMessage = rawFailureCandidate,
                timeline = timeline,
                wired = isWiredActive,
                reconnectExhausted = reconnectExhausted,
            )
            val prefix = if (isWiredActive) "有线没连上" else "无线没连上"
            return HomeConnectionSummary(
                headline = "$prefix · 卡在第 ${mapped.stepNumber} / ${mapped.totalSteps} 步",
                subtitle = "${mapped.code} · ${mapped.title}",
                nextHint = "建议：${mapped.nextHint}",
                errorCode = mapped.code,
                isError = true,
                stepProgress = inferStepProgress(timeline, rawFailureCandidate, isWiredActive),
                mappedError = mapped,
            )
        }

        if (isConnecting) {
            val progress = inferStepProgress(timeline, trimmed, isWiredActive)
            val prefix = if (isWiredActive) "有线连接中" else "无线连接中"
            return HomeConnectionSummary(
                headline = "$prefix · 第 ${progress.currentStep} / ${progress.totalSteps} 步",
                subtitle = "${progress.stepTitle} · ${progress.stepDetail}",
                nextHint = null,
                errorCode = null,
                isError = false,
                stepProgress = progress,
                mappedError = null,
            )
        }

        val idleHeadline = when {
            detectedUsbIphoneName != null && (normMode == "AUTO" || normMode == "WIRED") -> "已识别 USB iPhone"
            normMode == "WIRED" -> "等待插入 iPhone"
            autoApStarting -> "正在开启车机 5GHz 热点…"
            preferredName != null -> "连接你的 iPhone"
            else -> "先配对你的 iPhone"
        }
        val idleSubtitle = when {
            detectedUsbIphoneName != null && (normMode == "AUTO" || normMode == "WIRED") ->
                "已检测到 $detectedUsbIphoneName，点击立即开启有线 CarPlay。"
            normMode == "WIRED" ->
                "当前为有线模式，请使用数据线连接 iPhone 并解锁信任。"
            autoApStarting ->
                "正在自动拉起 5GHz 无线通道，稍候自动开始等待手机连接。"
            preferredName != null ->
                "已识别 $preferredName" + (if (bondedCount > 1) " 等 $bondedCount 台" else "") + "，点击立即开启无线互联。"
            else ->
                "通过蓝牙配对 iPhone，开启红旗 HS5 无线 CarPlay。"
        }
        return HomeConnectionSummary(
            headline = idleHeadline,
            subtitle = idleSubtitle,
            nextHint = null,
            errorCode = null,
            isError = false,
            stepProgress = null,
            mappedError = null,
        )
    }

    // P2-7：describe() 已改参照实现中文标签，这里同时接受中英文关键字，保证错误识别不受语言影响。
    private fun isFailureLikeStatus(lower: String): Boolean =
        lower.startsWith("failed:") ||
            lower.startsWith("error:") ||
            lower.startsWith("transport error") ||
            lower.startsWith("carplay failed") ||
            lower.startsWith("configuration invalid") ||
            lower.startsWith("could not ") ||
            lower.contains("was denied") ||
            lower.contains("is busy") ||
            lower.contains("failed") ||
            lower.startsWith("失败：") ||
            lower.startsWith("错误：") ||
            lower.contains("失败") ||
            lower.contains("被拒绝") ||
            lower.contains("忙")

    private fun inferStepFromStatusText(statusText: String, wired: Boolean): Int {
        val lower = statusText.lowercase(Locale.ROOT)
        if (lower.isBlank()) return 1
        return if (wired) {
            // P2-7：中文关键字与参照实现 b00.b 标签对应（已激活/会话、airplay/ncm、iap2/控制、配对、打开 usb 数据通道、配置、重新枚举、权限、等待/发现 iphone、mfi）
            when {
                lower.contains("active") || lower.contains("session") || lower.contains("已激活") || lower.contains("会话") -> 21
                lower.contains("airplay") || lower.contains("ncm") || lower.contains("vpn") -> 14
                lower.contains("iap2") || lower.contains("control") || lower.contains("控制") -> 13
                lower.contains("pair") || lower.contains("trust") || lower.contains("配对") -> 11
                lower.contains("opening usb") || lower.contains("data path") || lower.contains("打开 usb 数据通道") -> 9
                lower.contains("config") || lower.contains("配置") -> 9
                lower.contains("re-enum") || lower.contains("reenum") || lower.contains("重新枚举") -> 7
                lower.contains("permission") || lower.contains("权限") -> 5
                lower.contains("waiting for iphone") || lower.contains("discovering iphone") ||
                    lower.contains("等待 iphone") || lower.contains("发现 iphone") -> 3
                lower.contains("mfi") -> 2
                else -> 1
            }
        } else {
            // P2-7：中文关键字对应「无线 CarPlay 已激活 / 控制 / 正在连接蓝牙 / 等待已配对的 iPhone / 热点 / 权限 / MFi」
            when {
                lower.contains("active") || lower.contains("session") || lower.contains("已激活") || lower.contains("会话") -> 36
                lower.contains("wifi") && lower.contains("join") -> 34
                lower.contains("0x5702") || lower.contains("hotspot") && lower.contains("send") -> 31
                lower.contains("airplay") -> 12
                lower.contains("wireless carplay control") || lower.contains("iap2") || lower.contains("控制运行中") -> 21
                lower.contains("rfcomm") -> 20
                lower.contains("connecting bluetooth") || lower.contains("正在连接蓝牙") -> 18
                lower.contains("paired iphone") || lower.contains("已配对的 iphone") -> 17
                lower.contains("bonjour") -> 13
                lower.contains("hotspot") || lower.contains("热点") -> 3
                lower.contains("permission") || lower.contains("权限") -> 2
                lower.contains("mfi") -> 1
                else -> 1
            }
        }
    }

    private fun inferStepFromTimeline(timeline: HandshakeTimeline?, wired: Boolean): Int {
        if (timeline == null) return 1
        var step = 1
        val latestGroupTitle = timeline.latestGroup?.title.orEmpty()
        for (phase in timeline.phases) {
            if (phase.state == HandshakeTimeline.State.IDLE ||
                phase.state == HandshakeTimeline.State.SKIPPED
            ) {
                continue
            }
            val mapped = if (wired) {
                when (phase.kind) {
                    HandshakeTimeline.PhaseKind.MFI -> 2
                    HandshakeTimeline.PhaseKind.USB -> when (latestGroupTitle) {
                        HandshakeTimeline.G_USB_PERMISSION -> 5
                        HandshakeTimeline.G_USB_CONFIG -> 8
                        else -> 3
                    }
                    HandshakeTimeline.PhaseKind.USB_DATA -> 9
                    HandshakeTimeline.PhaseKind.LOCKDOWN -> when (latestGroupTitle) {
                        HandshakeTimeline.G_CARKIT -> 13
                        else -> 12
                    }
                    HandshakeTimeline.PhaseKind.NETWORK -> 14
                    HandshakeTimeline.PhaseKind.IAP2 -> 18
                    HandshakeTimeline.PhaseKind.PAIR -> 19
                    HandshakeTimeline.PhaseKind.SESSION -> 21
                    HandshakeTimeline.PhaseKind.STREAMS -> 23
                    else -> 1
                }
            } else {
                when (phase.kind) {
                    HandshakeTimeline.PhaseKind.MFI -> 1
                    HandshakeTimeline.PhaseKind.HOTSPOT -> 3
                    HandshakeTimeline.PhaseKind.ADVERTISE -> 13
                    HandshakeTimeline.PhaseKind.BLUETOOTH -> when (latestGroupTitle) {
                        HandshakeTimeline.G_RFCOMM -> 20
                        else -> 17
                    }
                    HandshakeTimeline.PhaseKind.IAP2 -> when (latestGroupTitle) {
                        HandshakeTimeline.G_AUTH -> 27
                        HandshakeTimeline.G_SUBSCRIPTIONS -> 28
                        HandshakeTimeline.G_WIFI -> 32
                        HandshakeTimeline.G_START -> 33
                        else -> 21
                    }
                    HandshakeTimeline.PhaseKind.HANDOFF -> 35
                    HandshakeTimeline.PhaseKind.PAIR -> 36
                    HandshakeTimeline.PhaseKind.SESSION -> 36
                    HandshakeTimeline.PhaseKind.STREAMS -> 37
                    else -> 1
                }
            }
            if (mapped > step) step = mapped
            if (phase.state == HandshakeTimeline.State.FAILED) break
        }
        return step
    }
}
