package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.carup.car.keepalive.KeepAliveBoot

/** Starts the CarPlay host (and HS5 keepalive/local AP service) after boot or package replace. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in ACCEPTED_ACTIONS) return
        // 参照实现只从已解锁的启动广播拉起前台保活服务；Activity 由服务走 BAL 豁免路径启动。
        if (!AirPlayPersistence.loadAutoStartOnBoot(context)) return
        // 参照实现 BootReceiver（字节码 236）：保活服务请求成功后 a(ctx, action) 弹开机/更新 Toast（action 原样透传）
        KeepAliveBoot.onBoot(context, action)
    }

    private companion object {
        val ACCEPTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.android.internal.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
