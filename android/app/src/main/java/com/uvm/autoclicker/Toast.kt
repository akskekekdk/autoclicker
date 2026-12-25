package com.uvm.autoclicker

import android.content.Context
import android.os.Build
import android.os.Handler
import android.view.WindowManager

/**
 * 안내 메시지. 앱 안에서는 android.widget.Toast 대신 항상 이것을 쓴다.
 *
 * 안드로이드 7.1(API 25)에는 메인 스레드가 잠깐 바쁜 사이 메시지 표시 시간이 지나면
 * 뒤늦게 띄우다가 BadTokenException 으로 앱 전체가 죽는 버그가 있다 (8.0에서 고쳐짐).
 * 그 예외만 삼켜서, 메시지 하나 때문에 실행 중인 매크로가 끊기지 않게 한다.
 */
object Toast {
    const val LENGTH_SHORT = android.widget.Toast.LENGTH_SHORT
    const val LENGTH_LONG = android.widget.Toast.LENGTH_LONG

    fun makeText(ctx: Context, text: CharSequence, duration: Int): android.widget.Toast =
        android.widget.Toast.makeText(ctx, text, duration).also { if (Build.VERSION.SDK_INT == 25) guard(it) }

    private fun guard(toast: android.widget.Toast) {
        try {
            val tn = android.widget.Toast::class.java.getDeclaredField("mTN").apply { isAccessible = true }.get(toast)!!
            val handler = tn.javaClass.getDeclaredField("mHandler").apply { isAccessible = true }.get(tn) as Handler
            Handler::class.java.getDeclaredField("mCallback").apply { isAccessible = true }.set(
                handler,
                Handler.Callback { msg ->
                    try { handler.handleMessage(msg) } catch (_: WindowManager.BadTokenException) {}
                    true
                },
            )
        } catch (_: Throwable) {}
    }
}
