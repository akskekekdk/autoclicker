package com.uvm.autoclicker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * 앱이 업데이트(덮어 설치)된 직후 호출된다. 안드로이드 7 등 일부 기기는 업데이트하면 접근성 서비스가
 * 꺼진 채로 남는다. 앱은 접근성을 스스로 켤 수 없으므로(권한이 있으면 시도), 잠시 기다려 서비스가
 * 다시 붙지 않았다면 '눌러서 접근성 켜기' 알림을 띄워 설정 화면으로 바로 보낸다.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                Thread.sleep(6000) // 시스템이 서비스를 다시 붙일 시간을 준다
                if (ClickService.instance == null && !isEnabled(app)) {
                    // WRITE_SECURE_SETTINGS가 허용된 기기는 여기서 바로 다시 켠다
                    if (!AutoEnable.tryEnable(app)) notifyEnable(app)
                }
            } catch (_: Throwable) {
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun isEnabled(ctx: Context): Boolean {
        val me = ComponentName(ctx, ClickService::class.java).flattenToString()
        val cur = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return cur.split(':').contains(me)
    }

    private fun notifyEnable(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val channel = "autoclicker_update"
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(channel, "업데이트 안내", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val flags = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getActivity(ctx, 0, open, flags)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else @Suppress("DEPRECATION") Notification.Builder(ctx)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        val n = b.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("오토 클리커 업데이트 완료")
            .setContentText("접근성이 꺼졌습니다. 눌러서 '오토 클리커'를 켜세요")
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(7001, n)
    }
}
