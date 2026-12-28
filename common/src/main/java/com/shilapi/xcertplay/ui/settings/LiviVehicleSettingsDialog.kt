package com.shilapi.xcertplay.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.carup.car.ultra.LiviVehicleSettings
import com.shilapi.xcertplay.ui.components.ListRow
import com.shilapi.xcertplay.ui.components.SelectRow
import com.shilapi.xcertplay.ui.components.SliderRow
import com.shilapi.xcertplay.ui.components.SwitchRow
import com.shilapi.xcertplay.ui.components.TrailingValue
import com.shilapi.xcertplay.ui.i18n.tr
import com.shilapi.xcertplay.ui.theme.LavenderSans

/**
 * CarPlay Ultra 段的「原车信息」入口与车辆设置编辑页。
 *
 * 参照实现 gs1.java:1077-1085 在 CarPlay Ultra 段末放小标题「原车信息」，下面内联「读取原车信息」一行和 ox1 的
 * 9 个控件，不受 Ultra 总开关影响。这里做成入口行 + 对话框：草稿即时改，「保存」才写盘并刷新
 * VehicleDataHub，「取消」丢弃。
 */
@Composable
internal fun LiviVehicleSettingsEntry() {
    var open by rememberSaveable { mutableStateOf(false) }
    ListRow(
        headline = tr(LiviVehicleSettingsUi.ENTRY_KEY),
        onClick = { open = true },
        trailing = { TrailingValue(null) },
    )
    if (open) {
        LiviVehicleSettingsDialog(onDismiss = { open = false })
    }
}

@Composable
internal fun LiviVehicleSettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // 每次打开都从 prefs 重读；宿主销毁重建时对话框随之关闭，未保存的草稿不会被写进一半。
    var draft by remember(context) {
        mutableStateOf(LiviVehicleDraft.of(LiviVehicleSettings.load(context)))
    }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val bgCard = Color(if (dark) 0xFF1A1D24 else 0xFFFFFFFF)
    val borderColor = Color(if (dark) 0xFF2B303B else 0xFFD9D6CD)
    val textPrimary = Color(if (dark) 0xFFECEEF3 else 0xFF1C1E22)
    val textSecondary = Color(if (dark) 0xFF9AA2B1 else 0xFF636975)
    val accent = Color(if (dark) 0xFFE2455A else 0xFFA9152B)
    val dialogShape = RoundedCornerShape(20.dp)
    val cockpitScheme = MaterialTheme.colorScheme.copy(
        primary = accent,
        onPrimary = Color.White,
        surface = bgCard,
        onSurface = textPrimary,
        onSurfaceVariant = textSecondary,
        outline = borderColor,
    )
    Dialog(onDismissRequest = onDismiss) {
        MaterialTheme(colorScheme = cockpitScheme) {
            Surface(
                // 车机横屏上别撑满整屏，边框与卡片色对齐红旗座舱视觉规范
                modifier = Modifier
                    .padding(vertical = 24.dp)
                    .widthIn(max = 580.dp)
                    .border(1.dp, borderColor, dialogShape),
                shape = dialogShape,
                color = bgCard,
                tonalElevation = 0.dp,
            ) {
                Column(Modifier.padding(top = 20.dp, bottom = 16.dp)) {
                    Text(
                        text = tr(LiviVehicleSettingsUi.ENTRY_KEY),
                        color = textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = LavenderSans,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "调整仪表量程、单位与车控开关，保存后立即同步",
                        color = textSecondary,
                        fontSize = 12.5.sp,
                        fontFamily = LavenderSans,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = borderColor, thickness = 1.dp)
                    // 9 项超出屏高：中间滚动，标题和按钮固定。
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 4.dp),
                    ) {
                        LiviVehicleFields(draft = draft, onChange = { draft = it })
                    }
                    HorizontalDivider(color = borderColor, thickness = 1.dp)
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text(tr("common.cancel")) }
                        Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            LiviVehicleSettingsUi.save(context, draft)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(11.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(tr("common.save"))
                    }
                    }
                }
            }
        }
    }
}

/** ox1 的 9 个控件，顺序同 packed-switch case 0..7 + default。 */
@Composable
private fun LiviVehicleFields(draft: LiviVehicleDraft, onChange: (LiviVehicleDraft) -> Unit) {
    val u = LiviVehicleSettingsUi
    // 1 动力类型（case 0）：nx1.j() 的 13 项
    SelectRow(
        title = tr("settings.vehicle.power_type"),
        options = u.POWER_TYPES.map { id -> id to tr(u.powerTypeKey(id).orEmpty()) },
        selected = draft.carType,
        onSelected = { onChange(draft.copy(carType = it)) },
    )
    // 2 最高车速（case 1）：内部始终存 km/h，切到 mph 只换算显示与两端标签（uq2.g）
    SliderRow(
        title = tr("settings.vehicle.max_speed"),
        valueLabel = u.speedLabel(draft.maxSpeedKph, draft.speedUnit),
        index = u.speedIndex(draft.maxSpeedKph),
        count = u.SPEED_COUNT,
        onIndexChange = { onChange(draft.copy(maxSpeedKph = u.speedFromIndex(it))) },
        startLabel = u.speedLabel(u.MIN_SPEED_KPH, draft.speedUnit),
        endLabel = u.speedLabel(u.MAX_SPEED_KPH, draft.speedUnit),
    )
    // 3 速度刻度间隔（case 2）
    SelectRow(
        title = tr("settings.vehicle.speed_step"),
        options = u.SPEED_STEPS.map { step -> step to step.toString() },
        selected = draft.speedScaleStep,
        onSelected = { onChange(draft.copy(speedScaleStep = it)) },
    )
    // 4 最高转速（case 3）
    SliderRow(
        title = tr("settings.vehicle.max_rpm"),
        valueLabel = tr("settings.vehicle.rpm_value", "value" to draft.maxRpm),
        index = u.rpmIndex(draft.maxRpm),
        count = u.RPM_COUNT,
        onIndexChange = { onChange(draft.copy(maxRpm = u.rpmFromIndex(it))) },
        startLabel = u.MIN_RPM.toString(),
        endLabel = u.MAX_RPM.toString(),
    )
    // 5 红线转速（case 4）：范围 0..最高转速；值标签显示草稿原值，与参照实现一致
    SliderRow(
        title = tr("settings.vehicle.redline_rpm"),
        valueLabel = tr("settings.vehicle.rpm_value", "value" to draft.redlineRpm),
        index = u.redlineIndex(draft.redlineRpm, draft.maxRpm),
        count = u.redlineCount(draft.maxRpm),
        onIndexChange = { onChange(draft.copy(redlineRpm = u.redlineFromIndex(it))) },
        startLabel = "0",
        endLabel = draft.maxRpm.toString(),
    )
    // 6 速度单位（case 5）
    SelectRow(
        title = tr("settings.vehicle.speed_unit"),
        options = u.SPEED_UNITS.map { unit -> unit to tr(u.speedUnitKey(unit)) },
        selected = draft.speedUnit,
        onSelected = { onChange(draft.copy(speedUnit = it)) },
    )
    // 7 温度单位（case 6）
    SelectRow(
        title = tr("settings.vehicle.temperature_unit"),
        options = u.TEMPERATURE_UNITS.map { unit -> unit to tr(u.temperatureUnitKey(unit)) },
        selected = draft.temperatureUnit,
        onSelected = { onChange(draft.copy(temperatureUnit = it)) },
    )
    // 8 CarPlay 栏位置（case 7）
    SelectRow(
        title = tr("settings.vehicle.dock_position"),
        options = u.DOCK_POSITIONS.map { position -> position to tr(u.dockPositionKey(position)) },
        selected = draft.dockPosition,
        onSelected = { onChange(draft.copy(dockPosition = it)) },
    )
    // 9 空调控制（default）
    SwitchRow(
        title = tr("settings.vehicle.climate"),
        checked = draft.climateControls,
        onCheckedChange = { onChange(draft.copy(climateControls = it)) },
        support = tr("settings.vehicle.climate.support"),
    )
}
