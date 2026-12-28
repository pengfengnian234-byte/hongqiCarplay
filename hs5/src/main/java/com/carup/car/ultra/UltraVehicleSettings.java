package com.carup.car.ultra;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ultra create 配置里的车辆设置表（{@code vehicleSettings}）。
 *
 * <p>12 对键名与顺序照参照实现 CarPlayHostActivity.java:1933-1983：动力类型 / 最高速度 / 速度刻度 / 最高转速 /
 * 红线转速 / 速度单位 / 温度单位 / CarPlay 栏位置 / 空调 / 仪表主题 / 车型 / 仪表布局。值是给人看的展示文案
 * （参照实现键与值都过 i18n 查表 o34.J0）。hs5 不依赖宿主模块的 i18n，文案取 {@link LiviSettingText} 同一张内置中文表。
 *
 * <p>取值来源：
 * <ul>
 *   <li>前 9 对读 {@link LiviVehicleSettings}；</li>
 *   <li>仪表主题 = 已装主题的标识（参照实现 s74.a），没装主题发「本地仪表」；</li>
 *   <li>车型：参照实现取 hqplay_ultra.vehicleModel，空则取已导入的车辆配置名，再空发「默认」
 *       （CarPlayHostActivity.java:1766-1773、:1956-1958）。v2 没有写入 vehicleModel 的地方，车辆配置在宿主模块、
 *       hs5 读不到，所以固定发 {@link #VEHICLE_MODEL}，与设置树「车型」一行同一个值；</li>
 *   <li>仪表布局 = 已选 cluster 布局在主题里的名字，查不到发「默认」。</li>
 * </ul>
 */
public final class UltraVehicleSettings {
    public static final String KEY_POWER_TYPE = "settings.vehicle.power_type";
    public static final String KEY_MAX_SPEED = "settings.vehicle.max_speed";
    public static final String KEY_SPEED_STEP = "settings.vehicle.speed_step";
    public static final String KEY_MAX_RPM = "settings.vehicle.max_rpm";
    public static final String KEY_REDLINE_RPM = "settings.vehicle.redline_rpm";
    public static final String KEY_SPEED_UNIT = "settings.vehicle.speed_unit";
    public static final String KEY_TEMPERATURE_UNIT = "settings.vehicle.temperature_unit";
    public static final String KEY_DOCK_POSITION = "settings.vehicle.dock_position";
    public static final String KEY_CLIMATE = "settings.vehicle.climate";
    public static final String KEY_THEME = "settings.vehicle.theme";
    public static final String KEY_MODEL = "vehicle.model";
    public static final String KEY_LAYOUT = "settings.vehicle.layout";

    /** 键的顺序与 12 项展示标签一一对应（写入原生 vehicleSettings 的 settingLabel）。 */
    static final String[] KEYS = {
            KEY_POWER_TYPE, KEY_MAX_SPEED, KEY_SPEED_STEP, KEY_MAX_RPM, KEY_REDLINE_RPM,
            KEY_SPEED_UNIT, KEY_TEMPERATURE_UNIT, KEY_DOCK_POSITION, KEY_CLIMATE,
            KEY_THEME, KEY_MODEL, KEY_LAYOUT,
    };

    /** 与 {@link #KEYS} 同序的中文展示标签（独立回落表，对齐 i18n/zh.json）。 */
    static final String[] LABELS = {
            "动力类型", "最高速度", "速度刻度间隔", "最高转速", "红线转速",
            "速度单位", "温度单位", "CarPlay 栏位置", "空调控制",
            "仪表主题", "车辆型号", "仪表布局",
    };

    /** 多语言文案解析器，由宿主启动时接入 I18n；未接入或查不到时自动回落内置中文表。 */
    public interface TextResolver {
        String resolve(String key);
    }

    private static volatile TextResolver textResolver;

    public static void setTextResolver(TextResolver resolver) {
        textResolver = resolver;
    }

    static String resolveText(String key, String fallback) {
        TextResolver r = textResolver;
        if (r != null && key != null) {
            try {
                String v = r.resolve(key);
                if (v != null && !v.trim().isEmpty() && !v.equals(key) && !v.startsWith("missing ")) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private static String powerTypeKey(int carType) {
        switch (carType) {
            case 1: return "settings.vehicle.car_type.gasoline";
            case 3: return "settings.vehicle.car_type.diesel_winter";
            case 4: return "settings.vehicle.car_type.diesel";
            case 5: return "settings.vehicle.car_type.biodiesel";
            case 6: return "settings.vehicle.car_type.e85";
            case 7: return "settings.vehicle.car_type.lpg";
            case 8: return "settings.vehicle.car_type.cng";
            case 9: return "settings.vehicle.car_type.lng";
            case 10: return "settings.vehicle.car_type.electric";
            case 11: return "settings.vehicle.car_type.hydrogen";
            case 12: return "settings.vehicle.car_type.other";
            case 101: return "settings.vehicle.car_type.hybrid_gasoline";
            case 102: return "settings.vehicle.car_type.hybrid_diesel";
            default: return null;
        }
    }

    private static String dockPositionKey(String dockPosition) {
        if ("bottom".equals(dockPosition)) return "position.dock.bottom";
        if ("side".equals(dockPosition)) return "position.dock.side";
        return "position.dock.auto";
    }

    /** 本机车型（设置树「车型」一行同值）。 */
    public static final String VEHICLE_MODEL = "红旗 HS5";
    /** 参照实现 settings.vehicle.local_dashboard，去掉上游项目名。 */
    static final String LOCAL_DASHBOARD = "本地仪表";
    /** 参照实现 settings.vehicle.default。 */
    static final String DEFAULT = "默认";
    /** 参照实现 settings.vehicle.speed_value / rpm_value 填好 {value} 之后的样子。 */
    private static final String SPEED_VALUE_SUFFIX = " 千米/小时";
    private static final String RPM_VALUE_SUFFIX = " 转/分钟";

    private UltraVehicleSettings() {
    }

    /**
     * 读当前状态组装。主题与布局取已装主题和已选布局；任何异常都退到「没装主题」的形态，表本身不会是空的。
     */
    public static Map<String, Object> load(android.content.Context ctx, LiviVehicleSettings livi) {
        LiviVehicleSettings settings = livi != null ? livi : LiviVehicleSettings.defaults();
        UltraThemePackage.Theme theme = null;
        String selectedLayoutId = null;
        try {
            theme = UltraThemePackage.loadThemeCached(ctx);
            UltraThemePackage.Selection selection = UltraThemePackage.currentSelection(ctx, theme);
            selectedLayoutId = selection == null ? null : selection.layoutId;
        } catch (Throwable ignored) {
        }
        return build(settings, theme, selectedLayoutId, VEHICLE_MODEL);
    }

    /**
     * 纯值组装（JVM 可测）。theme / selectedLayoutId / vehicleModel 都可为 null。
     *
     * @return 新建的有序表，恒为 12 项
     */
    public static Map<String, Object> build(LiviVehicleSettings livi, UltraThemePackage.Theme theme,
                                            String selectedLayoutId, String vehicleModel) {
        LiviVehicleSettings s = livi != null ? livi : LiviVehicleSettings.defaults();
        String ptKey = powerTypeKey(s.carType);
        String ptFallback = LiviSettingText.powerType(s.carType);
        String powerVal = ptKey != null ? resolveText(ptKey, ptFallback) : ptFallback;
        String speedVal = resolveText("settings.vehicle.speed_value", "{value}" + SPEED_VALUE_SUFFIX)
                .replace("{value}", String.valueOf(s.maxSpeedKph));
        String maxRpmVal = resolveText("settings.vehicle.rpm_value", "{value}" + RPM_VALUE_SUFFIX)
                .replace("{value}", String.valueOf(s.rpmMax));
        String redlineVal = resolveText("settings.vehicle.rpm_value", "{value}" + RPM_VALUE_SUFFIX)
                .replace("{value}", String.valueOf(s.redlineRpm));
        String speedUnitVal = "mph".equals(s.speedUnit)
                ? resolveText("settings.vehicle.miles_per_hour", LiviSettingText.speedUnit(s.speedUnit))
                : resolveText("settings.vehicle.km_per_hour", LiviSettingText.speedUnit(s.speedUnit));
        String tempUnitVal = "fahrenheit".equals(s.temperatureUnit)
                ? resolveText("settings.vehicle.fahrenheit", LiviSettingText.temperatureUnit(s.temperatureUnit))
                : resolveText("settings.vehicle.celsius", LiviSettingText.temperatureUnit(s.temperatureUnit));
        String dockVal = resolveText(dockPositionKey(s.dockPosition), LiviSettingText.dockPosition(s.dockPosition));
        String climateVal = s.climateControls
                ? resolveText("settings.vehicle.on", LiviSettingText.climateControl(true))
                : resolveText("settings.vehicle.off", LiviSettingText.climateControl(false));
        String localDashboardVal = resolveText("settings.vehicle.local_dashboard", LOCAL_DASHBOARD);
        String defaultVal = resolveText("settings.vehicle.default", DEFAULT);
        String[] values = {
                powerVal,
                speedVal,
                String.valueOf(s.speedScaleStep),
                maxRpmVal,
                redlineVal,
                speedUnitVal,
                tempUnitVal,
                dockVal,
                climateVal,
                theme != null && !isBlank(theme.id) ? theme.id : localDashboardVal,
                isBlank(vehicleModel) ? defaultVal : vehicleModel,
                layoutName(theme, selectedLayoutId, defaultVal),
        };
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < KEYS.length; i++) {
            out.put(resolveText(KEYS[i], LABELS[i]), values[i]);
        }
        return out;
    }

    /** 将额外的 QISI 原车配置键值按 putIfAbsent 合并（键过 i18n 查表，不覆盖前 12 项）。 */
    public static void appendExtraSettings(Map<String, Object> out, Map<String, String> extras) {
        if (out == null || extras == null || extras.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> e : extras.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (!isBlank(k) && !isBlank(v)) {
                String label = resolveText(k, k);
                if (!out.containsKey(label)) {
                    out.put(label, v);
                }
            }
        }
    }

    /** 已装主题里找已选 cluster 布局，取它的名字；没有主题或没这一项发「默认」。 */
    static String layoutName(UltraThemePackage.Theme theme, String selectedLayoutId) {
        return layoutName(theme, selectedLayoutId, resolveText("settings.vehicle.default", DEFAULT));
    }

    private static String layoutName(UltraThemePackage.Theme theme, String selectedLayoutId, String defaultVal) {
        if (theme == null || isBlank(selectedLayoutId)) {
            return defaultVal;
        }
        UltraThemePackage.Layout layout = theme.layoutById(selectedLayoutId);
        if (layout == null || isBlank(layout.name)) {
            return defaultVal;
        }
        return layout.name;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
