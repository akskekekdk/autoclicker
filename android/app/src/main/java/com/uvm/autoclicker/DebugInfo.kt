package com.uvm.autoclicker

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 문제를 알아보는 데 필요한 것을 한 번에 모은 글. 매크로 내용과 기기 ID 는 넣지 않는다. */
object DebugInfo {
    /** 클립보드로 넘길 수 있는 크기(약 1MB)를 넘지 않게 최근 기록만 넣는다 */
    private const val MAX_LOG = 150_000

    fun text(ctx: Context): String = buildString {
        fun part(name: String, body: () -> String?) {
            val s = try { body() } catch (e: Throwable) { "확인 실패: ${e.javaClass.simpleName} ${e.message}" }
            if (!s.isNullOrBlank()) append("[$name]\n").append(s.trim()).append("\n\n")
        }
        val c = Store.load(ctx)
        part("앱·기기") {
            "몬워클리커 v${Updater.currentVersionCode(ctx)} · ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}\n" +
                "안드로이드 ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · ${Build.SUPPORTED_ABIS.joinToString()}\n" +
                "화면 ${Screens.current(ctx).label()} · 밀도 ${ctx.resources.displayMetrics.densityDpi} · 창 하나로 그리기=${TouchRegion.supported}"
        }
        part("메모리") {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val m = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val rt = Runtime.getRuntime()
            "기기 여유 ${m.availMem / 1048576}/${m.totalMem / 1048576}MB${if (m.lowMemory) " (부족)" else ""} · 앱 ${(rt.totalMemory() - rt.freeMemory()) / 1048576}/${rt.maxMemory() / 1048576}MB"
        }
        part("설정") {
            "포인트 ${c.points.size}개(예약 ${c.points.count { it.scheduled }}, 종결 ${c.points.count { it.ending }}) · 저장된 매크로 ${Store.macroNames(ctx).size}개 · 예약 ${c.sessions.size}개 · 반복 ${c.repeat}\n" +
                "정지 방법=${c.stopMode.label} · 최고속도=${c.maxSpeed} · 실행 표시=${c.highlightRun} · 진단=${c.swipeDebug} · 타이머 자동=${c.auto.enabled} · 잡힌 타이머 공용=${c.keepTimers}"
        }
        part("지금 상태") { ClickService.instance?.debugState() ?: "접근성 서비스가 꺼져 있음" }
        part("앱이 꺼진 기록") { exits(ctx) }
        part("지난 오류") { Store.lastCrash(ctx)?.take(8000) }
        part("실행 기록") { Store.runLog(ctx)?.takeLast(MAX_LOG) ?: "없음" }
    }

    private fun exits(ctx: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return null
        val f = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        return am.getHistoricalProcessExitReasons(null, 0, 5).joinToString("\n") {
            "${f.format(Date(it.timestamp))} 이유=${it.reason} 상태=${it.status} 메모리=${it.pss / 1024}/${it.rss / 1024}MB ${it.description ?: ""}"
        }
    }
}
