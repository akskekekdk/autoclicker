package com.uvm.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.view.inputmethod.EditorInfo
import android.view.ContextThemeWrapper
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.widget.Toast
import kotlin.math.abs
import kotlin.random.Random

/**
 * 접근성 서비스: 플로팅 컨트롤 패널과 번호가 붙은 위치 마커를 화면 위에 띄우고,
 * 실행 시 마커 위치를 순서대로 터치(dispatchGesture)합니다.
 */
class ClickService : AccessibilityService() {

    companion object {
        var instance: ClickService? = null
            private set

        @Volatile private var crashRecorderInstalled = false

        private const val MARKER_DP = 32
        private const val NOTIF_CHANNEL = "autoclicker_run"
        private const val NOTIF_ID = 1001
        private const val ACTION_STOP = "com.uvm.autoclicker.STOP"
        /** 터치 감지층에서 터치 위치마다 비워 두는 구멍 크기 */
        private const val HOLE_DP = 24
        /** 한 제스처로 묶어 보내는 터치 수와 묶음 길이 상한 (정지 반응 속도와의 균형) */
        private const val MAX_BATCH_STROKES = 5
        private const val BATCH_WINDOW_MS = 80L
        /** 연타가 아주 빠를 때도 실제 터치(정지 버튼)가 들어오도록 묶음 사이에 최소로 쉬는 시간 */
        private const val MIN_BATCH_GAP_MS = 20L
        /** 이 시간마다 한 번씩 더 길게 쉬어 입력이 들어갈 틈을 준다 */
        private const val BREATHE_EVERY_MS = 350L
        private const val BREATHE_PAUSE_MS = 60L
        /** 첫 터치 전, 감지층·마커 창이 화면에 반영(2프레임)된 뒤 두는 짧은 여유 */
        private const val FIRST_TAP_SETTLE_MS = 15L
        /** 화면 프레임 신호가 오지 않을 때(화면 꺼짐 등) 이 시간이 지나면 그냥 시작한다 */
        private const val FIRST_TAP_MAX_WAIT_MS = 150L
        /** 이미 보낸 묶음의 터치가 남아 있을 수 있는 최대 시간 (최고 속도 묶음 길이 + 여유) */
        private const val INFLIGHT_MS = 1200L
        /** 밀기(스크롤) 직전에 두는 여유 (앞 동작이 끝나고 화면이 정리될 시간) */
        private const val SWIPE_LEAD_MS = 120L
        /** 밀기 전 시작점을 꾹 누르는 시간 (목록이 손가락을 잡도록) */
        private const val SWIPE_DWELL_MS = 80L
        /** 최고 속도 모드: 더 많은 터치를 한 묶음에, 더 긴 창으로 */
        private const val MAX_BATCH_STROKES_FAST = 60
        private const val BATCH_WINDOW_FAST_MS = 1000L
        /** 최고 속도 모드에서 터치 누르는 시간의 상한(ms). 길게 눌러 생기는 병목을 없앤다. */
        private const val FAST_TAP_MS = 5L
        /** 서로 다른 위치의 포인트로 넘어갈 때 두는 최소 간격(ms). 너무 빠르면 게임이 둘째 터치를 놓친다. */
        private const val MIN_DISTINCT_TAP_MS = 35L
        /**
         * 정지 후 이 시간 동안은 마커가 터치를 받지 않는다. 이미 보낸 묶음의 남은 터치가
         * 마커에 닿아 설정 창이 열리는 것을 막는다 (묶음 길이 + 여유).
         */
        private const val STOP_GRACE_MS = BATCH_WINDOW_FAST_MS + 200L
        /** 실행 시간 제한 확인/남은 시간 표시 갱신 주기 */
        private const val TIME_CHECK_MS = 30_000L
        /** 화면 켜짐 잠금 최대 유지 시간 (안전장치, 정지하면 바로 해제) */
        private const val WAKE_LOCK_MAX_MS = 24 * 60 * 60 * 1000L
        /** 제스처 콜백이 이 시간 안에 안 오면 멈춘 것으로 보고 다음 묶음을 강제로 이어 보낸다 */
        private const val GESTURE_WATCHDOG_MS = 1500L
        /** dispatchGesture 실패가 이 시간 넘게 이어지면 연결 끊김으로 본다 */
        private const val DISPATCH_FAIL_LIMIT_MS = 3000L
        private const val HEARTBEAT_MS = 30_000L
    }

    private class Marker(val view: TextView, val params: WindowManager.LayoutParams)

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    /** 인터넷 결과 전달용. handler 는 정지할 때 대기 작업을 모두 지우므로, 결과가 함께 사라지지 않게 따로 둔다 */
    private val uiHandler = Handler(Looper.getMainLooper())

    private var config = Config()
    private val markers = mutableListOf<Marker>()
    /** 삭제 되돌리기용: 최근에 지운 포인트를 되살리는 함수들 */
    private val deletedStack = ArrayDeque<() -> Unit>()
    /** 종료 매크로 포인트의 미리보기 마커(검정, 터치 안 됨) */
    private val previewMarkers = mutableListOf<View>()

    private var panel: View? = null
    private lateinit var expandedView: LinearLayout
    private lateinit var foldBtn: TextView
    private lateinit var orientBtn: TextView
    private lateinit var handleView: TextView
    private var foldable: List<View> = emptyList()
    private var minimized = false
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var playBtn: TextView
    private lateinit var infoText: TextView

    private var running = false

    // 화면 터치 감지층 조각들 (addTouchCatchers 참고)
    private val catchers = mutableListOf<View>()
    /** 순서 정하기 모드: 마커를 누른 순서대로 1,2,3… 번호를 다시 매긴다 */
    private var resequencing = false
    private val resequenceOrder = mutableListOf<Int>()
    private var seqBtn: TextView? = null
    /** 눈 버튼: 마커(매크로 포인트)를 화면에서 숨길지. 앱을 켤 때마다 기본값(보임)으로 시작한다. */
    private var markersHidden = false
    private var eyeBtn: TextView? = null
    private var macroBtn: TextView? = null
    /** 눈 버튼이 '보이기'일 때, 걸어둔 예약 세션 목록(매크로·횟수/무한·시각)을 보여주는 별도 오버레이 */
    private var scheduleView: TextView? = null
    // 패널 아래에 항상 떠 있는 메모리 표시 (진단 표시와 별개, 터치 통과)
    private var memView: TextView? = null
    private val memHandler = Handler(Looper.getMainLooper())
    private val memTick = object : Runnable {
        override fun run() {
            if (panel == null) return
            if (!config.showMemory) { if (memView != null) hideMemViewOnly(); memHandler.postDelayed(this, 2000); return }
            if (memView == null) createMemView()
            val v = memView ?: run { memHandler.postDelayed(this, 2000); return }
            val rt = Runtime.getRuntime()
            val txt = "메모리 ${(rt.totalMemory() - rt.freeMemory()) / 1048576}/${rt.maxMemory() / 1048576}MB"
            if (v.text.toString() != txt) v.text = txt
            positionMemView()
            memHandler.postDelayed(this, 2000)
        }
    }
    private fun positionMemView() {
        val v = memView ?: return
        val pn = panel ?: return
        val p = v.layoutParams as? WindowManager.LayoutParams ?: return
        val dm = resources.displayMetrics
        val nx = panelParams.x.coerceIn(0, (dm.widthPixels - v.width).coerceAtLeast(0))
        val ny = (panelParams.y + pn.height + dp(2)).coerceIn(0, (dm.heightPixels - v.height).coerceAtLeast(0))
        if (nx == p.x && ny == p.y) return
        p.x = nx; p.y = ny
        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
    }
    private fun hideMemViewOnly() {
        memView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        memView = null
    }
    private fun showMemView() {
        memHandler.removeCallbacks(memTick); memHandler.post(memTick)
    }
    private fun createMemView() {
        if (memView != null) return
        val v = TextView(this).apply {
            textSize = 10f
            setTextColor(Color.parseColor("#B2FF59"))
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply { setColor(Color.parseColor("#B3000000")); cornerRadius = dp(6).toFloat() }
        }
        val lp = overlayParams(0, 0).apply { flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE }
        try { wm.addView(v, lp) } catch (_: Exception) { return }
        memView = v
    }
    private fun hideMemView() {
        memHandler.removeCallbacks(memTick)
        memView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        memView = null
    }
    private var scheduleParams: WindowManager.LayoutParams? = null
    /** 실행 중 각 포인트의 화면 좌표 */
    private var targets: List<FloatArray> = emptyList()
    // 포인트마다 직전에 누른 흔들린 위치 (같은 지점을 연속으로 누르지 않게 비교용)
    private var jitLast = FloatArray(0)

    /**
     * 클릭 위치 흔들기: 포인트(마커) 안쪽의 원 안에서 매번 조금씩 다른 위치를 누른다.
     * 직전과 거의 같은 지점(1.5px 이내)이 나오면 다시 뽑는다. 꺼져 있으면 원래 좌표 그대로.
     */
    private fun jitterTarget(pi: Int, base: FloatArray): FloatArray {
        if (!config.tapJitter) return base
        val r = markerPx * 0.3f
        if (r < 1f) return base
        if (jitLast.size < (pi + 1) * 2) jitLast = jitLast.copyOf((pi + 1) * 2)
        var x = base[0]
        var y = base[1]
        for (attempt in 0 until 4) {
            val ang = Random.nextFloat() * (2f * Math.PI.toFloat())
            val rad = Math.sqrt(Random.nextFloat().toDouble()).toFloat() * r
            x = (base[0] + Math.cos(ang.toDouble()).toFloat() * rad).coerceIn(1f, screenW - 1f)
            y = (base[1] + Math.sin(ang.toDouble()).toFloat() * rad).coerceIn(1f, screenH - 1f)
            val dx = x - jitLast[pi * 2]
            val dy = y - jitLast[pi * 2 + 1]
            if (dx * dx + dy * dy >= 2.25f) break
        }
        jitLast[pi * 2] = x
        jitLast[pi * 2 + 1] = y
        return floatArrayOf(x, y)
    }
    /** 실제 화면 전체 크기(내비게이션 바 포함). 실행 시작 때 갱신한다. 포인트 좌표가 이 좌표계를 쓴다 */
    private var screenW = 1
    private var screenH = 1
    private fun refreshScreenSize() {
        val (w, h) = Store.curScreen(this)
        screenW = w.coerceAtLeast(2)
        screenH = h.coerceAtLeast(2)
    }
    /** 이번 beginRun 에서 아직 첫 동작을 보내지 않았는가 */
    private var firstDispatchPending = false
    private var beginRunAt = 0L
    /** 마지막으로 제스처를 보낸 시각 */
    private var lastDispatchAt = 0L
    /** 이 시각 전에 감지층에 닿은 터치는 무시한다 (앞 매크로가 보낸 묶음의 남은 터치일 수 있다) */
    private var catcherArmedAt = 0L
    private var stoppedByTouchAt = 0L
    private var stoppedAt = 0L
    /** 실행 시간 제한이 있을 때 정지할 시각 (uptime 기준), 없으면 0 */
    private var runEndAt = 0L
    /** 시작 대기(또는 다음 예약 세션 대기) 중 실제로 시작할 시각 (uptime), 대기 중이 아니면 0 */
    private var startAt = 0L
    /** 지금 실행 중인 반복 횟수 상한 (일반 실행=config.repeat, 예약 세션=그 세션 횟수) */
    private var activeRepeat = 0
    /** ▶을 누른 시각 (예약 세션 시각의 기준) */
    private var runBaseAt = 0L
    /** 지금 대기/실행 중인 예약 세션 번호 */
    private var sessionIdx = 0
    /** 종료 매크로를 실행 중인가 */
    private var endPhase = false
    /** 종료 매크로 실행 동안 보관해 둔 원래(본) 매크로 설정 */
    private var savedConfig: Config? = null
    /** 예약 세션 실행 중 보관하는 원래(본) 매크로. 세션마다 config를 해당 매크로로 바꾸므로 끝/정지 때 되돌린다. */
    private var baseConfig: Config? = null
    /** 실행 시작 시점에 고정한 예약 세션 목록 (세션마다 config가 바뀌어도 일정은 그대로 참조) */
    private var scheduleSessions: List<RunSession> = emptyList()
    /** 각 예약 세션의 절대 실행 시각(uptime). ▶을 누른 시점 + startSec */
    private var sessionFireAt: LongArray = LongArray(0)
    /** 실행 세대 번호. beginRun마다 증가시켜, 선점 시 옛 실행 루프를 무시한다. */
    private var runEpoch = 0
    /** dispatchBatch 호출마다 증가. 늦게 도착한 콜백/워치독이 체인을 둘로 만들지 않게 막는다 */
    private var batchSeq = 0
    /** dispatchGesture 가 연속으로 실패하기 시작한 시각 (0 = 정상). 접근성 연결이 끊기면 계속 false 가 나온다 */
    private var dispatchFailSince = 0L
    /** 이번 실행에서 워치독이 콜백 유실을 복구한 횟수 */
    private var watchdogFires = 0
    /** 대기 중인 워치독 (묶음마다 새로 걸되 이전 것은 지워서 1ms 연타 30분 동안 예약이 쌓이지 않게 한다) */
    private var watchdogRunnable: Runnable? = null
    private var lastWatchdogAt = 0L
    // 실행 기록용 카운터 (설정 화면 '실행 기록'에 30초마다 요약이 남는다)
    private var sentCount = 0L
    private var doneCount = 0L
    private var cancelCount = 0L
    private var consecCancel = 0
    private var lastDoneAt = 0L
    private var lastStopReason = "버튼/기타"
    private var hbCount = 0
    private var lastHbCancel = 0L
    private fun runLog(msg: String) = Store.appendRunLog(this, msg)
    // 메인 스레드가 굳었는지 별도 스레드에서 감시한다. 굳으면 어디서 막혔는지(스택)를 실행 기록에 남긴다.
    @Volatile private var pingAck = 0L
    @Volatile private var pingGen = 0
    @Volatile private var lastGcAt = 0L
    private fun startPingThread() {
        val gen = ++pingGen
        Thread {
            var stalled = false
            var stalledRounds = 0
            try {
                while (running && gen == pingGen) {
                    pingAck = 0L
                    handler.post { pingAck = SystemClock.uptimeMillis() }
                    Thread.sleep(5000)
                    if (!running || gen != pingGen) break
                    // 오래 연타하면 힙이 차올라 OOM 으로 죽는다: 높아지면 별도 스레드에서 정리하고 효과를 기록한다
                    val rt = Runtime.getRuntime()
                    val used = rt.totalMemory() - rt.freeMemory()
                    val nowG = SystemClock.uptimeMillis()
                    if (used > rt.maxMemory() * 6 / 10 && nowG - lastGcAt > 30_000L) {
                        lastGcAt = nowG
                        try { rt.gc(); System.runFinalization(); rt.gc() } catch (_: Throwable) {}
                        val after = rt.totalMemory() - rt.freeMemory()
                        runLog("🧹 메모리 정리: ${used / 1048576}MB → ${after / 1048576}MB (한도 ${rt.maxMemory() / 1048576}MB) ${memDetail()}")
                    }
                    if (pingAck == 0L) {
                        stalledRounds++
                        if (stalledRounds == 1 || stalledRounds % 6 == 0) {
                            val st = Looper.getMainLooper().thread.stackTrace.take(14)
                                .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                            runLog("🚨 메인 스레드 ${stalledRounds * 5}초째 응답 없음: $st")
                        }
                        stalled = true
                    } else if (stalled) {
                        runLog("메인 스레드 복귀 (${stalledRounds * 5}초 정지)")
                        stalled = false; stalledRounds = 0
                    }
                }
            } catch (_: Throwable) {}
        }.apply { isDaemon = true; name = "uvm-ping" }.start()
    }
    // 안드로이드 7(N)의 AccessibilityService 는 끝난 제스처의 콜백 정보(mGestureStatusCallbackInfos)를 지우지 않아
    // 연타할수록 제스처·콜백이 계속 쌓여 메모리가 한도까지 차오른다. 끝난 것은 직접 지운다.
    private val gcbField by lazy { runCatching { AccessibilityService::class.java.getDeclaredField("mGestureStatusCallbackInfos").apply { isAccessible = true } }.getOrNull() }
    private val gseqField by lazy { runCatching { AccessibilityService::class.java.getDeclaredField("mGestureStatusCallbackSequence").apply { isAccessible = true } }.getOrNull() }
    private val glockField by lazy { runCatching { AccessibilityService::class.java.getDeclaredField("mLock").apply { isAccessible = true } }.getOrNull() }
    private var purgedTotal = 0L
    private fun currentGestureSeq(): Int = try { gseqField?.getInt(this) ?: -1 } catch (_: Throwable) { -1 }
    private fun purgeGestureCallbacks(upToSeq: Int) {
        if (upToSeq < 0 || Build.VERSION.SDK_INT > 27) return
        try {
            val m = gcbField?.get(this) as? android.util.SparseArray<*> ?: return
            val lock = glockField?.get(this) ?: return
            synchronized(lock) {
                var i = 0
                while (i < m.size()) {
                    if (m.keyAt(i) <= upToSeq) { m.removeAt(i); purgedTotal++ } else i++
                }
            }
        } catch (_: Throwable) {}
    }

    /** 메모리가 왜 느는지 보려는 상세 수치: 자바 힙 / 네이티브 / GC 횟수·시간 / 스레드 수 / 시스템이 붙잡은 제스처 콜백 수 / 화면 객체 수 */
    private fun memDetail(): String {
        val sb = StringBuilder()
        try { sb.append("네이티브=${android.os.Debug.getNativeHeapAllocatedSize() / 1048576}MB ") } catch (_: Throwable) {}
        try {
            val gcCount = android.os.Debug.getRuntimeStat("art.gc.gc-count")
            val gcMs = android.os.Debug.getRuntimeStat("art.gc.gc-time")
            val blocking = android.os.Debug.getRuntimeStat("art.gc.blocking-gc-count")
            sb.append("GC=${gcCount}회/${gcMs}ms(블로킹${blocking}) ")
        } catch (_: Throwable) {}
        try { sb.append("스레드=${Thread.getAllStackTraces().size} ") } catch (_: Throwable) {}
        try {
            val f = AccessibilityService::class.java.getDeclaredField("mGestureStatusCallbackInfos")
            f.isAccessible = true
            val m = f.get(this) as? android.util.SparseArray<*>
            sb.append("시스템대기콜백=${m?.size() ?: 0}(정리 ${purgedTotal}) ")
        } catch (_: Throwable) { sb.append("시스템대기콜백=? ") }
        sb.append("마커=${markers.size} 감지층=${catchers.size} 진단줄=${diagLines.size} 예약포인트=${config.points.size}")
        return sb.toString()
    }
    private val heartbeat = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            val min = (now - runStartedAt) / 60_000
            val ago: Long = if (lastDoneAt == 0L) -1L else (now - lastDoneAt) / 1000
            Store.setLastAlive(this@ClickService)
            hbCount++
            // 로그가 하트비트로 가득 차 중요한 연결/끊김 기록이 밀려나지 않게: 처음 10분은 30초마다, 이후는 2.5분마다(이상 징후가 있으면 매번)
            val quiet = hbCount > 20 && hbCount % 5 != 0 && ago in 0L..3L && cancelCount == lastHbCancel
            lastHbCancel = cancelCount
            if (quiet) { handler.postDelayed(this, HEARTBEAT_MS); return }
            val rt = Runtime.getRuntime()
            val memMb = (rt.totalMemory() - rt.freeMemory()) / 1048576
            runLog("⏱ ${min}분 메모리=${memMb}/${rt.maxMemory() / 1048576}MB 보냄=$sentCount 완료=$doneCount 취소=$cancelCount 마지막완료=${ago}초전 워치독=$watchdogFires")
            runLog("   └ ${memDetail()}")
            updateInfo()
            handler.postDelayed(this, HEARTBEAT_MS)
        }
    }
    /** 기본 순서에 들어가는 포인트 번호들 (예약 포인트 제외). index는 이 목록의 위치 */
    private var mainIdx: List<Int> = emptyList()
    private var index = 0
    // 예약 포인트 상태: 다음 실행 시각 / 반복이 끝나는 시각 (uptime, 해당 없으면 MAX)
    private var timerNext = LongArray(0)
    private var timerEnd = LongArray(0)
    /** 지금 실행 중인 예약 포인트 (-1 = 기본 순서 실행 중) */
    private var activeTimed = -1
    /** 긴 대기 중에 예약 포인트가 끼어들었을 때, 기본 순서를 다시 이어갈 시각 (uptime) */
    private var mainResumeAt = 0L
    /** 지금 예약 포인트를 몇 번 터치했는지 */
    private var timedRepeat = 0
    private var wakeLock: PowerManager.WakeLock? = null
    /** 현재 포인트를 이번 바퀴에서 몇 번 터치했는지 */
    private var tapRepeat = 0
    /** 시간 기반 반복 포인트가 시작된 실제 시각(uptime). 0 = 아직 시작 안 함 */
    private var pointStartAt = 0L
    /** 이번 바퀴에 실행할 포인트 목록: (포인트번호, 실제 터치할지). 그룹·확률이 반영되어 있다. */
    private var cycleSteps: List<Pair<Int, Boolean>> = emptyList()
    /** cycleSteps 와 같은 길이. 각 단계가 속한 그룹 번호(0=그룹 아님, 1↑=각 묶음 고유번호).
     *  번호가 바뀌는 지점에서 제스처 묶음을 끊어, 한 그룹이 끝난 뒤 다음 그룹이 시작되게 한다. */
    private var cycleGroups: List<Int> = emptyList()
    /** 종결 포인트 번호들 */
    private var endingIdx: List<Int> = emptyList()
    /** 지금 종결 패스(전체 반복 뒤 종결 포인트 실행)를 하는 중인가 */
    private var endingPass = false
    private var cycle = 0
    /** 강조 표시 중인 마커 번호 (바뀐 것만 다시 칠하기 위해) */
    private var prevHighlight = -1
    /** 입력(정지 버튼 등)이 반드시 들어갈 틈을 만들기 위한 주기적 쉼 기준 시각 */
    private var lastBreatheAt = 0L
    /** 실행 시작 시각 (볼륨 변경 감지의 초기 오작동 방지용) */
    private var runStartedAt = 0L

    private val markerPx by lazy { dp(MARKER_DP) }

    // ------------------------------------------------------------ lifecycle
    /** 어디서 죽든(비동기 포함) 스택트레이스를 저장해 설정 화면에서 읽을 수 있게 한다. 한 번만 설치. */
    private fun installCrashRecorder() {
        if (crashRecorderInstalled) return
        crashRecorderInstalled = true
        val appCtx = applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                Store.appendRunLog(appCtx, "💥 앱 비정상 종료: ${e.javaClass.simpleName}: ${e.message}", now = true)
                Store.recordCrash(appCtx, "비정상 종료\n안드로이드 ${Build.VERSION.SDK_INT} · ${Build.MANUFACTURER} ${Build.MODEL}\n\n$sw", now = true)
            } catch (_: Throwable) {}
            prev?.uncaughtException(thread, e)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        installCrashRecorder()
        try {
            val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Throwable) { "?" }
            if (Store.wasRunning(this)) {
                val la = Store.lastAlive(this)
                val laTxt = if (la > 0) java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(la)) else "알 수 없음"
                Store.appendRunLog(this, "⚠ 이전 실행이 정상 정지 없이 끊김(앱 강제종료·메모리 부족·재부팅·시스템 정리 의심). 마지막 생존 신호: $laTxt")
                Store.markRunning(this, false)
            }
            Store.appendRunLog(this, "🔌 접근성 서비스 연결됨 (앱 v$ver, 안드로이드 ${Build.VERSION.RELEASE}/SDK ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL}, pid ${android.os.Process.myPid()})")
        } catch (_: Throwable) {}
        // 접근성 켤 때 어디서든 예외가 나면 서비스가 죽어 접근성이 자동으로 꺼진다.
        // 오류를 기록해 설정 화면에서 읽을 수 있게 하고, 서비스는 살려 둔다(진단용).
        try {
            instance = this
            wm = getSystemService(WINDOW_SERVICE) as WindowManager
            getSystemService(NotificationManager::class.java)?.cancel(7001) // 업데이트 후 '접근성 켜기' 안내 제거
            config = Store.load(this)
            // registerReceiver(수신기, 필터, 플래그) 3-인자 형태는 API 26부터라 안드로이드 7에서 쓰면
            // NoSuchMethodError로 접근성 켜는 순간 앱이 죽는다. 33 미만에선 2-인자 형태를 쓴다.
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(stopReceiver, IntentFilter(ACTION_STOP), Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(stopReceiver, IntentFilter(ACTION_STOP))
            }
            // 볼륨 값이 바뀌면(원격 앱의 소프트웨어 볼륨 포함) 정지 — 하드웨어 볼륨 키가 안 잡힐 때 대비
            registerReceiver(volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"))
            showPanel()
            refreshLicense() // 승인 목록을 조용히 갱신 (승인/차단 반영)
        } catch (e: Throwable) {
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                Store.recordCrash(this, "접근성 시작(onServiceConnected) 오류\n안드로이드 ${Build.VERSION.SDK_INT} · ${Build.MANUFACTURER} ${Build.MODEL}\n\n$sw")
                Toast.makeText(this, "시작 오류: ${e.javaClass.simpleName}: ${e.message} (설정 화면에 기록됨)", Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {}
        }
    }

    /** 승인 목록을 백그라운드로 확인해 캐시를 갱신한다. */
    private fun refreshLicense(onDone: ((Boolean?) -> Unit)? = null) {
        Thread {
            val result = License.refresh(this)
            uiHandler.post { onDone?.invoke(result) }
        }.start()
    }

    /** 승인되지 않은 기기임을 알리고, 기기 ID를 복사/재확인할 수 있게 한다. */
    private fun showLicenseBlock() {
        val theme = dialogTheme
        val id = License.deviceId(this)
        val idView = EditText(theme).apply {
            setText(id)
            setSelectAllOnFocus(true)
            keyListener = null // 읽기 전용이지만 선택·복사는 가능
        }
        val box = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(theme).apply {
                text = "이 기기는 아직 승인되지 않았습니다.\n아래 '기기 ID'를 관리자에게 보내 승인받은 뒤 '다시 확인'을 누르세요."
            })
            addView(idView)
        }
        overlayDialog(
            AlertDialog.Builder(theme)
                .setTitle("승인 필요")
                .setView(box)
                .setPositiveButton("ID 복사") { _, _ ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("deviceId", id))
                    Toast.makeText(this, "기기 ID를 복사했습니다", Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton("다시 확인") { _, _ ->
                    Toast.makeText(this, "확인 중…", Toast.LENGTH_SHORT).show()
                    refreshLicense {
                        Toast.makeText(
                            this,
                            if (License.isApproved(this)) "승인됨! ▶를 다시 누르세요" else "아직 승인되지 않았습니다",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                .setNegativeButton("닫기", null)
        ).show()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        val wasRunning = running
        lastStopReason = "시스템이 접근성 서비스를 중단(onInterrupt)"
        Store.appendRunLog(this, "🔌 시스템이 접근성 서비스를 일시 중단(onInterrupt, 실행 중=$wasRunning)")
        stop()
        if (wasRunning) Toast.makeText(this, "시스템이 접근성 서비스를 중단시켜 정지했습니다", Toast.LENGTH_LONG).show()
    }

    // 볼륨 키로 언제든 정지 (연타가 빨라 화면 터치가 안 먹힐 때도 동작). 이벤트는 소비하지 않아 볼륨도 평소대로 조절된다.
    override fun onKeyEvent(event: android.view.KeyEvent?): Boolean {
        if (running && event?.action == android.view.KeyEvent.ACTION_DOWN &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            lastStopReason = "볼륨 키"
            stop()
            Toast.makeText(this, "볼륨 키로 정지했습니다", Toast.LENGTH_SHORT).show()
        }
        return false
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Store.appendRunLog(this, "🔌 접근성 서비스 연결 해제됨(onUnbind) — 접근성이 꺼졌거나 시스템이 끊음")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Store.appendRunLog(this, "🔌 접근성 서비스 종료(onDestroy)")
        try { unregisterReceiver(stopReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(volumeReceiver) } catch (_: Exception) {}
        hideRunNotification()
        try { if (::wm.isInitialized) hidePanel() } catch (_: Exception) {}
        instance = null
        super.onDestroy()
    }

    // --------------------------------------------------------------- public
    val isPanelShown get() = panel != null

    fun showPanel() {
        if (panel != null) return
        buildPanel()
        rebuildMarkers()
    }

    fun hidePanel() {
        stop()
        removeMarkers()
        scheduleView?.let { v -> try { wm.removeView(v) } catch (_: Exception) {} }
        scheduleView = null
        scheduleParams = null
        hideMemView()
        panel?.let { wm.removeView(it) }
        panel = null
    }

    /** SettingsActivity에서 설정이 바뀌었을 때 호출. */
    fun reload() {
        stop()
        config = Store.load(this)
        deletedStack.clear() // 설정을 새로 읽으면 포인트 객체가 바뀌어 예전 되돌리기가 맞지 않는다
        removeDiag() // 설정 저장/새로고침 때 진단 상자를 없앤다 (다음 실행에서 진단 켜져 있으면 다시 뜸)
        if (panel != null) rebuildMarkers()
    }

    /** 화면 밖으로 나간 포인트를 화면 안으로 끌어온다. 옮긴 개수 반환. */
    fun rescueOffscreenPoints(): Int {
        if (running) return -1
        val moved = Store.clampToScreen(this, config)
        if (moved > 0) {
            saveConfig()
            if (panel != null) rebuildMarkers()
        }
        return moved
    }

    /** 현재 설정을 저장하고, 설정창이 떠 있으면 새 값으로 다시 그린다 (옛 입력값으로 되덮지 않게). */
    private fun saveConfig() {
        Store.save(this, config)
        SettingsActivity.instance?.refreshIfClean()
    }

    /** 실행 중 패널 크기·위치가 바뀌면 감지층의 패널 구멍도 다시 맞춘다. 안 그러면 패널 버튼을 눌러도 '화면 터치'로 정지된다. */
    private fun refreshTouchCatchers() {
        if (panel == null) return
        expandedView.post { if (running && catchers.isNotEmpty()) addTouchCatchers() }
    }

    // 화면을 돌리면 패널이 화면 밖에 남아 안 보일 수 있다: 방향마다 위치를 따로 기억하고 화면 안으로 맞춘다
    private var lastOrientation = 0
    private val panelPos = HashMap<Int, Pair<Int, Int>>()
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val o = newConfig.orientation
        if (o == lastOrientation) return
        val prev = lastOrientation
        lastOrientation = o
        val v = panel ?: return
        if (prev != 0) panelPos[prev] = panelParams.x to panelParams.y
        val (px, py) = panelPos[o] ?: (panelParams.x to panelParams.y)
        val dm = resources.displayMetrics
        panelParams.x = px.coerceIn(0, (dm.widthPixels - v.width).coerceAtLeast(0))
        panelParams.y = py.coerceIn(0, (dm.heightPixels - v.height).coerceAtLeast(0))
        try { wm.updateViewLayout(v, panelParams) } catch (_: Exception) {}
        positionScheduleView()
        positionMemView()
        refreshTouchCatchers()
    }

    // ------------------------------------------------------------- overlays
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun overlayParams(x: Int, y: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.x = x
        this.y = y
    }

    /** touchView를 끌면 window(오버레이 창)가 이동, 짧게 누르면 onTap. */
    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(
        touchView: View,
        window: View,
        params: WindowManager.LayoutParams,
        onTap: () -> Unit = {},
        onDragEnd: () -> Unit = {},
        onMove: () -> Unit = {},
    ) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        touchView.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        wm.updateViewLayout(window, params)
                        onMove()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) onDragEnd() else onTap()
            }
            true
        }
    }

    /** 아이콘 아래에 작은 글씨로 기능 이름을 붙인 패널 버튼. */
    private fun panelButton(icon: String, label: String, onClick: () -> Unit) = TextView(this).apply {
        text = buttonText(icon, label)
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setLineSpacing(0f, 0.9f)
        layoutParams = LinearLayout.LayoutParams(dp(46), dp(44))
        setOnClickListener { onClick() }
    }

    private fun buttonText(icon: String, label: String) = SpannableString("$icon\n$label").apply {
        setSpan(RelativeSizeSpan(0.5f), icon.length + 1, length, 0)
    }

    private fun buildPanel() {
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#DD222222"))
            cornerRadius = dp(12).toFloat()
        }
        expandedView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = bg
            setPadding(dp(1), dp(2), dp(1), dp(2))
        }

        val handle = TextView(this).apply {
            text = "⠿"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }
        handleView = handle
        playBtn = panelButton("▶", "시작") { toggle() }
        // 연타 중 정지 버튼이 더 잘 먹히도록, 실행 중에는 누르는 순간(ACTION_DOWN) 바로 멈춘다
        playBtn.setOnTouchListener { _, e ->
            if (running && e.actionMasked == MotionEvent.ACTION_DOWN) {
                stop()
                true
            } else {
                false
            }
        }
        infoText = TextView(this).apply {
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }
        // 예약 세션 목록 표시 — 패널과 별개의 오버레이 창으로 띄워 패널 크기에 영향 주지 않는다.
        val schedView = TextView(this).apply {
            textSize = 10f
            gravity = Gravity.START
            setTextColor(Color.parseColor("#FFD54F"))
            setLineSpacing(0f, 1f)
            maxWidth = dp(190)
            setPadding(dp(8), dp(6), dp(8), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6222222"))
                cornerRadius = dp(10).toFloat()
            }
            visibility = View.GONE
        }
        scheduleView = schedView
        orientBtn = panelButton("⇄", "가로") { togglePanelOrientation() }

        foldBtn = panelButton("▲", "접기") { setMinimized(!minimized) }
        // 접었을 때 숨길 버튼들 (핸들과 접기/펼치기 버튼은 항상 보임)
        foldable = listOf(
            playBtn,
            panelButton("＋", "추가") { addPoint() },
            panelButton("－", "삭제") { removeLastPoint() }.apply {
                setOnLongClickListener { undoDelete(); true }
            },
            panelButton("👁", "숨기기") { toggleMarkersHidden() }.also { btn ->
                eyeBtn = btn
                // 숨긴 채 패널을 닫았다 다시 열어도 버튼 글자가 실제 상태와 맞게 한다
                if (markersHidden) btn.text = buttonText("🙈", "보이기")
                // 실행 중에도 쓸 수 있게: 실행 중에는 누르는 순간 바로 토글하고 이벤트를 소비해
                // '화면 터치 정지'로 새지 않게 한다 (정지 버튼과 같은 방식).
                btn.setOnTouchListener { _, e ->
                    if (running && e.actionMasked == MotionEvent.ACTION_DOWN) {
                        toggleMarkersHidden()
                        true
                    } else {
                        false
                    }
                }
            },
            panelButton("🔁", "반복") { showRepeatDialog() },
            panelButton("⏰", "예약") { showScheduleDialog() },
            panelButton("💾", "매크로") { showMacroDialog() }.also { macroBtn = it },
            panelButton("⚙", "설정") { openSettings() },
            orientBtn,
            panelButton("✕", "닫기") { hidePanel() },
            infoText,
        )

        expandedView.addView(handle)
        foldable.dropLast(1).forEach { expandedView.addView(it) }
        expandedView.addView(foldBtn)
        expandedView.addView(infoText)

        panelParams = overlayParams(0, resources.displayMetrics.heightPixels / 4)
        // 패널을 끌면 예약 목록 오버레이도 같이 따라오게 한다
        lastOrientation = resources.configuration.orientation
        makeDraggable(handle, expandedView, panelParams, onDragEnd = { refreshTouchCatchers() }, onMove = { positionScheduleView(); positionMemView() })
        applyPanelOrientation()
        wm.addView(expandedView, panelParams)
        panel = expandedView
        // 예약 목록은 패널과 독립된 창(터치 통과)으로 띄운다 → 패널 크기가 변하지 않는다
        val schedP = overlayParams(0, 0).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        scheduleParams = schedP
        wm.addView(schedView, schedP)
        setMinimized(false)
        updateInfo()
        // 패널이 실제로 배치된 뒤 예약 목록 위치를 한 번 더 맞춘다
        expandedView.post { positionScheduleView() }
        showMemView()
    }

    private fun togglePanelOrientation() {
        config.panelHorizontal = !config.panelHorizontal
        // 예약 세션 실행 중에는 config 가 세션 매크로로 바뀌어 있다. 그대로 저장하면 본 매크로와 예약이 지워진다.
        val own = savedConfig ?: baseConfig ?: config
        own.panelHorizontal = config.panelHorizontal
        Store.save(this, own)
        applyPanelOrientation()
        // 방향을 바꾼 뒤 패널이 화면 밖으로 나가지 않도록 위치를 보정
        expandedView.post {
            val dm = resources.displayMetrics
            panelParams.x = panelParams.x.coerceIn(0, (dm.widthPixels - expandedView.width).coerceAtLeast(0))
            panelParams.y = panelParams.y.coerceIn(0, (dm.heightPixels - expandedView.height).coerceAtLeast(0))
            if (panel != null) wm.updateViewLayout(expandedView, panelParams)
            positionScheduleView()
            refreshTouchCatchers()
        }
    }

    /** 패널을 세로(기본) 또는 가로로 배치한다. 가로일 때는 휴대폰 폭에 맞도록 버튼을 조금 좁힌다. */
    private fun applyPanelOrientation() {
        val horizontal = config.panelHorizontal
        val btnW = dp(if (horizontal) 38 else 46)
        val btnH = dp(44)
        expandedView.orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        expandedView.gravity = if (horizontal) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
        if (horizontal) {
            expandedView.setPadding(dp(2), dp(1), dp(2), dp(1))
        } else {
            expandedView.setPadding(dp(1), dp(2), dp(1), dp(2))
        }
        for (i in 0 until expandedView.childCount) {
            val child = expandedView.getChildAt(i)
            child.layoutParams = when (child) {
                handleView -> if (horizontal) LinearLayout.LayoutParams(dp(20), btnH)
                else LinearLayout.LayoutParams(btnW, dp(22))
                infoText -> if (horizontal) LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, btnH)
                else LinearLayout.LayoutParams(btnW, LinearLayout.LayoutParams.WRAP_CONTENT)
                else -> LinearLayout.LayoutParams(btnW, btnH)
            }
        }
        infoText.minWidth = if (horizontal) dp(36) else 0
        orientBtn.text = if (horizontal) buttonText("⇅", "세로") else buttonText("⇄", "가로")
    }

    /** 패널을 접거나 펼친다. 같은 버튼을 다시 누르면 반대로 동작. 마커 표시는 접기와 무관하게 눈 버튼 상태를 따른다. */
    private fun setMinimized(value: Boolean) {
        minimized = value
        foldable.forEach { it.visibility = if (value) View.GONE else View.VISIBLE }
        // 접어도 시작/정지, 숨기기/보이기, 매크로 버튼은 그대로 보이게 둔다 (접은 채로도 시작·정지·숨기기 가능).
        if (value) {
            playBtn.visibility = View.VISIBLE
            eyeBtn?.visibility = View.VISIBLE
            macroBtn?.visibility = View.VISIBLE // 접어도 매크로 선택(불러오기)은 바로 할 수 있게
        }
        foldBtn.text = if (value) buttonText("▼", "펼치기") else buttonText("▲", "접기")
        applyMarkerVisibility()
        refreshTouchCatchers()
    }

    /** 눈 버튼: 마커(매크로 포인트)를 보이기/숨기기 토글. 실행 중에도 쓸 수 있다. */
    private fun toggleMarkersHidden() {
        markersHidden = !markersHidden
        eyeBtn?.text = if (markersHidden) buttonText("🙈", "보이기") else buttonText("👁", "숨기기")
        applyMarkerVisibility()
    }

    private fun applyMarkerVisibility() {
        // 마커 표시는 접기와 무관하게 눈 버튼(보이기/숨기기) 상태만 따른다.
        // (접어도 접기 전과 같은 상태가 유지된다.)
        val visible = !markersHidden
        markers.forEach { it.view.visibility = if (visible) View.VISIBLE else View.GONE }
        // 미리보기는 정지 상태에서 패널이 펼쳐져 있고, 숨기지 않았을 때만 보인다
        val pv = !running && !minimized && !markersHidden
        previewMarkers.forEach { it.visibility = if (pv) View.VISIBLE else View.GONE }
        updateScheduleView()
    }

    /** 눈 버튼이 '보이기'일 때, 걸어둔 예약 세션 목록(매크로·횟수/무한·시각)을 별도 오버레이로 보여준다. */
    private fun updateScheduleView() {
        val v = scheduleView ?: return
        // 실행 중에는 config가 세션 매크로로 바뀌어 config.sessions가 비므로, 시작 때 고정한 목록을 쓴다.
        val sessions = if (running && scheduleSessions.isNotEmpty()) scheduleSessions else config.sessions
        if (markersHidden || sessions.isEmpty()) {
            v.visibility = View.GONE
            return
        }
        val sb = StringBuilder("⏰ 예약 세션")
        val now = SystemClock.uptimeMillis()
        sessions.forEachIndexed { i, s ->
            val name = s.macro.ifEmpty { "현재" }
            val cnt = if (s.repeats == 0) "무한" else "${s.repeats}회"
            // 실행 중에는 '몇 초 뒤'(남은 시간)를, 정지 중에는 설정한 시각(▶ 기준)을 보여준다.
            val timeStr = if (running && i < sessionFireAt.size) {
                val rem = sessionFireAt[i] - now
                when {
                    i == sessionIdx && startAt == 0L -> "실행 중"
                    rem > 0 -> "${formatSec(((rem + 999) / 1000).toInt())} 뒤"
                    else -> "완료"
                }
            } else {
                val h = s.startSec / 3600
                val m = s.startSec / 60 % 60
                val sec = s.startSec % 60
                "${h}:${"%02d".format(m)}:${"%02d".format(sec)}"
            }
            sb.append("\n${i + 1}. [$timeStr] $name $cnt")
        }
        v.text = sb.toString()
        v.visibility = View.VISIBLE
        positionScheduleView()
    }

    /** 예약 목록 오버레이를 패널 옆(오른쪽, 넘치면 왼쪽)에 붙여 둔다. 패널 레이아웃에는 영향 없음. */
    private fun positionScheduleView() {
        val v = scheduleView ?: return
        val p = scheduleParams ?: return
        if (v.visibility != View.VISIBLE || panel == null) return
        val dm = resources.displayMetrics
        v.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST),
        )
        val sw = v.measuredWidth
        val sh = v.measuredHeight
        val pw = panel?.width?.takeIf { it > 0 } ?: dp(60)
        val gap = dp(6)
        var x = panelParams.x + pw + gap
        if (x + sw > dm.widthPixels) x = panelParams.x - sw - gap // 오른쪽이 넘치면 왼쪽
        val nx = x.coerceIn(0, (dm.widthPixels - sw).coerceAtLeast(0))
        val ny = panelParams.y.coerceIn(0, (dm.heightPixels - sh).coerceAtLeast(0))
        if (nx == p.x && ny == p.y) return // 위치가 그대로면 매초 창을 다시 배치하지 않는다
        p.x = nx
        p.y = ny
        wm.updateViewLayout(v, p)
    }

    /** 마커 색: 실행 중인 것은 초록, 예약 포인트는 파랑, 나머지는 빨강 */
    private fun markerBackground(active: Boolean, scheduled: Boolean = false, ending: Boolean = false) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(
            when {
                active -> Color.parseColor("#AA00C853")
                ending || endPhase -> Color.parseColor("#CC000000") // 종결 동작/종료 매크로는 검정
                scheduled -> Color.parseColor("#882962FF")
                else -> Color.parseColor("#88E53935")
            }
        )
        setStroke(dp(2), Color.WHITE)
    }

    private fun isScheduled(i: Int) = config.points.getOrNull(i)?.scheduled == true

    /** 초를 h:mm:ss 또는 m:ss로 */
    private fun formatSec(sec: Int): String =
        if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60)
        else "%d:%02d".format(sec / 60, sec % 60)

    /** 마커 글자: 큰 번호 + 작은 대기시간(ms), 여러 번 터치하면 "×횟수". */
    /** 마커에 표시할 번호 문자열. 그룹이면 머리 번호 기준 H-1, H-2 … 로 묶는다. */
    private fun markerLabels(): List<String> {
        val labels = MutableList(config.points.size) { (it + 1).toString() }
        var i = 0
        while (i < config.points.size) {
            val size = config.points[i].groupSize.coerceAtLeast(1)
            if (size > 1) {
                val head = i + 1
                val end = minOf(i + size, config.points.size)
                for (k in i until end) labels[k] = "$head-${k - i + 1}"
                i = end
            } else {
                i++
            }
        }
        var ec = 0
        config.points.forEachIndexed { i, p -> if (p.ending) { ec++; labels[i] = "종$ec" } }
        return labels
    }

    private fun markerText(label: String, point: ClickPoint): SpannableString {
        val n = label.length + 1
        if (point.groupSize > 1 || point.groupRepeat > 1) {
            val g = if (point.groupSize > 1) "⊏${point.groupSize}" else "↻"
            val rep = if (point.groupRepeat > 1) "×${point.groupRepeat}" else ""
            val ch = if (point.chance < 100) " ${point.chance}%" else ""
            return SpannableString("$label\n$g$rep$ch").apply {
                setSpan(RelativeSizeSpan(0.5f), n, length, 0)
            }
        }
        if (point.scheduled) {
            val repeat = if (point.intervalSec > 0) "↻" else ""
            return SpannableString("$label\n⏰${formatSec(point.startSec)}$repeat").apply {
                setSpan(RelativeSizeSpan(0.55f), n, length, 0)
            }
        }
        val base = if (point.action == Action.TAP) "${point.delayMs}" else "${point.action.arrow}${point.delayMs}"
        val withTaps = when {
            point.repeatSec > 0 -> "$base⏱${point.repeatSec}s"
            point.taps > 1 -> "$base×${point.taps}"
            else -> base
        }
        val detail = if (point.chance < 100) "$withTaps\n${point.chance}%" else withTaps
        return SpannableString("$label\n$detail").apply {
            setSpan(RelativeSizeSpan(0.55f), n, length, 0)
        }
    }

    private fun createMarker(index: Int, label: String, point: ClickPoint): Marker {
        val view = TextView(this).apply {
            text = markerText(label, point)
            textSize = 11f
            setLineSpacing(0f, 0.85f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = markerBackground(false, point.scheduled, point.ending)
            layoutParams = android.view.ViewGroup.LayoutParams(markerPx, markerPx)
        }
        val params = overlayParams(point.x - markerPx / 2, point.y - markerPx / 2).apply {
            width = markerPx
            height = markerPx
        }
        val marker = Marker(view, params)
        makeDraggable(
            view, view, params,
            onTap = { if (resequencing) tapResequence(index) else editPoint(index) },
            onDragEnd = { savePositions() },
        )
        wm.addView(view, params)
        return marker
    }

    /** 순서 정하기 모드 켜기/끄기. 켜면 마커를 누른 순서대로 번호가 다시 매겨진다. */
    private fun toggleResequence() {
        if (running) {
            Toast.makeText(this, "실행 중에는 순서를 바꿀 수 없습니다", Toast.LENGTH_SHORT).show()
            return
        }
        if (config.points.size < 2) {
            Toast.makeText(this, "포인트가 2개 이상일 때 사용하세요", Toast.LENGTH_SHORT).show()
            return
        }
        resequencing = !resequencing
        if (resequencing) {
            resequenceOrder.clear()
            seqBtn?.text = buttonText("✔", "순서완료")
            Toast.makeText(this, "원하는 순서대로 마커를 누르세요. 다 누르면 '순서완료'를 누르세요.", Toast.LENGTH_LONG).show()
        } else {
            applyResequence()
            seqBtn?.text = buttonText("🔢", "순서")
        }
    }

    /** 순서 정하기 모드에서 마커를 눌렀을 때: 그 포인트에 다음 순번을 매긴다. */
    private fun tapResequence(index: Int) {
        if (index !in config.points.indices || index in resequenceOrder) return
        resequenceOrder.add(index)
        val n = resequenceOrder.size
        markers.getOrNull(index)?.view?.apply {
            text = n.toString()
            textSize = 22f
            background = markerBackground(true)
        }
        // 모두 다 누르면 자동으로 적용
        if (resequenceOrder.size >= config.points.size) {
            resequencing = false
            applyResequence()
            seqBtn?.text = buttonText("🔢", "순서")
        }
    }

    /** 누른 순서대로 포인트 목록을 재배열한다. 누르지 않은 포인트는 원래 순서대로 뒤에 붙인다. */
    private fun applyResequence() {
        val tapped = resequenceOrder.filter { it in config.points.indices }.distinct()
        if (tapped.isEmpty()) { rebuildMarkers(); return }
        val newList = mutableListOf<ClickPoint>()
        tapped.forEach { newList.add(config.points[it]) }
        config.points.indices.forEach { if (it !in tapped) newList.add(config.points[it]) }
        config.points.clear()
        config.points.addAll(newList)
        resequenceOrder.clear()
        saveConfig()
        rebuildMarkers()
        Toast.makeText(this, "순서를 바꿨습니다", Toast.LENGTH_SHORT).show()
    }

    /** 마커를 탭하면 그 포인트의 대기 시간과 터치 횟수를 바로 입력하는 창을 띄운다. */
    private fun editPoint(index: Int) {
        if (running || index !in config.points.indices) return
        // 정지 직후 남은 자동 터치가 마커에 닿은 경우는 무시
        if (SystemClock.uptimeMillis() - stoppedAt < STOP_GRACE_MS) return
        val point = config.points[index]
        val theme = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        fun numberInput(value: Number) = EditText(theme).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE // 키보드에 '완료'가 떠서 다음다음 누를 필요 없음
            setText(value.toString())
            setSelectAllOnFocus(true)
        }
        fun label(s: String) = TextView(theme).apply {
            text = s
            setPadding(0, dp(8), 0, 0)
        }
        val delayInput = numberInput(point.delayMs)
        val tapsInput = numberInput(point.taps)
        val swipeDistInput = numberInput(point.swipeDp)
        val swipeMsInput = numberInput(point.swipeMs)
        val chanceInput = numberInput(point.chance)
        val randomInput = numberInput(point.randomPercent)
        val repeatSecInput = numberInput(point.repeatSec)
        val tapDurInput = numberInput(point.tapDurationMs)
        val groupSizeInput = numberInput(point.groupSize)
        val groupRepeatInput = numberInput(point.groupRepeat)
        // 시/분/초 입력 한 줄
        fun hmsRow(totalSec: Int): Pair<LinearLayout, () -> Int?> {
            val h = numberInput(totalSec / 3600)
            val m = numberInput(totalSec / 60 % 60)
            val sec = numberInput(totalSec % 60)
            val row = LinearLayout(theme).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                listOf(h to "시", m to "분", sec to "초").forEach { (e, unit) ->
                    addView(e, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(theme).apply { text = "$unit " })
                }
            }
            val read = {
                val hv = h.text.toString().ifBlank { "0" }.toIntOrNull()
                val mv = m.text.toString().ifBlank { "0" }.toIntOrNull()
                val sv = sec.text.toString().ifBlank { "0" }.toIntOrNull()
                if (hv == null || mv == null || sv == null || hv < 0 || mv < 0 || sv < 0) null
                else Store.hmsToSec(hv, mv, sv)
            }
            return row to read
        }
        val (startRow, readStart) = hmsRow(point.startSec)
        val (intervalRow, readInterval) = hmsRow(point.intervalSec)
        val (durationRow, readDuration) = hmsRow(point.durationSec)
        val scheduleBox = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("시작: 실행을 누르고 나서 이만큼 뒤에 처음 실행"))
            addView(startRow)
            addView(label("반복 간격 (0 = 한 번만)"))
            addView(intervalRow)
            addView(label("반복 기간 (0 = 실행이 끝날 때까지)"))
            addView(durationRow)
            visibility = if (point.scheduled) View.VISIBLE else View.GONE
        }
        val endingCheck = CheckBox(theme).apply {
            text = "종결 동작 (기본 순서에서 빠지고, 전체 반복이 끝난 뒤 종결끼리 순서대로 1회 실행 · 검정 원)"
            isChecked = point.ending
        }
        val scheduledCheck = CheckBox(theme).apply {
            text = "예약 실행 (기본 순서에서 빠지고, 정한 시간에 끼어들어 위 설정대로 실행)"
            isChecked = point.scheduled
            setOnCheckedChangeListener { _, on -> scheduleBox.visibility = if (on) View.VISIBLE else View.GONE }
        }
        val swipeBox = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("밀기 거리 (dp, 화면 높이는 보통 700~900)"))
            addView(swipeDistInput)
            addView(label("밀기 시간 (ms, 길수록 천천히·정확히 밀림)"))
            addView(swipeMsInput)
        }
        val actionGroup = RadioGroup(theme)
        Action.entries.forEachIndexed { i, a ->
            actionGroup.addView(RadioButton(theme).apply {
                id = View.generateViewId()
                text = a.label
                tag = a
                isChecked = a == point.action
            })
        }
        fun selectedAction(): Action =
            actionGroup.findViewById<RadioButton>(actionGroup.checkedRadioButtonId)?.tag as? Action ?: Action.TAP
        // 밀기 거리/시간 칸은 밀기일 때만 보인다 (터치·뒤로가기는 숨김)
        fun usesSwipeBox(a: Action) = a != Action.TAP && a != Action.BACK
        swipeBox.visibility = if (usesSwipeBox(point.action)) View.VISIBLE else View.GONE
        actionGroup.setOnCheckedChangeListener { _, _ ->
            swipeBox.visibility = if (usesSwipeBox(selectedAction())) View.VISIBLE else View.GONE
        }
        val normalBox = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("동작 후 대기 시간 (ms, 최소 1)"))
            addView(delayInput)
            addView(label("연속 반복 횟수"))
            addView(tapsInput)
            addView(label("또는 N초 동안 반복 (0 = 위 '횟수'대로. 1 이상이면 그 시간 동안 이 포인트를 계속 실행)"))
            addView(repeatSecInput)
            addView(label("실행 확률 (%, 100 = 항상)"))
            addView(chanceInput)
            addView(label("랜덤 딜레이 ±% (0 = 끔. 누른 뒤 대기시간과 누르는 시간 둘 다 적용. 예: 30이면 100ms가 70~130ms로 매번 달라짐)"))
            addView(randomInput)
            addView(label("누르는 시간 (ms, 0 = 전체 설정값 사용. 이 포인트만 따로 지정)"))
            addView(tapDurInput)
        }
        val groupBox = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("그룹 묶을 포인트 수 (이 포인트부터, 1 = 묶지 않음)"))
            addView(groupSizeInput)
            addView(label("묶음 반복 횟수 (묶음 전체를 몇 번 실행)"))
            addView(groupRepeatInput)
            addView(label("'묶음 반복 횟수'는 그룹 수가 1이어도 적용됩니다 (이 포인트를 그 횟수만큼 반복). 묶음 안 각 포인트는 자기 '실행 확률'로 따로 실행됩니다."))
        }
        val advancedBox = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(groupBox)
            addView(endingCheck)
            addView(scheduledCheck)
            addView(scheduleBox)
        }
        val advancedToggle = TextView(theme).apply {
            text = "고급 설정 (그룹·예약) ▾"
            setPadding(0, dp(12), 0, dp(4))
            setOnClickListener {
                val show = advancedBox.visibility != View.VISIBLE
                advancedBox.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "고급 설정 (그룹·예약) ▴" else "고급 설정 (그룹·예약) ▾"
            }
        }
        // 그룹이나 예약이 이미 설정돼 있으면 고급 설정을 펼친 상태로 연다
        if (point.groupSize > 1 || point.groupRepeat > 1 || point.scheduled || point.ending) {
            advancedBox.visibility = View.VISIBLE
            advancedToggle.text = "고급 설정 (그룹·예약) ▴"
        }
        var curIndex = index
        var dialogRef: AlertDialog? = null
        val orderLabel = TextView(theme).apply {
            text = "순서: ${curIndex + 1}번 / 전체 ${config.points.size}개"
            setPadding(0, dp(4), 0, dp(2))
        }
        fun moveBy(delta: Int) {
            val j = curIndex + delta
            if (j < 0 || j >= config.points.size) return
            config.points.removeAt(curIndex)
            config.points.add(j, point)
            curIndex = j
            saveConfig()
            rebuildMarkers()
            orderLabel.text = "순서: ${curIndex + 1}번 / 전체 ${config.points.size}개"
            dialogRef?.setTitle("${curIndex + 1}번 포인트")
        }
        val orderRow = LinearLayout(theme).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(android.widget.Button(theme).apply { text = "◀ 앞으로"; setOnClickListener { moveBy(-1) } })
            addView(android.widget.Button(theme).apply { text = "뒤로 ▶"; setOnClickListener { moveBy(1) } })
            addView(android.widget.Button(theme).apply {
                text = "삭제"
                setOnClickListener {
                    if (curIndex in config.points.indices) {
                        pushDeleted(Store.removePoint(config.points, curIndex))
                        saveConfig()
                        rebuildMarkers()
                        Toast.makeText(this@ClickService, "삭제됨 (－ 길게 누르면 되돌리기)", Toast.LENGTH_SHORT).show()
                    }
                    dialogRef?.dismiss()
                }
            })
        }
        val box = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(orderLabel)
            addView(orderRow)
            addView(label("동작"))
            addView(actionGroup)
            addView(swipeBox)
            addView(normalBox)
            addView(advancedToggle)
            addView(advancedBox)
        }

        // 입력칸 바깥을 누르면 키보드를 닫아 '저장' 버튼이 보이게 한다
        box.isFocusableInTouchMode = true
        box.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(box.windowToken, 0)
            box.requestFocus()
        }
        val scroll = ScrollView(theme).apply { addView(box) }
        val apply = { delay: Long, taps: Int ->
            point.delayMs = delay
            point.taps = taps
            saveConfig()
            rebuildMarkers() // 그룹을 바꾸면 이웃 번호도 바뀌므로 전체를 다시 그린다
        }
        val dialog = AlertDialog.Builder(theme)
            .setTitle("${index + 1}번 포인트")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val delay = delayInput.text.toString().toLongOrNull()
                val taps = tapsInput.text.toString().toIntOrNull()
                val dist = swipeDistInput.text.toString().toIntOrNull()
                val swipeMs = swipeMsInput.text.toString().toLongOrNull()
                val chance = chanceInput.text.toString().toIntOrNull()
                val startSec = readStart()
                val intervalSec = readInterval()
                val durationSec = readDuration()
                if (startSec == null || intervalSec == null || durationSec == null) {
                    Toast.makeText(this, "예약 시간은 0 이상의 숫자로 입력하세요", Toast.LENGTH_SHORT).show()
                } else if (delay == null || delay < 1 || taps == null || taps < 1 ||
                    dist == null || dist < 10 || swipeMs == null || swipeMs < 50 ||
                    chance == null || chance !in 0..100
                ) {
                    Toast.makeText(
                        this, "대기 1 이상, 횟수 1 이상, 밀기 거리 10 이상, 밀기 시간 50 이상, 확률 0~100으로 입력하세요",
                        Toast.LENGTH_LONG,
                    ).show()
                } else if (groupSizeInput.text.toString().toIntOrNull().let { it == null || it < 1 } ||
                    groupRepeatInput.text.toString().toIntOrNull().let { it == null || it < 1 }
                ) {
                    Toast.makeText(this, "그룹 수와 묶음 반복은 1 이상으로 입력하세요", Toast.LENGTH_SHORT).show()
                } else {
                    point.groupSize = groupSizeInput.text.toString().toInt()
                    point.groupRepeat = groupRepeatInput.text.toString().toInt().coerceAtMost(100_000)
                    point.action = selectedAction()
                    point.swipeDp = dist
                    point.swipeMs = swipeMs
                    point.chance = chance
                    point.randomPercent = (randomInput.text.toString().toIntOrNull() ?: 0).coerceIn(0, 100)
                    point.repeatSec = (repeatSecInput.text.toString().toIntOrNull() ?: 0).coerceAtLeast(0)
                    point.tapDurationMs = (tapDurInput.text.toString().toLongOrNull() ?: 0L).coerceIn(0, 2000)
                    point.ending = endingCheck.isChecked
                    point.scheduled = scheduledCheck.isChecked
                    point.startSec = startSec
                    point.intervalSec = intervalSec
                    point.durationSec = durationSec
                    apply(delay, taps)
                }
            }
            .setNeutralButton("기본값 ${config.defaultDelayMs}ms") { _, _ ->
                apply(config.defaultDelayMs, point.taps)
            }
            .setNegativeButton("취소", null)
            .create()
        dialogRef = dialog
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    private fun removeMarkers() {
        markers.forEach { wm.removeView(it.view) }
        markers.clear()
        removePreviewMarkers()
    }

    private fun removePreviewMarkers() {
        previewMarkers.forEach { wm.removeView(it) }
        previewMarkers.clear()
    }

    /** 설정된 종료 매크로의 포인트들을 검정 미리보기 원으로 보여준다 (정지 상태에서만). */
    private fun addEndMacroPreview() {
        removePreviewMarkers()
        if (endPhase || running) return
        val name = config.endMacro
        if (name.isEmpty() || name !in Store.macroNames(this)) return
        val preview = Store.load(this)
        if (!Store.applyMacro(this, name, preview)) return
        preview.points.forEachIndexed { i, p ->
            val view = TextView(this).apply {
                text = "종${i + 1}"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#99000000"))
                    setStroke(dp(2), Color.parseColor("#AAFFFFFF"))
                }
                alpha = 0.75f
            }
            val params = overlayParams(p.x - markerPx / 2, p.y - markerPx / 2).apply {
                width = markerPx
                height = markerPx
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            wm.addView(view, params)
            previewMarkers.add(view)
        }
    }

    private fun rebuildMarkers() {
        removeMarkers()
        val labels = markerLabels()
        config.points.forEachIndexed { i, p -> markers.add(createMarker(i, labels[i], p)) }
        addEndMacroPreview()
        applyMarkerVisibility()
        // 실행 중(예약 세션 전환·종료 매크로·대기 중 유지 탭 등)에 마커를 새로 만들면
        // 기본값이 '터치 가능'이라 주입된 탭을 마커가 가로챈다. 실행 중이면 터치 통과로 다시 고정한다.
        if (running) setMarkersTouchable(false)
        updateInfo()
    }

    private fun savePositions() {
        markers.forEachIndexed { i, m ->
            config.points[i].x = m.params.x + markerPx / 2
            config.points[i].y = m.params.y + markerPx / 2
        }
        saveConfig()
    }

    private fun setMarkersTouchable(touchable: Boolean) {
        markers.forEach { m ->
            m.params.flags = if (touchable) {
                m.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                m.params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            m.view.alpha = if (touchable) 1f else 0.5f
            wm.updateViewLayout(m.view, m.params)
        }
    }

    private fun updateInfo() {
        if (!::infoText.isInitialized) return
        val newInfo = if (running && startAt > 0) {
            val sec = ((startAt - SystemClock.uptimeMillis()).coerceAtLeast(0) + 999) / 1000
            val head = if (scheduleSessions.isNotEmpty()) "${sessionIdx + 2}번 세션까지" else "시작까지"
            "$head\n${formatSec(sec.toInt())}"
        } else if (running) {
            val total = if (activeRepeat == 0) "∞" else activeRepeat.toString()
            val left = if (runEndAt > 0) {
                val min = ((runEndAt - SystemClock.uptimeMillis()).coerceAtLeast(0) + 59_999) / 60_000
                "\n남은 ${min / 60}:${"%02d".format(min % 60)}"
            } else {
                ""
            }
            "${cycle + 1}/$total$left"
        } else {
            val name = config.currentMacro.let { if (it.length > 6) it.take(5) + "…" else it }
            if (name.isEmpty()) "${config.points.size}개" else "${config.points.size}개\n$name"
        }
        // 1ms 연타처럼 묶음이 초당 수십~수백 번 돌 때, 같은 글자를 계속 다시 그리지 않도록 바뀔 때만 갱신한다
        if (infoText.text.toString() != newInfo) infoText.text = newInfo
    }

    // ---------------------------------------------------------- point edits
    private fun addPoint() {
        if (running) return
        val dm = resources.displayMetrics
        val offset = dp(24) * (config.points.size % 6)
        // 마지막 포인트와 위치만 다르고 나머지(동작·대기·횟수·확률·예약 설정)는 똑같이 만든다.
        // 첫 포인트는 기본값.
        val x = dm.widthPixels / 2 + offset
        val y = dm.heightPixels / 2 + offset
        // 마지막 포인트의 대기·횟수·확률·동작만 이어받고, 예약/종결/그룹은 끈 '보통 포인트'로 만든다.
        // (예약·종결·그룹이 실수로 딸려와 "지정했는데 동작 안 함"이 생기던 문제 방지)
        val last = config.points.lastOrNull()
        Store.trimLastGroup(config.points)
        config.points.add(
            if (last != null) ClickPoint(
                x, y,
                delayMs = last.delayMs, taps = last.taps, action = last.action,
                swipeDp = last.swipeDp, swipeMs = last.swipeMs, chance = last.chance,
                randomPercent = last.randomPercent,
            ) else ClickPoint(x, y, config.defaultDelayMs)
        )
        saveConfig()
        rebuildMarkers()
    }

    private fun removeLastPoint() {
        if (running || config.points.isEmpty()) return
        pushDeleted(Store.removePoint(config.points, config.points.lastIndex))
        saveConfig()
        rebuildMarkers()
        Toast.makeText(this, "삭제됨 (－ 길게 누르면 되돌리기)", Toast.LENGTH_SHORT).show()
    }

    private fun pushDeleted(restore: () -> Unit) {
        deletedStack.addLast(restore)
        while (deletedStack.size > 20) deletedStack.removeFirst()
    }

    /** 방금 삭제한 포인트를 되돌린다. */
    private fun undoDelete() {
        if (running) return
        val last = deletedStack.removeLastOrNull()
        if (last == null) {
            Toast.makeText(this, "되돌릴 삭제가 없습니다", Toast.LENGTH_SHORT).show()
            return
        }
        last()
        saveConfig()
        rebuildMarkers()
        Toast.makeText(this, "되돌렸습니다", Toast.LENGTH_SHORT).show()
    }

    // --------------------------------------------------------------- macros
    private fun overlayDialog(builder: AlertDialog.Builder): AlertDialog =
        builder.create().apply { window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) }

    private val dialogTheme get() = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    /** 전체 반복 횟수를 패널에서 바로 정한다. */
    private fun showRepeatDialog() {
        if (running) return
        val theme = dialogTheme
        val input = EditText(theme).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(config.repeat.toString())
            setSelectAllOnFocus(true)
        }
        // 시간 동안 반복: 시/분/초 입력
        fun timeField(v: Int) = EditText(theme).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(v.toString())
            setSelectAllOnFocus(true)
        }
        val hIn = timeField(config.maxRunSeconds / 3600)
        val mIn = timeField(config.maxRunSeconds / 60 % 60)
        val sIn = timeField(config.maxRunSeconds % 60)
        val timeRow = LinearLayout(theme).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            listOf(hIn to "시", mIn to "분", sIn to "초").forEach { (e, u) ->
                addView(e, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(theme).apply { text = "$u " })
            }
        }
        val box = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(theme).apply { text = "매크로 한 바퀴를 몇 번 반복할지 (0 = 무한)" })
            addView(input)
            addView(TextView(theme).apply {
                text = "또는 이 시간 동안 반복 (0이 아니면 횟수와 상관없이 이 시간이 지나면 정지)"
                setPadding(0, dp(14), 0, dp(2))
            })
            addView(timeRow)
        }
        overlayDialog(
            AlertDialog.Builder(theme)
                .setTitle("전체 반복")
                .setView(box)
                .setPositiveButton("저장") { _, _ ->
                    val rp = input.text.toString().ifBlank { "0" }.toIntOrNull()
                    val h = hIn.text.toString().ifBlank { "0" }.toIntOrNull()
                    val m = mIn.text.toString().ifBlank { "0" }.toIntOrNull()
                    val s = sIn.text.toString().ifBlank { "0" }.toIntOrNull()
                    if (rp == null || rp < 0 || h == null || m == null || s == null || h < 0 || m < 0 || s < 0) {
                        Toast.makeText(this, "0 이상의 숫자로 입력하세요", Toast.LENGTH_SHORT).show()
                    } else {
                        config.repeat = rp
                        config.maxRunSeconds = Store.hmsToSec(h, m, s)
                        saveConfig()
                        val msg = when {
                            config.maxRunSeconds > 0 -> "${h}시 ${m}분 ${s}초 동안 반복"
                            rp == 0 -> "무한 반복"
                            else -> "$rp 회 반복"
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("취소", null)
        ).show()
    }

    /** 패널에서 바로 예약 세션과 유지 탭을 편집한다 (설정 화면 없이). */
    private fun showScheduleDialog() {
        if (running) return
        val theme = dialogTheme
        fun numberInput(value: Int, width: Int) = EditText(theme).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(value.toString())
            layoutParams = LinearLayout.LayoutParams(dp(width), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        fun small(t: String) = TextView(theme).apply { text = t }

        val rowsBox = LinearLayout(theme).apply { orientation = LinearLayout.VERTICAL }
        // 각 세션 행의 입력칸을 들고 있다가 저장할 때 읽는다
        data class Row(val view: View, val h: EditText, val m: EditText, val s: EditText, val rep: EditText, val inf: CheckBox, val macro: () -> String)
        val rows = mutableListOf<Row>()
        fun addRow(startSec: Int, repeats: Int, macroName: String) {
            val h = numberInput(startSec / 3600, 40)
            val m = numberInput(startSec / 60 % 60, 40)
            val s = numberInput(startSec % 60, 40)
            val rep = numberInput(if (repeats == 0) 1 else repeats, 44)
            // 반복을 '무한'으로 (0회). 체크하면 숫자 칸은 쓰지 않는다. 마지막 세션이면 ■ 정지까지 계속 돈다.
            val inf = CheckBox(theme).apply {
                text = "무한"
                isChecked = repeats == 0
            }
            fun syncInf() { rep.isEnabled = !inf.isChecked; rep.alpha = if (inf.isChecked) 0.4f else 1f }
            inf.setOnCheckedChangeListener { _, _ -> syncInf() }
            syncInf()
            var macroSel = macroName
            val macroBtn = android.widget.Button(theme)
            macroBtn.text = "매크로: " + macroSel.ifEmpty { "현재" }
            macroBtn.setOnClickListener {
                val names = Store.macroNames(this@ClickService)
                val items = (listOf("현재 매크로") + names).toTypedArray()
                overlayDialog(
                    AlertDialog.Builder(theme)
                        .setTitle("이 세션에 실행할 매크로")
                        .setItems(items) { _, which ->
                            macroSel = if (which == 0) "" else items[which]
                            macroBtn.text = "매크로: " + macroSel.ifEmpty { "현재" }
                        }
                ).show()
            }
            lateinit var row: LinearLayout
            val del = TextView(theme).apply {
                text = "  ✕"
                setOnClickListener { rowsBox.removeView(row); rows.removeAll { it.view === row } }
            }
            row = LinearLayout(theme).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(10))
                addView(macroBtn)
                addView(LinearLayout(theme).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(h); addView(small("시 ")); addView(m); addView(small("분 ")); addView(s); addView(small("초"))
                })
                addView(LinearLayout(theme).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(rep); addView(small("회 반복 ")); addView(inf); addView(small("   ")); addView(del)
                })
            }
            rows.add(Row(row, h, m, s, rep, inf) { macroSel })
            rowsBox.addView(row)
        }
        config.sessions.forEach { addRow(it.startSec, it.repeats, it.macro) }

        val keepAlive = numberInput(config.keepAliveSec, 56)
        val addBtn = TextView(theme).apply {
            text = "＋ 세션 추가"
            setPadding(0, dp(8), 0, dp(8))
            setOnClickListener { addRow(0, 1, "") }
        }
        val box = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
            addView(small("예약 세션 (여러 매크로를 각각 다른 시간에) — ▶을 누른 시점 기준으로, 각 세션의 '매크로'를 정한 시간에 실행합니다. 다음 세션 시간이 되면 앞 매크로가 실행 중이어도 끊고 그 매크로로 바꿉니다(선점). '현재'로 두면 지금 매크로를 실행합니다. 세션이 없으면 바로 실행됩니다."))
            addView(rowsBox)
            addView(addBtn)
            addView(small("대기 중 유지 탭 간격 (초, 0=끔). 대기 동안 1번 포인트를 눌러 게임이 끊기는 것을 막습니다. (모든 매크로 공통)"))
            addView(LinearLayout(theme).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(keepAlive); addView(small(" 초"))
            })
        }
        val dialog = overlayDialog(
            AlertDialog.Builder(theme)
                .setTitle("예약 실행")
                .setView(ScrollView(theme).apply { addView(box) })
                .setPositiveButton("저장") { _, _ ->
                    val newSessions = mutableListOf<RunSession>()
                    for (r in rows) {
                        val hv = r.h.text.toString().ifBlank { "0" }.toIntOrNull()
                        val mv = r.m.text.toString().ifBlank { "0" }.toIntOrNull()
                        val sv = r.s.text.toString().ifBlank { "0" }.toIntOrNull()
                        val infinite = r.inf.isChecked
                        val rpField = r.rep.text.toString().ifBlank { "1" }.toIntOrNull()
                        if (hv == null || mv == null || sv == null || rpField == null || hv < 0 || mv < 0 || sv < 0 || (!infinite && rpField < 1)) {
                            Toast.makeText(this, "시간은 0 이상, 횟수는 1 이상으로 입력하세요 ('무한' 체크 시 끝까지)", Toast.LENGTH_SHORT).show()
                            return@setPositiveButton
                        }
                        val rp = if (infinite) 0 else rpField
                        newSessions.add(RunSession(Store.hmsToSec(hv, mv, sv), rp, r.macro()))
                    }
                    newSessions.sortBy { it.startSec }
                    val ka = keepAlive.text.toString().ifBlank { "0" }.toIntOrNull()
                    if (ka == null || ka < 0) {
                        Toast.makeText(this, "유지 탭 간격은 0 이상으로 입력하세요", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    config.endMacro = "" // 종료 매크로 기능 제거: 예약 저장 시 항상 비운다
                    config.sessions = newSessions
                    config.keepAliveSec = ka
                    saveConfig()
                    rebuildMarkers()
                    val sameTime = newSessions.groupBy { it.startSec }.any { it.value.size > 1 }
                    val msg = if (sameTime) "저장했습니다. 단, 시작 시간이 같은 예약은 마지막 것만 실행됩니다 — 시간을 다르게 정하세요"
                    else if (newSessions.isEmpty()) "예약을 비웠습니다 (바로 실행)"
                    else "예약 ${newSessions.size}개 저장 — ▶로 시작"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("닫기", null)
        )
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        dialog.show()
    }

    /** 저장된 매크로 목록: ★로 즐겨찾기 등록(위로 정렬), 이름을 누르면 불러오기, 길게 누르면 삭제. */
    private fun showMacroDialog() {
        if (running) return
        val theme = dialogTheme
        val rowsBox = LinearLayout(theme).apply { orientation = LinearLayout.VERTICAL }
        val dialog = overlayDialog(
            AlertDialog.Builder(theme)
                .setTitle("매크로 (★즐겨찾기 · 이름=불러오기 · 길게=삭제 · 📤=1개 공유)")
                .setView(ScrollView(theme).apply { addView(rowsBox) })
                .setPositiveButton("현재 상태 저장") { _, _ -> showSaveMacroDialog() }
                .setNegativeButton("닫기", null)
        )

        fun populate() {
            rowsBox.removeAllViews()
            val all = Store.macroNames(this)
            val favs = Store.favoriteNames(this)
            // 즐겨찾기를 위로, 그 안에서는 이름순(= macroNames가 이미 정렬됨)
            val ordered = all.filter { it in favs } + all.filter { it !in favs }
            if (ordered.isEmpty()) {
                rowsBox.addView(TextView(theme).apply {
                    text = "'현재 상태 저장'을 눌러 지금 포인트와 설정을 이름 붙여 저장하세요."
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                })
                return
            }
            for (name in ordered) {
                val isFav = name in favs
                val star = TextView(theme).apply {
                    text = if (isFav) "★" else "☆"
                    textSize = 22f
                    setTextColor(if (isFav) Color.parseColor("#FFC107") else Color.GRAY)
                    gravity = Gravity.CENTER
                    setPadding(dp(10), dp(10), dp(14), dp(10))
                    setOnClickListener {
                        Store.setFavorite(this@ClickService, name, !isFav)
                        populate()
                    }
                }
                val label = TextView(theme).apply {
                    text = if (name == config.currentMacro) "✓ $name" else name
                    textSize = 17f
                    setPadding(0, dp(12), dp(8), dp(12))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { dialog.dismiss(); loadMacro(name) }
                    setOnLongClickListener { dialog.dismiss(); confirmDeleteMacro(name); true }
                }
                val shareBtn = TextView(theme).apply {
                    text = "📤"
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    setOnClickListener { exportMacro(name) }
                }
                rowsBox.addView(LinearLayout(theme).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(star)
                    addView(label)
                    addView(shareBtn)
                })
            }
        }

        populate()
        dialog.show()
    }

    /** 저장된 모든 매크로를 코드 하나로 묶어 공유한다. */
    private fun exportAllMacros() {
        val names = Store.macroNames(this)
        if (names.isEmpty()) {
            Toast.makeText(this, "저장된 매크로가 없습니다", Toast.LENGTH_SHORT).show()
            return
        }
        val code = Store.exportAllMacrosCode(this)
        if (code == null) {
            Toast.makeText(this, "내보내지 못했습니다", Toast.LENGTH_SHORT).show()
            return
        }
        shareCodeDialog("모든 매크로 공유 (${names.size}개)", code)
    }

    /** 매크로를 공유 코드로 만들어 복사/공유한다. */
    private fun exportMacro(name: String) {
        val code = Store.exportMacroCode(this, name)
        if (code == null) {
            Toast.makeText(this, "'$name'을(를) 내보내지 못했습니다", Toast.LENGTH_SHORT).show()
            return
        }
        shareCodeDialog("매크로 공유: $name", code)
    }

    /** 공유 코드를 보여주고 복사/다른앱 공유를 제공하는 공통 다이얼로그. */
    private fun shareCodeDialog(title: String, code: String) {
        val theme = dialogTheme
        val field = EditText(theme).apply {
            setText(code)
            setSelectAllOnFocus(true)
            isSingleLine = false
            textSize = 11f
            setTextColor(Color.LTGRAY)
        }
        val box = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
            addView(TextView(theme).apply {
                text = "'번호 받기'를 누르면 6자리 번호가 나옵니다. 받는 쪽은 '가져오기'에 그 번호만 넣으면 됩니다.\n(코드를 직접 복사해 보내도 됩니다.)\n"
            })
            addView(field)
        }
        overlayDialog(
            AlertDialog.Builder(theme)
                .setTitle(title)
                .setView(ScrollView(theme).apply { addView(box) })
                .setPositiveButton("복사") { _, _ ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("오토클리커 매크로", code))
                    Toast.makeText(this, "코드를 복사했습니다", Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton("번호 받기") { _, _ -> uploadForNumber(code) }
                .setNegativeButton("닫기", null)
        ).show()
    }

    /** 매크로 코드를 서버에 올려 6자리 번호를 받아 보여준다. */
    private fun uploadForNumber(code: String) {
        if (!MacroShare.serverReady) {
            Toast.makeText(this, "번호 서버가 아직 설정되지 않았습니다", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "번호 받는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val n = MacroShare.upload(this, code)
            uiHandler.post {
                if (n == null) {
                    Toast.makeText(this, (if (MacroShare.lastStatus == 403) "이 기기는 번호 서버를 쓸 수 없습니다 (승인된 기기만 가능)" else "번호를 받지 못했습니다 (인터넷 확인)"), Toast.LENGTH_LONG).show()
                } else {
                    val theme = dialogTheme
                    overlayDialog(
                        AlertDialog.Builder(theme)
                            .setTitle("공유 번호")
                            .setView(TextView(theme).apply {
                                text = n
                                textSize = 40f
                                gravity = Gravity.CENTER
                                setPadding(dp(20), dp(16), dp(20), dp(8))
                            })
                            .setMessage("받는 기기의 '가져오기'에 이 번호를 입력하세요. (7일간 유효)")
                            .setPositiveButton("닫기", null)
                    ).show()
                }
            }
        }.start()
    }

    /** 공유받은 매크로 코드를 붙여넣어 가져온다. */
    private fun showImportMacroDialog() {
        if (running) return
        val theme = dialogTheme
        val field = EditText(theme).apply {
            hint = "매크로 코드 또는 6자리 번호"
            isSingleLine = false
            textSize = 12f
        }
        val box = LinearLayout(theme).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
            addView(TextView(theme).apply { text = "받은 매크로 코드를 붙여넣거나 6자리 번호를 입력하고 '불러오기'를 누르세요." })
            addView(field)
        }
        val dialog = overlayDialog(
            AlertDialog.Builder(theme)
                .setTitle("매크로 가져오기")
                .setView(ScrollView(theme).apply { addView(box) })
                .setPositiveButton("불러오기") { _, _ ->
                    val input = field.text.toString()
                    if (MacroShare.isNumber(input)) {
                        Toast.makeText(this, "번호로 불러오는 중…", Toast.LENGTH_SHORT).show()
                        Thread {
                            val code = MacroShare.fetch(this, input)
                            uiHandler.post {
                                if (code == null) Toast.makeText(this, (if (MacroShare.lastStatus == 403) "이 기기는 번호 서버를 쓸 수 없습니다 (승인된 기기만 가능)" else "그 번호의 매크로를 찾지 못했습니다 (번호·인터넷 확인)"), Toast.LENGTH_LONG).show()
                                else importMacroText(code)
                            }
                        }.start()
                    } else {
                        importMacroText(input)
                    }
                }
                .setNeutralButton("서버 목록") { _, _ -> showServerMacroList() }
                .setNegativeButton("취소", null)
        )
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        field.requestFocus()
    }

    /** 저장소에 올라온 매크로 목록을 보여주고, 고르면 바로 가져온다. */
    private fun showServerMacroList() {
        Toast.makeText(this, "목록 불러오는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val list = MacroShare.list()
            uiHandler.post {
                if (list == null) {
                    Toast.makeText(this, "목록을 불러오지 못했습니다 (인터넷 확인)", Toast.LENGTH_LONG).show()
                } else if (list.isEmpty()) {
                    Toast.makeText(this, "올라온 매크로가 없습니다", Toast.LENGTH_LONG).show()
                } else {
                    overlayDialog(
                        AlertDialog.Builder(dialogTheme)
                            .setTitle("서버 매크로 (눌러서 가져오기)")
                            .setItems(list.map { it.label }.toTypedArray()) { _, which ->
                                Thread {
                                    val code = MacroShare.fetchFile(list[which].file)
                                    uiHandler.post {
                                        if (code == null) Toast.makeText(this, "받지 못했습니다", Toast.LENGTH_LONG).show()
                                        else importMacroText(code)
                                    }
                                }.start()
                            }
                            .setNegativeButton("닫기", null)
                    ).show()
                }
            }
        }.start()
    }

    private fun importMacroText(text: String) {
        // 먼저 '모두' 번들인지 확인 → 여러 개 한 번에 병합
        val bundled = Store.importMacrosBundle(this, text)
        if (bundled >= 0) {
            Toast.makeText(this, "매크로 ${bundled}개를 가져왔습니다", Toast.LENGTH_SHORT).show()
            return
        }
        val parsed = Store.parseMacroCode(text)
        if (parsed == null) {
            Toast.makeText(this, "올바른 매크로 코드가 아닙니다", Toast.LENGTH_SHORT).show()
        } else {
            promptImportName(parsed)
        }
    }

    /** 가져온 매크로를 저장할 이름을 물어본다 (겹치지 않는 이름을 미리 제안). */
    private fun promptImportName(parsed: Store.ImportedMacro) {
        val theme = dialogTheme
        val input = EditText(theme).apply {
            setSingleLine()
            val base = parsed.name.ifBlank { "가져온 매크로" }
            var candidate = base
            var n = 2
            val existing = Store.macroNames(this@ClickService)
            while (candidate in existing) { candidate = "$base ($n)"; n++ }
            setText(candidate)
            setSelectAllOnFocus(true)
        }
        val boxView = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = overlayDialog(
            AlertDialog.Builder(theme)
                .setTitle("이 이름으로 저장")
                .setView(boxView)
                .setPositiveButton("저장") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isEmpty()) {
                        Toast.makeText(this, "이름을 입력하세요", Toast.LENGTH_SHORT).show()
                    } else {
                        // 보낸 기기의 화면 크기 기준 좌표를 이 기기 화면에 맞게 변환한 뒤 저장한다
                        // (saveMacro 가 해상도 기록을 이 기기 것으로 덮어쓰므로, 변환을 먼저 하지 않으면 상대 위치가 사라진다)
                        Store.scaleToCurrent(this, parsed.config)
                        Store.saveMacro(this, name, parsed.config)
                        Toast.makeText(this, "'$name' 매크로를 가져왔습니다\n" + Store.lastScaleInfo, Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("취소", null)
        )
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun showSaveMacroDialog() {
        val input = EditText(dialogTheme).apply {
            setSingleLine()
            setText(config.currentMacro.ifEmpty { "매크로 ${Store.macroNames(this@ClickService).size + 1}" })
            setSelectAllOnFocus(true)
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = overlayDialog(
            AlertDialog.Builder(dialogTheme)
                .setTitle("매크로 이름")
                .setView(box)
                .setPositiveButton("저장") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isEmpty()) {
                        Toast.makeText(this, "이름을 입력하세요", Toast.LENGTH_SHORT).show()
                    } else {
                        val existed = name in Store.macroNames(this)
                        config.currentMacro = name
                        saveConfig()
                        Store.saveMacro(this, name, config)
                        updateInfo()
                        Toast.makeText(
                            this, if (existed) "'$name' 덮어써서 저장했습니다" else "'$name' 저장했습니다",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                .setNegativeButton("취소", null)
        )
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun loadMacro(name: String) {
        if (running) return
        // 저장된 매크로는 '현재 상태 저장'을 눌렀을 때만 바뀐다 (불러온 뒤 수정한 내용은 자동 저장하지 않음)
        if (!Store.applyMacro(this, name, config)) {
            Toast.makeText(this, "'$name'을(를) 불러오지 못했습니다", Toast.LENGTH_SHORT).show()
            return
        }
        deletedStack.clear() // 다른 매크로에서 지운 포인트가 이 매크로로 되살아나지 않게
        saveConfig()
        rebuildMarkers()
        val moved = Store.lastClampedCount
        Toast.makeText(
            this,
            (if (moved > 0) "'$name' 불러왔습니다 (화면 밖 포인트 ${moved}개를 안으로 옮김)" else "'$name' 불러왔습니다") +
                "\n" + Store.lastScaleInfo,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun confirmDeleteMacro(name: String) {
        overlayDialog(
            AlertDialog.Builder(dialogTheme)
                .setTitle("'$name' 삭제할까요?")
                .setPositiveButton("삭제") { _, _ ->
                    Store.deleteMacro(this, name)
                    if (config.currentMacro == name) {
                        config.currentMacro = ""
                        saveConfig()
                        updateInfo()
                    }
                    Toast.makeText(this, "'$name' 삭제했습니다", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("취소", null)
        ).show()
    }

    private fun openSettings() {
        // 설정창이 이미 떠 있으면 다시 닫아 원래 화면으로 돌아간다 (⚙ 버튼 토글).
        val open = SettingsActivity.instance
        if (open != null) {
            open.finish()
            return
        }
        stop()
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // -------------------------------------------------------------- running
    private fun toggle() {
        when {
            running -> stop()
            // ■ 버튼을 누른 터치가 이미 '화면 터치 정지'를 일으켰다면 다시 시작하지 않는다
            SystemClock.uptimeMillis() - stoppedByTouchAt < 700 -> Unit
            else -> start()
        }
    }

    private fun stopByTouch() {
        if (!running) return
        lastStopReason = "화면 터치(정지 방식 설정)"
        stop()
        stoppedByTouchAt = SystemClock.uptimeMillis()
        Toast.makeText(this, "화면 터치로 정지했습니다", Toast.LENGTH_SHORT).show()
    }

    private var lastSwipeToastAt = 0L
    /** 밀기 진단 메시지. 반복이 많아도 눈에 보이게 최소 간격을 둔다. */
    private fun swipeToast(msg: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastSwipeToastAt < 700) return
        lastSwipeToastAt = now
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // 사라지지 않는 진단 상자 (동작 진단 표시가 켜졌을 때 화면 위에 계속 떠서 스크린샷으로 확인 가능)
    private var diagView: TextView? = null
    private val diagLines = ArrayDeque<String>()
    private fun diag(msg: String) {
        if (!config.swipeDebug) return
        handler.post {
            diagLines.addLast(msg)
            while (diagLines.size > 14) diagLines.removeFirst()
            val v = diagView ?: TextView(this).apply {
                setBackgroundColor(0xDD000000.toInt())
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 11f
                setPadding(dp(8), dp(28), dp(8), dp(8))
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP }
                runCatching { wm.addView(this, lp) }
                diagView = this
            }
            v.text = "［진단］\n" + diagLines.joinToString("\n")
        }
    }
    private fun removeDiag() {
        diagView?.let { v -> runCatching { wm.removeView(v) } }
        diagView = null
        diagLines.clear()
    }

    private fun start() {
        // 승인되지 않은 기기는 실행을 막는다 (공유 대상만 사용)
        if (!License.isApproved(this)) {
            showLicenseBlock()
            // 방금 승인됐을 수 있으니 한 번 더 확인
            refreshLicense { if (License.isApproved(this)) Toast.makeText(this, "승인되었습니다. ▶를 다시 누르세요", Toast.LENGTH_LONG).show() }
            return
        }
        // 순서 정하기 모드가 켜진 채 실행하면, 지금까지 누른 순서를 먼저 적용하고 모드를 끈다
        if (resequencing) {
            resequencing = false
            applyResequence()
            seqBtn?.text = buttonText("🔢", "순서")
        }
        // 현재 매크로에 포인트가 없어도, 예약 세션이 저장된 다른 매크로를 불러오게 돼 있으면 실행할 수 있다
        // (매크로 목록 읽기는 느릴 수 있어 포인트가 없을 때만 확인한다)
        if (config.points.isEmpty() && Store.macroNames(this).let { saved -> config.sessions.none { it.macro in saved } }) {
            Toast.makeText(this, "＋ 버튼으로 터치할 위치를 먼저 추가하거나, 예약에 저장된 매크로를 지정하세요", Toast.LENGTH_SHORT).show()
            return
        }
        running = true
        tickErrorLogged = false
        watchdogFires = 0
        dispatchFailSince = 0L
        prevHighlight = -1
        runStartedAt = SystemClock.uptimeMillis()
        lastBreatheAt = runStartedAt
        sentCount = 0; doneCount = 0; cancelCount = 0; consecCancel = 0; lastDoneAt = 0L
        lastStopReason = "버튼/기타"
        hbCount = 0; lastHbCancel = 0L
        Store.markRunning(this, true); Store.setLastAlive(this)
        runLog("▶ 시작 (포인트 ${config.points.size}개, 최고속도=${config.maxSpeed})")
        handler.removeCallbacks(heartbeat); handler.postDelayed(heartbeat, HEARTBEAT_MS)
        startPingThread()
        playBtn.text = buttonText("■", "정지")
        setKeepScreenOn(true) // 화면이 꺼지면 자동 터치가 멈추므로 실행(과 대기) 중에는 켜 둔다
        if (config.sessions.isNotEmpty() || config.startDelaySec > 0) {
            showRunNotification()
            setMarkersTouchable(false)
            acquireWakeLock(bright = false)
            setScreenDimHint(true)
        } else {
            // 바로 시작: 첫 클릭이 늦어지지 않게 알림은 클릭이 시작된 뒤에 띄운다 (마커·화면 켜짐은 beginRun 이 처리)
            handler.postDelayed({ if (running) showRunNotification() }, 300)
        }
        runBaseAt = SystemClock.uptimeMillis()
        if (config.sessions.isNotEmpty()) {
            // 예약 세션 모드: 각 세션의 '절대 시각'(▶ 기준)에 그 매크로를 실행한다.
            // 다음 세션 시각이 되면 앞 매크로가 실행 중이라도 끊고(선점) 바로 그 매크로로 바꾼다.
            baseConfig = config
            scheduleSessions = config.sessions.toList()
            sessionFireAt = LongArray(scheduleSessions.size) { runBaseAt + scheduleSessions[it].startSec * 1000L }
            sessionIdx = -1
            advanceSession()
            if (startAt > 0L) scheduleKeepAlive() // 첫 세션을 기다리는 동안에도 유지 탭을 보낸다
            scheduleSessionTick()
        } else if (config.startDelaySec > 0) {
            // 시작 대기: 이 동안은 화면을 자유롭게 쓸 수 있고, 시간이 되면 매크로를 시작한다 (■로 취소)
            activeRepeat = config.repeat
            startAt = runBaseAt + config.startDelaySec * 1000L
            updateInfo()
            scheduleStartCountdown()
            scheduleKeepAlive()
        } else {
            activeRepeat = config.repeat
            beginRun()
        }
    }

    /** 다음 점검까지 1초. 그 전에 시작할 세션이 있으면 그 시각에 맞춰 늦지 않게 깨어난다. */
    private fun nextSessionTickDelay(): Long {
        val now = SystemClock.uptimeMillis()
        val next = sessionFireAt.firstOrNull { it > now } ?: return 1000L
        return (next - now).coerceIn(1L, 1000L)
    }

    /** 1초마다 예약 세션 시각을 점검한다 (유휴 대기 중에도, 실행 중에도 — 선점 처리). */
    private fun scheduleSessionTick() {
        handler.postDelayed({
            if (running && scheduleSessions.isNotEmpty()) {
                // 몇십 분~몇 시간 대기하는 동안 어떤 예외가 나도 앱이 죽지 않고 다음 틱을 이어가게 한다
                try {
                    advanceSession()
                    updateScheduleView() // 남은 시간 카운트다운을 매초 갱신
                } catch (e: Throwable) {
                    recordTickError("예약 세션 틱", e)
                }
                scheduleSessionTick()
            }
        }, nextSessionTickDelay())
    }

    /**
     * 지금 시각에 '실행 중이어야 할' 세션을 정해 반영한다.
     * - 아직 첫 세션 전이면 본 매크로 마커를 보여주며 대기.
     * - 새 세션 시각이 되면, 앞 매크로가 돌고 있어도 끊고(선점) 그 세션의 매크로를 실행.
     */
    private fun advanceSession() {
        val now = SystemClock.uptimeMillis()
        var target = -1
        for (i in scheduleSessions.indices) if (sessionFireAt[i] <= now) target = i
        if (target == -1) {
            // 첫 세션 전: 본 매크로를 보여주며 대기 (매 틱 카운트다운 갱신)
            if (sessionIdx != -1) { // 방금 유휴로 전환
                removeTouchCatchers()
                acquireWakeLock(bright = false)
                setScreenDimHint(true)
                handler.removeCallbacks(keepAliveRunnable); scheduleKeepAlive()
            }
            sessionIdx = -1
            startAt = sessionFireAt.firstOrNull() ?: 0L
            baseConfig?.let { if (config !== it) { config = it; rebuildMarkers() } }
            updateInfo()
            return
        }
        if (target == sessionIdx) {
            if (startAt > 0) updateInfo() // 유휴 대기(반복을 일찍 끝냄) 중 카운트다운 갱신
            return
        }
        // 새 세션 시각 도달 → (실행 중이면 선점하고) 그 매크로를 실행
        sessionIdx = target
        startAt = 0L
        applySessionMacro(scheduleSessions[target])
        activeRepeat = scheduleSessions[target].repeats
        val name = scheduleSessions[target].macro.ifEmpty { "현재 매크로" }
        // 세션 시작 알림은 진단(동작 진단)일 때만. 평소엔 아무 창도 띄우지 않는다(속도/방해 최소화).
        diag("세션${target + 1} 시작: $name (${if (activeRepeat == 0) "무한" else "${activeRepeat}회"})")
        runLog("세션${target + 1} 시작: $name (포인트 ${config.points.size}개, ${if (activeRepeat == 0) "무한" else "${activeRepeat}회"})")
        beginRun()
    }

    /** 세션이 지정한 매크로를 config에 올린다 (빈 이름이거나 없으면 본 매크로). */
    private fun applySessionMacro(s: RunSession) {
        val base = baseConfig ?: config
        if (s.macro.isNotEmpty()) {
            val c = Store.load(this)
            if (Store.applyMacro(this, s.macro, c)) {
                c.sessions.clear() // 세션 안의 매크로가 또 예약을 돌리지 않게
                c.endMacro = ""
                c.startDelaySec = 0
                config = c
            } else {
                runLog("⚠ 예약 매크로 '${s.macro}'이(가) 없어 현재 매크로로 대신 실행")
                Toast.makeText(this, "예약 매크로 '${s.macro}'을(를) 찾을 수 없어 현재 매크로를 실행합니다", Toast.LENGTH_LONG).show()
                config = base
            }
        } else {
            config = base
        }
        rebuildMarkers()
    }

    /** 한 번의 실행(일반 또는 예약 세션 하나)이 끝났을 때. 세션이 남았으면 다음으로, 아니면 정지. */
    private fun onRunDone(message: String) {
        if (scheduleSessions.isNotEmpty()) {
            // 이 세션 매크로가 자기 반복을 다 마쳤다.
            // 뒤에 세션이 더 있으면 그 시각까지 유휴 대기(틱이 선점 실행), 마지막이면 종료한다.
            if (sessionIdx in 0 until scheduleSessions.size - 1) {
                // 끝난 매크로의 남은 콜백·워치독을 무효화한다. 그러지 않으면 대기 중에 워치독이
                // '콜백 유실'로 오해해 계속 클릭하거나, 포인트 수가 다르면 앱이 죽는다.
                runEpoch++
                watchdogRunnable?.let { handler.removeCallbacks(it) }
                runEndAt = 0L
                startAt = sessionFireAt[sessionIdx + 1]
                removeTouchCatchers()
                baseConfig?.let { if (config !== it) { config = it; rebuildMarkers() } }
                acquireWakeLock(bright = false)
                setScreenDimHint(true)
                handler.removeCallbacks(keepAliveRunnable); scheduleKeepAlive()
                updateInfo()
            } else {
                baseConfig?.let { config = it; rebuildMarkers() }
                finishOrEndMacro(message)
            }
        } else {
            finishOrEndMacro(message)
        }
    }

    /** 본 매크로가 끝났을 때: 종료 매크로가 있으면 한 번 더 실행하고, 없으면 정지한다. */
    private fun finishOrEndMacro(message: String) {
        if (!endPhase && config.endMacro.isNotEmpty() && config.endMacro in Store.macroNames(this)) {
            startEndPhase(config.endMacro)
        } else {
            val wasEnd = endPhase
            stop() // stop()이 종결 상태면 원래 매크로로 되돌린다
            Toast.makeText(this, if (wasEnd) "종료 매크로까지 완료" else message, Toast.LENGTH_SHORT).show()
        }
    }

    /** 종료 매크로를 임시로 올려 그 매크로의 반복 횟수만큼 실행한다. 원래 매크로는 보관했다가 끝나면 되돌린다. */
    private fun startEndPhase(name: String) {
        savedConfig = config
        val endCfg = Store.load(this) // 앱 전체 설정(정지 방법 등)은 그대로 쓰고 포인트/설정만 덮어쓴다
        if (!Store.applyMacro(this, name, endCfg)) {
            stop()
            Toast.makeText(this, "종료 매크로 '$name'을(를) 불러오지 못했습니다", Toast.LENGTH_SHORT).show()
            return
        }
        // 반복 횟수는 종료 매크로 자체에 저장된 값을 그대로 쓴다 (0 = 무한)
        endCfg.sessions.clear()
        endCfg.startDelaySec = 0
        endCfg.endMacro = "" // 종료 매크로가 또 종료 매크로를 부르지 않게
        config = endCfg
        endPhase = true
        rebuildMarkers()
        runBaseAt = SystemClock.uptimeMillis()
        activeRepeat = endCfg.repeat
        Toast.makeText(this, "종료 매크로 '$name' 실행", Toast.LENGTH_SHORT).show()
        beginRun()
    }

    /** 시작 대기 중 남은 시간을 1초마다 표시하고, 시간이 되면 실행을 시작한다. */
    private fun scheduleStartCountdown() {
        handler.postDelayed({
            if (!running || startAt == 0L) return@postDelayed
            try {
                if (SystemClock.uptimeMillis() >= startAt) {
                    startAt = 0L
                    beginRun()
                } else {
                    updateInfo()
                    scheduleStartCountdown()
                }
            } catch (e: Throwable) {
                recordTickError("시작 대기 카운트다운", e)
                if (running && startAt > 0L) scheduleStartCountdown()
            }
            Unit
        }, ((startAt - SystemClock.uptimeMillis()) % 1000).let { if (it <= 0) 1000L else it })
    }

    /** 대기 중 게임이 끊기지 않도록 일정 간격으로 1번 포인트를 한 번 터치한다. */
    private fun scheduleKeepAlive() {
        if (config.keepAliveSec <= 0 || markers.isEmpty()) return
        handler.postDelayed(keepAliveRunnable, config.keepAliveSec * 1000L)
    }

    private val keepAliveRunnable = Runnable {
        if (running && startAt > 0 && config.keepAliveSec > 0 && markers.isNotEmpty()) try {
            // 마커를 숨겨 두면 뷰 위치를 알 수 없으므로(왼쪽 위 구석을 누르게 됨) 포인트 좌표를 쓴다
            refreshScreenSize()
            val p0 = config.points[0]
            val cx = p0.x.toFloat().coerceIn(1f, screenW - 1f)
            val cy = p0.y.toFloat().coerceIn(1f, screenH - 1f)
            val path = Path().apply { moveTo(cx, cy) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 30))
                .build()
            dispatchGesture(g, null, handler)
            scheduleKeepAlive()
        } catch (e: Throwable) {
            recordTickError("대기 중 유지 탭", e)
            scheduleKeepAlive()
        }
    }

    /** 대기 틱에서 난 예외를 오류 기록에 남긴다 (앱은 죽이지 않는다). 같은 오류가 반복돼도 첫 기록만 남긴다. */
    private var tickErrorLogged = false
    private fun recordTickError(where: String, e: Throwable) {
        if (tickErrorLogged) return
        tickErrorLogged = true
        try {
            val sw = java.io.StringWriter()
            e.printStackTrace(java.io.PrintWriter(sw))
            Store.recordCrash(this, "$where 오류 (앱은 계속 동작)\n안드로이드 ${Build.VERSION.SDK_INT} · ${Build.MANUFACTURER} ${Build.MODEL}\n\n$sw")
        } catch (_: Throwable) {}
    }

    /** 실제 실행 시작: 실행 시간 제한과 예약 포인트 시각은 이때부터 센다. */
    private fun beginRun() {
        runEpoch++ // 이전 실행 루프(선점당한 매크로)의 남은 콜백을 무효화한다
        val epoch = runEpoch
        beginRunAt = SystemClock.uptimeMillis()
        firstDispatchPending = true
        catcherArmedAt = if (beginRunAt - lastDispatchAt < INFLIGHT_MS) beginRunAt + INFLIGHT_MS else 0L
        refreshScreenSize()
        diag("▶실행시작 e$runEpoch (${config.points.size}p rep=$activeRepeat)")
        handler.removeCallbacks(keepAliveRunnable)
        acquireWakeLock(bright = true)
        setScreenDimHint(false)
        // 예약 세션·종료 매크로는 실행 직전에 rebuildMarkers()로 마커를 새로 만드는데,
        // 새 마커는 기본적으로 '터치 가능'이라 주입된 탭이 마커에 가로채여 editPoint가 열리고
        // 첫 포인트 뒤에 멈추던 문제가 있었다. 모든 실행 시작에서 마커를 터치 통과로 다시 고정한다.
        setMarkersTouchable(false)
        index = 0
        tapRepeat = 0
        pointStartAt = 0L
        mainResumeAt = 0L
        cycle = 0
        mainIdx = config.points.indices.filter { !config.points[it].scheduled && !config.points[it].ending }
        endingIdx = config.points.indices.filter { config.points[it].ending && !config.points[it].scheduled }
        endingPass = false
        setCycle(mainIdx)
        initTimers(SystemClock.uptimeMillis())
        // 실행 중에는 마커가 움직이지 않으므로 터치 좌표를 한 번만 계산한다 (상태바/노치 오프셋 보정)
        // 마커 뷰가 아직 배치되지 않았을 수 있으므로(종료 매크로처럼 방금 그린 경우) 저장된 좌표를 바로 쓴다.
        // 마커 중심 = 포인트 좌표(화면 좌표)이므로 그대로 터치 지점이 된다.
        // 화면 밖(음수·해상도 초과) 좌표가 있으면 GestureDescription이 'Path bounds must not be negative'로
        // 예외를 던져 앱이 죽는다(안드로이드 7 등). 화면 안으로 제한해 둔다.
        targets = config.points.map {
            floatArrayOf(
                it.x.toFloat().coerceIn(1f, screenW - 1f),
                it.y.toFloat().coerceIn(1f, screenH - 1f)
            )
        }
        if (config.stopMode != StopMode.BUTTON_ONLY) addTouchCatchers()
        // 매크로 전체 실행 시간 제한: '시간 동안 반복'(초)이 있으면 그것을, 없으면 설정의 분 제한을 쓴다
        val limitSec = if (config.maxRunSeconds > 0) config.maxRunSeconds else config.maxRunMinutes * 60
        runEndAt = if (limitSec > 0) SystemClock.uptimeMillis() + limitSec * 1000L else 0L
        updateInfo()
        if (runEndAt > 0) scheduleTimeCheck()
        // 감지층·마커 창이 자리잡기 전 첫 터치가 묻히지 않도록, 창 변경이 화면에 반영되는 2프레임만 기다렸다 시작한다
        var begun = false
        val begin = Runnable {
            if (!begun && running && epoch == runEpoch) {
                begun = true
                dispatchBatch()
            }
        }
        val choreographer = Choreographer.getInstance()
        choreographer.postFrameCallback {
            choreographer.postFrameCallback { handler.postDelayed(begin, FIRST_TAP_SETTLE_MS) }
        }
        handler.postDelayed(begin, FIRST_TAP_MAX_WAIT_MS)
    }

    /** beginRun 뒤 첫 동작을 보낼 때 한 번: 걸린 시간을 기록하고 화면 터치 감지를 켠다. */
    private fun onFirstDispatch(gesture: Boolean) {
        if (!firstDispatchPending) return
        firstDispatchPending = false
        val now = SystemClock.uptimeMillis()
        // 새 제스처를 보내면 시스템이 앞 제스처를 취소하므로 곧바로 감지를 켜도 된다
        if (gesture) catcherArmedAt = minOf(catcherArmedAt, now + 100)
        runLog("첫 동작까지 ${now - beginRunAt}ms")
    }

    /** 실행 시간 제한: 남은 시간 표시를 갱신하고, 시간이 다 되면 정지한다. */
    private fun scheduleTimeCheck() {
        val epoch = runEpoch
        handler.postDelayed({
            if (!running || epoch != runEpoch) return@postDelayed
            if (SystemClock.uptimeMillis() >= runEndAt) {
                onRunDone("설정한 실행 시간이 지나 정지했습니다")
            } else {
                updateInfo()
                scheduleTimeCheck()
            }
        }, minOf(TIME_CHECK_MS, (runEndAt - SystemClock.uptimeMillis()).coerceAtLeast(1)))
    }

    /**
     * 자동 터치는 '사용자 활동'으로 치지 않아 화면이 어두워지다 꺼질 수 있다.
     * 실행 중에는 화면 켜짐 잠금을 잡아 화면을 밝게 유지한다 (정지하면 해제).
     */
    private var wakeLockBright = false

    @Suppress("DEPRECATION")
    private fun acquireWakeLock(bright: Boolean) {
        if (wakeLock?.isHeld == true && wakeLockBright == bright) return
        releaseWakeLock()
        wakeLockBright = bright
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val level = if (bright) PowerManager.SCREEN_BRIGHT_WAKE_LOCK else PowerManager.SCREEN_DIM_WAKE_LOCK
        wakeLock = pm.newWakeLock(level or PowerManager.ON_AFTER_RELEASE, "autoclicker:run").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_MAX_MS)
        }
    }

    /** 대기 중에는 화면을 어둡게 유지해 열·번인을 줄인다. */
    private fun setScreenDimHint(dim: Boolean) {
        val view = panel ?: return
        val level = if (dim) 0.05f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (panelParams.screenBrightness == level) return
        panelParams.screenBrightness = level
        wm.updateViewLayout(view, panelParams)
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    /** 실행 중 '정지' 버튼이 있는 알림을 띄운다 (원격 조종 등 화면 버튼을 못 누를 때 대비). */
    private fun showRunNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL, "오토 클리커", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val flags = if (Build.VERSION.SDK_INT >= 31)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT
        val stopPi = PendingIntent.getBroadcast(this, 1, Intent(ACTION_STOP).setPackage(packageName), flags)
        val openPi = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, NOTIF_CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = builder
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle("오토 클리커 실행 중")
            .setContentText("알림의 '정지'를 누르면 멈춥니다")
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "정지", stopPi).build())
            .build()
        // 실행·예약 대기 중에는 포그라운드 서비스로 올려 제조사 절전(OPPO 등)이 오래 대기하는 앱을 죽이지 못하게 한다.
        // (안드로이드 10+ 는 포그라운드 유형 선언이 필요해 기존처럼 일반 알림만 쓴다)
        if (Build.VERSION.SDK_INT < 29) {
            try {
                startForeground(NOTIF_ID, n)
                foregroundOn = true
                return
            } catch (_: Throwable) { /* 실패하면 아래 일반 알림 */ }
        }
        nm.notify(NOTIF_ID, n)
    }

    private var foregroundOn = false

    private fun hideRunNotification() {
        if (foregroundOn) {
            try { stopForeground(true) } catch (_: Throwable) {}
            foregroundOn = false
        }
        getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
    }

    /** 알림의 '정지' 버튼이 보내는 방송을 받아 멈춘다. */
    /** 볼륨이 바뀌면 정지 (실행 시작 직후 잠깐은 무시해 오작동 방지). */
    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!running || intent?.action != "android.media.VOLUME_CHANGED_ACTION") return
            val newV = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
            val prevV = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
            if (newV >= 0 && prevV >= 0 && newV != prevV &&
                SystemClock.uptimeMillis() - runStartedAt > 800
            ) {
                lastStopReason = "볼륨 변경"
                stop()
                Toast.makeText(this@ClickService, "볼륨 변경으로 정지했습니다", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_STOP) { lastStopReason = "알림의 정지 버튼"; stop() }
        }
    }

    private fun setKeepScreenOn(on: Boolean) {
        val view = panel ?: return
        panelParams.flags = if (on) {
            panelParams.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            panelParams.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        wm.updateViewLayout(view, panelParams)
    }

    fun stop() {
        if (!running) return
        runLog("■ 정지: $lastStopReason (실행 ${(SystemClock.uptimeMillis() - runStartedAt) / 60_000}분, 보냄=$sentCount 완료=$doneCount 취소=$cancelCount)")
        Store.markRunning(this, false)
        running = false
        removeDiag() // 정지하면 진단 상자도 없앤다
        hideRunNotification()
        handler.removeCallbacksAndMessages(null)
        removeTouchCatchers()
        setKeepScreenOn(false)
        setScreenDimHint(false) // 대기 중에 정지하면 어두워진 화면이 그대로 남던 문제 방지
        releaseWakeLock()
        runEndAt = 0L
        startAt = 0L
        runBaseAt = 0L
        sessionIdx = 0
        if (endPhase) {
            // 종료 매크로 실행이 끝났으니 원래 매크로로 되돌린다
            savedConfig?.let { config = it }
            savedConfig = null
            endPhase = false
            rebuildMarkers()
        } else if (baseConfig != null && config !== baseConfig) {
            // 예약 세션 중 다른 매크로를 올려둔 상태면 본 매크로로 되돌린다
            config = baseConfig!!
            rebuildMarkers()
        }
        baseConfig = null
        scheduleSessions = emptyList()
        sessionFireAt = LongArray(0)
        runEpoch++ // 남아있는 배치 콜백을 모두 무효화
        stoppedAt = SystemClock.uptimeMillis()
        if (::playBtn.isInitialized) playBtn.text = buttonText("▶", "시작")
        markers.forEachIndexed { k, m -> m.view.background = markerBackground(false, isScheduled(k), config.points.getOrNull(k)?.ending == true) }
        // 이미 보낸 터치가 끝날 때까지 기다렸다가 마커를 다시 만질 수 있게 한다
        handler.postDelayed({ if (!running) setMarkersTouchable(true) }, STOP_GRACE_MS)
        applyMarkerVisibility()
        updateInfo()
    }

    /**
     * 실행 중 화면을 덮는 투명한 감지층. 터치할 위치마다 작은 구멍을 남겨 두어
     * 앱의 터치는 그대로 통과하고, 그 밖의 곳을 사용자가 누르면 정지한다.
     * 감지층은 여러 개의 사각형 창으로 "화면 전체 - 구멍들" 영역을 덮는다.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun addTouchCatchers() {
        removeTouchCatchers()
        val half = dp(HOLE_DP) / 2
        // 마커 창과 같은 좌표계(오버레이 배치 좌표)로 구멍을 만든다
        val holes = markers.map { m ->
            val cx = m.params.x + markerPx / 2
            val cy = m.params.y + markerPx / 2
            intArrayOf(cx - half, cy - half, cx + half, cy + half)
        }.toMutableList()
        // 실제 터치 위치(targets)가 마커 중심과 다르면(화면 밖 좌표를 화면 안으로 제한한 경우 등) 거기에도 구멍을 둔다.
        // 안 그러면 우리가 보낸 자동 터치가 감지층에 걸려 '화면 터치로 정지'가 되어 버린다.
        targets.forEachIndexed { i, t ->
            val m = markers.getOrNull(i) ?: return@forEachIndexed
            val mcx = m.params.x + markerPx / 2
            val mcy = m.params.y + markerPx / 2
            if (abs(t[0] - mcx) > 1f || abs(t[1] - mcy) > 1f) {
                val tx = t[0].toInt(); val ty = t[1].toInt()
                holes.add(intArrayOf(tx - half, ty - half, tx + half, ty + half))
            }
        }
        // 패널(정지 버튼 포함) 영역도 구멍으로 남겨 실행 중에도 버튼을 누를 수 있게 한다
        panel?.let { pv ->
            val pw = if (pv.width > 0) pv.width else dp(120)
            val ph = if (pv.height > 0) pv.height else dp(360)
            holes.add(intArrayOf(panelParams.x - dp(4), panelParams.y - dp(4),
                panelParams.x + pw + dp(4), panelParams.y + ph + dp(4)))
        }
        val dm = resources.displayMetrics
        val big = maxOf(dm.widthPixels, dm.heightPixels) * 3
        for (r in coverRects(holes, -big, -big, big, big)) {
            val view = View(this)
            if (config.stopMode == StopMode.LONG_PRESS) {
                val slop = ViewConfiguration.get(this).scaledTouchSlop
                val timeout = ViewConfiguration.getLongPressTimeout().toLong()
                var downX = 0f
                var downY = 0f
                val longPress = Runnable { if (running) stopByTouch() }
                view.setOnTouchListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = e.rawX; downY = e.rawY
                            handler.postDelayed(longPress, timeout)
                        }
                        MotionEvent.ACTION_MOVE ->
                            if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)
                                handler.removeCallbacks(longPress)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            handler.removeCallbacks(longPress)
                    }
                    true
                }
            } else {
                view.setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN && SystemClock.uptimeMillis() >= catcherArmedAt) stopByTouch()
                    true
                }
            }
            val params = overlayParams(r[0], r[1]).apply {
                width = r[2] - r[0]
                height = r[3] - r[1]
                flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            }
            wm.addView(view, params)
            catchers.add(view)
        }
    }

    private fun removeTouchCatchers() {
        catchers.forEach { wm.removeView(it) }
        catchers.clear()
    }

    /** 사각형 영역 [l,t,r,b]에서 구멍들을 뺀 나머지를 덮는 사각형 목록 (가로 띠로 나눠 계산). */
    private fun coverRects(holes: List<IntArray>, l: Int, t: Int, r: Int, b: Int): List<IntArray> {
        val ys = (holes.flatMap { listOf(it[1], it[3]) } + listOf(t, b))
            .map { it.coerceIn(t, b) }.distinct().sorted()
        val out = mutableListOf<IntArray>()
        for (k in 0 until ys.size - 1) {
            val y0 = ys[k]
            val y1 = ys[k + 1]
            if (y1 <= y0) continue
            val inBand = holes.filter { it[1] < y1 && it[3] > y0 }.sortedBy { it[0] }
            var x = l
            for (h in inBand) {
                if (h[0] > x) out.add(intArrayOf(x, y0, h[0], y1))
                x = maxOf(x, h[2])
            }
            if (x < r) out.add(intArrayOf(x, y0, r, y1))
        }
        return out
    }

    /** 실행 시작 시 예약 포인트들의 첫 실행 시각과 끝 시각을 정한다. */
    private fun initTimers(now: Long) {
        val n = config.points.size
        timerNext = LongArray(n) { Long.MAX_VALUE }
        timerEnd = LongArray(n) { Long.MAX_VALUE }
        config.points.forEachIndexed { i, p ->
            if (!p.scheduled || p.ending) return@forEachIndexed
            timerNext[i] = now + p.startSec * 1000L
            if (p.durationSec > 0) timerEnd[i] = timerNext[i] + p.durationSec * 1000L
        }
        activeTimed = -1
        timedRepeat = 0
    }

    /** 시각 at까지 차례가 된 예약 포인트 중 번호가 가장 앞선 것, 없으면 -1 */
    private fun dueTimer(at: Long): Int = timerNext.indices.firstOrNull { timerNext[it] <= at } ?: -1

    /** 예약 포인트 한 번 실행을 마친 뒤 다음 실행 시각을 정한다 (한 번만이거나 기간이 끝나면 종료). */
    private fun finishTimerFire(i: Int) {
        val p = config.points[i]
        val next = if (p.intervalSec > 0) timerNext[i] + p.intervalSec * 1000L else Long.MAX_VALUE
        timerNext[i] = if (next < timerEnd[i]) next else Long.MAX_VALUE
    }

    /**
     * 이번 바퀴에 실행할 포인트들을 그룹·확률을 반영해 펼친다.
     * 그룹 머리는 확률로 실행 여부를 정하고, 실행되면 묶음 전체를 groupRepeat번 반복한다.
     * 일반 포인트는 확률로 터치 여부를 정하되 시간은 그대로 흐르도록 목록에는 남긴다.
     */
    /** mainIdx(또는 종결 목록)로부터 cycleSteps/cycleGroups 를 다시 만든다. */
    private fun setCycle(from: List<Int>) {
        val steps = mutableListOf<Pair<Int, Boolean>>()
        val groups = mutableListOf<Int>()
        var i = 0
        var gid = 0 // 그룹을 만날 때마다 증가시켜 각 묶음에 고유 번호를 준다
        while (i < from.size) {
            val headPi = from[i]
            val head = config.points[headPi]
            val size = head.groupSize.coerceAtLeast(1)
            val groupRep = head.groupRepeat.coerceAtLeast(1)
            // 포인트를 2개 이상 묶었거나(size>1), 한 포인트라도 묶음 반복이 2 이상이면 묶음으로 본다
            if (size > 1 || groupRep > 1) {
                // 화면의 묶음 번호(머리 번호부터 size개)와 같게 고른다. 묶음 안에 예약·종결 포인트가 있으면
                // 그것만 빠지고, 묶음 밖의 다음 포인트를 대신 끌어오지 않는다.
                val block = from.subList(i, from.size).takeWhile { it < headPi + size }
                gid++
                // 묶음을 groupRep번 반복한다. 머리를 포함한 각 포인트는 자기 확률로 터치 여부를 따로 정한다.
                repeat(groupRep) {
                    block.forEach { pi ->
                        val c = config.points[pi].chance
                        steps.add(pi to (c >= 100 || Random.nextInt(100) < c))
                        groups.add(gid)
                    }
                }
                i += block.size
            } else {
                steps.add(headPi to (head.chance >= 100 || Random.nextInt(100) < head.chance))
                groups.add(0) // 그룹이 아닌 단독 포인트
                i++
            }
        }
        cycleSteps = steps
        cycleGroups = groups
    }

    /** 전체 반복이 끝났을 때. 종결 포인트가 있으면 종결 패스를 시작하고 false, 끝이면 true. */
    private fun reachedEnd(): Boolean {
        if (!endingPass && endingIdx.isNotEmpty()) {
            endingPass = true
            setCycle(endingIdx)
            index = 0
            tapRepeat = 0
            pointStartAt = 0L
            return cycleSteps.isEmpty()
        }
        return true
    }

    /** 랜덤 딜레이: ms를 ±pct% 범위에서 무작위로 흔든다. 0이면 그대로. */
    private fun jitter(ms: Long, pct: Int): Long {
        if (pct <= 0 || ms <= 0) return ms
        val d = ms * pct / 100
        if (d <= 0) return ms
        // 0이 되면 앞뒤 터치가 맞붙어 두 손가락 터치로 인식될 수 있으므로 최소 1ms
        return (ms - d + Random.nextLong(2 * d + 1)).coerceAtLeast(1)
    }

    /**
     * 다음 동작 여러 개를 하나의 제스처로 묶어 보낸다. 터치마다 따로 보내면 생기는
     * 지연이 사라져 연타가 빨라진다. 정지가 늦어지지 않도록 묶음 길이는 BATCH_WINDOW_MS로 제한한다.
     * 예약 포인트는 차례가 되면 기본 순서 사이에 끼어들어 실행된다.
     */
    private fun dispatchBatch() {
        if (!running) return
        val epoch = runEpoch // 선점으로 새 실행이 시작되면 이 배치 체인은 멈춘다
        val seq = ++batchSeq
        val now = SystemClock.uptimeMillis()
        if (activeTimed < 0) activeTimed = dueTimer(now)
        if (activeTimed < 0 && mainIdx.isEmpty() && !endingPass) {
            // 기본 순서가 없고 예약 포인트만 있는 경우: 다음 예약 시각까지 기다린다
            val next = timerNext.minOrNull() ?: Long.MAX_VALUE
            if (next == Long.MAX_VALUE) {
                // 종결 포인트가 있으면 끝내기 전에 실행한다
                if (reachedEnd()) onRunDone("예약 동작을 모두 마쳤습니다") else dispatchBatch()
            } else {
                handler.postDelayed({
                    if (running && epoch == runEpoch && seq == batchSeq) dispatchBatch()
                }, (next - now).coerceIn(1, 1000))
            }
            return
        }
        if (activeTimed < 0 && mainResumeAt > now) {
            // 앞 포인트의 대기 시간이 아직 남았다: 끝날 때 또는 다음 예약 포인트 시각까지 기다린다
            val wake = minOf(mainResumeAt, timerNext.minOrNull() ?: Long.MAX_VALUE)
            handler.postDelayed({
                if (running && epoch == runEpoch && seq == batchSeq) dispatchBatch()
            }, wake - now)
            return
        }
        val wantStrokes = if (config.maxSpeed) MAX_BATCH_STROKES_FAST else MAX_BATCH_STROKES
        val maxStrokes = minOf(wantStrokes, GestureDescription.getMaxStrokeCount())
        val windowMs = if (config.maxSpeed) BATCH_WINDOW_FAST_MS else BATCH_WINDOW_MS
        // 최고 속도 모드에서는 누르는 시간을 짧게 눌러(상한 FAST_TAP_MS) 연타 속도를 끌어올린다
        val tapMs = if (config.maxSpeed) minOf(config.tapDurationMs, FAST_TAP_MS) else config.tapDurationMs
        val builder = GestureDescription.Builder()
        val highlights = mutableListOf<Pair<Long, Int>>()
        var t = 0L
        var steps = 0
        var strokes = 0
        var lastStrokeEnd = 0L
        var finished = false
        var swipeLead = 0L // 다음 묶음이 밀기로 시작하면, 그 앞에 둘 여유 시간
        var batchGroup = Int.MIN_VALUE // 이번 묶음이 담고 있는 그룹 번호 (첫 터치가 정해진다)
        var batchHasSwipe = false // 이번 묶음에 밀기가 들어 있는가 (진단 표시 + 가로채기 처리용)
        var backThisBatch = false // 이번 묶음이 뒤로가기(전역 동작)인가
        while (strokes < maxStrokes && (steps == 0 || t <= windowMs)) {
            // 예약 포인트만 있는 매크로에서 예약 실행이 끝나면 묶음을 마친다
            if (activeTimed < 0 && mainIdx.isEmpty() && !endingPass) break
            // 예약 포인트를 마쳤지만 기본 순서의 남은 대기 시간이 있으면 묶음을 마치고 기다린다
            if (activeTimed < 0 && steps > 0 && mainResumeAt > now + t) break
            // 이번 바퀴에 실행할 게 하나도 없으면(그룹이 모두 건너뜀 등) 바퀴만 넘긴다
            if (activeTimed < 0 && cycleSteps.isEmpty()) {
                cycle++
                if (endingPass || activeRepeat in 1..cycle) {
                    if (reachedEnd()) { finished = true; break }
                    continue // 종결 패스 시작됨
                }
                setCycle(mainIdx)
                t += config.loopDelayMs
                if (cycleSteps.isEmpty()) { t += 200L; break }
                continue
            }
            var breakAfter = false // 이번 동작을 넣은 뒤 묶음을 끊을지 (다른 위치로 넘어갈 때)
            val timed = activeTimed >= 0
            val pi = if (timed) activeTimed else cycleSteps[index].first
            val point0 = config.points[pi]
            // 그룹 경계에서 묶음을 끊는다: 한 그룹(과 그 반복)이 모두 끝난 뒤에야 다음 그룹이 시작되도록,
            // 이번 묶음에 담긴 그룹과 다른 그룹이 나오면 여기서 끊어 다음 묶음으로 넘긴다.
            val stepGroup = if (timed) -1 else cycleGroups.getOrElse(index) { 0 }
            if (strokes > 0 && stepGroup != batchGroup) break
            if (strokes == 0) batchGroup = stepGroup
            // (다른 위치 탭을 별개 제스처로 나누는 처리는 아래 breakAfter 로 통일)
            // 밀기(스크롤)는 앞의 터치와 섞이면 안 먹힐 수 있어, 단독 묶음으로 보낸다.
            // 또 바로 앞 동작 직후엔 화면이 안 정리돼 첫 밀기가 묻히므로, 밀기 앞에 여유를 둔다.
            if (point0.action != Action.TAP && strokes > 0) { swipeLead = SWIPE_LEAD_MS; break }
            val p = jitterTarget(pi, targets[pi])
            val point = config.points[pi]
            val path = Path().apply { moveTo(p[0], p[1]) }
            var destX = p[0]
            var destY = p[1]
            // 포인트가 자기 '누르는 시간'을 지정했으면(>0) 그 값을 쓴다(최고 속도 모드여도 존중).
            // 지정하지 않았으면(0) 전체 설정값(tapMs)을 따른다.
            val pointTapMs = if (point.tapDurationMs > 0) point.tapDurationMs else tapMs
            val duration = when (point.action) {
                // 랜덤 딜레이(randomPercent)는 누른 뒤 대기시간뿐 아니라 누르는 시간에도 적용한다 (최소 1ms)
                Action.TAP -> jitter(pointTapMs, point.randomPercent).coerceAtLeast(1L)
                Action.BACK -> pointTapMs // 뒤로가기는 제스처가 아니므로 짧게 잡는다
                else -> {
                    // 밀기: 시작점에서 정한 방향으로 이동 (화면 밖으로 나가지 않게 제한)
                    val d = dp(point.swipeDp).toFloat()
                    val (dx, dy) = when (point.action) {
                        Action.SWIPE_UP -> 0f to -d
                        Action.SWIPE_DOWN -> 0f to d
                        Action.SWIPE_LEFT -> -d to 0f
                        else -> d to 0f
                    }
                    destX = (p[0] + dx).coerceIn(1f, screenW - 1f)
                    destY = (p[1] + dy).coerceIn(1f, screenH - 1f)
                    path.lineTo(destX, destY)
                    // 시스템 제스처 최대 길이(60초)를 넘기면 예외로 앱이 죽는다
                    point.swipeMs.coerceIn(1L, GestureDescription.getMaxGestureDuration() - t)
                }
            }
            // 예약 포인트·시간반복 포인트는 매번 자기 확률로, 기본 순서는 정해진 값(cycleSteps)으로 터치 여부를 정한다.
            val doTap = if (timed || point.repeatSec > 0) point.chance >= 100 || Random.nextInt(100) < point.chance
                        else cycleSteps[index].second
            if (doTap && point.action == Action.BACK) {
                // 뒤로가기: 제스처가 아니라 전역 동작으로 수행한다. 단독 묶음으로 분리된다.
                backThisBatch = true
                highlights.add(t to pi)
            } else if (doTap) {
                // 밀기는 매끄러운 단일 제스처로 보낸다. (꾹 누르면 게임이 "길게 누르기"로
                // 인식해 스크롤이 아니라 선택이 되어버리므로, 멈춤 없이 끌어야 스크롤이 된다.)
                builder.addStroke(GestureDescription.StrokeDescription(path, t, duration))
                lastStrokeEnd = t + duration
                highlights.add(t to pi)
                strokes++
                if (point.action != Action.TAP) batchHasSwipe = true
            }
            steps++
            var gap = jitter(point.delayMs, point.randomPercent)
            if (timed) {
                // 예약 포인트도 반복 횟수만큼, 매번 대기 시간을 두고 실행한다
                timedRepeat++
                if (timedRepeat >= point.taps) {
                    timedRepeat = 0
                    finishTimerFire(pi)
                    // 같이 차례가 된 다음 예약 포인트를 번호 순서대로 바로 이어서 실행하고,
                    // 더 없으면 기본 순서로 돌아간다
                    activeTimed = dueTimer(now + t + duration + gap)
                    // 다음 예약 포인트가 다른 위치면 묶음을 끊어 단독 제스처로 보낸다
                    // (한 제스처에 묶이면 첫 터치의 화면 전환으로 둘째가 함께 취소돼 유실된다)
                    if (activeTimed >= 0 && config.splitDistinctTaps) {
                        val nxt = config.points[activeTimed]
                        if (nxt.x != point.x || nxt.y != point.y) {
                            gap = gap.coerceAtLeast(MIN_DISTINCT_TAP_MS)
                            breakAfter = true
                        }
                    }
                }
            } else {
                // 다음 터치 위치로 진행하고, 이번 터치 뒤의 대기 시간을 구한다
                tapRepeat++
                // 시간 기반 반복이면 정한 시간이 지날 때까지 이 포인트를 계속 누른다
                val advance = if (point.repeatSec > 0) {
                    if (pointStartAt == 0L) pointStartAt = now + t
                    (now + t) - pointStartAt >= point.repeatSec * 1000L
                } else {
                    tapRepeat >= point.taps
                }
                if (advance) {
                    tapRepeat = 0
                    pointStartAt = 0L
                    index++
                    if (index >= cycleSteps.size) {
                        index = 0
                        cycle++
                        if (endingPass || activeRepeat in 1..cycle) {
                            if (reachedEnd()) finished = true
                        } else {
                            gap += jitter(config.loopDelayMs, point.randomPercent)
                            setCycle(mainIdx)
                        }
                    }
                    // 다른 '위치'의 포인트로 넘어가면, 게임이 각 터치를 따로 인식하도록 최소 간격을 두고
                    // 이번 묶음을 여기서 끊어 '한 포인트 = 한 제스처'로 따로 보낸다.
                    // (첫 터치가 화면을 바꾸면 시스템이 그 제스처를 취소하는데, 둘째 터치가 같은 제스처에
                    //  묶여 있으면 함께 취소돼 안 눌리던 문제를 막는다. 같은 위치 연타는 그대로 빠르게 유지.)
                    if (!finished && config.splitDistinctTaps) {
                        val nextPi = cycleSteps.getOrNull(index)?.first
                        if (nextPi != null) {
                            val cur = config.points[pi]
                            val nxt = config.points[nextPi]
                            if (nxt.x != cur.x || nxt.y != cur.y) {
                                gap = gap.coerceAtLeast(MIN_DISTINCT_TAP_MS)
                                breakAfter = true
                            }
                        }
                    }
                }
            }
            t += duration + gap
            if (finished) break
            // 긴 대기 중에 예약 포인트 시각이 오면, 대기를 거기서 나눠 제때 실행하고 나머지 대기는 그 뒤에 이어간다
            // (예전에는 대기가 다 끝난 뒤에야 밀린 예약이 한꺼번에 실행됐다)
            if (!timed && gap > 100) {
                val nextTimer = timerNext.minOrNull() ?: Long.MAX_VALUE
                if (nextTimer < now + t) {
                    mainResumeAt = now + t
                    t = maxOf(t - gap + MIN_DISTINCT_TAP_MS, nextTimer - now)
                    break
                }
            }
            // 밀기를 넣었으면 여기서 묶음을 끝내 단독으로 보낸다
            if (point.action != Action.TAP) break
            // 다른 위치의 포인트로 넘어가면 여기서 묶음을 끊어 이 터치를 단독 제스처로 보낸다
            if (breakAfter) break
            // 예약 포인트 차례가 되면 묶음을 끊고 다음 묶음에서 실행한다
            if (!timed && dueTimer(now + t) >= 0) break
        }
        // 마지막으로 실제 실행한 동작이 끝난 뒤부터 이번 묶음이 끝날 때까지 남은 시간
        val waitAfter = t - lastStrokeEnd

        if (config.highlightRun && !config.maxSpeed) {
            highlights.forEach { (at, i) ->
                handler.postDelayed({
                    if (!running) return@postDelayed
                    // 바뀐 마커만 다시 칠한다 (포인트가 많아도 가볍게)
                    val prev = prevHighlight
                    if (prev != i && prev in markers.indices) {
                        markers[prev].view.background =
                            markerBackground(false, config.points[prev].scheduled, config.points[prev].ending)
                    }
                    if (i in markers.indices) {
                        markers[i].view.background =
                            markerBackground(true, config.points[i].scheduled, config.points[i].ending)
                    }
                    prevHighlight = i
                }, at)
            }
        }
        // 진단: 어떤 포인트가 실제로 발사되는지 번호를 띄운다 (문제 포인트 찾기용)
        if (config.swipeDebug) {
            highlights.forEach { (at, i) ->
                handler.postDelayed({ if (running) diag("탭 ${i + 1}번") }, at)
            }
        }
        val afterBatch = {
            if (!running) { /* 정지됨 */ }
            else if (epoch != runEpoch) diag("묶음중단: 선점됨(e$epoch→e$runEpoch)")
            else if (seq != batchSeq) { /* 워치독이 이미 이어 보냄 — 늦은 콜백은 무시 */ }
            else {
                updateInfo()
                if (finished) {
                    diag("반복 완료 → 종료판정")
                    onRunDone("반복 완료")
                } else {
                    dispatchBatch()
                }
            }
        }
        onFirstDispatch(gesture = strokes > 0)
        if (strokes == 0) {
            // 뒤로가기 묶음이면 전역 뒤로가기 동작을 수행한다 (제스처가 아님)
            if (backThisBatch) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                if (config.swipeDebug) swipeToast("뒤로가기 실행")
            }
            // 나머지(확률로 모두 건너뜀 등)는 시간만 흘려보낸다
            handler.postDelayed({ afterBatch() }, t)
            return
        }
        var nextGap = if (config.maxSpeed) waitAfter else waitAfter.coerceAtLeast(MIN_BATCH_GAP_MS)
        if (swipeLead > 0) nextGap = nextGap.coerceAtLeast(swipeLead)
        // 최고 속도 모드가 아니면, 실제 터치(정지 버튼)가 들어가도록 주기적으로 한 번 더 길게 쉰다
        if (!config.maxSpeed) {
            val nowMs = SystemClock.uptimeMillis()
            if (nowMs - lastBreatheAt >= BREATHE_EVERY_MS) {
                lastBreatheAt = nowMs
                nextGap = nextGap.coerceAtLeast(BREATHE_PAUSE_MS)
            }
        }
        // 시스템이 신호를 빠뜨리거나 취소가 생기기 시작하면(입력 처리가 밀리는 중) 잠시 숨 돌릴 틈을 둔다
        if (watchdogFires > 0 && SystemClock.uptimeMillis() - lastWatchdogAt < 120_000L) nextGap = nextGap.coerceAtLeast(30)
        var gSeq = -1
        val callback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                purgeGestureCallbacks(gSeq)
                if (!running) return
                dispatchFailSince = 0L
                doneCount++; consecCancel = 0; lastDoneAt = SystemClock.uptimeMillis()
                if (batchHasSwipe && config.swipeDebug) swipeToast("밀기 완료")
                handler.postDelayed({ afterBatch() }, nextGap)
            }

            override fun onCancelled(g: GestureDescription?) {
                purgeGestureCallbacks(gSeq)
                if (!running) return
                cancelCount++; consecCancel++
                if (consecCancel == 50) runLog("⚠ 제스처 취소 50번 연속 — 입력이 막혔을 수 있음 (간격을 늘려 재시도)")
                if (batchHasSwipe && config.swipeDebug) swipeToast("밀기 취소됨")
                // 제스처 취소는 사용자 터치뿐 아니라 게임의 입력 가로채기·화면 전환으로도 일어나므로
                // 이것으로 매크로를 멈추지 않는다 (오작동 방지). 화면 터치 정지는 감지층(catcher)이 담당한다.
                handler.postDelayed({ afterBatch() }, if (consecCancel >= 50) nextGap.coerceAtLeast(100) else nextGap)
            }
        }
        sentCount++
        lastDispatchAt = SystemClock.uptimeMillis()
        if (!dispatchGesture(builder.build(), callback, handler)) {
            // false = 접근성 서비스 연결이 끊긴 상태. 예전에는 이걸 무시하고 계속 돌아 '켜져 있는데 클릭이 전혀 안 되는' 멈춤이 됐다.
            val nowF = SystemClock.uptimeMillis()
            if (dispatchFailSince == 0L) { dispatchFailSince = nowF; runLog("🔌 제스처 전송 실패 시작 (dispatchGesture=false, 접근성 연결 이상 의심)") }
            if (nowF - dispatchFailSince > DISPATCH_FAIL_LIMIT_MS) {
                onGestureLinkLost()
                return
            }
            if (batchHasSwipe && config.swipeDebug) swipeToast("밀기 전송 실패")
            handler.postDelayed({ afterBatch() }, t.coerceAtLeast(16))
        } else {
            if (dispatchFailSince != 0L) runLog("🔌 제스처 전송 복구됨 (${(SystemClock.uptimeMillis() - dispatchFailSince) / 1000}초간 실패)")
            dispatchFailSince = 0L
            gSeq = currentGestureSeq()
        }
        // 워치독: 장시간 연타 중 시스템이 콜백(onCompleted/onCancelled)을 빠뜨리면 체인이 조용히 멈춘다.
        // 예상 시간 + 여유가 지나도 다음 묶음이 안 나갔으면 직접 이어 보낸다.
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        val wd = Runnable {
            if (running && epoch == runEpoch && seq == batchSeq) {
                diag("워치독: 콜백 유실 → 다음 묶음 강제 진행")
                watchdogFires++
                lastWatchdogAt = SystemClock.uptimeMillis()
                if (watchdogFires <= 5 || watchdogFires % 50 == 0) runLog("워치독 복구 #$watchdogFires (콜백 유실)")
                if (watchdogFires == 1) {
                    Toast.makeText(this, "클릭 신호가 끊겨 자동 복구했습니다 (다시 끊기면 접근성을 껐다 켜세요)", Toast.LENGTH_LONG).show()
                }
                afterBatch() // 마지막 묶음이었다면 한 바퀴 더 돌지 않고 끝낸다
            }
        }
        watchdogRunnable = wd
        // 복구가 잦을수록 여유를 늘린다: 느려진 에뮬레이터의 '늦은 완료'를 '유실'로 오해해 새 제스처로 끊어 버리면 오히려 취소가 늘어난다
        val margin = (GESTURE_WATCHDOG_MS * (1 + watchdogFires.coerceAtMost(4))).coerceAtMost(6000L)
        handler.postDelayed(wd, t + nextGap + margin)
    }

    /**
     * dispatchGesture 가 몇 초 넘게 계속 실패하면 접근성 서비스 연결이 끊긴 것이다.
     * 조용히 헛돌지 않고 원인을 남기고, 멈춘 뒤 다시 켜는 방법을 알려준다.
     */
    private fun onGestureLinkLost() {
        val min = (SystemClock.uptimeMillis() - runStartedAt) / 60_000
        Store.recordCrash(
            this,
            "제스처 전송이 ${DISPATCH_FAIL_LIMIT_MS / 1000}초 넘게 실패 → 접근성 연결 끊김 추정\n" +
                "실행 ${min}분 경과 · 워치독 복구 ${watchdogFires}회\n" +
                "안드로이드 ${Build.VERSION.SDK_INT} · ${Build.MANUFACTURER} ${Build.MODEL}"
        )
        lastStopReason = "접근성 연결 끊김(제스처 전송 3초 이상 실패)"
        stop()
        AutoEnable.notifyEnable(this, "접근성 연결이 끊겨 정지했습니다. 눌러서 '오토 클리커'를 껐다 다시 켜세요")
        Toast.makeText(this, "접근성 연결이 끊겨 정지했습니다 (접근성에서 껐다 켜세요)", Toast.LENGTH_LONG).show()
    }
}
