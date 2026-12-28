package com.carup.car.ultra.merchant;

/**
 * 参照实现 r64.onDraw 导航卡布局公式（纯 Java，便于单测）。
 * 全部为卡片局部坐标（已 scale(fC)），字段/公式逐条对应 r64.java 行号。
 */
public final class MerchantNavCardLayout {
    private MerchantNavCardLayout() { }

    /** 参照实现 r64.java:823-835 主卡布局：返回 {f11, f12, f13, f14, z11(0/1)}；fW 已在外部钳到 ≥150。 */
    public static float[] mainCard(float fWidth, float fW) {
        float f11 = 0.25f * fWidth;
        float f12 = (fWidth - 22.0f) - f11;
        float f13 = fW + 94.0f + 24.0f;
        float f14 = f12 - 20.0f;
        boolean z11 = f14 - f13 < 80.0f;
        return new float[]{f11, f12, f13, f14, z11 ? 1f : 0f};
    }

    /** 参照实现 r64.java:829-834：if (fW < 150) fW = 150。 */
    public static float clampDistanceWidth(float fW) {
        return fW < 150f ? 150f : fW;
    }

    /** 参照实现 r64.java:835：z12 = ef1Var4 != null && f12 - 242 < 140。 */
    public static boolean tightLight(boolean hasFreshLight, float f12) {
        return hasFreshLight && f12 - 242f < 140f;
    }

    /** 参照实现 r64.java:845：rectF8 = z11 ? (22,114,fWidth-(z12?140:22),148) : (f13,15,f14,65)。 */
    public static float[] laneArea(float fWidth, float f13, float f14, boolean z11, boolean z12) {
        return z11
                ? new float[]{22f, 114f, fWidth - (z12 ? 140f : 22f), 148f}
                : new float[]{f13, 15f, f14, 65f};
    }

    /** 参照实现 r64.java:861-866：fMin4 = min(50, w/max(1,n))；centerX = center - ((n-1)*fMin4/2)。 */
    public static float laneCell(float areaWidth, int count) {
        int size = Math.max(1, count);
        return Math.min(50f, areaWidth / size);
    }

    /** 参照实现 r64.java:872：fMin5 = min(1, min(fMin4/50, h/50))。 */
    public static float laneScale(float fMin4, float areaHeight) {
        return Math.min(1f, Math.min(fMin4 / 50f, areaHeight / 50f));
    }

    /** 参照实现 r64.java:1012：道路宽 = (f12-118) - ((ef1Var==null || z12) ? 0 : 124)。 */
    public static float mainRoadWidth(float f12, boolean hasLight, boolean z12) {
        return (f12 - 118f) - ((!hasLight || z12) ? 0f : 124f);
    }

    /** 参照实现 r64.java:1022-1026：f31 = z12 ? fWidth-110 : f12-110；f32 = z12 ? 126 : 96。 */
    public static float[] trafficLightAnchor(float fWidth, float f12, boolean z12) {
        return z12 ? new float[]{fWidth - 110f, 126f} : new float[]{f12 - 110f, 96f};
    }

    /** 参照实现 r64.java:1056-1064：倒计时 = max(0, b - (now - c)/1000)，仅 b!=null && a(now) 新鲜。 */
    public static int trafficLightCountdown(Integer seconds, long observedAt, long now, boolean fresh) {
        if (seconds == null || !fresh) return -1;
        int v = seconds - (int) ((now - observedAt) / 1000L);
        return v < 0 ? 0 : v;
    }

    /** 参照实现 r64.java:1146-1150：fW2 = max(82, wo.w(...))；f34 = fW2 + 76 + f，f=16。 */
    public static float compactRoadX(float drawnDistance) {
        float fW2 = drawnDistance < 82f ? 82f : drawnDistance;
        return fW2 + 76f + 16f;
    }

    /** 参照实现 r64.java:1182-1192：fMin6 = min(210, fWidth*0.25)；f36 = fWidth-18；f37 = f36 - fMin6；z13 → f36 = f37 - 20；f38 = f36 - 250。 */
    public static float[] compactRightColumn(float fWidth, boolean z13) {
        float fMin6 = Math.min(210f, fWidth * 0.25f);
        float f36 = fWidth - 18f;
        float f37 = f36 - fMin6;
        if (z13) f36 = f37 - 20f;
        float f38 = f36 - 250f;
        return new float[]{fMin6, f36, f37, f38};
    }

    /** 参照实现 r64.java:1164-1172：nw1 列表用 "   ·   " join（qa0.D0）。 */
    public static String joinRemaining(Iterable<String> parts) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String s : parts) {
            if (!first) sb.append("   ·   ");
            sb.append(s);
            first = false;
        }
        return sb.toString();
    }

    /** 参照实现 r64.java:1219-1237：N0 重排间隔。z6/z5（沉浸/folia）Phase B 恒 false。 */
    public static long nextRefreshDelay(boolean ambientActive, boolean hasRoute, boolean textOverflow) {
        if (ambientActive) return 50L;
        if (!hasRoute) return 250L;
        return textOverflow ? 33L : 250L;
    }

    /** 参照实现 r64.java:1072-1086：车道描述绘制条件（ye1 != null && desc != null && !empty && !z11 && !z12）。 */
    public static boolean showLaneDescription(String desc, boolean z11, boolean z12) {
        return desc != null && !desc.isEmpty() && !z11 && !z12;
    }
}
