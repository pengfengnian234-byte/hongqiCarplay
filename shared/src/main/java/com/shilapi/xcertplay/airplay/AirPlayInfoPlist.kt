package com.shilapi.xcertplay.airplay

/**
 * Builds the /info response the phone reads before it requests media streams.
 *
 * The declaration is complete on purpose: it must carry the display, audio formats/latencies,
 * CarPlay resource modes, and the HID input devices, otherwise the phone aborts the session.
 */
object AirPlayInfoPlist {
    const val MAIN_UUID = "b7e6c5a0-1111-4000-8000-000000000001"
    const val ALT_UUID = "b7e6c5a0-2222-4000-8000-000000000002"

    private const val STREAM_TYPE_MAIN_SCREEN = 110
    private const val STREAM_TYPE_ALT_SCREEN = 111
    private const val DISPLAY_FEATURE_KNOBS = 0x02
    private const val DISPLAY_FEATURE_HIGH_FIDELITY_TOUCH = 0x08
    /** 参照实现 dk.o() 硬编码 features=10（= HIGH_FIDELITY_TOUCH | KNOBS）。 */
    private const val DISPLAY_FEATURES_MERCHANT = DISPLAY_FEATURE_HIGH_FIDELITY_TOUCH or DISPLAY_FEATURE_KNOBS
    private const val CARPLAY_FEATURES = 0x615653aee2L
    private const val CARPLAY_AUDIO_FEATURES = 0x10004540a00L
    private val CARPLAY_FEATURES_NO_AUDIO = CARPLAY_FEATURES and CARPLAY_AUDIO_FEATURES.inv()

    private const val RESOURCE_SCREEN = 1
    private const val RESOURCE_AUDIO = 2
    private const val TRANSFER_TAKE = 1
    private const val PRIORITY_NICE_TO_HAVE = 100
    private const val CONSTRAINT_ANYTIME = 100

    fun build(
        config: AirPlayConfig,
        enabledFeatures: Set<String>? = null,
        mainUuid: String = MAIN_UUID,
        altUuid: String = ALT_UUID,
    ): Map<String, Any?> {
        val cluster = config.cluster
        val displays = arrayListOf<Any?>(
            displayEntry(config.main, STREAM_TYPE_MAIN_SCREEN, mainUuid),
        )
        cluster?.let { displays.add(displayEntry(it, STREAM_TYPE_ALT_SCREEN, altUuid)) }

        val info = linkedMapOf<String, Any?>(
            "sourceVersion" to config.sourceVersion,
            "features" to if (config.disableAudioOutput) CARPLAY_FEATURES_NO_AUDIO else CARPLAY_FEATURES,
            "statusFlags" to 4L,
            "model" to config.model,
            "manufacturer" to config.manufacturer,
            "deviceID" to config.deviceId,
            "bluetoothIDs" to listOf(config.btMac),
            "name" to config.deviceName,
            "rightHandDrive" to config.rightHandDrive,
            "keepAliveLowPower" to false,
            "keepAliveSendStatsAsBody" to false,
            "modes" to modes(),
        )
        if (!config.disableAudioOutput) {
            info["audioLatencies"] = audioLatencies()
            info["audioFormats"] = CarPlayAudioFormats.build(config.audioQuality, config.microphone, config.wirelessAudio, config.audioSupportedFormats)
        }
        info["extendedFeatures"] = listOf("vocoderInfo", "enhancedRequestCarUI")
        info["displays"] = displays
        if (cluster != null) {
            info["altScreenSuggestUIURLs"] = if (cluster.initialUrl == "maps:/car/instrumentcluster/map") {
                listOf("maps:/car/instrumentcluster/map")
            } else {
                listOf("maps:/car/instrumentcluster/map", "maps:/car/instrumentcluster/instructioncard")
            }
            if (enabledFeatures == null || "uiContext" in enabledFeatures) {
                info["uiContextLastOnDisplayURLs"] = emptyList<String>()
                info["uiContextNowOnDisplayURLs"] = listOfNotNull(config.main.initialUrl, cluster.initialUrl)
            }
        }
        info["hidDevices"] = buildList {
            add(AirPlayHid.touchHidDevice(config.main.widthPixels, config.main.heightPixels, mainUuid))
            add(AirPlayHid.knobHidDevice(mainUuid))
            add(AirPlayHid.mediaHidDevice(mainUuid))
            add(AirPlayHid.telephonyHidDevice(mainUuid))
            if (cluster != null && enabledFeatures != null && "uiSync" in enabledFeatures) {
                add(AirPlayHid.clusterKnobHidDevice(altUuid))
            }
        }
        if (config.icons.isNotEmpty()) {
            info["oemIconVisible"] = true
            info["oemIconLabel"] = config.oemLabel
            info["oemIcons"] = config.icons.map { icon ->
                linkedMapOf(
                    "imageData" to icon.data,
                    "widthPixels" to icon.widthPixels,
                    "heightPixels" to icon.heightPixels,
                    "prerendered" to true,
                )
            }
        }
        if (config.hevc && (enabledFeatures == null || "hevc" in enabledFeatures)) {
            info["hevcInfo"] = emptyMap<String, Any?>()
        }
        if (config.videoPlayback.enabled) {
            info["playbackCapabilities"] = linkedMapOf(
                "supportsOfflineHLS" to false,
                "supportsV2ArtworkMetadata" to false,
                "supportsFPSSecureStop" to false,
                "supportsUIForAudioOnlyContent" to true,
            )
            info["videoPlaybackInfo"] = linkedMapOf(
                "videoPlaybackAllowed" to true,
                "featuresEx" to config.videoPlayback.featuresEx,
            )
        }
        return info
    }

    private fun resource(resourceId: Int): Map<String, Any?> = linkedMapOf(
        "resourceID" to resourceId,
        "transferType" to TRANSFER_TAKE,
        "transferPriority" to PRIORITY_NICE_TO_HAVE,
        "takeConstraint" to CONSTRAINT_ANYTIME,
        "borrowConstraint" to CONSTRAINT_ANYTIME,
        "unborrowConstraint" to CONSTRAINT_ANYTIME,
    )

    private fun modes(): Map<String, Any?> = linkedMapOf(
        "resources" to listOf(resource(RESOURCE_SCREEN), resource(RESOURCE_AUDIO)),
        "appStates" to listOf(
            linkedMapOf("appStateID" to 2, "state" to false),
            linkedMapOf("appStateID" to 1, "speechMode" to -1),
            linkedMapOf("appStateID" to 3, "state" to false),
        ),
    )

    private fun audioLatencies(): List<Map<String, Any?>> {
        fun base(type: Int, audioType: String? = null): Map<String, Any?> {
            val entry = linkedMapOf<String, Any?>(
                "type" to type,
                "inputLatencyMicros" to 0L,
                "outputLatencyMicros" to 0L,
            )
            if (audioType != null) entry["audioType"] = audioType
            return entry
        }
        return listOf(
            base(100), base(100, "default"), base(100, "media"), base(100, "telephony"),
            base(100, "speechRecognition"), base(100, "alert"), base(101), base(101, "default"),
            base(102, "default"),
        )
    }

    private fun displayEntry(display: AirPlayDisplayConfig, type: Int, uuid: String): Map<String, Any?> {
        val widthPhysical = AirPlayDisplaySettings.sanitizeReportedPhysicalMm(
            display.widthPhysicalMm ?: AirPlayDisplaySettings.DEFAULT_WIDTH_PHYSICAL_MM,
        )
        val heightPhysical = AirPlayDisplaySettings.sanitizeReportedPhysicalMm(
            display.heightPhysicalMm
                ?: Math.round(
                    widthPhysical * display.heightPixels.toDouble() / display.widthPixels,
                ).toInt(),
        )
        val fps = AirPlayDisplaySettings.sanitizeFps(display.fps)

        // 参照实现 dk.o()（dk.java:3619-3690）：uuid/type/maxFPS/widthPixels/heightPixels/widthPhysical/heightPhysical/
        // features=10/primaryInputDevice/viewAreas/initialViewArea/initialURL。无 widthPixelsMax/heightPixelsMax/adjacentViewAreas。
        val entry = linkedMapOf<String, Any?>(
            "uuid" to uuid,
            "type" to type,
            "maxFPS" to fps,
            "widthPixels" to display.widthPixels,
            "heightPixels" to display.heightPixels,
            "widthPhysical" to widthPhysical,
            "heightPhysical" to heightPhysical,
            "features" to DISPLAY_FEATURES_MERCHANT,
            "primaryInputDevice" to display.primaryInputDevice,
        )

        if (display.viewAreas.isEmpty()) {
            entry["viewAreas"] = listOf(areaDict(display))
            entry["initialViewArea"] = 0
        } else {
            val initial = display.initialViewArea.coerceIn(display.viewAreas.indices)
            entry["viewAreas"] = display.viewAreas.mapIndexed { index, area -> areaDict(display, index, area) }
            entry["initialViewArea"] = initial
        }
        if (display.initialUrl != null) entry["initialURL"] = display.initialUrl
        return entry
    }

    /**
     * Switches a declared main-display view area over the event channel.
     * Reverse-engineered from an iOS 27 capture against a real Tang vehicle: the iPhone
     * responds only with both animationDurationMillis and adjacentViewAreas, matching
     * CarPlaySDK ViewAreaUpdate.
     */
    fun viewAreaCommand(index: Int, areaCount: Int, mainUuid: String = MAIN_UUID): Map<String, Any?> = linkedMapOf(
        "type" to "updateViewArea",
        "params" to linkedMapOf(
            "uuid" to mainUuid,
            "viewAreaIndex" to index,
            "animationDurationMillis" to VIEW_AREA_ANIMATION_MILLIS,
            "adjacentViewAreas" to (0 until areaCount).filter { it != index },
        ),
    )

    private const val VIEW_AREA_ANIMATION_MILLIS = 300

    /** Every area shares the display origin; its safe area is relative to that same origin. */
    private fun areaDict(display: AirPlayDisplayConfig, index: Int, area: AirPlayViewArea): Map<String, Any?> {
        val safe = area.safeArea ?: AirPlayInsets()
        return linkedMapOf(
            "viewAreaIndex" to index,
            "widthPixels" to area.widthPixels,
            "heightPixels" to area.heightPixels,
            "originXPixels" to 0,
            "originYPixels" to 0,
            "viewAreaTransitionControl" to 0,
            "viewAreaSupportsFocusTransfer" to false,
            "safeArea" to linkedMapOf(
                "widthPixels" to (area.widthPixels - safe.left - safe.right),
                "heightPixels" to (area.heightPixels - safe.top - safe.bottom),
                "originXPixels" to safe.left,
                "originYPixels" to safe.top,
                "drawUIOutsideSafeArea" to (display.safeAreaDrawOutside ?: true),
            ),
        ).apply {
            // 参照实现 dk.java:3653-3655：y5.m（statusBarEdge）为 0 时不输出 viewAreaStatusBarEdge。
            if (display.statusBarEdge != 0) put("viewAreaStatusBarEdge", display.statusBarEdge)
        }
    }

    private fun areaDict(display: AirPlayDisplayConfig): Map<String, Any?> {
        // The session SETUP response enables "viewAreas", so /info must always describe one.
        // A display without custom insets uses the full panel for both the view and safe areas.
        val view = display.viewArea ?: AirPlayInsets()
        val width = display.widthPixels
        val height = display.heightPixels
        val result = linkedMapOf<String, Any?>(
            "viewAreaIndex" to 0,
            "widthPixels" to (width - view.left - view.right),
            "heightPixels" to (height - view.top - view.bottom),
            "originXPixels" to view.left,
            "originYPixels" to view.top,
            "viewAreaTransitionControl" to 0,
            "viewAreaSupportsFocusTransfer" to false,
        )
        // 参照实现 dk.java:3653-3655：y5.m（statusBarEdge）为 0 时不输出 viewAreaStatusBarEdge。
        if (display.statusBarEdge != 0) result["viewAreaStatusBarEdge"] = display.statusBarEdge
        val safe = display.safeArea ?: AirPlayInsets()
        val safeArea = linkedMapOf<String, Any?>(
            "widthPixels" to (width - safe.left - safe.right),
            "heightPixels" to (height - safe.top - safe.bottom),
            "originXPixels" to safe.left,
            "originYPixels" to safe.top,
            "drawUIOutsideSafeArea" to (display.safeAreaDrawOutside ?: true),
        )
        result["safeArea"] = safeArea
        return result
    }
}

/** Ordinary alternate-display UI control, independent of the Ultra vehicle/UI-sync stack. */
internal object AirPlayDisplayControlFactory {
    fun create(config: AirPlayConfig, send: (Map<String, Any?>) -> Boolean, log: (String) -> Unit) =
        Session(config, send, log)

    class Session internal constructor(
        private val config: AirPlayConfig,
        private val send: (Map<String, Any?>) -> Boolean,
        private val log: (String) -> Unit,
    ) {
        private var enabled: Set<String>? = null
        private var altUrls = emptyList<String>()
        private val selected = linkedMapOf<String, String>()
        private val previous = linkedMapOf<String, String>()
        private val pending = linkedMapOf<String, Map<String, Any?>>()
        private var pendingResponses = 0
        private var alternateReady = false
        private var altKeyFramePending = false
        private var viewAreaIndex = config.main.initialViewArea
        private val viewAreaCount = config.main.viewAreas.size.coerceAtLeast(1)

        private fun isUltraUiSync(): Boolean = "uiSync" in enabled.orEmpty()

        // 参照实现 s5.b() / s5.c()（s5.java:71-83）：会话带主题（h7 != null 且主题装配出显示器）时，
        // /info 里仪表 / 主屏的 display uuid 就是主题的 display id（Cluster_Display / Center_Display），
        // 没有主题才是 b7e6c5a0 标准格式。商家实跑日志里的标准 UUID 来自未装配主题的普通会话
        // （conn3.log：displays=[b7e6c5a0-1111…, b7e6c5a0-2222…]，无 uiSync 通道），不是"商家永远用标准 UUID"。
        // displayPanels 的 uid（UltraInfoInjector：取 displays 里的 uuid）、HID 设备与 native create 配置
        // （v50.java:66-70 取同一套主题 display id）必须用同一套值，否则 /info 与 create 配置对不上。
        private fun activeMainUuid(): String =
            if (isUltraUiSync()) {
                runCatching {
                    com.carup.car.ultra.UltraInfoInjector.activeMainDisplayUuid(
                        com.carup.car.ultra.UltraEapBridge.appContext(),
                    )
                }.getOrNull()?.takeIf { it.isNotEmpty() } ?: AirPlayInfoPlist.MAIN_UUID
            } else {
                AirPlayInfoPlist.MAIN_UUID
            }

        private fun activeAltUuid(): String =
            if (isUltraUiSync()) {
                runCatching {
                    com.carup.car.ultra.UltraInfoInjector.activeClusterDisplayUuid(
                        com.carup.car.ultra.UltraEapBridge.appContext(),
                    )
                }.getOrNull()?.takeIf { it.isNotEmpty() } ?: AirPlayInfoPlist.ALT_UUID
            } else {
                AirPlayInfoPlist.ALT_UUID
            }

        @Synchronized fun acceptsViewAreas(): Boolean = "viewAreas" in enabled.orEmpty()

        /** Queues the switch until the event channel is ready and pending responses finish. */
        @Synchronized fun showViewArea(index: Int): Boolean {
            if (index !in 0 until viewAreaCount || "viewAreas" !in enabled.orEmpty()) return false
            viewAreaIndex = index
            val mainId = activeMainUuid()
            pending["area:$mainId"] = AirPlayInfoPlist.viewAreaCommand(index, viewAreaCount, mainId)
            flush()
            return true
        }

        @Synchronized fun negotiate(value: Any?, eventPortAvailable: Boolean): List<String> {
            val requested = strings(value)
            // Reference implementation e7.java:1133-1156 emits the fixed supported accessory feature set
            // without intersecting the phone's proposal or adding hevc/uiContext.
            // altScreen 只看仪表显示配置（e7.java:1138 `this.Y.f != null`），不再要求事件端口；
            // iAPChannel 保留事件端口条件（与 Ultra 分支 ia.u 一致）。Ultra 路径的「支持集 ∩ 请求」在
            // UltraInfoInjector.negotiateUltra（e7.java:1158-1212）。
            val accepted = linkedSetOf<String>().apply {
                if (eventPortAvailable) add("iAPChannel")
                add("viewAreas")
                if (config.cluster != null) add("altScreen")
                if (config.videoPlayback.enabled) add("videoPlayback")
            }
            enabled = accepted
            if ("altScreen" in accepted && !isUltraUiSync()) {
                altUrls.firstOrNull()?.let { select(activeAltUuid(), it) }
            }
            log("airplay SETUP feature proposal requested=$requested enabled=$accepted")
            return accepted.toList()
        }

        /** Keeps displayControl state synchronized when UltraInfoInjector appends features during SETUP. */
        @Synchronized fun syncNegotiatedFeatures(features: Collection<String>) {
            val updated = features.toCollection(linkedSetOf())
            enabled = updated
            if ("uiSync" in updated) {
                selected.remove(AirPlayInfoPlist.ALT_UUID)
                pending.remove(AirPlayInfoPlist.ALT_UUID)
            } else if ("altScreen" in updated) {
                altUrls.firstOrNull()?.let { select(activeAltUuid(), it) }
            }
        }

        @Synchronized fun info(request: Map<String, Any?>): Map<String, Any?> {
            altUrls = strings(request["altScreenURLs"])
            val uiSync = isUltraUiSync()
            val mainId = activeMainUuid()
            val altId = activeAltUuid()
            if ("altScreen" in enabled.orEmpty() && !uiSync) {
                val url = config.cluster?.initialUrl?.takeIf { it in altUrls } ?: altUrls.firstOrNull()
                url?.let { select(altId, it) }
            }
            // 对齐参照实现 dk.java:3183-3195（n30Var）：Ultra uiSync 生效时，主屏与仪表画布均须按主题包声明尺寸
            // （1920x720）并清空 viewArea/safeArea/viewAreas，避免在未刷 V14 的 1030x509 车机上 iPhone 仍按 1920x720
            // 排版却只编码左上角 1030x508 导致车标与道路被裁出屏幕。
            val mainCanvas = if (uiSync) {
                runCatching {
                    com.carup.car.ultra.UltraInfoInjector.activeMainCanvasSize(
                        com.carup.car.ultra.UltraEapBridge.appContext(),
                    )
                }.getOrNull()
            } else {
                null
            }
            val main = if (mainCanvas != null && mainCanvas.size == 2) {
                config.main.copy(
                    widthPixels = mainCanvas[0],
                    heightPixels = mainCanvas[1],
                    viewArea = null,
                    safeArea = null,
                    viewAreas = emptyList(),
                    initialViewArea = 0,
                    initialUrl = selected[mainId] ?: config.main.initialUrl,
                )
            } else {
                config.main.copy(
                    initialUrl = selected[mainId] ?: config.main.initialUrl,
                    initialViewArea = viewAreaIndex,
                )
            }
            // 对齐参照实现 dk.java:3204-3209：Ultra 主题会话（uiSync 生效）下 111 仪表由 uiSync/displayPlugins 接管，
            // 清空 initialURL 且同步对齐主题包 Cluster_Display 画布尺寸（1920x720）与等比物理宽度（保持 @2x DPI）。
            val clusterCanvas = if (uiSync) {
                runCatching {
                    com.carup.car.ultra.UltraInfoInjector.activeClusterCanvasSize(
                        com.carup.car.ultra.UltraEapBridge.appContext(),
                    )
                }.getOrNull()
            } else {
                null
            }
            val cluster = config.cluster?.let { base ->
                if (uiSync) {
                    if (clusterCanvas != null && clusterCanvas.size == 2) {
                        val mainW = main.widthPixels.coerceAtLeast(1)
                        val mainMm = main.widthPhysicalMm ?: AirPlayDisplaySettings.DEFAULT_WIDTH_PHYSICAL_MM
                        val scaledMm = Math.round(
                            mainMm.toDouble() * clusterCanvas[0].toDouble() / mainW.toDouble(),
                        ).toInt().coerceIn(1, 2000)
                        base.copy(
                            widthPixels = clusterCanvas[0],
                            heightPixels = clusterCanvas[1],
                            widthPhysicalMm = scaledMm,
                            heightPhysicalMm = null,
                            viewArea = null,
                            safeArea = null,
                            initialUrl = null,
                        )
                    } else {
                        base.copy(initialUrl = null)
                    }
                } else {
                    base.copy(initialUrl = selected[altId] ?: base.initialUrl)
                }
            }
            val info = AirPlayInfoPlist.build(
                config.copy(main = main, cluster = cluster),
                enabled,
                mainUuid = mainId,
                altUuid = altId,
            ).toMutableMap()
            if ("uiContext" in enabled.orEmpty()) {
                info["uiContextLastOnDisplayURLs"] = previous.values.distinct()
            }
            log("airplay /info altScreenURLs=$altUrls selected=${selected[altId] ?: "none"} mainUuid=$mainId altUuid=$altId uiSync=$uiSync")
            // altScreenURLs belongs to the phone's request; never echo it as a response sidecar.
            return info
        }

        @Synchronized fun screenReady(type: Int) {
            if (type == 111) {
                alternateReady = true
                if (!isUltraUiSync()) {
                    val altId = activeAltUuid()
                    selected[altId]?.let {
                        pending[altId] = command("showUI", linkedMapOf("uuid" to altId, "url" to it))
                    }
                    // 与参照实现 e7.java:45-46 一致：非 Ultra 仪表 showUI 发出后立刻再发一条 forceKeyFrame。
                    altKeyFramePending = true
                }
            }
        }

        @Synchronized fun screenClosed(type: Int) {
            if (type == 111) alternateReady = false
        }

        @Synchronized fun acceptsAlternateScreen(): Boolean = "altScreen" in enabled.orEmpty()

        @Synchronized fun receive(type: String, params: Map<String, Any?>) {
            val features = enabled.orEmpty()
            val mainId = activeMainUuid()
            val altId = activeAltUuid()
            when (type) {
                "suggestUI", "changeUIContext" -> {
                    if ("uiContext" !in features && "altScreen" !in features) return
                    val offered = if (type == "suggestUI") strings(params["urls"])
                        else listOfNotNull((params["url"] as? String)?.takeIf { it.isNotBlank() })
                    val explicit = (params["uuid"] ?: params["displayUUID"]) as? String
                    val alt = explicit == altId || (explicit == null && offered.any { it in altUrls })
                    val uuid = explicit ?: if (alt) altId else mainId
                    require(uuid == mainId || (uuid == altId && "altScreen" in features)) {
                        "Unknown UI display UUID"
                    }
                    val url = if (alt && explicit == null) offered.firstOrNull { it in altUrls } else offered.firstOrNull()
                    url?.let { select(uuid, it) }
                }
                "requestViewArea" -> {
                    if ("viewAreas" !in features) return
                    val uuid = params["displayUUID"] as? String ?: throw IllegalArgumentException("Missing displayUUID")
                    require(uuid == mainId || (uuid == altId && "altScreen" in features))
                    val view = params["viewArea"]
                    val index = (view as? Number)?.toLong() ?: ((view as? Map<*, *>)?.get("viewAreaIndex") as? Number)?.toLong()
                    // The host owns area selection (it follows the activity size); only the
                    // currently shown main area is confirmed.
                    val current = if (uuid == mainId) viewAreaIndex else 0
                    require(index == current.toLong()) { "Unknown view area" }
                    pending["area:$uuid"] = if (uuid == mainId && config.main.viewAreas.isNotEmpty()) {
                        AirPlayInfoPlist.viewAreaCommand(current, viewAreaCount, mainId)
                    } else {
                        command("updateViewArea", linkedMapOf(
                            "uuid" to uuid, "viewAreaIndex" to 0, "adjacentViewAreas" to emptyList<Int>(), "animationDurationMillis" to 0,
                        ))
                    }
                }
            }
        }

        @Synchronized fun responseStarted() {
            pendingResponses++
        }

        @Synchronized fun responseSent() {
            pendingResponses--
            flush()
        }

        @Synchronized fun flush() {
            if (pendingResponses != 0) return
            val altId = activeAltUuid()
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val (key, value) = iterator.next()
                if (key == altId && !alternateReady) continue
                if (!send(value)) break
                log("airplay display command sent type=${value["type"]} params=${value["params"]}")
                iterator.remove()
                // showUI 发完紧跟 forceKeyFrame（参照实现同序），强制手机重推一整帧。
                if (key == altId && altKeyFramePending) {
                    altKeyFramePending = false
                    val keyFrame = command("forceKeyFrame", linkedMapOf("uuid" to altId))
                    if (!send(keyFrame)) {
                        altKeyFramePending = true
                        break
                    }
                    log("airplay display command sent type=forceKeyFrame params=${keyFrame["params"]}")
                }
            }
        }

        private fun select(uuid: String, url: String) {
            if (selected[uuid] == url) return
            selected[uuid]?.let { previous[uuid] = it }
            selected[uuid] = url
            pending[uuid] = command("showUI", linkedMapOf("uuid" to uuid, "url" to url))
            log("airplay display UI selected uuid=$uuid url=$url")
        }

        private fun command(type: String, params: Map<String, Any?>): Map<String, Any?> =
            linkedMapOf("type" to type, "params" to params)

        private fun strings(value: Any?): List<String> = (value as? List<*>)
            .orEmpty().filterIsInstance<String>().filter { it.isNotBlank() }.distinct()
    }
}
