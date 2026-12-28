package com.shilapi.xcertplay

/**
 * OEM 标签的清洗规则。纯计算，不依赖 Android 类。
 *
 * OEM 标签经 AirPlay `/info` 的 `oemIconLabel` 原样发给 iPhone，显示在 CarPlay 网格里车标图标下方，
 * iPhone 不做任何清洗。12-23 平板实测：偏好里的 `oem_label` 是 4 个 U+FFFD，网格里就显示 4 个乱码字符
 * （车机名、自报语言都改过，网格名字不变）。
 */
object OemLabelSanitizer {

    /**
     * @param stored 偏好里的原始值。
     * @return 空串原样返回（设置页把标签清空的既有行为不变）；否则剔除 NUL 与替换字符 U+FFFD，
     * 剔完只剩空白就退回 [brandDefault]，其余原样返回（不 trim，保持既有行为）。
     */
    fun sanitize(stored: String, brandDefault: String = AirPlayPersistence.DEFAULT_OEM_LABEL): String {
        if (stored.isEmpty()) {
            return stored
        }
        val clean = stored.replace("\u0000", "").replace("\uFFFD", "")
        return if (clean.isBlank()) brandDefault else clean
    }
}
