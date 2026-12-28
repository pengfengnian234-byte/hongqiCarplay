package com.carup.car.mode;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 连接模式持久化。
 *
 * 复用 CarUp 已有的 xcertplay_airplay SharedPreferences，不新建第二套配置体系。
 * 读取失败、类型异常、损坏值一律回退 STANDARD_CARPLAY。
 */
public final class ConnectionModeStore {
    /** 与 AirPlayPersistence 等现有配置使用同一个偏好文件。 */
    public static final String PREFS_NAME = "xcertplay_airplay";
    /** 唯一模式键，禁止用多个布尔值表示 Ultra 开关。 */
    public static final String KEY = "carup_connection_mode";

    public interface Storage {
        String get(String key);

        void put(String key, String value);
    }

    private ConnectionModeStore() {
    }

    public static ConnectionMode read(Storage storage) {
        if (storage == null) {
            return ConnectionMode.CARPLAY_ULTRA;
        }
        try {
            return ConnectionMode.fromStored(storage.get(KEY));
        } catch (Throwable ignored) {
            return ConnectionMode.STANDARD_CARPLAY;
        }
    }

    public static void write(Storage storage, ConnectionMode mode) {
        if (storage == null || mode == null) {
            return;
        }
        try {
            storage.put(KEY, mode.toStored());
        } catch (Throwable ignored) {
            // 保存失败不改变当前会话；下次读取仍回退默认值。
        }
    }

    public static ConnectionMode read(Context context) {
        if (context == null) {
            return ConnectionMode.CARPLAY_ULTRA;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return read(new SharedPreferencesStorage(prefs));
        } catch (Throwable ignored) {
            return ConnectionMode.STANDARD_CARPLAY;
        }
    }

    public static void write(Context context, ConnectionMode mode) {
        if (context == null || mode == null) {
            return;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            write(new SharedPreferencesStorage(prefs), mode);
        } catch (Throwable ignored) {
            // 与 read 对称：持久化失败不抛出到 UI/连接链。
        }
    }

    private static final class SharedPreferencesStorage implements Storage {
        private final SharedPreferences prefs;

        SharedPreferencesStorage(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public String get(String key) {
            // getString 在类型不匹配时会抛 ClassCastException，由外层回退。
            return prefs.getString(key, null);
        }

        @Override
        public void put(String key, String value) {
            prefs.edit().putString(key, value).apply();
        }
    }
}
