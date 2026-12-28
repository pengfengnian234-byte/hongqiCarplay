package com.shilapi.xcertplay.ui.settings

import android.content.Context
import com.carup.car.ultra.LiviVehicleSettings
import com.carup.car.ultra.VehicleDataHub

/**
 * 车辆设置编辑页的取值、换算与文案键。纯逻辑，JVM 单测可测。
 *
 * 参照实现页面 ox1（packed-switch 1304-1313）9 个控件的顺序：动力类型 / 最高车速 / 速度刻度间隔 /
 * 最高转速 / 红线转速 / 速度单位 / 温度单位 / CarPlay 栏位置 / 空调控制；文案键与参照实现同一套 i18n。
 *
 * 滑杆位置数按取值范围精确计算。参照实现把「位置数」当 steps 传给 Slider（多出 2 个吸附位，拖到最右越界后
 * 由 nx1.d() 钳回），这里不留越界位。
 */
internal object LiviVehicleSettingsUi {

    /** 入口行文案：参照实现 gs1.java:1077 `uq2.h(tr("settings.ultra.oem_info"), 0)`。 */
    const val ENTRY_KEY = "settings.ultra.oem_info"

    /** 最高车速（ox1 :pswitch_379）：value = kph - 60，60..400；内部始终存 km/h。 */
    const val MIN_SPEED_KPH = 60
    const val MAX_SPEED_KPH = 400
    const val SPEED_COUNT = MAX_SPEED_KPH - MIN_SPEED_KPH + 1

    /** 速度刻度间隔（ox1 :pswitch_2ef）：10 / 20 / 40，标签就是数字。 */
    val SPEED_STEPS: List<Int> = listOf(10, 20, 40)

    /** 最高转速（ox1 :pswitch_278）：value = (rpm - 3000) / 1000，3000..20000 共 18 档。 */
    const val MIN_RPM = 3000
    const val MAX_RPM = 20000
    const val RPM_STEP = 1000
    const val RPM_COUNT = (MAX_RPM - MIN_RPM) / RPM_STEP + 1

    /** 红线转速（ox1 :pswitch_1ed）：value = redline / 100，范围 0..最高转速。 */
    const val REDLINE_STEP = 100

    /** 动力类型：参照实现 nx1.j() 的 13 项与顺序（id 见 nx1.java:10）。 */
    val POWER_TYPES: List<Int> = listOf(1, 4, 10, 101, 102, 6, 5, 3, 7, 8, 9, 11, 12)
    val SPEED_UNITS: List<String> = listOf("kmh", "mph")
    val TEMPERATURE_UNITS: List<String> = listOf("celsius", "fahrenheit")
    val DOCK_POSITIONS: List<String> = listOf("bottom", "side", "auto")

    /** 参照实现 ga4.a(int)：枚举名按 `([a-z])([A-Z])` → `$1_$2` 拆开再小写，拼成 settings.vehicle.car_type.<name>。 */
    private val POWER_TYPE_SUFFIX: List<Pair<Int, String>> = listOf(
        1 to "gasoline",
        4 to "diesel",
        10 to "electric",
        101 to "hybrid_gasoline",
        102 to "hybrid_diesel",
        6 to "e85",
        5 to "biodiesel",
        3 to "diesel_winter",
        7 to "lpg",
        8 to "cng",
        9 to "lng",
        11 to "hydrogen",
        12 to "other",
    )

    /** 表外 id 得到 null（参照实现表外得到空枚举名；归一化后不会出现表外 id）。 */
    fun powerTypeKey(id: Int): String? =
        POWER_TYPE_SUFFIX.firstOrNull { it.first == id }?.let { "settings.vehicle.car_type.${it.second}" }

    fun speedUnitKey(unit: String): String =
        if (unit == "mph") "settings.vehicle.miles_per_hour" else "settings.vehicle.km_per_hour"

    fun temperatureUnitKey(unit: String): String =
        if (unit == "fahrenheit") "settings.vehicle.fahrenheit" else "settings.vehicle.celsius"

    /** position.dock.bottom / side / auto。 */
    fun dockPositionKey(position: String): String = "position.dock.$position"

    /** 参照实现 uq2.g(fh2, kph)：Math.round(kph × 换算系数) + " km/h" | " mph"（c82.r1 换算，l22.F 取整）。 */
    fun speedLabel(kph: Int, unit: String): String {
        val mph = unit == "mph"
        val shown = Math.round(kph * if (mph) 0.621371 else 1.0).toInt()
        return "$shown " + if (mph) "mph" else "km/h"
    }

    fun speedIndex(kph: Int): Int = (kph - MIN_SPEED_KPH).coerceIn(0, SPEED_COUNT - 1)

    fun speedFromIndex(index: Int): Int = (MIN_SPEED_KPH + index).coerceIn(MIN_SPEED_KPH, MAX_SPEED_KPH)

    fun rpmIndex(rpm: Int): Int = ((rpm - MIN_RPM) / RPM_STEP).coerceIn(0, RPM_COUNT - 1)

    fun rpmFromIndex(index: Int): Int = (MIN_RPM + index * RPM_STEP).coerceIn(MIN_RPM, MAX_RPM)

    /** 红线滑杆的吸附位数：0, 100, … 最高转速（参照实现 steps = maxRpm / 100 + 1）。 */
    fun redlineCount(maxRpm: Int): Int =
        (maxRpm.coerceIn(MIN_RPM, MAX_RPM) / REDLINE_STEP + 1).coerceAtLeast(2)

    /** 红线超过草稿里的最高转速时吸附在最右一档（参照实现 Slider 自己 clamp），保存时由 nx1.d() 钳。 */
    fun redlineIndex(redline: Int, maxRpm: Int): Int =
        (redline / REDLINE_STEP).coerceIn(0, redlineCount(maxRpm) - 1)

    fun redlineFromIndex(index: Int): Int = index * REDLINE_STEP

    /**
     * 保存并刷新：9 键全量写（[LiviVehicleSettings.save] 内部先按 nx1.d() 归一化、apply() 并发布一次），
     * 再用回读值刷新 [VehicleDataHub]——与 save 发布的是同一组值，重复赋值无副作用。
     *
     * @return 落盘的归一化值；ctx 为空或写盘异常时返回 null，内存镜像保持原值
     */
    fun save(ctx: Context?, draft: LiviVehicleDraft): LiviVehicleSettings? {
        if (ctx == null) {
            return null
        }
        val saved = LiviVehicleSettings.save(ctx, draft.normalized()) ?: return null
        VehicleDataHub.setLiviSettings(LiviVehicleSettings.load(ctx))
        return saved
    }
}

/**
 * 编辑页草稿：9 个原始值。拖动和点选只改草稿，「保存」才写盘；「取消」直接丢弃。
 * 最高转速调低时不联动红线（参照实现 ox1 两个滑杆各改各的），保存时由 nx1.d() 把红线钳到 0..最高转速。
 */
internal data class LiviVehicleDraft(
    val carType: Int = LiviVehicleSettings.DEFAULT_CAR_TYPE,
    val maxSpeedKph: Int = LiviVehicleSettings.DEFAULT_MAX_SPEED_KPH,
    val speedScaleStep: Int = LiviVehicleSettings.DEFAULT_SPEED_SCALE_STEP,
    val maxRpm: Int = LiviVehicleSettings.DEFAULT_MAX_RPM,
    val redlineRpm: Int = LiviVehicleSettings.DEFAULT_REDLINE_RPM,
    val speedUnit: String = LiviVehicleSettings.DEFAULT_SPEED_UNIT,
    val temperatureUnit: String = LiviVehicleSettings.DEFAULT_TEMPERATURE_UNIT,
    val dockPosition: String = LiviVehicleSettings.DEFAULT_DOCK_POSITION,
    val climateControls: Boolean = LiviVehicleSettings.DEFAULT_CLIMATE_CONTROLS,
) {
    companion object {
        fun of(settings: LiviVehicleSettings) = LiviVehicleDraft(
            carType = settings.carType,
            maxSpeedKph = settings.maxSpeedKph,
            speedScaleStep = settings.speedScaleStep,
            maxRpm = settings.rpmMax,
            redlineRpm = settings.redlineRpm,
            speedUnit = settings.speedUnit,
            temperatureUnit = settings.temperatureUnit,
            dockPosition = settings.dockPosition,
            climateControls = settings.climateControls,
        )
    }

    /** 交给 nx1.d() 归一化。 */
    fun normalized(): LiviVehicleSettings = LiviVehicleSettings.normalize(
        carType,
        maxSpeedKph,
        speedScaleStep,
        maxRpm,
        redlineRpm,
        speedUnit,
        temperatureUnit,
        dockPosition,
        climateControls,
    )
}
