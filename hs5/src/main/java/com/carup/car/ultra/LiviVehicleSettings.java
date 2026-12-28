package com.carup.car.ultra;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Livi 仪表车辆参数（参照实现 sx1 + nx1.d() 逐段复刻）。
 *
 * <p>参照实现 sx1.a()（sx1.java:15-32）：从 prefs {@code hqplay_livi_vehicle} 读 10 键，
 * 经 nx1.d()（nx1.java:70-112）做值域钳制/枚举校验后生成不可变对象；
 * gf.f()（gf.java:301-302）每次构建车辆状态 Map 时 putAll(nx1.e())：
 * {@code maxSpeedKph / speedScaleStep / rpmMax / redlineRpm / speedUnit / temperatureUnit / carType}。
 *
 * <p>默认值全部沿用参照实现 sx1.a()：maxRpm 5000 / redlineRpm 4500（sx1.java:20-21），
 * 其余键见下方各常量；写入 prefs 后经 nx1.d() 钳制。
 *
 * <p>写入：{@link #save} 照参照实现 uq2.f()——归一化后 9 键全量写、apply()、
 * 再交 VehicleDataHub。改前全模块只读不写，仪表上始终是默认值。
 */
public final class LiviVehicleSettings {

    public static final String PREFS = "hqplay_livi_vehicle";

    public static final String KEY_CAR_TYPE = "carType";
    public static final String KEY_MAX_SPEED_KPH = "maxSpeedKph";
    public static final String KEY_SPEED_SCALE_STEP = "speedScaleStep";
    public static final String KEY_MAX_RPM = "maxRpm";
    public static final String KEY_REDLINE_RPM = "redlineRpm";
    public static final String KEY_SPEED_UNIT = "speedUnit";
    public static final String KEY_TEMPERATURE_UNIT = "temperatureUnit";
    public static final String KEY_DOCK_POSITION = "dockPosition";
    public static final String KEY_CLIMATE_CONTROLS = "climateControls";

    /** 参照实现 sx1.a() 默认（sx1.java:20-21）：maxRpm 5000 / redlineRpm 4500。 */
    public static final int DEFAULT_MAX_RPM = 5000;
    public static final int DEFAULT_REDLINE_RPM = 4500;
    /** 参照实现 sx1 默认（sx1.java:17-30）。 */
    public static final int DEFAULT_CAR_TYPE = 1;
    public static final int DEFAULT_MAX_SPEED_KPH = 200;
    public static final int DEFAULT_SPEED_SCALE_STEP = 40;
    public static final String DEFAULT_SPEED_UNIT = "kmh";
    public static final String DEFAULT_TEMPERATURE_UNIT = "celsius";
    public static final String DEFAULT_DOCK_POSITION = "bottom";
    public static final boolean DEFAULT_CLIMATE_CONTROLS = true;

    public final int carType;
    public final int maxSpeedKph;
    public final int speedScaleStep;
    public final int rpmMax;
    public final int redlineRpm;
    /** "kmh" | "mph" */
    public final String speedUnit;
    /** "celsius" | "fahrenheit" */
    public final String temperatureUnit;
    /** "bottom" | "side" | "auto" */
    public final String dockPosition;
    public final boolean climateControls;

    private LiviVehicleSettings(int carType, int maxSpeedKph, int speedScaleStep,
                                int rpmMax, int redlineRpm,
                                String speedUnit, String temperatureUnit,
                                String dockPosition, boolean climateControls) {
        this.carType = carType;
        this.maxSpeedKph = maxSpeedKph;
        this.speedScaleStep = speedScaleStep;
        this.rpmMax = rpmMax;
        this.redlineRpm = redlineRpm;
        this.speedUnit = speedUnit;
        this.temperatureUnit = temperatureUnit;
        this.dockPosition = dockPosition;
        this.climateControls = climateControls;
    }

    public static LiviVehicleSettings load(Context ctx) {
        if (ctx == null) {
            return defaults();
        }
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences sp = (app != null ? app : ctx)
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp == null) {
                return defaults();
            }
            return readFrom(sp);
        } catch (Throwable ignored) {
            return defaults();
        }
    }

    /**
     * 保存 9 项（参照实现 uq2.f()，uq2.java:1626-1632）：先按 nx1.d() 归一化，
     * 9 键全量写进 prefs 后 apply()，再把归一化结果交给 VehicleDataHub（参照实现 fh2.setValue(d)）。
     * 读它的几处（UltraVehicleMapper、UltraClusterWindow、设置树读数）下一次构建就取到新值。
     *
     * @return 落盘的归一化对象；ctx / s 为 null 或写盘异常时返回 null，内存镜像保持不变
     */
    public static LiviVehicleSettings save(Context ctx, LiviVehicleSettings s) {
        if (ctx == null || s == null) {
            return null;
        }
        LiviVehicleSettings normalized = normalize(s.carType, s.maxSpeedKph, s.speedScaleStep,
                s.rpmMax, s.redlineRpm, s.speedUnit, s.temperatureUnit, s.dockPosition, s.climateControls);
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences sp = (app != null ? app : ctx)
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp == null) {
                return null;
            }
            writeInto(sp.edit(), normalized).apply();
        } catch (Throwable ignored) {
            return null;
        }
        VehicleDataHub.setLiviSettings(normalized);
        return normalized;
    }

    /** 同 {@link #save(Context, LiviVehicleSettings)}，入参是编辑界面的 9 个原始值：先归一化再保存。 */
    public static LiviVehicleSettings save(Context ctx, int carType, int maxSpeedKph, int speedScaleStep,
                                           int maxRpm, int redlineRpm, String speedUnit, String temperatureUnit,
                                           String dockPosition, boolean climateControls) {
        return save(ctx, normalize(carType, maxSpeedKph, speedScaleStep, maxRpm, redlineRpm,
                speedUnit, temperatureUnit, dockPosition, climateControls));
    }

    /** 参照实现 sx1.a()（sx1.java:15-32）：9 键读取 + nx1.d() 归一化。 */
    static LiviVehicleSettings readFrom(SharedPreferences sp) {
        return normalize(
                sp.getInt(KEY_CAR_TYPE, DEFAULT_CAR_TYPE),
                sp.getInt(KEY_MAX_SPEED_KPH, DEFAULT_MAX_SPEED_KPH),
                sp.getInt(KEY_SPEED_SCALE_STEP, DEFAULT_SPEED_SCALE_STEP),
                sp.getInt(KEY_MAX_RPM, DEFAULT_MAX_RPM),
                sp.getInt(KEY_REDLINE_RPM, DEFAULT_REDLINE_RPM),
                sp.getString(KEY_SPEED_UNIT, DEFAULT_SPEED_UNIT),
                sp.getString(KEY_TEMPERATURE_UNIT, DEFAULT_TEMPERATURE_UNIT),
                sp.getString(KEY_DOCK_POSITION, DEFAULT_DOCK_POSITION),
                sp.getBoolean(KEY_CLIMATE_CONTROLS, DEFAULT_CLIMATE_CONTROLS));
    }

    /**
     * 参照实现 uq2.f()：9 键全量写（int×5、String×3、boolean×1），不提交——由调用方 apply()。
     * 键名、类型、顺序与 uq2.java:1630 一致。
     */
    static SharedPreferences.Editor writeInto(SharedPreferences.Editor e, LiviVehicleSettings s) {
        return e.putInt(KEY_CAR_TYPE, s.carType)
                .putInt(KEY_MAX_SPEED_KPH, s.maxSpeedKph)
                .putInt(KEY_SPEED_SCALE_STEP, s.speedScaleStep)
                .putInt(KEY_MAX_RPM, s.rpmMax)
                .putInt(KEY_REDLINE_RPM, s.redlineRpm)
                .putString(KEY_SPEED_UNIT, s.speedUnit)
                .putString(KEY_TEMPERATURE_UNIT, s.temperatureUnit)
                .putString(KEY_DOCK_POSITION, s.dockPosition)
                .putBoolean(KEY_CLIMATE_CONTROLS, s.climateControls);
    }

    public static LiviVehicleSettings defaults() {
        return normalize(DEFAULT_CAR_TYPE, DEFAULT_MAX_SPEED_KPH, DEFAULT_SPEED_SCALE_STEP,
                DEFAULT_MAX_RPM, DEFAULT_REDLINE_RPM,
                DEFAULT_SPEED_UNIT, DEFAULT_TEMPERATURE_UNIT, DEFAULT_DOCK_POSITION,
                DEFAULT_CLIMATE_CONTROLS);
    }

    /** 参照实现 nx1.d()（nx1.java:70-112）：值域钳制 + 枚举校验，非法值回退默认。纯 JVM 友好。 */
    public static LiviVehicleSettings normalize(int carType, int maxSpeedKph, int speedScaleStep,
                                                int maxRpm, int redlineRpm,
                                                String speedUnit, String temperatureUnit,
                                                String dockPosition, boolean climateControls) {
        // nx1.d():85 carType 不在 nx1.j 枚举（nx1.java:10，共 13 项：1,4,10,101,102,6,5,3,7,8,9,11,12）内 → 1。
        // 改前多接受 13——那是把「13 项」误当成了取值，v2 没有任何地方写入或使用 13。
        int ct = (carType == 1 || carType == 3 || carType == 4 || carType == 5 || carType == 6
                || carType == 7 || carType == 8 || carType == 9 || carType == 10
                || carType == 11 || carType == 12 || carType == 101
                || carType == 102) ? carType : DEFAULT_CAR_TYPE;
        // nx1.d():86 maxSpeedKph clamp [60, 400]
        int maxKph = clamp(maxSpeedKph, 60, 400);
        // nx1.d():87-92 speedScaleStep 仅 {10, 20, 40}，否则 40
        int step = (speedScaleStep == 10 || speedScaleStep == 20 || speedScaleStep == 40)
                ? speedScaleStep : DEFAULT_SPEED_SCALE_STEP;
        // nx1.d():94 maxRpm clamp [3000, 20000]
        int rpmMaxV = clamp(maxRpm, 3000, 20000);
        // nx1.d():95 redlineRpm clamp [0, rpmMax]
        int redlineV = clamp(redlineRpm, 0, rpmMaxV);
        // nx1.d():96-101 speedUnit 仅 {kmh, mph}，否则 kmh
        String su = "kmh".equals(speedUnit) || "mph".equals(speedUnit) ? speedUnit : DEFAULT_SPEED_UNIT;
        // nx1.d():102-107 temperatureUnit 仅 {celsius, fahrenheit}，否则 celsius
        String tu = "celsius".equals(temperatureUnit) || "fahrenheit".equals(temperatureUnit)
                ? temperatureUnit : DEFAULT_TEMPERATURE_UNIT;
        // nx1.d():108-111 dockPosition 仅 {bottom, side, auto}，否则 bottom
        String dp = "bottom".equals(dockPosition) || "side".equals(dockPosition)
                || "auto".equals(dockPosition) ? dockPosition : DEFAULT_DOCK_POSITION;
        return new LiviVehicleSettings(ct, maxKph, step, rpmMaxV, redlineV, su, tu, dp, climateControls);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 参照实现 nx1.c()。nx1.d() 末位掩码 256 的含义是「沿用原值」（a(this, …, false, 256) 取 this.i），
     *  climateControls 并不被强制成 false；Ultra 配置的 climate 键取的就是它（CarPlayHostActivity.java:1773 → o50.b）。 */
    public boolean isElectric() {
        // nx1.c(): carType ∈ {10, 11, 101, 102}
        return carType == 10 || carType == 11 || carType == 101 || carType == 102;
    }

    /** 速度单位换算系数：mph → 0.621371，kmh → 1.0。 */
    public float speedUnitScale() {
        return "mph".equals(speedUnit) ? 0.621371f : 1f;
    }

    @Override
    public String toString() {
        return "LiviVehicleSettings(carType=" + carType + ", maxSpeedKph=" + maxSpeedKph
                + ", speedScaleStep=" + speedScaleStep + ", rpmMax=" + rpmMax
                + ", redlineRpm=" + redlineRpm + ", speedUnit=" + speedUnit
                + ", temperatureUnit=" + temperatureUnit + ", dockPosition=" + dockPosition
                + ", climateControls=" + climateControls + ")";
    }
}
