package com.shilapi.xcertplay.ui.ultra

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carup.car.cluster.FawNavigationBridge
import com.carup.car.media.QisiMediaBridge
import com.carup.car.ultra.AmbientRhythmController
import com.carup.car.ultra.OnlineLyricsClient
import com.carup.car.ultra.UltraEntertainmentConfig
import com.carup.car.ultra.UltraVehicleClient
import com.carup.car.ultra.UltraMerchantPresentation
import com.carup.car.ultra.VehicleDataHub
import com.carup.car.ultra.merchant.MerchantAmbientFrameSource
import com.carup.car.ultra.merchant.MerchantNavOverlayView
import com.carup.car.ultra.merchant.MerchantNavSettings
import kotlinx.coroutines.delay

@Composable
fun ImmersiveEntertainmentOverlay(
    sessionActive: Boolean,
    modifier: Modifier = Modifier,
    // 会话本身还在不在（不看菜单、安全区编辑这类遮挡）。会话没了才清退在线歌词。
    sessionConnected: Boolean = sessionActive,
) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(UltraEntertainmentConfig.load(context)) }

    DisposableEffect(context) {
        // 仪表侧联动歌词：进出沉浸覆盖层时注册 / 注销仪表的整屏渲染器（是否启用见 MerchantClusterLyricsStage.ENABLED）
        MerchantClusterLyricsStage.install()
        val listener = UltraEntertainmentConfig.Listener { updated -> config = updated }
        UltraEntertainmentConfig.addListener(listener)
        onDispose {
            MerchantClusterLyricsStage.remove()
            UltraEntertainmentConfig.removeListener(listener)
            AmbientRhythmController.get().setParkedImmersiveActive(false)
            UltraMerchantPresentation.setLinkedLyricLine("")
            // 参照实现 i74.close() / a64.b()——控制器关闭时先整体复位在线歌词状态机
            // （取消在途请求、清缓存），再关掉它。
            runCatching { OnlineLyricsClient.reset() }
        }
    }

    // 会话结束或歌词功能被关掉才整体复位在线歌词（取消在途请求、清缓存）。
    // 菜单、安全区编辑只是把覆盖层挡住，不算会话结束：那里不清，否则每开关一次菜单都要重新取一遍词。
    if (!sessionConnected || !config.enabled) {
        LaunchedEffect(Unit) {
            runCatching { OnlineLyricsClient.reset() }
        }
    }

    if (!sessionActive || !config.enabled) {
        LaunchedEffect(Unit) {
            AmbientRhythmController.get().setParkedImmersiveActive(false)
            UltraMerchantPresentation.setLinkedLyricLine("")
        }
        return
    }

    var mediaTitle by remember { mutableStateOf("") }
    var mediaArtist by remember { mutableStateOf("") }
    var mediaAlbum by remember { mutableStateOf("") }
    var mediaApp by remember { mutableStateOf("") }
    var mediaStatus by remember { mutableIntStateOf(0) }
    var mediaElapsedMs by remember { mutableLongStateOf(0L) }
    var mediaDurationMs by remember { mutableLongStateOf(0L) }
    var mediaCover by remember { mutableStateOf<Bitmap?>(null) }

    // 1-second gear stability hold debounce matching reference implementation r54/t54
    var confirmedGear by remember { mutableIntStateOf(-1) }
    var candidateGear by remember { mutableIntStateOf(-1) }
    var candidateSinceMs by remember { mutableLongStateOf(-1L) }
    var dismissedGear by remember { mutableIntStateOf(Int.MIN_VALUE) }
    // 歌词门（参照实现 t54.b：P/N 沉浸开关 + 手动退出标记）与停车音乐面板门分开记
    var lyricsGate by remember { mutableStateOf(false) }
    var panelGate by remember { mutableStateOf(PanelGateState()) }

    var lyricLines by remember { mutableStateOf<List<OnlineLyricsClient.LyricLine>>(emptyList()) }
    // 参照实现 r64.d：行对象为空（行间空隙）时保留上一行的词，渲染层接着做入场 / 漂浮
    var stagedLineText by remember { mutableStateOf("") }
    // 实时播放读数（位置采样 + 时长 + 在播）与按实时位置选出的当前行。
    var lyricReading by remember { mutableStateOf<MerchantLyricsClock.Reading?>(null) }
    var liveLyricLine by remember { mutableStateOf<OnlineLyricsClient.LyricLine?>(null) }
    val navSettings = remember(config) { MerchantNavSettings.from(config) }
    // 参照实现 r64.getLinkedAmbientActive$common()（r64.java:428-436）：氛围音乐活跃 && settings.j(ambientRhythm)
    //   && (settings.e(parkedLyrics) || settings.w(foliaLyrics)) && settings.i(linkedLyrics)。
    // 由每帧求值器更新，不再单独跑 120ms 循环。
    var linkedAmbient by remember { mutableStateOf(false) }

    // 参照实现 500ms 状态轮询：媒体元数据、播放状态、位置、时长。
    // 逐词进度不靠它 —— MerchantLyricsView 拿到（位置, 时刻）后自己往前推。
    LaunchedEffect(config) {
        while (true) {
            mediaTitle = QisiMediaBridge.mediaTitle().orEmpty()
            mediaArtist = QisiMediaBridge.mediaArtist().orEmpty()
            mediaAlbum = QisiMediaBridge.mediaAlbum().orEmpty()
            mediaApp = QisiMediaBridge.mediaAppName().orEmpty()
            mediaStatus = QisiMediaBridge.mediaStatus()
            mediaElapsedMs = QisiMediaBridge.mediaElapsedMs()
            mediaDurationMs = QisiMediaBridge.mediaDurationMs()
            mediaCover = QisiMediaBridge.mediaCover()
            delay(500L)
        }
    }

    // 参照实现 r64.e(now) 每帧求值器：挡位、面板门、歌词门、当前行、推给仪表联动。
    // 节拍在循环末尾（歌词在动或氛围联动时 50ms，否则 250ms）；挡位 200ms 快通道在 UltraVehicleClient 里，不在这里。
    LaunchedEffect(config) {
        while (true) {
            val title = mediaTitle
            val artist = mediaArtist

            val snap = VehicleDataHub.get().snapshot()
            val nowMs = SystemClock.elapsedRealtime()
            val freshGear = if (
                snap != null &&
                snap.live &&
                snap.gear in 0..8 &&
                (nowMs - snap.ts) in 0L..3000L
            ) {
                snap.gear
            } else {
                -1
            }
            if (freshGear < 0) {
                candidateGear = -1
                candidateSinceMs = -1L
                confirmedGear = -1
            } else if (freshGear != candidateGear) {
                candidateGear = freshGear
                candidateSinceMs = nowMs
            } else if (freshGear != confirmedGear && candidateSinceMs >= 0L && (nowMs - candidateSinceMs) >= 1000L) {
                confirmedGear = freshGear
                dismissedGear = Int.MIN_VALUE
            }

            // 参照实现 t9.java:1661-1671：每次媒体状态更新都调一次 a64.f —— 换歌、在途、次数≤3、退避、
            // 暂停满 5 分钟复位，全部由 OnlineLyricsClient 内部按参照实现状态机处理。
            //   z15(active) = enabled && !z(navigation) && j74.y(onlineLyrics) —— 不看挡位
            //   z16(wanted) = enabled && !demo && (parkedLyricsActive || foliaActive)
            // parkedLyricsActive/foliaActive = r64.e t54.b(...)（P/N 挡位 + 1s 稳定 + 导航/内容/退出闸门）
            // 非驻车只把 wanted 置 false 走 a64.f 的 "活跃但不要歌词" 分支（记 j0、满 5 分钟清行、预算保留），
            // 不调 reset()（reset = a64.b()，参照实现只在歌词功能被关掉时调）。
            // 停车音乐面板门（参照实现 r64.java:236-265 的 u0 分支）。
            //   z6 = enabled && parkedMusic && !route —— 只认 P 档，不看「沉浸 P/N」开关（那是歌词门 t54.b 的参数）；
            //   z5 = 有媒体；读数只认「有效档」（年龄 ≤ 1000ms，r54.validMillis），时间戳取挡位 200ms 快通道；
            //   读数无效或不是 P → 清计时；同一 P 读数稳定满 1000ms 才出面板。
            val panelAllowed =
                config.enabled &&
                    config.parkedMusic &&
                    !FawNavigationBridge.isNavigationActive() &&
                    (title.isNotBlank() || mediaCover != null)
            val fastLaneGear = UltraVehicleClient.gearReading()
            val panelValidGear: Int
            val panelSampleAtMs: Long
            if (fastLaneGear != null) {
                panelValidGear = fastLaneGear.valid(nowMs)?.toInt() ?: -1
                panelSampleAtMs = fastLaneGear.atMs
            } else if (snap != null && snap.live && snap.gear in 0..8 && (nowMs - snap.ts) in 0L..1000L) {
                panelValidGear = snap.gear
                panelSampleAtMs = snap.ts
            } else {
                panelValidGear = -1
                panelSampleAtMs = if (snap != null) snap.ts else -1L
            }
            panelGate = parkedPanelStep(panelAllowed, panelValidGear, panelSampleAtMs, panelGate, nowMs)

            val lyricsActive = config.enabled && config.onlineLyrics
            val parkedNow = lyricsGateOpen(
                config.enabled,
                config.parkedMusic,
                config.allowsGear(confirmedGear),
                FawNavigationBridge.isNavigationActive(),
                mediaTitle.isNotBlank() || mediaCover != null,
                dismissedGear == confirmedGear,
            )
            // 双击只把歌词门关掉（参照实现 l64.java:35-38 只 reset 歌词门 r0），面板门不含手动退出标记。
            lyricsGate = parkedNow
            if (lyricsActive) {
                OnlineLyricsClient.request(
                    title, artist, mediaDurationMs, mediaAlbum,
                    title.isNotBlank(),
                    (parkedNow && config.parkedLyrics) || (parkedNow && config.foliaLyrics),
                )
                lyricLines = if (title.isBlank()) {
                    emptyList()
                } else {
                    OnlineLyricsClient.currentLines(title, artist, mediaDurationMs, mediaAlbum)
                }
            } else if (lyricLines.isNotEmpty()) {
                // 参照实现 a64.b()：仅在线歌词开关关闭（j74.y=false）时整体复位
                OnlineLyricsClient.reset()
                lyricLines = emptyList()
            }

            // 位置 / 状态 / 时长直接读桥上的缓存值，不用 500ms 轮询的状态值。
            // 位置值一变就记下采样时刻，按实时位置选行：换行最多晚一个节拍，而不是一个轮询周期。
            lyricReading = MerchantLyricsClock.poll(
                lyricReading,
                QisiMediaBridge.mediaElapsedMs(),
                QisiMediaBridge.mediaStatus(),
                QisiMediaBridge.mediaDurationMs(),
                nowMs,
            )
            val positionMs = lyricReading?.positionMs(nowMs) ?: -1L
            val idx = if (positionMs < 0L) -1 else OnlineLyricsClient.activeLineIndex(lyricLines, positionMs)
            val activeLine = if (idx >= 0 && idx < lyricLines.size) lyricLines[idx] else null
            // LyricLine 没重写 equals：行对象不变，这次写入不会触发重组。
            liveLyricLine = activeLine
            activeLine?.text?.let { if (MerchantLyricMath.normalizeText(it).isNotEmpty()) stagedLineText = it }
            if (parkedNow && config.linkedLyrics && activeLine != null) {
                UltraMerchantPresentation.setLinkedLyricState(
                    activeLine,
                    // 仪表侧拿到位置后按它绑定的时刻往前推，所以要给此刻的实时位置；给快照会晚一个上报间隔。
                    if (positionMs >= 0L) positionMs else mediaElapsedMs,
                    config.foliaEffect,
                    config.foliaLyrics,
                    lyricReading?.playing ?: (mediaStatus == 1),
                )
            } else if (parkedNow && config.linkedLyrics && mediaTitle.isNotBlank() && mediaStatus == 1) {
                UltraMerchantPresentation.setLinkedLyricLine("$mediaTitle · $mediaArtist")
            } else {
                UltraMerchantPresentation.setLinkedLyricLine("")
            }

            // 参照实现氛围联动（r64.b）：原来单独的 120ms 循环并入每帧求值器
            linkedAmbient = MerchantAmbientFrameSource.linkedAmbientActive(AmbientRhythmController.get().ambientMusicActive(), navSettings)
            // 参照实现 x64.v / n54.v：(在播 && 有词 && (行对象为空 || 行带逐词时间)) || 封面主色过渡中。
            // 主色过渡只有渲染层知道，这里不计 —— 换封面后的 800ms 求值器仍是 250ms（渲染层自己按 50ms 重绘）。
            val lyricsAnimating = MerchantParkedLyrics.animating(
                playing = mediaStatus == 1,
                hasWords = stagedLineText.isNotBlank(),
                hasLine = activeLine != null,
                hasWordTiming = MerchantParkedLyrics.lineHasTiming(
                    activeLine?.text.orEmpty(),
                    activeLine?.words.orEmpty().map { MerchantLyricSegment(it.startMs, it.endMs, it.text) },
                ),
                tintFading = false,
            )
            // r64.java:629-633：歌词在动或氛围联动 → 50ms，否则 250ms
            delay(if (lyricsAnimating || linkedAmbient) 50L else 250L)
        }
    }

    val navActive = FawNavigationBridge.isNavigationActive()
    val hasMedia = mediaTitle.isNotBlank() || mediaCover != null
    // 参照实现 r64.e 的 u0 面板门（r64.java:236-265）：enabled && parkedMusic && !route && 有媒体 && P 档有效读数稳定满 1000ms。
    // 不看「沉浸 P/N」开关，不含手动退出标记 —— 双击只退歌词。
    val wantParkedPanel =
        config.enabled &&
            config.parkedMusic &&
            panelGate.stable &&
            !navActive &&
            hasMedia

    LaunchedEffect(wantParkedPanel) {
        AmbientRhythmController.get().setParkedImmersiveActive(wantParkedPanel)
        runCatching {
            com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                com.carup.car.cluster.IncidentArchiveManager.CAT_IMMERSIVE,
                "parkedPanel=$wantParkedPanel gear=$confirmedGear nav=$navActive",
            )
        }
    }

    // 参照实现 r64.getLinkedLyricsActive$common()（r64.java:438-444）：
    //   (t0 沉浸 || w0 folia) && settings.i(linkedLyrics) && (settings.e(parkedLyrics) || settings.w(foliaLyrics))
    //   settings 即参照实现 j74：i = linkedLyrics、j = ambientRhythm（j74.java:170-173）；下面的 config.linkedLyrics 对应 settings.i。
    //   v2 的 (t0||w0) ≈ 歌词门 lyricsGate（P/N 沉浸开关 + 导航 / 媒体 / 手动退出闸门）；
    //   不再多要求「氛围律动」。
    val linkedLyrics =
        lyricsGate &&
            config.linkedLyrics &&
            (config.parkedLyrics || config.foliaLyrics)
    // 参照实现 r64.getLinkedAmbientActive$common()（r64.java:377-386）：v0 && j && (e||w) && i；v0 = AmbientRhythmController.ambientMusicActive()
    // 参照实现 m64.c():70-72：z2 = i0(outputEnabled) && linkedLyrics；z = i0 && (z2 || (linkedAmbient && settings.v(ambientEdge)))
    // 边框层独立于 wantParkedPanel（wantParkedPanel 只管 ParkedEntertainmentPanel）。
    val edgeVisible = linkedLyrics || (linkedAmbient && navSettings.ambientEdge)
    // 参照实现 m64.b / rz case 0：联动歌词激活且这一层在屏上时，从按下起整段手势
    // 留在车机侧，不落到下面的 CarPlay 画面转发给 iPhone；双击退歌词（参照实现 l64）。停车面板在时它自己已经
    // 拦了，这里只补「歌词层在、面板不在」的那种（比如允许 N 挡时）——否则画面还在、触摸却没人接。
    val lyricsLayerVisible = linkedLyrics && !wantParkedPanel
    val lyricsLayerModifier = if (lyricsLayerVisible) {
        modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { dismissedGear = confirmedGear }) }
    } else {
        modifier.fillMaxSize()
    }

    Box(modifier = lyricsLayerModifier) {
        if (edgeVisible) {
            // 参照实现 m64（主屏沉浸 View）：复用 MerchantNavOverlayView.drawAmbient(canvas, now, mainSide = true)
            // 即 r64.a(canvas, now, w54.Y)，MAIN 路径 l8.b/e（12..3828）镜像 translate(-1920,0)。
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MerchantMainAmbientEdgeView(ctx).apply {
                        setClickable(false)
                        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
                    }
                },
                update = { view ->
                    view.bind(navSettings, linkedLyrics, config.enabled, mediaStatus == 1)
                },
            )
        }

        AnimatedVisibility(
            visible = wantParkedPanel,
            enter = fadeIn(animationSpec = tween(250)),
            exit = fadeOut(animationSpec = tween(200)),
        ) {
            ParkedEntertainmentPanel(
                config = config,
                title = mediaTitle,
                artist = mediaArtist,
                album = mediaAlbum,
                appName = mediaApp,
                status = mediaStatus,
                elapsedMs = mediaElapsedMs,
                durationMs = mediaDurationMs,
                live = lyricReading,
                activeLine = liveLyricLine,
                cover = mediaCover,
                lyricLines = lyricLines,
                lyricsVisible = lyricsGate,
                onDoubleTapDismiss = { dismissedGear = confirmedGear },
            )
        }
    }
}

/**
 * 参照实现 m64（主屏沉浸 View）的 v2 复刻：只承载氛围边框绘制，歌词由 ParkedEntertainmentPanel 绘制。
 * - 可见性（参照实现 m64.c():70-72）：z2 = linkedLyrics；z = z2 || (linkedAmbient && settings.v)
 *   由 ImmersiveEntertainmentOverlay 计算 edgeVisible 并决定是否组合本 View（等价 setVisibility）。
 * - onDraw（参照实现 m64.onDraw:138-166）：
 *   1) 条件再次校验，不满足则 c() 退回（v2 直接 return）；
 *   2) save → scale = min(w/1920, h/720)，translate((w-1920·s)/2, (h-720·s)/2)（y21.C），scale(s,s)；
 *   3) if (linkedLyrics) {画歌词}（v2 由 ParkedEntertainmentPanel 承担，本 View 不重复绘制）；
 *   4) 无条件 r64.a(canvas, now, w54.Y) → MerchantNavOverlayView.drawAmbient(canvas, now, mainSide = true)；
 *   5) restore；下一帧 (lyricsAnimating || r64.b(now)) ? 50 : 250 → postInvalidateDelayed。
 * 绘制载体复用 [MerchantNavOverlayView] 的公开 drawAmbient/ambientGate/setSettings，本类不修改它。
 */
private class MerchantMainAmbientEdgeView(context: Context) : View(context) {
    private val host: MerchantNavOverlayView = MerchantNavOverlayView(context)
    private var settings: MerchantNavSettings = MerchantNavSettings.defaults()
    private var linkedLyrics: Boolean = false
    private var outputEnabled: Boolean = false
    private var lyricsAnimating: Boolean = false
    private val refreshRunnable = Runnable { invalidate() }

    init {
        setWillNotDraw(false)
    }

    fun bind(settings: MerchantNavSettings, linkedLyrics: Boolean, outputEnabled: Boolean, lyricsAnimating: Boolean) {
        host.setSettings(settings)
        this.settings = settings
        this.linkedLyrics = linkedLyrics
        this.outputEnabled = outputEnabled
        this.lyricsAnimating = lyricsAnimating
        invalidate()
    }

    /** 参照实现 m64.c()：i0 && (z2 || (linkedAmbient && settings.v))；这里 i0 = outputEnabled（session 活跃且 enabled）。 */
    private fun merchantVisible(now: Long): Boolean {
        if (!outputEnabled) return false
        val z2 = linkedLyrics
        val linkedAmbient = MerchantAmbientFrameSource.linkedAmbientActive(
            AmbientRhythmController.get().ambientMusicActive(), settings,
        )
        return z2 || (linkedAmbient && settings.ambientEdge)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.elapsedRealtime()
        if (!merchantVisible(now)) {
            // 参照实现 m64.onDraw:143-146：条件不满足 → c() 重算可见性并 return
            return
        }
        val save = canvas.save()
        // 参照实现 m64.onDraw:148-150：fMin = min(w/1920, h/720)；translate(y21.C(1920,fMin,w,2), y21.C(720,fMin,h,2))；scale
        val fMin = Math.min(width / 1920.0f, height / 720.0f)
        canvas.translate((width - 1920.0f * fMin) / 2.0f, (height - 720.0f * fMin) / 2.0f)
        canvas.scale(fMin, fMin)
        // 参照实现 m64.onDraw:152-161：if (linkedLyrics) {画歌词} —— v2 由 ParkedEntertainmentPanel 绘制歌词，
        // 该面板的显示闸门 wantParkedPanel ⊇ linkedLyrics，条件保持参照实现语义，此处不重复绘制。
        // 参照实现 m64.onDraw:163：无条件 r64.a(canvas, now, w54.Y) —— MAIN 路径（12..3828）+ translate(-1920,0) 镜像
        host.drawAmbient(canvas, now, true)
        canvas.restoreToCount(save)
        // 参照实现 m64.onDraw:164-168：j0 = (lyricsAnimating || r64.b(now)) ? 50 : 250；attached && shown && windowVisible → postDelayed
        val nextDelay = if (lyricsAnimating || host.ambientGate(now)) 50L else 250L
        removeCallbacks(refreshRunnable)
        if (isAttachedToWindow && isShown && windowVisibility == VISIBLE) {
            postDelayed(refreshRunnable, nextDelay)
        }
    }

    override fun onDetachedFromWindow() {
        // 参照实现 m64.onDetachedFromWindow：removeCallbacks；j0 = 0
        removeCallbacks(refreshRunnable)
        super.onDetachedFromWindow()
    }
}

/**
 * 停车音乐面板门（参照实现 r64.java:236-265 的 u0 分支）：只认 P 档有效读数，且同一读数稳定满 1000ms。
 * 不看「沉浸 P/N」开关（那是歌词门的参数），也没有「手动退出」入参 —— 双击只退歌词。
 *
 * @param gateOpen   enabled && parkedMusic && 无导航 && 有媒体
 * @param validGear   有效档挡位读数（参照实现 r54.valid，年龄 ≤ 1000ms），0 = P，无有效读数传 -1
 * @param sampleAtMs  该读数的采样时刻（参照实现 r54.b）；无读数传 -1
 * @param state       上一步返回的状态，首次传 null
 */
internal fun parkedPanelStep(
    gateOpen: Boolean,
    validGear: Int,
    sampleAtMs: Long,
    state: PanelGateState?,
    nowMs: Long,
): PanelGateState {
    var sinceMs = state?.sinceMs ?: -1L
    val lastSampleAtMs = state?.lastSampleAtMs ?: -1L
    // 参照实现 r64.java:246-249：门关着、读数无效或不是 P → X / Y 清空
    if (!gateOpen || validGear != 0) return PanelGateState()
    // 参照实现 r64.java:251-258：读数时间戳倒退、或距上一次超过 2000ms → 清计时
    if (lastSampleAtMs >= 0L && (sampleAtMs < lastSampleAtMs || sampleAtMs - lastSampleAtMs > 2000L)) sinceMs = -1L
    // 参照实现 r64.java:259-265：X 为空或系统时钟倒退 → X = now（本帧不稳定）；否则稳定 = now - X >= 1000
    if (sinceMs < 0L || nowMs < sinceMs) return PanelGateState(nowMs, sampleAtMs, false)
    return PanelGateState(sinceMs, sampleAtMs, nowMs - sinceMs >= 1000L)
}

/** 停车音乐面板门的计时状态：参照实现 de2.X（稳定计时起点）、de2.Y（上一次读数时间戳）。 */
internal data class PanelGateState(
    val sinceMs: Long = -1L,
    val lastSampleAtMs: Long = -1L,
    val stable: Boolean = false,
)

/** 歌词门（参照实现 t54.b 的静态前置 + l64 双击留下的手动退出标记）：P / N 是否放行由 [allowGear] 传入。 */
internal fun lyricsGateOpen(
    enabled: Boolean,
    parkedMusic: Boolean,
    allowGear: Boolean,
    hasRoute: Boolean,
    mediaPresent: Boolean,
    manuallyExited: Boolean,
): Boolean = enabled && parkedMusic && allowGear && !hasRoute && mediaPresent && !manuallyExited

@Composable
private fun ParkedEntertainmentPanel(
    config: UltraEntertainmentConfig,
    title: String,
    artist: String,
    album: String,
    appName: String,
    status: Int,
    elapsedMs: Long,
    durationMs: Long,
    /** 实时播放读数（位置采样 + 时长 + 在播）；null 表示求值器还没读到媒体状态。 */
    live: MerchantLyricsClock.Reading?,
    /** 调用方按实时位置选好的当前行（参照实现 a64.d 每帧选行）；null 表示此刻没有行。 */
    activeLine: OnlineLyricsClient.LyricLine?,
    cover: Bitmap?,
    lyricLines: List<OnlineLyricsClient.LyricLine>,
    lyricsVisible: Boolean,
    onDoubleTapDismiss: () -> Unit,
) {
    val coverBitmap = remember(cover) { cover?.asImageBitmap() }
    val splitBlurBg = remember(cover, config.linkedLyrics) {
        if (config.linkedLyrics) buildBlurredSplitAlbumBitmap(cover, leftHalf = false)?.asImageBitmap() else null
    }
    // 行由调用方按实时位置选好，这里只换成下标（LyricLine 没重写 equals，按对象比对）。
    // 改前用 500ms 轮询的位置快照选行，换行比参照实现晚一个轮询周期以内。
    val activeIdx = lyricLines.indexOf(activeLine)
    // 参照实现 r64.onDraw 三选一（r64.java:659 / :682）：停车歌词 t0（x64.b）优先于 Folia w0（n54.c），
    // 两者又优先于停车音乐面板 u0 —— parkedLyrics 开着就走停车歌词，否则才轮到 Folia。
    val merchantLyrics = lyricsVisible && (config.parkedLyrics || config.foliaLyrics)
    // v2 的车机主屏覆盖层承担参照实现 r64（仪表侧）的职责 → INSTRUMENT 版心与左半幅背景；
    // 要改成主屏形态（MAIN 版心、右半幅背景、漂浮大词）只动下面 side 一个参数。
    val merchantState = MerchantLyricsView.State(
        folia = !config.parkedLyrics && config.foliaLyrics,
        side = MerchantLyricMath.Side.INSTRUMENT,
        line = lyricLines.getOrNull(activeIdx),
        positionMs = elapsedMs,
        // 歌词按采样时刻往前推并封顶到时长；在播态用实时读数，暂停后不会多走一个轮询周期再弹回。
        sample = live?.sample,
        durationMs = live?.durationMs ?: 0L,
        playing = live?.playing ?: (status == 1),
        linked = config.linkedLyrics,
        effect = MerchantFoliaFx.of(config.foliaEffect) ?: MerchantFoliaFx.FUME,
        cover = cover,
        title = title,
        artist = artist,
        albumEnabled = config.album,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xD9090D16))
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onDoubleTapDismiss() })
            },
    ) {
        if (splitBlurBg != null && !merchantLyrics) {
            Image(
                bitmap = splitBlurBg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 36.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!merchantLyrics && (config.album || config.parkedMusic)) {
                Column(
                    modifier = Modifier.weight(0.42f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (config.album && coverBitmap != null) {
                        Image(
                            bitmap = coverBitmap,
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(220.dp)
                                .clip(RoundedCornerShape(20.dp)),
                        )
                    } else if (config.album) {
                        Box(
                            modifier = Modifier
                                .size(220.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF1E293B)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = title.take(1).ifBlank { "♪" },
                                color = Color(0xFF94A3B8),
                                fontSize = 56.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        // 参照实现 r64.java:760：停车音乐面板标题为空时的文案
                        text = title.ifBlank { "等待播放音乐" },
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (artist.isNotBlank() || album.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = listOf(artist, album).filter { it.isNotBlank() }.joinToString(" · "),
                            color = Color(0xFFCBD5E1),
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (durationMs > 0L) {
                        Spacer(modifier = Modifier.height(14.dp))
                        val progress = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = Color(0xFF38BDF8),
                            trackColor = Color(0x33FFFFFF),
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = buildString {
                            if (appName.isNotBlank()) append(appName).append(" · ")
                            append(if (status == 1) "驻车沉浸播放中" else "已暂停")
                            append(" · 双击退出")
                        },
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp,
                    )
                }
            }

        }

        // 整屏歌词：封面模糊背景 + 逐词位图 + 标题 / 歌手槽位，1920×720 逻辑坐标；
        // 动画节拍（50ms / 250ms）由视图自己 postInvalidate，不靠这里重组。双击手势仍在上面 Box 的 pointerInput 里。
        if (merchantLyrics) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MerchantLyricsView(ctx).apply {
                        setClickable(false)
                        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
                    }
                },
                update = { view -> view.bind(merchantState) },
            )
        }
    }
}
