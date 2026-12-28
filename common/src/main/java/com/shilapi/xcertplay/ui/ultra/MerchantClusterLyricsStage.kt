package com.shilapi.xcertplay.ui.ultra

import android.content.Context
import android.view.View
import com.carup.car.ultra.OnlineLyricsClient
import com.carup.car.ultra.UltraMerchantPresentation

/**
 * 仪表侧联动歌词：参照实现 m64 在主屏沉浸 View 上用 x64.b / n54.c 整屏画词，联动态另画三个漂浮大词。
 * hs5 不能反向依赖 common，所以 [UltraMerchantPresentation] 只留工厂钩子 [UltraMerchantPresentation.LinkedLyricsStage]，
 * 实现放这里，进出沉浸覆盖层时注册 / 注销。
 *
 * **默认不启用**：整屏的词和漂浮大词会盖在仪表表盘与导航上，这个形态尚未确定；没注册时仪表保持原来的两行文本窗。
 * 启用 = 把 [ENABLED] 改成 true。
 */
internal object MerchantClusterLyricsStage : UltraMerchantPresentation.LinkedLyricsStage {

    const val ENABLED = false

    fun install() {
        if (ENABLED) UltraMerchantPresentation.setLinkedLyricsStage(this)
    }

    fun remove() {
        UltraMerchantPresentation.setLinkedLyricsStage(null)
    }

    override fun create(context: Context): View = MerchantLyricsView(context).apply {
        setClickable(false)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * 参照实现 m64：版心用主屏那套（b64.Y，cap 130），联动态取右半幅背景并画漂浮大词；m64 自己不铺封面背景、不画标题槽位，
     * 所以 [MerchantLyricsView.State.decorated] 关掉。效果开关沿用仪表侧原语义：Folia 开着走 Folia，否则走停车歌词。
     */
    override fun update(
        view: View,
        line: OnlineLyricsClient.LyricLine?,
        positionMs: Long,
        playing: Boolean,
        foliaEffect: Int,
        foliaEnabled: Boolean,
        show: Boolean,
    ) {
        val stage = view as? MerchantLyricsView ?: return
        val visibility = if (show) View.VISIBLE else View.GONE
        if (stage.visibility != visibility) stage.visibility = visibility
        if (!show) return
        stage.bind(
            MerchantLyricsView.State(
                folia = foliaEnabled,
                side = MerchantLyricMath.Side.MAIN,
                line = line,
                positionMs = positionMs,
                playing = playing,
                linked = true,
                effect = MerchantFoliaFx.of(foliaEffect) ?: MerchantFoliaFx.FUME,
                decorated = false,
            ),
        )
    }
}
