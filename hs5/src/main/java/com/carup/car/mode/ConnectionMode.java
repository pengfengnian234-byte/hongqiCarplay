package com.carup.car.mode;

/**
 * CarUp 连接模式。
 *
 * 持久化字符串必须保持稳定：STANDARD_CARPLAY / CARPLAY_ULTRA。
 * 任何缺失、空值、未知值都回退到 STANDARD_CARPLAY，保证老用户升级行为不变。
 */
public enum ConnectionMode {
    STANDARD_CARPLAY,
    CARPLAY_ULTRA;

    public static ConnectionMode fromStored(String raw) {
        if (raw == null) {
            return STANDARD_CARPLAY;
        }
        String value = raw.trim();
        if ("CARPLAY_ULTRA".equalsIgnoreCase(value)) {
            return CARPLAY_ULTRA;
        }
        // 包括 STANDARD_CARPLAY、旧版本缺失、损坏值、大小写变体。
        return STANDARD_CARPLAY;
    }

    public String toStored() {
        return name();
    }
}
