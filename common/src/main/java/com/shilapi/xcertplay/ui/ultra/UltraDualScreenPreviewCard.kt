package com.shilapi.xcertplay.ui.ultra

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carup.car.ultra.AmbientRhythmController
import com.carup.car.ultra.ClusterNavIconCatalog
import com.carup.car.ultra.OnlineLyricsClient
import com.carup.car.ultra.UltraEntertainmentConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class UltraPreviewAssets(
    val previewMap: androidx.compose.ui.graphics.ImageBitmap? = null,
    val navArrow: androidx.compose.ui.graphics.ImageBitmap? = null,
    val coverRaw: androidx.compose.ui.graphics.ImageBitmap? = null,
    val coverLeftBlur: androidx.compose.ui.graphics.ImageBitmap? = null,
    val coverRightBlur: androidx.compose.ui.graphics.ImageBitmap? = null,
)

private object UltraPreviewAssetsCache {
    @Volatile
    var cached: UltraPreviewAssets? = null

    fun loadSync(context: android.content.Context): UltraPreviewAssets {
        cached?.let { return it }
        val app = context.applicationContext
        val mapBmp = runCatching {
            app.assets.open("cluster-visual/preview-map.png").use { input ->
                BitmapFactory.decodeStream(input)?.asImageBitmap()
            }
        }.getOrNull()
        val arrowBmp = runCatching {
            ClusterNavIconCatalog.renderBitmap(
                app,
                ClusterNavIconCatalog.keyForManeuver(4),
                36,
                android.graphics.Color.parseColor("#38BDF8"),
            )?.asImageBitmap()
        }.getOrNull()
        val (rawImg, leftImg, rightImg) = runCatching {
            val raw = app.assets.open("hs5u/hongqi_hs5_car.png").use { input ->
                BitmapFactory.decodeStream(input)
            }
            if (raw != null) {
                val left = buildBlurredSplitAlbumBitmap(raw, true)?.asImageBitmap()
                val right = buildBlurredSplitAlbumBitmap(raw, false)?.asImageBitmap()
                Triple(raw.asImageBitmap(), left, right)
            } else {
                Triple(null, null, null)
            }
        }.getOrElse { Triple(null, null, null) }
        return UltraPreviewAssets(mapBmp, arrowBmp, rawImg, leftImg, rightImg).also { cached = it }
    }
}

/**
 * 1:1 port of reference implementation `UltraSettingsActivity` + `r64` + `m64` real-time dual-screen preview card:
 *   - Demo mode tabs: 导航 / 专辑 / 沉浸歌词 / Folia 歌词
 *   - Side-by-side Cluster (16:6) & Center (16:6) live interactive previews
 *   - 2x4 Folia effect grid immediately updating the dual-screen animation
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UltraDualScreenPreviewCard(
    config: UltraEntertainmentConfig,
    onSelectFoliaEffect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onSelectDemoMode: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    var demoMode by remember { mutableIntStateOf(3) } // 0=导航, 1=专辑, 2=沉浸歌词, 3=Folia 歌词
    var demoElapsedMs by remember { mutableLongStateOf(600L) }

    LaunchedEffect(demoMode, config.foliaEffect, config.foliaLyrics) {
        while (true) {
            demoElapsedMs = (demoElapsedMs + 80L) % 6400L
            delay(80L)
        }
    }

    val sampleLine = remember {
        OnlineLyricsClient.LyricLine(
            0L,
            6400L,
            "红旗领航 夜色微光 并肩向前",
            listOf(
                OnlineLyricsClient.LyricWord(0L, 800L, "红"),
                OnlineLyricsClient.LyricWord(800L, 1400L, "旗"),
                OnlineLyricsClient.LyricWord(1400L, 2100L, "领"),
                OnlineLyricsClient.LyricWord(2100L, 2900L, "航 "),
                OnlineLyricsClient.LyricWord(2900L, 3600L, "夜"),
                OnlineLyricsClient.LyricWord(3600L, 4200L, "色"),
                OnlineLyricsClient.LyricWord(4200L, 4900L, "微"),
                OnlineLyricsClient.LyricWord(4900L, 5600L, "光 "),
                OnlineLyricsClient.LyricWord(5600L, 6400L, "向前"),
            ),
        )
    }

    var assets by remember { mutableStateOf(UltraPreviewAssetsCache.cached) }
    LaunchedEffect(Unit) {
        if (assets == null) {
            assets = withContext(Dispatchers.IO) { UltraPreviewAssetsCache.loadSync(context) }
        }
    }
    val previewMapBitmap = assets?.previewMap
    val navArrowBitmap = assets?.navArrow
    val demoCoverPair = Triple(assets?.coverRaw, assets?.coverLeftBlur, assets?.coverRightBlur)

    val demoModes = listOf("导航", "专辑", "沉浸歌词", "Folia 歌词")

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF0E1420))
            .border(1.dp, Color(0xFF233046), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "双屏联动效果实时预览（仪表 + 中控）",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                demoModes.forEachIndexed { idx, label ->
                    val selected = demoMode == idx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) Color(0xFF2563EB) else Color(0xFF1A2333))
                            .border(
                                1.dp,
                                if (selected) Color(0xFF60A5FA) else Color(0xFF2B3A52),
                                RoundedCornerShape(12.dp),
                            )
                            .clickable {
                                demoMode = idx
                                // 参照实现 k74 case 8 / 11，「沉浸歌词」「Folia 歌词」不只是切预览，
                                // 还会存成用户的歌词样式；由调用方决定（见 UltraSettingsGate.demoLyricsStyle）。
                                onSelectDemoMode(idx)
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.White else Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Left: Cluster Preview (r64)
            PreviewScreenPane(
                label = "仪表副屏",
                demoMode = demoMode,
                isClusterSide = true,
                config = config,
                sampleLine = sampleLine,
                elapsedMs = demoElapsedMs,
                mapBitmap = previewMapBitmap,
                navArrowBitmap = navArrowBitmap,
                coverThumb = demoCoverPair.first,
                splitBg = if (config.linkedLyrics) demoCoverPair.second else null,
                modifier = Modifier.weight(1f),
            )
            // Right: Center Head-Unit Preview (m64)
            PreviewScreenPane(
                label = "中控主屏",
                demoMode = demoMode,
                isClusterSide = false,
                config = config,
                sampleLine = sampleLine,
                elapsedMs = demoElapsedMs,
                mapBitmap = previewMapBitmap,
                navArrowBitmap = navArrowBitmap,
                coverThumb = demoCoverPair.first,
                splitBg = if (config.linkedLyrics) demoCoverPair.third else null,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Folia 8 套动效快速切换 · 当前：${UltraEntertainmentConfig.FOLIA_EFFECT_NAMES[config.foliaEffect]}",
            color = Color(0xFFCBD5E1),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(modifier = Modifier.height(8.dp))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UltraEntertainmentConfig.FOLIA_EFFECT_NAMES.forEachIndexed { idx, name ->
                val active = config.foliaEffect == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) Color(0xFF1E3A8A) else Color(0xFF172030))
                        .border(
                            1.dp,
                            if (active) Color(0xFF60A5FA) else Color(0xFF283548),
                            RoundedCornerShape(10.dp),
                        )
                        .clickable {
                            onSelectFoliaEffect(idx)
                            demoMode = 3
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = name,
                        color = if (active) Color.White else Color(0xFFCBD5E1),
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = UltraEntertainmentConfig.FOLIA_EFFECT_DESCS[config.foliaEffect],
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF94A3B8),
        )
    }
}

@Composable
private fun PreviewScreenPane(
    label: String,
    demoMode: Int,
    isClusterSide: Boolean,
    config: UltraEntertainmentConfig,
    sampleLine: OnlineLyricsClient.LyricLine,
    elapsedMs: Long,
    mapBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    navArrowBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    coverThumb: androidx.compose.ui.graphics.ImageBitmap?,
    splitBg: androidx.compose.ui.graphics.ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    val paletteRgb = AmbientRhythmController.OEM_PALETTE_32_RGB
    val paletteColor = Color(paletteRgb[((elapsedMs / 800L) % paletteRgb.size).toInt()] or 0xFF000000.toInt())

    Box(
        modifier = modifier
            .aspectRatio(16f / 7f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF070B12))
            .border(1.dp, Color(0xFF293548), RoundedCornerShape(12.dp))
            .clipToBounds(),
    ) {
        if (demoMode == 0 && mapBitmap != null) {
            Image(
                bitmap = mapBitmap,
                contentDescription = label,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val zoom = if (config.navigation) config.navMapZoom else 1.0f
                        scaleX = zoom
                        scaleY = zoom
                    },
            )
            // Simulated top navigation frosted HUD scaled by navGlassScale
            val glassScale = if (config.navigation) config.navGlassScale else 1.0f
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp)
                    .graphicsLayer {
                        scaleX = glassScale
                        scaleY = glassScale
                    }
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xBB0B1220))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (navArrowBitmap != null) {
                    Image(
                        bitmap = navArrowBitmap,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("260米", color = Color(0xFF38BDF8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                } else {
                    Text("↱ 260米", color = Color(0xFF38BDF8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(6.dp))
                Text("人民大街", color = Color.White, fontSize = 10.sp)
            }
        } else {
            if (splitBg != null) {
                Image(
                    bitmap = splitBg,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            when (demoMode) {
                1 -> {
                    // 专辑封面大卡片预览
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (coverThumb != null) {
                            Image(
                                bitmap = coverThumb,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("红旗声景 · 示波旋律", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("HS5 Ultra 驻车沉浸", color = Color(0xFF94A3B8), fontSize = 10.sp)
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { (elapsedMs % 6400L) / 6400f },
                                modifier = Modifier.fillMaxWidth().height(3.dp),
                                color = Color(0xFF38BDF8),
                                trackColor = Color(0x33FFFFFF),
                            )
                        }
                    }
                }
                2 -> {
                    // 沉浸整行歌词预览
                    Column(
                        modifier = Modifier.fillMaxSize().padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(sampleLine.text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text("下一句：城市流光与星辰同行", color = Color(0x88CBD5E1), fontSize = 11.sp)
                    }
                }
                else -> {
                    // 逐字 Folia 歌词双屏联动预览
                    Box(modifier = Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                        FoliaWordLyricsStage(
                            line = sampleLine,
                            elapsedMs = elapsedMs,
                            effectId = config.foliaEffect,
                            isClusterSide = isClusterSide,
                            fontSizeSp = 14f,
                            animating = true,
                        )
                    }
                }
            }
        }

        // Ambient Edge / Exterior Light Marquee preview glow
        if (config.ambientEdge || config.ambientRhythm || config.exteriorLightRhythm) {
            val sweepTransition = rememberInfiniteTransition(label = "preview-edge")
            val sweep by sweepTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(2400, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "preview-sweep",
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                val shiftX = size.width * sweep
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            paletteColor.copy(alpha = 0.8f),
                            paletteColor.copy(alpha = 0.18f),
                            Color(0xFF38BDF8).copy(alpha = 0.8f),
                        ),
                        start = Offset(shiftX - size.width * 0.4f, 0f),
                        end = Offset(shiftX + size.width * 0.4f, size.height),
                    ),
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0x88000000))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(label, color = Color(0xFFE2E8F0), fontSize = 10.sp)
        }
    }
}
