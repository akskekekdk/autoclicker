package com.uvm.autoclicker

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle

/** 안드로이드 10 이하에서 '화면 캡처 허용' 창을 띄우고 결과를 돌려주는 보이지 않는 화면. */
class CapturePermissionActivity : Activity() {
    companion object {
        private var pending: (() -> Unit)? = null
        private var open: CapturePermissionActivity? = null
        private const val LOST_MS = 4000L

        /** 캡처를 쓸 수 있으면 바로, 아니면 허용을 받은 뒤 onReady 를 부른다 (거절하면 부르지 않는다). */
        fun ensure(service: ClickService, onReady: () -> Unit) {
            if (ScreenReader.ready) { onReady(); return }
            pending = onReady
            open?.let { open = null; it.finishActivity(1); it.finish() } // 뒤로 밀려난 옛 허용 창이 남아 두 번 묻지 않게
            service.setOverlaysHidden(true) // 원이나 패널이 '시작하기' 버튼을 가리지 않게
            service.startActivity(
                Intent(service, CapturePermissionActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open = this
        if (savedInstanceState != null) return
        try {
            val m = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(m.createScreenCaptureIntent(), 1)
        } catch (e: Throwable) {
            Toast.makeText(this, "이 기기는 화면 캡처를 지원하지 않습니다", Toast.LENGTH_LONG).show()
            pending = null
            finish()
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    /** 허용 창이 떠 있는데 다른 앱이 앞으로 나온 경우. 그대로 두면 숨겨 둔 패널이 돌아오지 않아 아무것도 할 수 없다. */
    private val lost = Runnable {
        if (isFinishing || open !== this) return@Runnable
        val service = ClickService.instance ?: return@Runnable
        service.setOverlaysHidden(false)
        Store.appendRunLog(this, "📷 화면 캡처 허용 창이 가려져 시작하지 못함")
        Toast.makeText(this, "화면 캡처를 허용하지 않아 시작하지 못했습니다. ▶를 다시 누르세요", Toast.LENGTH_LONG).show()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) handler.postDelayed(lost, LOST_MS)
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(lost)
        if (!isFinishing && !ScreenReader.ready) ClickService.instance?.setOverlaysHidden(true)
    }

    override fun onDestroy() {
        handler.removeCallbacks(lost)
        // 새 허용 창을 띄우며 닫는 옛 창이면 표시를 되돌리지 않는다
        if (open === this || open == null) { open = null; ClickService.instance?.setOverlaysHidden(false) }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (open !== this) { finish(); return } // 새 허용 창으로 바뀐 뒤 늦게 온 옛 창의 결과
        val cb = pending
        pending = null
        val service = ClickService.instance
        if (resultCode == RESULT_OK && data != null && service != null) {
            try {
                // 안드로이드 10 은 캡처용 포그라운드 서비스가 먼저 떠 있어야 한다
                if (Build.VERSION.SDK_INT == 29) service.startCaptureForeground()
                val m = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                ScreenReader.setProjection(m.getMediaProjection(resultCode, data))
                // 이 화면이 완전히 닫힌 뒤(게임이 다시 보일 때) 이어간다
                if (cb != null) service.postUi(700) { cb() }
            } catch (e: Throwable) {
                Store.appendRunLog(this, "📷 화면 캡처 시작 실패: ${e.javaClass.simpleName}: ${e.message}")
                Toast.makeText(this, "화면 캡처를 시작하지 못했습니다", Toast.LENGTH_LONG).show()
            }
        } else {
            Store.appendRunLog(this, "📷 화면 캡처를 허용하지 않아 시작하지 않음")
            Toast.makeText(this, "화면 캡처를 허용해야 타이머를 읽을 수 있습니다", Toast.LENGTH_LONG).show()
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
