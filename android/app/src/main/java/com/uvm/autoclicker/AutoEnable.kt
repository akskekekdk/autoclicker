package com.uvm.autoclicker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * WRITE_SECURE_SETTINGS 권한이 있으면 접근성 서비스를 앱이 스스로 켠다.
 * 권한은 PC에서 한 번만 주면 되고(앱 업데이트 설치로는 유지, 삭제 후 재설치하면 다시 필요):
 *   adb shell pm grant com.uvm.autoclicker android.permission.WRITE_SECURE_SETTINGS
 * 권한이 없으면 아무것도 하지 않고 false를 돌려준다 (기존처럼 수동으로 켜야 함).
 */
object AutoEnable {
    fun tryEnable(ctx: Context): Boolean {
        if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val cr = ctx.contentResolver
            val comp = ComponentName(ctx, ClickService::class.java)
            val me = comp.flattenToString()
            val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            val list = cur.split(':').filter { it.isNotEmpty() }
            // 이미 목록에 있는데 서비스가 안 떠 있으면(강제 종료 등) 껐다 켜서 다시 연결시킨다
            val without = list.filter { ComponentName.unflattenFromString(it) != comp } // 짧은 표기(패키지/.ClickService)도 같은 것으로 본다
            if (without.size != list.size) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, without.joinToString(":"))
            }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (without + me).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** '눌러서 접근성 켜기' 알림을 띄운다 (접근성 설정 화면으로 바로 이동). */
    fun notifyEnable(ctx: Context, text: String, toSettings: Boolean = true) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val channel = "autoclicker_update"
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(channel, "업데이트·연결 안내", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = (if (toSettings) Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) else Intent(ctx, SettingsActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val flags = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getActivity(ctx, if (toSettings) 0 else 3, open, flags)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else @Suppress("DEPRECATION") Notification.Builder(ctx)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        val n = b.setSmallIcon(R.drawable.ic_play)
            .setContentTitle("몬워클리커")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(7001, n)
    }
}
