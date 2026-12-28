package com.shilapi.xcertplay.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import com.carup.car.panel.MerchantScreenAdapter

/**
 * Returns a [Density] matching the reference implementation 22hs5play CarPlayHostActivity.A()
 * reference-canvas formula (1920x720 * 1.6f, clamped [0.4, 4.0], portrait floors at raw density).
 *
 * Uses [LocalWindowInfo.current].containerSize so split-screen, freeform windows,
 * and dynamic display resizes adapt immediately without relying on rounded Configuration dp.
 */
@Composable
fun rememberMerchantAdaptedDensity(): Density {
    val ctx = LocalContext.current
    val dm = ctx.resources.displayMetrics
    val containerSize = LocalWindowInfo.current.containerSize
    val widthPx = if (containerSize.width > 0) containerSize.width else dm.widthPixels
    val heightPx = if (containerSize.height > 0) containerSize.height else dm.heightPixels
    val adapted = MerchantScreenAdapter.adaptedDensity(widthPx, heightPx, dm.density)
    return remember(adapted) { Density(density = adapted, fontScale = 1f) }
}
