package com.uvm.autoclicker

import android.content.ComponentName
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
            val me = ComponentName(ctx, ClickService::class.java).flattenToString()
            val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            val list = cur.split(':').filter { it.isNotEmpty() }
            // 이미 목록에 있는데 서비스가 안 떠 있으면(강제 종료 등) 껐다 켜서 다시 연결시킨다
            val without = list.filter { it != me }
            if (list.contains(me)) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, without.joinToString(":"))
            }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (without + me).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
