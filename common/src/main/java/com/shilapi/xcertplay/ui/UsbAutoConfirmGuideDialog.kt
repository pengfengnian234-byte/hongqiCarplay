package com.shilapi.xcertplay.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.shilapi.xcertplay.UsbAutoConfirmPolicy

/**
 * 打开「自动确认 USB 权限」前的三按钮说明对话框。
 *
 * 参照实现 `d10.java:56-88`：标题「自动确认 USB 权限」，正文说明两条路径和风险，三个按钮
 * 「取消 / 前往系统设置开启 / 通过本地 ADB 申请」。文案见 [UsbAutoConfirmPolicy]。
 * 参照实现另把宽度设成屏宽的 0.9 并统一按钮字号（`k10`），那是它 View 体系的适配，这里用主题默认样式。
 */
@Composable
internal fun UsbAutoConfirmGuideDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onApplyViaAdb: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(
                    text = UsbAutoConfirmPolicy.DIALOG_TITLE,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = UsbAutoConfirmPolicy.DIALOG_MESSAGE,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(24.dp))
                // 车机首选路径排在最上面：去系统设置里打开，一次就成。
                Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                    Text(UsbAutoConfirmPolicy.BUTTON_OPEN_SETTINGS)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onApplyViaAdb, modifier = Modifier.fillMaxWidth()) {
                    Text(UsbAutoConfirmPolicy.BUTTON_APPLY_VIA_ADB)
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(UsbAutoConfirmPolicy.BUTTON_CANCEL)
                }
            }
        }
    }
}
