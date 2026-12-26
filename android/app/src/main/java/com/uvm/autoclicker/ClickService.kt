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
import android.graphics.Rect
import android.graphics.Region
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.view.inputmethod.EditorInfo
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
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
        /** 패널을 끄는 손잡이의 두께 */
        private const val HANDLE_DP = 14
        private const val NOTIF_CHANNEL = "autoclicker_run"
        private const val NOTIF_ID = 1001
        /** 화면이 바뀐 뒤 자리잡을 때까지 기다리는 시간 */
        private const val SCREEN_SETTLE_MS = 400L
        private const val CAPTURE_NOTIF_ID = 1003
        private const val ACTION_STOP = "com.uvm.autoclicker.STOP"
        /** 터치 감지층에서 터치 위치마다 비워 두는 구멍 크기 */
        private const val HOLE_DP = 24
        /** 화면 전체 감지층을 만든 뒤 터치를 받기 시작할 때까지 */
        private const val CATCHER_ON_MS = 60L
        private const val MAX_CATCHERS = 40
        /** 화면 작업이 이보다 오래 걸리면 실행 기록에 남긴다 */
        private const val SLOW_UI_MS = 300L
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
        const val FAST_TAP_MS = 5L
        /** 서로 다른 위치의 포인트로 넘어갈 때 두는 최소 간격(ms). 너무 빠르면 게임이 둘째 터치를 놓친다. */
        const val MIN_DISTINCT_TAP_MS = 35L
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
        /** 마지막 생존 신호가 이보다 오래됐으면(기기를 한참 꺼 둔 경우 등) 예약을 이어가지 않는다 */
        private const val RESUME_LIMIT_MS = 30 * 60_000L
        private const val MAX_RESUMES = 3
        private const val RESUME_STABLE_MS = 10 * 60_000L
        /** 타이머 화면에서 이 시간 안에 못 읽으면 실패로 본다 */
        private const val AUTO_READ_TIMEOUT_MS = 20_000L
        /** 숫자가 보이는데 글자 인식이 느린 기기면, 이만큼은 읽어 보고 / 길어도 여기까지만 기다린다 */
        private const val AUTO_READ_MIN_TRIES = 6
        private const val AUTO_READ_LIMIT_MS = 90_000L
        /** 읽어 둔 타이머까지 이만큼도 안 남았으면, 안 보이는 다른 타이머는 잠깐만 본다 */
        private const val HURRY_MS = 120_000L
        /** 두 타이머가 이 안에 끝나면 동시에 끝난 것으로 본다 (초 단위로 읽으므로 1초쯤 어긋난다) */
        private const val AUTO_SAME_MS = 1500L
        /** 잡아 둔 타이머: 이만큼 전에 알리고, 이보다 많이 늦었으면 실행하지 않고, 이만큼 안에 다음 타이머가 있으면 그대로 이어서 한다 */
        private const val BOOK_WARN_MS = 10_000L
        private const val BOOK_LATE_MS = 10 * 60_000L
        private const val BOOK_STAY_MS = 20_000L
        /** 안 떠 있던 타이머를 다시 보러 갔을 때, 이만큼 봐도 숫자가 없으면 아직 안 뜬 것으로 본다 */
        private const val AUTO_PEEK_MS = 5_000L
        private const val AUTO_NO_CYCLE_MS = 60_000L
        /** 평소 매크로 한 바퀴가 이보다 짧으면, 이만큼은 돌고 나서 타이머를 다시 보러 간다 */
        private const val AUTO_PEEK_GAP_MS = 30_000L
    }

    /** params 는 화면에서의 위치. touch 는 TouchRegion 을 못 쓰는 기기에서 누르기를 받는 투명한 창 */
    private class Marker(val view: TextView, val params: WindowManager.LayoutParams, val touch: View?)
    /** 모든 원을 함께 그리는 창. 원마다 창을 만들면 수십 개일 때 하나씩 늦게 나타난다 */
    private var board: FrameLayout? = null
    private var boardParams: WindowManager.LayoutParams? = null

    lateinit var wm: WindowManager
        private set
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
    private lateinit var mainGroup: LinearLayout
    /** '더보기'를 눌렀을 때 옆에 펼쳐지는 버튼들 */
    private lateinit var moreGroup: LinearLayout
    private lateinit var moreBtn: TextView
    /** 접었을 때 숨길 버튼들 */
    private var foldable: List<View> = emptyList()
    private var moreOpen = false
    private var minimized = false
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var playBtn: TextView
    private lateinit var infoText: TextView

    private var running = false

    // 화면 터치 감지층 조각들 (addTouchCatchers 참고)
    private val catchers = mutableListOf<View>()
    /** 감지층을 만들 때의 화면 크기 */
    private var catcherSize = 0 to 0
    /** 눈 버튼: 마커(매크로 포인트)를 화면에서 숨길지. 앱을 켤 때마다 기본값(보임)으로 시작한다. */
    private var markersHidden = false
    private var eyeBtn: TextView? = null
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
    /** 끝까지 마친 마지막 예약 번호 (-1 = 없음) */
    private var sessionDone = -1
    /** 앱이 죽었다가 이어서 실행한 횟수 */
    private var planResumes = 0

    // ---- 타이머 자동 세팅 상태
    private enum class AutoPhase(val label: String) {
        NONE(""), GO("이동"), READ("타이머 읽기"), BACK("복귀"), IDLE("대기"), WAIT("대기 장소로"), MAIN("본 매크로")
    }
    private var autoPhase = AutoPhase.NONE
    private var auto = AutoTimer()
    /** 단계가 바뀔 때마다 증가. 앞 단계에서 걸어 둔 작업이 늦게 와도 무시한다 */
    private var autoGen = 0
    /** 타이머가 끝나 본 매크로를 실행할 시각 (uptime), 모르면 0 */
    private var autoFireAt = 0L
    /** 읽어 둔 타이머별 종료 시각 (uptime, 0 = 모름), 지금 읽는 타이머, 지금 기다리는(또는 실행하는) 타이머 */
    private val autoFires = LongArray(2)
    private var autoReadIdx = 0
    private var autoIdx = 0
    private val target get() = auto.timers.getOrElse(autoIdx) { auto }
    /** 대기 장소까지 아직 더 돌려야 할 매크로들 */
    private var autoRouteLeft: List<String> = emptyList()
    private var autoTries = 0
    /** 복귀 매크로가 끝난 뒤 할 일: true = 본 매크로 시각까지 대기, false = 처음부터 다시 */
    private var autoBackToIdle = false
    /** 대기 중 매크로를 바퀴 단위로 끝내는 중인가, 한 바퀴 예상 시간, 시작한 시각 */
    private var idleByCycle = false
    private var idleOneMs = 0L
    private var idleStartedAt = 0L
    /** 바퀴 단위로 돌다가 이제 대기 장소로 가기로 했는가 */
    private var idleCut = false
    /** 안 떠 있는 타이머가 있어, 지금 도는 대기 중 매크로가 끝나면 다시 읽으러 갈 것인가 / 지금 다시 읽으러 간 것인가 */
    private var autoPeek = false
    private var autoPeeking = false
    /** 다시 읽으러 다녀오는 동안 이어 갈, 평소 매크로 안 예약 포인트들의 다음 시각과 끝 시각 (null = 처음부터) */
    private var idleTimers: Pair<LongArray, LongArray>? = null
    /** 이번에 숫자가 없어서가 아니라 화면을 캡처하지 못해서 못 읽었는가 */
    private var autoReadBroken = false
    /** 타이머 하나를 읽는 데 넉넉히 잡을 시간. 느린 기기에서 더 걸린 적이 있으면 그만큼 늘린다 */
    private var autoReadMs = AUTO_READ_TIMEOUT_MS
    /** 본 매크로를 한 번이라도 마쳤는가 */
    private var autoMained = false
    /** 시험 실행: 이동 → 읽기까지만 하고 결과를 보여준다 */
    private var autoTest = false
    private var recorder: Recorder? = null
    private var regionPicker: RegionPicker? = null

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
            // 한동안 잘 돌았으면 '계속 꺼짐'이 아니다: 몇 시간에 한 번씩 꺼져도 끝까지 이어가게 횟수를 새로 센다
            if (planResumes > 0 && now - runStartedAt >= RESUME_STABLE_MS) { planResumes = 0; persistPlan() }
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
    /** 이번 바퀴에 실행할 순서 (반복 구간이 반영되어 있다) */
    private var order = RunOrder.EMPTY
    /** 확률을 이미 정한 단계와 그 결과. 한 단계(연속 횟수 전체)는 한 번만 정한다. */
    private var rolledIndex = -1
    private var rolledTap = true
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

    /** 앱이 지난번에 왜 꺼졌는지 시스템이 남긴 기록을 실행 기록에 옮긴다 (안드로이드 11부터, 한 번씩만). */
    private fun logLastExit() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = getSystemService(android.app.ActivityManager::class.java) ?: return
            val e = am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return
            if (e.timestamp <= Store.lastExitSeen(this)) return
            Store.setLastExitSeen(this, e.timestamp)
            val why = when (e.reason) {
                android.app.ApplicationExitInfo.REASON_ANR -> "응답 없음(ANR)"
                android.app.ApplicationExitInfo.REASON_CRASH -> "앱 오류"
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "네이티브 오류"
                android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "메모리 부족"
                android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "자원을 너무 많이 써서 시스템이 종료"
                android.app.ApplicationExitInfo.REASON_SIGNALED -> "시스템이 강제 종료(신호 ${e.status})"
                android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "사용자·시스템 설정에서 종료"
                android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "사용자 전환으로 종료"
                android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "앱이 스스로 종료"
                else -> "기타(${e.reason})"
            }
            val at = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(e.timestamp))
            runLog("🧾 지난번 꺼진 이유: $why · $at · 메모리 ${e.pss / 1024}/${e.rss / 1024}MB · ${e.description ?: ""}")
        } catch (_: Throwable) {}
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        installCrashRecorder()
        try {
            val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Throwable) { "?" }
            if (Store.wasRunning(this)) {
                resumePlan = Store.loadPlan(this)?.takeIf { System.currentTimeMillis() - Store.lastAlive(this) in 0..RESUME_LIMIT_MS }
                val la = Store.lastAlive(this)
                val laTxt = if (la > 0) java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(la)) else "알 수 없음"
                Store.appendRunLog(this, "⚠ 이전 실행이 정상 정지 없이 끊김(앱 강제종료·메모리 부족·재부팅·시스템 정리 의심). 마지막 생존 신호: $laTxt")
                Store.markRunning(this, false)
            } else Store.clearPlan(this) // 정상으로 끝났는데 남아 있는 옛 계획은 버린다
            logLastExit()
            Store.appendRunLog(this, "🔌 접근성 서비스 연결됨 (앱 v$ver, 안드로이드 ${Build.VERSION.RELEASE}/SDK ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL}, pid ${android.os.Process.myPid()})")
        } catch (_: Throwable) {}
        // 접근성 켤 때 어디서든 예외가 나면 서비스가 죽어 접근성이 자동으로 꺼진다.
        // 오류를 기록해 설정 화면에서 읽을 수 있게 하고, 서비스는 살려 둔다(진단용).
        try {
            instance = this
            wm = getSystemService(WINDOW_SERVICE) as WindowManager
            getSystemService(NotificationManager::class.java)?.cancel(7001) // 업데이트 후 '접근성 켜기' 안내 제거
            config = Store.load(this)
            Store.fitToScreen(this, config)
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
            booking = Store.loadBooking(this)?.takeIf { config.keepTimers }
            booking?.let { runLog("⏰ 잡아 둔 타이머 이어서 기다림: ${bookText()?.replace('\n', ' ')}"); planBooking(); keepAwakeForBooking() }
            offerResume()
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

    private var resumePlan: RunPlan? = null

    /** 실행 중 앱이 죽었다가 다시 연결됐으면, 잠시 뒤 남은 예약을 이어서 실행한다. */
    private fun offerResume() {
        val plan = resumePlan ?: return
        resumePlan = null
        if (!config.autoResume || !License.isApproved(this)) { Store.clearPlan(this); return }
        if (plan.resumes >= MAX_RESUMES) {
            runLog("↩ 이어서 실행하면 계속 꺼져서 더 이상 이어가지 않음 (${plan.resumes}번 시도)")
            Store.clearPlan(this)
            return
        }
        Toast.makeText(this, "앱이 꺼졌다 켜졌습니다. 5초 뒤 남은 예약을 이어서 실행합니다 (볼륨 키로 취소)", Toast.LENGTH_LONG).show()
        Store.markRunning(this, true) // 기다리는 5초 사이에 또 꺼져도 다음에 이어갈 수 있게
        resumeSoon(plan)
    }

    private var pendingResume: Runnable? = null

    /** 사용자가 직접 시작하거나 다른 매크로를 불러오면 이어하기를 그만둔다 (멈춘 뒤 혼자 다시 시작하지 않게). */
    private fun cancelResume() {
        pendingBack?.let { uiHandler.removeCallbacks(it) }
        pendingBack = null
        uiHandler.removeCallbacks(pendingResume ?: return)
        pendingResume = null
        Store.markRunning(this, false)
        Store.clearPlan(this)
    }

    private fun resumeSoon(plan: RunPlan) {
        val task = Runnable {
            pendingResume = null
            if (running || panel == null) return@Runnable
            // 녹화·위치 지정·설정 창을 쓰는 중이면 끝날 때까지 미룬다 (편집 중인 내용과 섞이지 않게)
            if (recorder != null || regionPicker != null || dialogs.any { it.get()?.isShowing == true }) { resumeSoon(plan); return@Runnable }
            val next = RunPlan(plan.auto, plan.sessions, plan.fireAt, plan.doneIdx, plan.resumes + 1)
            Store.markRunning(this, false) // 실제로 시작되면 다시 켜진다
            runLog("↩ 남은 예약 이어서 실행 (${next.resumes}번째)")
            if (plan.auto) startAuto(test = false, resumes = next.resumes) else start(next)
        }
        pendingResume = task
        uiHandler.postDelayed(task, 5000)
    }

    /** 지금 예약 진행 상황을 저장한다 (앱이 죽었을 때 이어하기용). */
    private fun persistPlan() {
        // 잡아 둔 타이머를 실행하는 중이면 남기지 않는다 (지금 매크로의 예약이 아니고, 남은 타이머는 따로 저장돼 있다)
        if (autoTest || detached != null) return
        Store.savePlan(this, currentPlan())
    }

    private fun currentPlan(): RunPlan {
        val up = SystemClock.uptimeMillis()
        val wall = System.currentTimeMillis()
        val fire = LongArray(sessionFireAt.size) { if (sessionFireAt[it] == Long.MAX_VALUE) 0L else wall + (sessionFireAt[it] - up) }
        return RunPlan(autoPhase != AutoPhase.NONE, scheduleSessions, fire, sessionDone, planResumes)
    }

    /** 안드로이드 10: 화면 캡처 전에 포그라운드 서비스로 올린다. */
    fun startCaptureForeground() {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(CAPTURE_NOTIF_ID, buildRunNotification("몬워클리커", "타이머 읽기용 화면 캡처 허용됨"), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        }
    }

    /** 정지해도 지워지지 않는 지연 작업 */
    fun postUi(delay: Long, f: () -> Unit) { uiHandler.postDelayed({ f() }, delay) }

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
        if ((running || pendingResume != null || pendingBack != null) && event?.action == android.view.KeyEvent.ACTION_DOWN &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            lastStopReason = "볼륨 키"
            stop()
            Toast.makeText(this, "볼륨 키로 정지했습니다", Toast.LENGTH_SHORT).show()
        }
        return false
    }

    /** 메모리가 모자라 앱이 꺼지기 직전인지 기록한다 (패널이 저절로 꺼지는 원인 확인용) */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level != android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL && level != android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) return
        val now = SystemClock.uptimeMillis()
        if (lastTrimAt != 0L && now - lastTrimAt < 60_000L) return
        lastTrimAt = now
        runLog("⚠ 기기 메모리 부족 신호($level) ${memDetail()}")
    }
    private var lastTrimAt = 0L

    /** 설정의 '디버깅 로그 복사'에 넣는 지금 상태 */
    fun debugState(): String =
        "패널=${if (panel == null) "꺼짐" else if (panel?.visibility == View.VISIBLE) "보임" else "숨김"} 원=${if (markersHidden) "숨김" else "보임"} 실행 중=$running 타이머 단계=$autoPhase\n${memDetail()}"

    override fun onUnbind(intent: Intent?): Boolean {
        Store.appendRunLog(this, "🔌 접근성 서비스 연결 해제됨(onUnbind) — 접근성이 꺼졌거나 시스템이 끊음")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Store.appendRunLog(this, "🔌 접근성 서비스 종료(onDestroy)")
        try { unregisterReceiver(stopReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(volumeReceiver) } catch (_: Exception) {}
        uiHandler.removeCallbacks(bookTick)
        booking = null // 저장된 것은 남겨 두어 다시 켜지면 이어서 기다린다
        hideRunNotification()
        try { if (::wm.isInitialized) hidePanel() } catch (_: Exception) {}
        ScreenReader.release()
        ScreenReader.closeRecognizers()
        instance = null
        super.onDestroy()
    }

    // --------------------------------------------------------------- public
    val isPanelShown get() = panel != null

    fun showPanel() {
        if (panel != null) return
        runLog("▣ 패널 켬 (포인트 ${config.points.size}개)")
        buildPanel()
        addBarProbes()
        Store.fitToScreen(this, config)
        rebuildMarkers()
        screenChanged()
    }

    fun hidePanel() {
        if (panel != null) runLog("▢ 패널 끔")
        if (booking != null) {
            clearBooking("패널을 닫음")
            Toast.makeText(this, "잡아 둔 타이머도 지웠습니다", Toast.LENGTH_SHORT).show()
        }
        stop()
        recorder?.close(null)
        regionPicker?.close(null)
        removeMarkers()
        removeBoard()
        scheduleView?.let { v -> try { wm.removeView(v) } catch (_: Exception) {} }
        scheduleView = null
        scheduleParams = null
        hideMemView()
        removeBarProbes()
        panel?.let { wm.removeView(it) }
        panel = null
    }

    /** SettingsActivity에서 설정이 바뀌었을 때 호출. */
    fun reload() {
        stop()
        config = Store.load(this)
        Store.fitToScreen(this, config)
        deletedStack.clear() // 설정을 새로 읽으면 포인트 객체가 바뀌어 예전 되돌리기가 맞지 않는다
        removeDiag() // 설정 저장/새로고침 때 진단 상자를 없앤다 (다음 실행에서 진단 켜져 있으면 다시 뜸)
        if (panel != null) rebuildMarkers()
    }

    /** 화면 밖으로 나간 포인트를 화면 안으로 끌어온다. 옮긴 개수 반환. */
    fun rescueOffscreenPoints(): Int {
        if (running) return -1
        val moved = Store.fitToScreen(this, config).clamped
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
        screenChanged()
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
    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun overlayParams(x: Int, y: Int) = WindowManager.LayoutParams(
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
    fun makeDraggable(
        touchView: View,
        window: View,
        params: WindowManager.LayoutParams,
        onTap: () -> Unit = {},
        onDragEnd: () -> Unit = {},
        onMove: () -> Unit = {},
        place: () -> Unit = { wm.updateViewLayout(window, params) },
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
                        place()
                        onMove()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) onDragEnd() else onTap()
            }
            true
        }
    }

    /** 아이콘 아래에 작은 글씨로 기능 이름을 붙인 패널 버튼. */
    private fun panelButton(icon: Int, label: String, onClick: () -> Unit) = TextView(this).apply {
        textSize = 9.5f
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        setTextColor(Color.parseColor("#DCE3F5"))
        val r = dp(12).toFloat()
        background = Ui.ripple(null, r, 0x33FFFFFF)
        setPadding(0, dp(2), 0, dp(2))
        setBtn(this, icon, label)
        setOnClickListener { onClick() }
    }

    private fun setBtn(v: TextView, icon: Int, label: String) {
        val d = getDrawable(icon)?.mutate()
        d?.setTint(Color.WHITE)
        val size = dp(18)
        d?.setBounds(0, 0, size, size)
        v.setCompoundDrawables(null, d, null, null)
        v.compoundDrawablePadding = dp(1)
        v.text = label
        v.contentDescription = label
    }

    private fun playBackground(stop: Boolean) = dp(13).toFloat().let { r ->
        Ui.ripple(Ui.round(if (stop) Ui.RED else Ui.ACCENT, r), r, 0x44FFFFFF)
    }

    private fun buildPanel() {
        expandedView = LinearLayout(this).apply {
            background = Ui.round(Ui.PANEL, dp(13).toFloat(), 0x26FFFFFF, dp(1))
            setPadding(dp(2), dp(1), dp(2), dp(2))
        }
        mainGroup = LinearLayout(this)
        moreGroup = LinearLayout(this).apply { visibility = View.GONE }
        moreOpen = false

        // 끌어서 옮기는 손잡이 (짧은 막대)
        val handle = TextView(this).apply {
            text = "⠿"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Ui.PANEL_SUB)
        }
        handleView = handle
        playBtn = panelButton(R.drawable.ic_play, "시작") { toggle() }
        playBtn.background = playBackground(false)
        playBtn.setTextColor(Color.WHITE)
        // 연타 중 정지 버튼이 더 잘 먹히도록, 실행 중에는 누르는 순간(ACTION_DOWN) 바로 멈춘다
        playBtn.setOnTouchListener { _, e ->
            if (running && e.actionMasked == MotionEvent.ACTION_DOWN) {
                lastStopReason = "패널의 정지 버튼"
                stop()
                bookToast("정지했습니다")
                true
            } else {
                false
            }
        }
        infoText = TextView(this).apply {
            textSize = 9.5f
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Ui.PANEL_SUB)
        }
        // 예약 세션 목록 표시 — 패널과 별개의 오버레이 창으로 띄워 패널 크기에 영향 주지 않는다.
        val schedView = TextView(this).apply {
            textSize = 10f
            gravity = Gravity.START
            setTextColor(Color.parseColor("#DCE3F5"))
            setLineSpacing(0f, 1.15f)
            maxWidth = dp(200)
            setPadding(dp(11), dp(8), dp(11), dp(9))
            background = Ui.round(Ui.PANEL, dp(14).toFloat(), 0x26FFFFFF, dp(1))
            visibility = View.GONE
        }
        scheduleView = schedView
        orientBtn = panelButton(R.drawable.ic_rotate, "가로로") { togglePanelOrientation() }
        timerBtn = panelButton(R.drawable.ic_clock, "타이머") { toggleTimers() }
        syncTimerBtn()
        // 눈 버튼처럼 실행 중에는 누르는 순간 처리해 '화면 터치 정지'로 새지 않게 한다
        timerBtn.setOnTouchListener { _, e ->
            if (running && e.actionMasked == MotionEvent.ACTION_DOWN) { toggleTimers(); true } else false
        }
        foldBtn = panelButton(R.drawable.ic_up, "접기") { setMinimized(!minimized) }
        val eye = panelButton(R.drawable.ic_eye, "숨기기") { toggleMarkersHidden() }
        eyeBtn = eye
        // 숨긴 채 패널을 닫았다 다시 열어도 버튼 글자가 실제 상태와 맞게 한다
        if (markersHidden) setBtn(eye, R.drawable.ic_eye_off, "보이기")
        // 실행 중에도 쓸 수 있게: 실행 중에는 누르는 순간 바로 토글하고 이벤트를 소비해
        // '화면 터치 정지'로 새지 않게 한다 (정지 버튼과 같은 방식).
        eye.setOnTouchListener { _, e ->
            if (running && e.actionMasked == MotionEvent.ACTION_DOWN) {
                toggleMarkersHidden()
                true
            } else {
                false
            }
        }
        val macro = panelButton(R.drawable.ic_folder, "매크로") { showMacroDialog() }
        val add = panelButton(R.drawable.ic_add, "추가") { addPoint() }
        val sched = panelButton(R.drawable.ic_clock, "예약") { showScheduleDialog() }
        moreBtn = panelButton(R.drawable.ic_more, "더보기") { setMoreOpen(!moreOpen) }
        // 접어도 손잡이·시작·숨기기·매크로·펼치기는 남는다
        foldable = listOf(add, sched, moreBtn, infoText)

        listOf(handle, playBtn, eye, macro, add, sched, moreBtn, foldBtn, infoText).forEach { mainGroup.addView(it) }
        listOf(
            panelButton(R.drawable.ic_remove, "삭제") { removeLastPoint() },
            panelButton(R.drawable.ic_undo, "되돌리기") { undoDelete() },
            panelButton(R.drawable.ic_repeat, "반복") { showRepeatDialog() },
            panelButton(R.drawable.ic_record, "녹화") { startRecording() },
            panelButton(R.drawable.ic_tune, "설정") { openSettings() },
            timerBtn,
            orientBtn,
            panelButton(R.drawable.ic_close, "닫기") { hidePanel() },
        ).forEach { moreGroup.addView(it) }
        expandedView.addView(mainGroup)
        expandedView.addView(moreGroup)

        panelParams = overlayParams(0, resources.displayMetrics.heightPixels / 5)
        // 패널을 끌면 예약 목록 오버레이도 같이 따라오게 한다
        lastOrientation = resources.configuration.orientation
        // 손잡이가 작으므로 맨 아래 상태 글자를 잡고 끌어도 옮겨진다
        for (grip in listOf(handle, infoText))
            makeDraggable(grip, expandedView, panelParams, onDragEnd = { refreshTouchCatchers() }, onMove = { positionScheduleView(); positionMemView() })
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

    private fun setMoreOpen(open: Boolean) {
        moreOpen = open
        moreGroup.visibility = if (open) View.VISIBLE else View.GONE
        moreBtn.background = if (open) Ui.ripple(Ui.round(0x26FFFFFF, dp(12).toFloat()), dp(12).toFloat(), 0x33FFFFFF)
        else Ui.ripple(null, dp(12).toFloat(), 0x33FFFFFF)
        keepPanelOnScreen()
    }

    /** 패널 크기가 바뀐 뒤 화면 밖으로 나가지 않게 하고, 붙어 다니는 표시들도 맞춘다. */
    private fun keepPanelOnScreen() {
        expandedView.post {
            if (panel == null) return@post
            val dm = resources.displayMetrics
            val x = panelParams.x.coerceIn(0, (dm.widthPixels - expandedView.width).coerceAtLeast(0))
            val y = panelParams.y.coerceIn(0, (dm.heightPixels - expandedView.height).coerceAtLeast(0))
            if (x != panelParams.x || y != panelParams.y) {
                panelParams.x = x
                panelParams.y = y
                wm.updateViewLayout(expandedView, panelParams)
            }
            positionScheduleView()
            positionMemView()
            refreshTouchCatchers()
        }
    }

    private lateinit var timerBtn: TextView

    private fun syncTimerBtn() {
        setBtn(timerBtn, R.drawable.ic_clock, if (config.showTimers) "시간숨김" else "시간보임")
        timerBtn.alpha = if (config.showTimers) 1f else 0.6f
    }

    /** 타이머 자동 안내와 남은 시간을 보이기/숨기기. 실행 중에도 쓸 수 있고, 매크로를 바꿔도 유지된다. */
    private fun toggleTimers() {
        val own = savedConfig ?: baseConfig ?: config
        config.showTimers = !config.showTimers
        own.showTimers = config.showTimers
        Store.save(this, own)
        syncTimerBtn()
        updateInfo()
        updateScheduleView()
        Toast.makeText(this, when {
            !config.showTimers -> "타이머 표시를 숨겼습니다 (타이머 기능은 그대로 동작합니다)"
            !running && !config.auto.enabled -> "타이머 표시를 켰습니다. 타이머 자동을 쓰는 매크로에서 보입니다"
            else -> "타이머 표시를 켰습니다"
        }, Toast.LENGTH_SHORT).show()
    }

    private fun togglePanelOrientation() {
        config.panelHorizontal = !config.panelHorizontal
        // 예약 세션 실행 중에는 config 가 세션 매크로로 바뀌어 있다. 그대로 저장하면 본 매크로와 예약이 지워진다.
        val own = savedConfig ?: baseConfig ?: config
        own.panelHorizontal = config.panelHorizontal
        Store.save(this, own)
        applyPanelOrientation()
        keepPanelOnScreen()
    }

    /** 패널을 세로(기본) 또는 가로로 배치한다. 더보기 버튼들은 그 옆에 한 줄 더 붙는다. */
    private fun applyPanelOrientation() {
        val horizontal = config.panelHorizontal
        // 안드로이드는 내용 크기 창을 먼저 폭 320dp로 재므로, 가로 배치는 그 안에 다 들어가야 글자가 안 깨진다
        val btnW = dp(if (horizontal) 36 else 38)
        val btnH = dp(35)
        val inner = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        expandedView.orientation = if (horizontal) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (group in listOf(mainGroup, moreGroup)) {
            group.orientation = inner
            group.gravity = if (horizontal) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                child.layoutParams = when (child) {
                    handleView -> if (horizontal) LinearLayout.LayoutParams(dp(HANDLE_DP), btnH) else LinearLayout.LayoutParams(btnW, dp(HANDLE_DP))
                    infoText -> if (horizontal) LinearLayout.LayoutParams(dp(36), btnH)
                    else LinearLayout.LayoutParams(btnW, LinearLayout.LayoutParams.WRAP_CONTENT)
                    else -> LinearLayout.LayoutParams(btnW, btnH)
                }
            }
        }
        // 세로일 때 더보기 줄은 손잡이 높이만큼 내려 버튼끼리 줄을 맞춘다
        moreGroup.setPadding(if (horizontal) dp(HANDLE_DP) else 0, if (horizontal) 0 else dp(HANDLE_DP), 0, 0)
        setBtn(orientBtn, R.drawable.ic_rotate, if (horizontal) "세로로" else "가로로")
    }

    /** 패널을 접거나 펼친다. 같은 버튼을 다시 누르면 반대로 동작. 마커 표시는 접기와 무관하게 눈 버튼 상태를 따른다. */
    private fun setMinimized(value: Boolean) {
        minimized = value
        foldable.forEach { it.visibility = if (value) View.GONE else View.VISIBLE }
        if (value) setMoreOpen(false)
        setBtn(foldBtn, if (value) R.drawable.ic_down else R.drawable.ic_up, if (value) "펼치기" else "접기")
        applyMarkerVisibility()
        keepPanelOnScreen()
    }

    /** 화면을 직접 누르는 대로 포인트를 만든다. */
    private fun startRecording() {
        if (running || recorder != null) return
        panel?.visibility = View.GONE
        setMarkersVisibility(View.GONE)
        scheduleView?.visibility = View.GONE
        Toast.makeText(this, "평소처럼 화면을 누르세요. 한 번 누르고 게임이 반응한 뒤 다음을 누르면 정확합니다", Toast.LENGTH_LONG).show()
        recorder = Recorder(this) { points ->
            recorder = null
            panel?.visibility = View.VISIBLE
            applyMarkerVisibility()
            if (!points.isNullOrEmpty()) askRecorded(points)
        }.also { it.start() }
    }

    private fun askRecorded(points: List<ClickPoint>) {
        fun finish(replace: Boolean, fresh: Boolean = false) {
            if (running) { Toast.makeText(this, "실행 중에는 바꿀 수 없습니다", Toast.LENGTH_LONG).show(); return }
            if (fresh) { // 앞 매크로의 예약·타이머·시간 반복이 남으면 ▶을 눌러도 녹화한 동작이 바로 실행되지 않는다
                config.sessions.clear()
                config.auto = AutoTimer()
                config.maxRunSeconds = 0
            }
            if (replace) {
                config.points.clear()
                config.currentMacro = ""
                config.repeat = 1
                deletedStack.clear()
            }
            Store.fitToScreen(this, config)
            Store.trimLoops(config.points)
            config.points.addAll(points)
            saveConfig()
            rebuildMarkers()
            Toast.makeText(this, if (replace) "${points.size}개로 새로 만들었습니다 (1회 반복). 매크로에서 저장하세요" else "${points.size}개를 뒤에 추가했습니다", Toast.LENGTH_LONG).show()
        }
        if (config.points.isEmpty()) { finish(true); return }
        overlayDialog(
            AlertDialog.Builder(dialogTheme)
                .setTitle("녹화한 동작 ${points.size}개")
                .setMessage("지금 화면의 포인트 ${config.points.size}개를 어떻게 할까요?\n'새로 바꾸기'는 지금 걸린 예약과 타이머 설정도 비웁니다.\n(저장해 둔 매크로는 바뀌지 않습니다)")
                .setPositiveButton("새로 바꾸기") { _, _ -> finish(true, fresh = true) }
                .setNeutralButton("뒤에 추가") { _, _ -> finish(false) }
                .setNegativeButton("버리기", null)
        ).show()
    }

    /** 눈 버튼: 마커(매크로 포인트)를 보이기/숨기기 토글. 실행 중에도 쓸 수 있다. */
    private fun toggleMarkersHidden() {
        markersHidden = !markersHidden && !settingsOnTop // 설정 화면 때문에 안 보이던 중이면 '보이기'로 동작한다
        if (!markersHidden) {
            showOverSettings = true
            if (!running) {
                if (Store.fitToScreen(this, config).moved) { saveConfig(); rebuildMarkers() }
                if (config.points.isEmpty()) Toast.makeText(this, "이 매크로에는 표시할 포인트가 없습니다", Toast.LENGTH_SHORT).show()
            }
        }
        applyMarkerVisibility()
    }

    /** 설정 화면 위에서도 원을 보이게 할지. 설정 화면이 떠 있을 때 매크로를 불러오거나 '보이기'를 누르면 켜진다. */
    private var showOverSettings = false

    /** 설정 화면을 보는 동안에는 원과 예약 안내가 글과 버튼을 가리지 않게 숨긴다 (실행 중에는 그대로) */
    private val settingsOnTop get() = !running && !showOverSettings && SettingsActivity.instance != null

    fun onSettingsVisibility() {
        showOverSettings = false
        if (panel != null && recorder == null && regionPicker == null) applyMarkerVisibility()
    }

    // ------------------------------------------------------------- 화면 바뀜(회전·해상도·홈버튼 줄)
    private val screenHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val screenCheck = Runnable { onScreenSettled() }
    private var barProbes: List<View> = emptyList()
    private val dialogs = ArrayList<java.lang.ref.WeakReference<AlertDialog>>()

    private fun screenChanged() {
        screenHandler.removeCallbacks(screenCheck)
        screenHandler.postDelayed(screenCheck, SCREEN_SETTLE_MS)
    }

    /**
     * 홈버튼 줄이 지금 보이는지 재는 두께 1px 투명 창 두 개 (가로줄·세로줄).
     * 시스템이 홈버튼 줄을 뺀 자리에 창을 놓아 주므로, 창 끝과 화면 끝의 차이가 홈버튼 줄 두께다.
     */
    private fun addBarProbes() {
        if (barProbes.isNotEmpty()) return
        val match = WindowManager.LayoutParams.MATCH_PARENT
        barProbes = listOf(match to 1, 1 to match).mapNotNull { (w, h) ->
            val v = View(this)
            val p = WindowManager.LayoutParams(
                w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = android.view.WindowInsets.Type.navigationBars()
            }
            v.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if (r - l != or - ol || b - t != ob - ot) screenChanged()
            }
            try { wm.addView(v, p); v } catch (_: Exception) { null }
        }
    }

    private fun removeBarProbes() {
        barProbes.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        barProbes = emptyList()
        screenHandler.removeCallbacks(screenCheck)
    }

    private fun measureBars() {
        val (row, col) = barProbes.takeIf { it.size == 2 } ?: return
        if (row.width <= 1 || col.height <= 1) return
        val (w, h) = Store.curScreen(this)
        val a = IntArray(2).also { row.getLocationOnScreen(it) }
        val b = IntArray(2).also { col.getLocationOnScreen(it) }
        Screens.visibleBars = intArrayOf(a[0].coerceAtLeast(0), (w - a[0] - row.width).coerceAtLeast(0), (h - b[1] - col.height).coerceAtLeast(0))
    }

    private fun onScreenSettled() {
        if (panel == null) return
        // 우리 창이 떠 있으면 게임이 숨겨 둔 홈버튼 줄이 잠깐 나온다. 닫힌 뒤에 잰다
        dialogs.removeAll { it.get()?.isShowing != true }
        if (dialogs.isNotEmpty() || recorder != null || regionPicker != null) { screenChanged(); return }
        measureBars()
        if (running) retarget() else if (Store.fitToScreen(this, config).moved) rebuildMarkers() else fitBoard()
    }

    /** 실행 중 화면이 바뀌면(게임이 켜지며 가로로 도는 등) 누를 위치와 원을 새 화면에 맞춘다. */
    private fun retarget() {
        fitBoard()
        if (catchers.isNotEmpty() && catcherSize != (screenW to screenH)) addTouchCatchers()
        if (targets.size != config.points.size) return
        val next = Screens.targets(config, Screens.current(this))
        if (next.indices.all { next[it].contentEquals(targets[it]) }) return
        targets = next
        markers.forEachIndexed { i, m ->
            val t = next.getOrNull(i) ?: return@forEachIndexed
            m.params.x = t[0].toInt() - markerPx / 2
            m.params.y = t[1].toInt() - markerPx / 2
            placeMarker(m)
        }
        runLog("화면이 바뀌어 누를 위치를 맞춤 (${Screens.current(this).label()})")
        if (catchers.isNotEmpty()) addTouchCatchers()
    }

    private fun applyMarkerVisibility() {
        // 마커 표시는 접기와 무관하게 눈 버튼(보이기/숨기기) 상태만 따른다.
        // (접어도 접기 전과 같은 상태가 유지된다.)
        val visible = !markersHidden && !settingsOnTop
        eyeBtn?.let { if (visible) setBtn(it, R.drawable.ic_eye, "숨기기") else setBtn(it, R.drawable.ic_eye_off, "보이기") }
        val covered = editDialog?.isShowing == true && markersOverEdit
        setMarkersVisibility(if (visible && !covered) View.VISIBLE else View.GONE)
        // 미리보기는 정지 상태에서 패널이 펼쳐져 있고, 숨기지 않았을 때만 보인다
        val pv = !running && !minimized && visible
        previewMarkers.forEach { it.visibility = if (pv) View.VISIBLE else View.GONE }
        val any = (visible && !covered && markers.isNotEmpty()) || (pv && previewMarkers.isNotEmpty())
        board?.let { b -> (if (any) View.VISIBLE else View.GONE).let { if (b.visibility != it) b.visibility = it } }
        updateScheduleView()
    }

    /** 눈 버튼이 '보이기'일 때, 걸어둔 예약 세션 목록(매크로·횟수/무한·시각)을 별도 오버레이로 보여준다. */
    private fun updateScheduleView() {
        val v = scheduleView ?: return
        // 실행 중에는 config가 세션 매크로로 바뀌어 config.sessions가 비므로, 시작 때 고정한 목록을 쓴다.
        val sessions = if (running && scheduleSessions.isNotEmpty()) scheduleSessions else config.sessions
        if (settingsOnTop) { v.visibility = View.GONE; return }
        if (recorder != null || regionPicker != null) { v.visibility = View.GONE; return }
        val booked = if (config.showTimers) bookText() else null
        val autoOn = if (running) autoPhase != AutoPhase.NONE else config.auto.enabled
        if (autoOn) {
            // 원을 숨겨도 타이머는 따로 볼 수 있게, 눈 버튼이 아니라 '시간숨김' 버튼만 따른다
            if (!config.showTimers) { v.visibility = View.GONE; return }
            val a = if (running) auto else config.auto
            fun line(p: AutoPhase, name: String) = (if (running && autoPhase == p) "▸ " else "   ") + p.label + (if (name.isEmpty()) "" else ": $name")
            v.text = listOfNotNull(
                booked,
                "타이머 자동",
                if (a.goMacro.isEmpty()) null else line(AutoPhase.GO, a.goMacro),
                line(AutoPhase.READ, if (a.timers.size > 1) "2개" else ""),
                if (a.backMacro.isEmpty()) null else line(AutoPhase.BACK, a.backMacro),
                line(AutoPhase.IDLE, a.idleRun?.ifEmpty { "이 매크로" } ?: ""),
            ).plus(a.timers.flatMapIndexed { i, t ->
                // 실행 중에는 지금 기다리는 타이머에만 ▸ 를 붙인다
                fun l(p: AutoPhase, name: String) = (if (running && autoPhase == p && i == autoIdx) "▸ " else "   ") + (if (a.timers.size > 1) "[${i + 1}] " else "") + p.label + ": $name"
                listOfNotNull(
                    if (t.leadSec > 0) l(AutoPhase.WAIT, a.waitRoute(i).lastOrNull() ?: "제자리") + " (${Ui.duration(t.leadSec * 1000.0)} 전" +
                        (if (t.waitAgain) "부터 ${if (t.waitUntilSec > 0) Ui.duration(t.waitUntilSec * 1000.0) + " 전" else "끝"}까지 ${Ui.duration(t.waitGapSec * 1000.0)}마다" else "") + ")" else null,
                    l(AutoPhase.MAIN, t.mainLabel) + (if (running && a.timers.size > 1 && autoFires[i] > 0L) " · " + Ui.hms((autoFires[i] - SystemClock.uptimeMillis()).coerceAtLeast(0) / 1000)
                        else if (running && a.timers.size > 1 && autoPhase == AutoPhase.IDLE && autoPeek) " · 아직 없음" else ""),
                )
            }).plus(listOfNotNull(
                if (running && autoFireAt > 0L) "본 매크로까지 " + Ui.hms((autoFireAt - SystemClock.uptimeMillis() + 999) / 1000) else null,
            )).joinToString("\n")
            v.visibility = View.VISIBLE
            positionScheduleView()
            return
        }
        if (markersHidden || sessions.isEmpty()) {
            v.text = booked ?: ""
            v.visibility = if (booked == null) View.GONE else View.VISIBLE
            if (booked != null) positionScheduleView()
            return
        }
        val sb = StringBuilder(if (booked == null) "예약" else "$booked\n예약")
        val now = SystemClock.uptimeMillis()
        sessions.forEachIndexed { i, s ->
            val name = s.macro.ifEmpty { "현재" }
            val cnt = if (s.repeats == 0) "무한" else "${s.repeats}회"
            // 실행 중에는 '몇 초 뒤'(남은 시간)를, 정지 중에는 설정한 시각(▶ 기준)을 보여준다.
            val timeStr = if (running && i < sessionFireAt.size) {
                val rem = sessionFireAt[i] - now
                when {
                    i == sessionIdx && startAt == 0L -> "실행 중"
                    sessionFireAt[i] == Long.MAX_VALUE -> if (i > sessionIdx) "앞 예약 뒤" else "건너뜀"
                    rem > 0 -> "${formatSec(((rem + 999) / 1000).toInt())} 뒤"
                    else -> "완료"
                }
            } else if (s.afterPrev) {
                if (s.startSec == 0) "끝나면 바로" else "끝나고 ${formatSec(s.startSec)}"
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
        var y = panelParams.y
        if (x + sw > dm.widthPixels) x = panelParams.x - sw - gap // 오른쪽이 넘치면 왼쪽
        if (x < 0) { // 양옆 모두 자리가 없으면 패널 버튼을 가리지 않게 아래(없으면 위)에 둔다
            x = panelParams.x
            val below = panelParams.y + (panel?.height ?: 0) + gap + (memView?.let { it.height + gap } ?: 0)
            y = if (below + sh <= dm.heightPixels) below else panelParams.y - sh - gap
        }
        val nx = x.coerceIn(0, (dm.widthPixels - sw).coerceAtLeast(0))
        val ny = y.coerceIn(0, (dm.heightPixels - sh).coerceAtLeast(0))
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
                active -> Color.parseColor("#CC12A97C")
                ending || endPhase -> Color.parseColor("#CC131A2B") // 종결 동작/종료 매크로는 검정
                scheduled -> Color.parseColor("#AA4F6BFF")
                else -> Color.parseColor("#AAF04452")
            }
        )
        setStroke(dp(1) + 1, 0xE6FFFFFF.toInt())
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
        var ec = 0
        config.points.forEachIndexed { i, p -> if (p.ending) { ec++; labels[i] = "종$ec" } }
        return labels
    }

    private fun markerText(label: String, point: ClickPoint): SpannableString {
        val n = label.length + 1
        if (point.loops.isNotEmpty()) {
            // 이 포인트에서 시작하는 반복 구간: "↻3개×10" (겹치면 바깥 것부터)
            val g = point.loops.take(2).joinToString("\n") { "↻${if (it.size > 1) "${it.size}개" else ""}×${it.times}" }
            return SpannableString("$label\n$g").apply { setSpan(RelativeSizeSpan(0.5f), n, length, 0) }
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
        val touch = if (TouchRegion.supported) null else View(this)
        val marker = Marker(view, params, touch)
        makeDraggable(
            touch ?: view, view, params,
            onTap = { editPoint(index) },
            onDragEnd = { savePositions(); board?.let { TouchRegion.refresh(it) } },
            place = { placeMarker(marker) },
        )
        view.translationX = params.x.toFloat()
        view.translationY = params.y.toFloat()
        board?.addView(view)
        touch?.let { wm.addView(it, params) }
        return marker
    }

    private fun placeMarker(m: Marker) {
        m.view.translationX = m.params.x.toFloat()
        m.view.translationY = m.params.y.toFloat()
        m.touch?.let { try { wm.updateViewLayout(it, m.params) } catch (_: Exception) {} }
    }

    /** 원을 그리는 창을 만들고, 이미 있으면 지금 화면 크기에 맞춘다. */
    private fun fitBoard() {
        refreshScreenSize()
        val b = board
        val old = boardParams
        if (b != null && old != null) {
            if (old.width == screenW && old.height == screenH) return
            old.width = screenW
            old.height = screenH
            wm.updateViewLayout(b, old)
            TouchRegion.refresh(b)
            return
        }
        val params = overlayParams(0, 0).apply {
            width = screenW
            height = screenH
            if (!TouchRegion.supported) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        val view = FrameLayout(this)
        TouchRegion.install(view) {
            Region().apply {
                markers.forEach { m -> if (m.view.visibility == View.VISIBLE) op(m.params.x, m.params.y, m.params.x + markerPx, m.params.y + markerPx, Region.Op.UNION) }
            }
        }
        view.visibility = View.GONE
        wm.addView(view, params)
        board = view
        boardParams = params
    }

    private fun removeBoard() {
        board?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        board = null
        boardParams = null
    }

    /** 원을 한꺼번에 보이거나 숨긴다. */
    private fun setMarkersVisibility(v: Int) {
        markers.forEach { m ->
            m.view.visibility = v
            m.touch?.visibility = if (running) View.GONE else v
        }
        board?.let { TouchRegion.refresh(it) }
    }

    /** 시/분/초 입력 줄과, 그 값을 초로 읽는 함수(잘못된 값이면 null). */
    private fun hmsRow(c: Context, totalSec: Int): Pair<LinearLayout, () -> Int?> {
        val fields = listOf(totalSec / 3600 to "시간", totalSec / 60 % 60 to "분", totalSec % 60 to "초")
            .map { (v, unit) -> Ui.numberField(c, v) to unit }
        val read = {
            val v = fields.map { it.first.text.toString().ifBlank { "0" }.toIntOrNull() }
            if (v.any { it == null || it < 0 }) null else Store.hmsToSec(v[0]!!, v[1]!!, v[2]!!)
        }
        fun show(sec: Int) = listOf(sec / 3600, sec / 60 % 60, sec % 60).forEachIndexed { i, v -> fields[i].first.setText(v.toString()) }
        fun add(sec: Int): () -> Unit = { show(Store.hmsToSec(0, 0, read() ?: 0).let { (it.toLong() + sec).coerceAtMost(366L * 24 * 3600).toInt() }) }
        val row = Ui.column(c).apply {
            addView(Ui.row(c).apply {
                fields.forEach { (e, unit) ->
                    addView(e, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Ui.text(c, unit, 13f, Ui.SUB).apply { setPadding(dp(4), 0, dp(8), 0) })
                }
            })
            addView(Ui.quickRow(c, listOf("+10초" to add(10), "+1분" to add(60), "+10분" to add(600), "+1시간" to add(3600), "0으로" to { show(0) })), Ui.wide(dp(6)))
        }
        return row to read
    }

    /**
     * 입력 창을 띄운다. '저장'을 눌렀을 때 onSave 가 오류 문구를 돌려주면 창을 닫지 않고 알려준다
     * (잘못된 값 하나 때문에 입력한 내용이 모두 사라지지 않게).
     */
    private fun showForm(title: String, content: View, save: String = "저장", neutral: Pair<String, (AlertDialog) -> Unit>? = null, onSave: () -> String?): AlertDialog {
        val c = dialogTheme
        // 입력칸 바깥을 누르면 키보드를 닫아 '저장' 버튼이 보이게 한다
        content.isFocusableInTouchMode = true
        content.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(content.windowToken, 0)
            content.requestFocus()
        }
        content.setPadding(dp(22), dp(6), dp(22), dp(10))
        val dialog = overlayDialog(
            AlertDialog.Builder(c)
                .setTitle(title)
                .setView(ScrollView(c).apply { addView(content) })
                .setPositiveButton(save, null)
                .setNegativeButton("취소", null)
                .apply { if (neutral != null) setNeutralButton(neutral.first, null) }
        )
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val error = if (running) "실행 중에는 바꿀 수 없습니다" else onSave()
            if (error == null) dialog.dismiss() else Toast.makeText(this, error, Toast.LENGTH_LONG).show()
        }
        if (neutral != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { neutral.second(dialog) }
        return dialog
    }

    /** 누르면 목록에서 고르는 칸 */
    private fun pickerButton(c: Context, items: () -> List<Pair<String, String>>, initial: String, title: String, onPick: (String) -> Unit): TextView {
        fun nameOf(v: String) = items().firstOrNull { it.first == v }?.second ?: "$v (없음)"
        return Ui.text(c, nameOf(initial) + "  ▾", 14f).apply {
            background = Ui.ripple(Ui.round(Ui.FIELD, dp(10).toFloat()), dp(10).toFloat())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minHeight = dp(42)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                val list = items()
                overlayDialog(
                    AlertDialog.Builder(c).setTitle(title)
                        .setItems(list.map { it.second }.toTypedArray()) { _, i -> text = list[i].second + "  ▾"; onPick(list[i].first) }
                ).show()
            }
        }
    }

    /** 마커를 탭하면 그 포인트의 동작·시간·횟수를 바꾸는 창을 띄운다. */
    private fun editPoint(index: Int) {
        if (running || index !in config.points.indices) return
        // 정지 직후 남은 자동 터치가 마커에 닿은 경우는 무시
        if (SystemClock.uptimeMillis() - stoppedAt < STOP_GRACE_MS) return
        val point = config.points[index]
        val c = dialogTheme
        var action = point.action
        val delay = Ui.MsField(c, point.delayMs)
        val taps = Ui.numberField(c, point.taps)
        val tapDur = Ui.numberField(c, point.tapDurationMs)
        val random = Ui.numberField(c, point.randomPercent)
        val chance = Ui.numberField(c, point.chance)
        val repeatSec = Ui.numberField(c, point.repeatSec)
        val swipeDist = Ui.numberField(c, point.swipeDp)
        val swipeMs = Ui.numberField(c, point.swipeMs)
        val allDelay = Ui.check(c, "모든 포인트에 같은 대기 시간 적용", false)
        val (startRow, readStart) = hmsRow(c, point.startSec)
        val (intervalRow, readInterval) = hmsRow(c, point.intervalSec)
        val (durationRow, readDuration) = hmsRow(c, point.durationSec)

        // 밀기 거리/시간 칸은 밀기일 때만, 누르는 시간은 터치일 때만 보인다
        val swipeBox = Ui.column(c).apply {
            addView(Ui.stepRow(c, "밀기 거리 (dp)", swipeDist, 50, 10))
            addView(Ui.stepRow(c, "밀기 시간 (ms)", swipeMs, 50, 50, 59_000))
            addView(Ui.hint(c, "화면 높이는 보통 700~900dp입니다. 시간이 길수록 천천히 정확하게 밀립니다."))
        }
        val tapDurRow = Ui.stepRow(c, "누르는 시간 (ms)\n0 = 기본값", tapDur, 10, 0, 2000)
        fun syncAction() {
            swipeBox.visibility = if (action != Action.TAP && action != Action.BACK) View.VISIBLE else View.GONE
            tapDurRow.visibility = if (action == Action.TAP) View.VISIBLE else View.GONE
        }
        val actionBtn = pickerButton(c, { Action.entries.map { it.name to it.label } }, action.name, "동작") {
            action = Action.valueOf(it)
            syncAction()
        }
        syncAction()

        val scheduleBox = Ui.column(c).apply {
            addView(Ui.label(c, "▶을 누르고 이만큼 뒤에 처음 실행")); addView(startRow)
            addView(Ui.label(c, "반복 간격 (0 = 한 번만)")); addView(intervalRow)
            addView(Ui.label(c, "반복 기간 (0 = 끝날 때까지)")); addView(durationRow)
            visibility = if (point.scheduled) View.VISIBLE else View.GONE
        }
        val (endingRow, endingSw) = Ui.switchRow(c, "종결 동작", "순서에서 빠지고, 전체 반복이 끝난 뒤 한 번 실행", point.ending)
        val (schedRow, schedSw) = Ui.switchRow(c, "예약 실행", "순서에서 빠지고, 정한 시간에 끼어들어 실행", point.scheduled)
        schedSw.setOnCheckedChangeListener { _, on -> scheduleBox.visibility = if (on) View.VISIBLE else View.GONE }
        val advanced = Ui.column(c).apply {
            addView(Ui.stepRow(c, "실행 확률 (%)", chance, 10, 0, 100))
            addView(Ui.stepRow(c, "횟수 대신 시간으로 (초)\n0 = 횟수 사용", repeatSec, 5))
            addView(endingRow)
            addView(schedRow)
            addView(scheduleBox)
            // 이미 쓰고 있는 고급 설정이 있으면 펼친 상태로 연다
            visibility = if (point.scheduled || point.ending || point.chance < 100 || point.repeatSec > 0 || point.randomPercent > 0) View.VISIBLE else View.GONE
        }
        val toggle = Ui.text(c, "", 14f, Ui.ACCENT, true).apply {
            setPadding(0, dp(14), 0, dp(8))
            fun sync() { text = if (advanced.visibility == View.VISIBLE) "고급 설정 접기 ▴" else "고급 설정 (랜덤 · 확률 · 예약 · 종결) ▾" }
            sync()
            setOnClickListener { advanced.visibility = if (advanced.visibility == View.VISIBLE) View.GONE else View.VISIBLE; sync() }
        }

        var dialog: AlertDialog? = null
        val order = Ui.numberField(c, index + 1)
        fun title() {
            val at = config.points.indexOfFirst { it === point }
            dialog?.setTitle("${at + 1}번 포인트")
            order.setText("${at + 1}")
        }
        /** 이 포인트를 to(0부터)번째로 한 번에 옮긴다. 사이에 있던 포인트들은 한 칸씩 밀린다. */
        fun moveTo(to: Int) {
            val at = config.points.indexOfFirst { it === point }
            val t = to.coerceIn(0, config.points.lastIndex)
            if (running || at < 0 || at == t) { title(); return }
            Store.movePoint(config.points, at, t)
            saveConfig()
            rebuildMarkers()
            title()
        }
        fun moveBy(d: Int) = moveTo(config.points.indexOfFirst { it === point } + d)
        /** 순서 칸에 적은 번호 (0부터). 범위를 벗어나면 null */
        fun wanted() = order.text.toString().toIntOrNull()?.minus(1)?.takeIf { it in config.points.indices }
        val badOrder = "순서는 1~${config.points.size}번으로 입력하세요"
        fun moveToWanted() {
            val from = config.points.indexOfFirst { it === point }
            val to = wanted() ?: run { Toast.makeText(this, badOrder, Toast.LENGTH_LONG).show(); return }
            moveTo(to)
            if (from != to) Toast.makeText(this, "${from + 1}번을 ${to + 1}번으로 옮겼습니다", Toast.LENGTH_SHORT).show()
        }
        order.setOnEditorActionListener { _, _, _ -> moveToWanted(); true }
        val orderRow = Ui.column(c).apply {
            if (config.points.size > 1) {
                addView(Ui.row(c).apply {
                    setPadding(0, dp(8), 0, 0)
                    addView(Ui.text(c, "순서 (1~${config.points.size})", 14f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(order, LinearLayout.LayoutParams(dp(70), LinearLayout.LayoutParams.WRAP_CONTENT))
                    addView(Ui.text(c, "번으로", 13f, Ui.SUB).apply { setPadding(dp(6), 0, dp(8), 0) })
                    addView(Ui.button(c, "이동") { moveToWanted() }, LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT))
                })
                addView(Ui.quickRow(c, listOf("맨 앞" to { moveTo(0) }, "앞으로" to { moveBy(-1) }, "뒤로" to { moveBy(1) }, "맨 뒤" to { moveTo(config.points.lastIndex) })), Ui.wide(dp(6)))
            }
            addView(Ui.button(c, "이 포인트 삭제", 2) {
                val at = config.points.indexOfFirst { it === point }
                if (!running && at >= 0) {
                    pushDeleted(Store.removePoint(config.points, at))
                    saveConfig()
                    rebuildMarkers()
                    Toast.makeText(this@ClickService, "삭제했습니다 (더보기 → 되돌리기로 복구)", Toast.LENGTH_SHORT).show()
                }
                dialog?.dismiss()
            }, Ui.wide(dp(8)))
        }
        // 자주 바꾸는 것부터: 대기 → 횟수 → 동작 → 반복 구간 → 순서 → 고급
        val inLoop = Loops.spans(config.points).lastOrNull { index in it.from..it.to }
        advanced.addView(Ui.stepRow(c, "랜덤 딜레이 (±%)", random, 5, 0, 100), 0)
        advanced.addView(Ui.hint(c, "30이면 100ms가 매번 70~130ms로 달라집니다. 누르는 시간에도 적용됩니다."), 1)
        val box = Ui.column(c).apply {
            addView(Ui.fieldRow(c, "대기 시간", delay.view, 190))
            addView(Ui.quickRow(c, listOf(1L to "1ms", 50L to "50ms", 100L to "0.1초", 500L to "0.5초", 1000L to "1초", 3000L to "3초").map { (v, t) -> t to { delay.set(v) } }), Ui.wide(dp(2)))
            if (config.points.size > 1) addView(allDelay)
            addView(Ui.stepRow(c, "연속 횟수", taps, 1, 1))
            addView(Ui.fieldRow(c, "동작", actionBtn, 156))
            addView(swipeBox)
            addView(tapDurRow)
            addView(Ui.button(c, if (inLoop == null) "반복 구간 만들기" else "반복 구간: ${inLoop.from + 1}~${inLoop.to + 1}번 × ${inLoop.times}회") { showRepeatDialog(index) }, Ui.wide(dp(8)))
            addView(toggle)
            addView(advanced)
            addView(orderRow)
        }
        fun trySave(): String? {
            fun int(e: EditText) = e.text.toString().ifBlank { "0" }.toIntOrNull()
            val vDelay = delay.read()
            val vTaps = int(taps)
            val vDur = tapDur.text.toString().ifBlank { "0" }.toLongOrNull()
            val vRandom = int(random)
            val vChance = int(chance)
            val vRepeat = int(repeatSec)
            val vDist = int(swipeDist)
            val vSwipe = swipeMs.text.toString().toLongOrNull()
            val st = readStart(); val iv = readInterval(); val du = readDuration()
            return when {
                vDelay == null || vDelay < 1 -> "'대기 시간'은 1ms 이상으로 입력하세요"
                vTaps == null || vTaps < 1 -> "'연속 횟수'는 1 이상으로 입력하세요"
                vDur == null || vDur !in 0..2000 -> "'누르는 시간'은 0~2000으로 입력하세요"
                vRandom == null || vRandom !in 0..100 -> "'랜덤 딜레이'는 0~100으로 입력하세요"
                vChance == null || vChance !in 0..100 -> "'실행 확률'은 0~100으로 입력하세요"
                vRepeat == null || vRepeat < 0 -> "'이 시간 동안 반복'은 0 이상으로 입력하세요"
                vDist == null || vDist < 10 -> "'밀기 거리'는 10 이상으로 입력하세요"
                vSwipe == null || vSwipe !in 50..59_000 -> "'밀기 시간'은 50~59000으로 입력하세요"
                config.points.size > 1 && wanted() == null -> badOrder
                st == null || iv == null || du == null -> "예약 시간은 0 이상의 숫자로 입력하세요"
                else -> {
                    point.action = action
                    point.delayMs = vDelay
                    point.taps = vTaps
                    point.tapDurationMs = vDur
                    point.randomPercent = vRandom
                    point.chance = vChance
                    point.repeatSec = vRepeat
                    point.swipeDp = vDist
                    point.swipeMs = vSwipe
                    if (allDelay.isChecked) config.points.forEach { it.delayMs = vDelay }
                    point.ending = endingSw.isChecked
                    point.scheduled = schedSw.isChecked
                    point.startSec = st
                    point.intervalSec = iv
                    point.durationSec = du
                    // 번호만 적고 '이동'을 안 눌렀어도 저장할 때 옮긴다
                    val at = config.points.indexOfFirst { it === point }
                    val to = wanted()
                    if (at >= 0 && to != null && to != at) Store.movePoint(config.points, at, to)
                    saveConfig()
                    rebuildMarkers()
                    null
                }
            }
        }
        // 여러 포인트를 창을 닫지 않고 이어서 고칠 수 있게 한다
        val next = if (config.points.size > 1) "저장하고 다음" to { d: AlertDialog ->
            val error = if (running) "실행 중에는 바꿀 수 없습니다" else trySave()
            if (error != null) {
                Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            } else {
                val at = config.points.indexOfFirst { it === point }
                d.dismiss()
                editPoint((at + 1) % config.points.size)
            }
        } else null
        dialog = showForm("${index + 1}번 포인트", box, neutral = next) { trySave() }
        editDialog = dialog
        dialog.setOnDismissListener { d ->
            if (editDialog === d) editDialog = null
            if (panel != null) applyMarkerVisibility()
        }
        title()
    }

    private fun removeMarkers() {
        markers.forEach { m ->
            board?.removeView(m.view)
            m.touch?.let { wm.removeView(it) }
        }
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
            }
            view.translationX = params.x.toFloat()
            view.translationY = params.y.toFloat()
            board?.addView(view, FrameLayout.LayoutParams(markerPx, markerPx))
            previewMarkers.add(view)
        }
    }

    /** 열려 있는 포인트 창. 그동안 새로 만든 원은 창 위로 올라와 버튼을 가리므로 닫을 때까지 숨긴다 */
    private var editDialog: AlertDialog? = null
    private var markersOverEdit = false

    private fun rebuildMarkers() {
        val began = SystemClock.uptimeMillis()
        markersOverEdit = !TouchRegion.supported && editDialog?.isShowing == true
        removeMarkers()
        fitBoard()
        val labels = markerLabels()
        config.points.forEachIndexed { i, p -> markers.add(createMarker(i, labels[i], p)) }
        addEndMacroPreview()
        applyMarkerVisibility()
        // 실행 중(예약 세션 전환·종료 매크로 등)에 마커를 새로 만들면
        // 기본값이 '터치 가능'이라 주입된 탭을 마커가 가로챈다. 실행 중이면 터치 통과로 다시 고정한다.
        if (running) setMarkersTouchable(false)
        updateInfo()
        val took = SystemClock.uptimeMillis() - began
        if (took >= SLOW_UI_MS) runLog("🐢 원 ${markers.size}개 그리는 데 ${took}ms")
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
            m.view.alpha = if (touchable) 1f else 0.5f
            m.touch?.visibility = if (touchable) m.view.visibility else View.GONE
        }
        val b = board ?: return
        val params = boardParams ?: return
        if (!TouchRegion.supported) return
        val off = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (touchable) params.flags and off.inv() else params.flags or off
        if (flags == params.flags) return
        params.flags = flags
        wm.updateViewLayout(b, params)
    }

    private var lastAutoViewAt = 0L
    private fun updateInfo() {
        if (!::infoText.isInitialized) return
        val newInfo = if (running && startAt > 0) {
            val sec = ((startAt - SystemClock.uptimeMillis()).coerceAtLeast(0) + 999) / 1000
            val head = when {
                autoPhase != AutoPhase.NONE && !config.showTimers -> null
                autoPhase != AutoPhase.NONE -> "본 매크로"
                scheduleSessions.isNotEmpty() -> "${sessionFireAt.indexOfFirst { it == startAt } + 1}번까지"
                else -> "시작까지"
            }
            if (head == null) "대기 중" else "$head\n${formatSec(sec.toInt())}"
        } else if (running) {
            val total = if (activeRepeat == 0) "∞" else activeRepeat.toString()
            val left = if (runEndAt > 0) {
                val min = ((runEndAt - SystemClock.uptimeMillis()).coerceAtLeast(0) + 59_999) / 60_000
                "\n남은 ${min / 60}:${"%02d".format(min % 60)}"
            } else {
                ""
            }
            val autoLeft = if (autoFireAt > 0L && config.showTimers) "\n" + Ui.hms((autoFireAt - SystemClock.uptimeMillis() + 999) / 1000) else ""
            if (autoPhase == AutoPhase.READ) "타이머\n읽는 중" else "${cycle + 1}/$total$left$autoLeft${bookLeft()}"
        } else {
            val name = config.currentMacro.let { if (it.length > 6) it.take(5) + "…" else it }
            (if (name.isEmpty()) "${config.points.size}개" else "${config.points.size}개\n$name") + bookLeft()
        }
        // 1ms 연타처럼 묶음이 초당 수십~수백 번 돌 때, 같은 글자를 계속 다시 그리지 않도록 바뀔 때만 갱신한다
        if (infoText.text.toString() != newInfo) infoText.text = newInfo
        if (autoPhase != AutoPhase.NONE && SystemClock.uptimeMillis() - lastAutoViewAt >= 500) {
            lastAutoViewAt = SystemClock.uptimeMillis()
            updateScheduleView()
        }
    }

    // ---------------------------------------------------------- point edits
    private fun addPoint() {
        if (running) return
        Store.fitToScreen(this, config) // 기존 원들을 지금 화면에 맞춘 뒤 새 원을 놓는다
        val dm = resources.displayMetrics
        val offset = dp(24) * (config.points.size % 6)
        // 마지막 포인트와 위치만 다르고 나머지(동작·대기·횟수·확률·예약 설정)는 똑같이 만든다.
        // 첫 포인트는 기본값.
        val x = dm.widthPixels / 2 + offset
        val y = dm.heightPixels / 2 + offset
        // 마지막 포인트의 대기·횟수·확률·동작만 이어받고, 예약/종결/그룹은 끈 '보통 포인트'로 만든다.
        // (예약·종결·그룹이 실수로 딸려와 "지정했는데 동작 안 함"이 생기던 문제 방지)
        val last = config.points.lastOrNull()
        Store.trimLoops(config.points)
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
        Toast.makeText(this, "삭제했습니다 (되돌리기로 복구)", Toast.LENGTH_SHORT).show()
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
        Store.fitToScreen(this, config)
        saveConfig()
        rebuildMarkers()
        Toast.makeText(this, "되돌렸습니다", Toast.LENGTH_SHORT).show()
    }

    // --------------------------------------------------------------- macros
    private fun overlayDialog(builder: AlertDialog.Builder): AlertDialog =
        builder.create().apply {
            window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            dialogs.add(java.lang.ref.WeakReference(this))
        }

    private val dialogTheme get() = Ui.dialogContext(this)

    /** 전체 반복 횟수와, 일부 포인트만 되풀이하는 반복 구간을 정한다. point: 이 포인트로 새 구간을 하나 만들어 둔다. */
    private fun showRepeatDialog(point: Int = -1) {
        if (running) return
        val c = dialogTheme
        val input = Ui.numberField(c, if (config.repeat == 0) 1 else config.repeat)
        val (timeRow, readTime) = hmsRow(c, config.maxRunSeconds)
        val countBox = Ui.stepRow(c, "몇 번 반복할까요", input, 1, 1)
        val timeBox = Ui.column(c).apply { addView(Ui.label(c, "이 시간 동안 반복하고 멈춤")); addView(timeRow) }
        val hint = Ui.hint(c, "정지 버튼을 누를 때까지 계속 반복합니다.")
        fun sync(i: Int) {
            hint.visibility = if (i == 0) View.VISIBLE else View.GONE
            countBox.visibility = if (i == 1) View.VISIBLE else View.GONE
            timeBox.visibility = if (i == 2) View.VISIBLE else View.GONE
        }
        val mode = Ui.Chips(c, listOf("무한", "횟수", "시간"), if (config.maxRunSeconds > 0) 2 else if (config.repeat > 0) 1 else 0) { sync(it) }
        sync(mode.index)

        // ---- 반복 구간
        val count = config.points.size
        class Row(val view: View, var from: Int, var to: Int, val times: EditText) {
            fun read(): LoopSpan? {
                val n = times.text.toString().toIntOrNull() ?: return null
                return if (from <= to && n in 1..Loops.MAX_TIMES) LoopSpan(from, to, n) else null
            }
        }
        val rows = mutableListOf<Row>()
        val rowsBox = Ui.column(c)
        val preview = Ui.text(c, "", 13f, Ui.INK)
        /** 잘못된 구간이 있으면 그 이유 */
        fun problem(): String? {
            val list = rows.map { it.read() ?: return "반복 구간은 앞 번호부터 뒤 번호까지로, 횟수는 1 이상으로 정하세요" }
            return Loops.crossing(list)?.let { (a, b) ->
                "${a.from + 1}~${a.to + 1}번과 ${b.from + 1}~${b.to + 1}번 구간이 엇갈립니다. 한쪽이 다른 쪽 안에 완전히 들어가야 합니다"
            }
        }
        fun refresh() {
            val bad = problem()
            preview.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            preview.setTextColor(if (bad == null) Ui.INK else Ui.RED)
            preview.text = bad ?: ("실행 순서:  " + loopText(rows.map { it.read()!! }))
        }
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
        }
        fun addRow(s: LoopSpan) {
            lateinit var row: Row
            val items = { (0 until count).map { it.toString() to "${it + 1}번" } }
            val times = Ui.numberField(c, s.times)
            lateinit var card: LinearLayout
            card = Ui.column(c).apply {
                background = Ui.round(Color.WHITE, dp(14).toFloat(), Ui.LINE, dp(1))
                setPadding(dp(10), dp(8), dp(10), dp(8))
                addView(Ui.row(c).apply {
                    val lp = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
                    addView(pickerButton(c, items, "${s.from}", "어디부터") { row.from = it.toInt(); refresh() }, lp())
                    addView(Ui.text(c, "부터", 13f, Ui.SUB).apply { setPadding(dp(6), 0, dp(10), 0) })
                    addView(pickerButton(c, items, "${s.to}", "어디까지") { row.to = it.toInt(); refresh() }, lp())
                    addView(Ui.text(c, "까지", 13f, Ui.SUB).apply { setPadding(dp(6), 0, 0, 0) })
                })
                addView(Ui.row(c).apply {
                    setPadding(0, dp(6), 0, 0)
                    addView(Ui.stepper(c, times, 1, 1, Loops.MAX_TIMES), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Ui.text(c, "번 되풀이", 13f, Ui.SUB).apply { setPadding(dp(2), 0, dp(10), 0) })
                    addView(Ui.button(c, "삭제", 2) { rowsBox.removeView(card); rows.removeAll { it.view === card }; refresh() })
                })
            }
            row = Row(card, s.from, s.to, times)
            rows.add(row)
            rowsBox.addView(card, Ui.wide(dp(8)))
            times.addTextChangedListener(watcher)
        }
        Loops.spans(config.points).forEach { addRow(it) }
        if (point in 0 until count && rows.none { r -> r.read()?.let { point in it.from..it.to } == true }) addRow(LoopSpan(point, point, 2))
        refresh()

        val box = Ui.column(c).apply {
            addView(Ui.label(c, "전체 반복"))
            addView(mode.view, Ui.wide())
            addView(Ui.space(c, 6))
            addView(hint); addView(countBox); addView(timeBox)
            addView(Ui.label(c, "반복 구간"))
            addView(Ui.hint(c, "일부 포인트만 여러 번 되풀이합니다. 구간 안에 구간을 넣을 수도 있습니다. 예: 1~5번을 10번, 그 안에서 2~3번은 5번씩"))
            addView(rowsBox)
            addView(preview.apply { setPadding(dp(2), dp(10), dp(2), 0) })
            if (count > 0) addView(Ui.button(c, "＋ 구간 추가") { addRow(LoopSpan(0, count - 1, 2)); refresh() }, Ui.wide(dp(10)))
        }
        showForm("반복", box) {
            val n = input.text.toString().toIntOrNull()
            val sec = readTime()
            when {
                mode.index == 1 && (n == null || n < 1) -> "반복 횟수는 1 이상으로 입력하세요"
                mode.index == 2 && (sec == null || sec < 1) -> "시간을 1초 이상으로 입력하세요"
                config.points.size != count -> "그 사이 포인트가 바뀌었습니다. 창을 닫고 다시 열어 주세요"
                problem() != null -> problem()
                else -> {
                    config.repeat = if (mode.index == 1) n!! else 0
                    config.maxRunSeconds = if (mode.index == 2) sec!! else 0
                    Loops.set(config.points, rows.map { it.read()!! })
                    saveConfig()
                    rebuildMarkers()
                    val cut = config.maxRunMinutes * 60 // 설정의 '실행 시간 제한'이 먼저 끝나면 알려준다
                    Toast.makeText(this, when (mode.index) { 0 -> "무한 반복"; 1 -> "${n}회 반복"; else -> "${formatSec(sec!!)} 동안 반복" } +
                        (if (cut > 0 && (mode.index != 2 || cut < sec!!)) "\n설정의 '실행 시간 제한' ${formatSec(cut)}이 되면 먼저 멈춥니다" else ""), Toast.LENGTH_LONG).show()
                    null
                }
            }
        }
    }

    /** 반복 구간을 "1 [2 3]×5 4" 처럼 한 줄로 보여준다. */
    private fun loopText(spans: List<LoopSpan>): String {
        val sorted = spans.sortedByDescending { it.to - it.from }
        return config.points.indices.joinToString(" ") { i ->
            sorted.filter { it.from == i }.joinToString("") { "[" } + (i + 1) +
                sorted.reversed().filter { it.to == i }.joinToString("") { "]×${it.times}" }
        }
    }

    /** 예약: 시간을 정해 여러 매크로를 실행하거나, 화면의 타이머를 읽어 자동으로 맞춘다. */
    /** 타이머 자동 세팅을 지금 매크로에 저장한다. 이름 있는 매크로면 저장된 매크로에도 바로 넣는다. */
    private fun saveAuto(a: AutoTimer): Boolean {
        val name = config.currentMacro
        config.auto = a.ownedBy(name)
        saveConfig()
        rebook(name, config.auto)
        return name.isNotEmpty() && Store.saveMacroAuto(this, name, config.auto)
    }

    private fun showScheduleDialog(tab: Int = -1, preset: AutoTimer? = null) {
        if (running) return
        val c = dialogTheme
        val current = config.currentMacro
        val a = (preset ?: config.auto).dup()
        val b = a.second ?: AutoTimer(goMacro = "")
        var dialog: AlertDialog? = null

        // ---- 시간 예약
        class Row(val view: View, val read: () -> RunSession?)
        val rows = mutableListOf<Row>()
        val rowsBox = Ui.column(c)
        val macroItems = { listOf("" to "현재 매크로") + Store.macroNames(this).map { it to it } }
        fun addRow(s: RunSession) {
            var macro = s.macro
            val (timeRow, readTime) = hmsRow(c, s.startSec)
            val rep = Ui.numberField(c, if (s.repeats == 0) 1 else s.repeats)
            val inf = Ui.check(c, "무한", s.repeats == 0)
            fun syncInf() { rep.isEnabled = !inf.isChecked; rep.alpha = if (inf.isChecked) 0.35f else 1f }
            inf.setOnCheckedChangeListener { _, _ -> syncInf() }
            syncInf()
            val timeLabel = Ui.label(c, "")
            fun syncLabel(i: Int) { timeLabel.text = if (i == 1) "앞 예약이 끝나고 이만큼 뒤 (0 = 바로)" else "▶을 누르고 이만큼 뒤" }
            val kind = Ui.Chips(c, listOf("시간 정하기", "앞 예약 끝나면"), if (s.afterPrev) 1 else 0) { syncLabel(it) }
            syncLabel(kind.index)
            lateinit var card: LinearLayout
            card = Ui.column(c).apply {
                background = Ui.round(Color.WHITE, dp(14).toFloat(), Ui.LINE, dp(1))
                setPadding(dp(12), dp(10), dp(12), dp(12))
                addView(Ui.row(c).apply {
                    addView(pickerButton(c, macroItems, macro, "실행할 매크로") { macro = it }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Ui.button(c, "삭제", 2) { rowsBox.removeView(card); rows.removeAll { it.view === card } }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
                })
                addView(kind.view, Ui.wide(dp(8)))
                addView(timeLabel); addView(timeRow)
                addView(Ui.row(c).apply {
                    setPadding(0, dp(8), 0, 0)
                    addView(Ui.text(c, "반복", 14f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Ui.stepper(c, rep, 1, 1), LinearLayout.LayoutParams(dp(134), LinearLayout.LayoutParams.WRAP_CONTENT))
                    addView(Ui.text(c, " 회  ", 13f, Ui.SUB)); addView(inf)
                })
            }
            rows.add(Row(card) {
                val t = readTime()
                val n = rep.text.toString().ifBlank { "1" }.toIntOrNull()
                if (t == null || (!inf.isChecked && (n == null || n < 1))) null
                else RunSession(t, if (inf.isChecked) 0 else n!!, macro, kind.index == 1)
            })
            rowsBox.addView(card, Ui.wide(dp(8)))
        }
        config.sessions.forEach { addRow(it) }
        val timeTab = Ui.column(c).apply {
            addView(Ui.hint(c, "▶을 누른 때부터 시간을 셉니다. 다음 예약 시간이 되면 앞 매크로가 실행 중이어도 끊고 넘어갑니다. 예약이 없으면 바로 실행됩니다."))
            addView(rowsBox)
            addView(Ui.button(c, "＋ 예약 추가") { addRow(RunSession(0, 1, "", afterPrev = rows.isNotEmpty())) }, Ui.wide(dp(10)))
        }

        // ---- 타이머 자동
        val none = { t: String -> { listOf("" to t) + Store.macroNames(this).map { it to it } } }
        val mainRep = Ui.numberField(c, a.mainRepeats)
        val offset = Ui.numberField(c, if (a.offsetMs % 1000 == 0) a.offsetMs / 1000 else a.offsetMs / 1000.0, signed = true)
        val settle = Ui.numberField(c, if (a.settleMs % 1000 == 0) a.settleMs / 1000 else a.settleMs / 1000.0, signed = true)
        val retries = Ui.numberField(c, a.retries)
        val (leadRow, readLead) = hmsRow(c, a.leadSec)
        val hm = Ui.Chips(c, listOf("분:초", "시:분"), if (a.twoIsHourMinute) 1 else 0)
        val (loopRow, loopSw) = Ui.switchRow(c, "끝나면 처음부터 되풀이", "본 매크로가 끝나면 다시 타이머를 읽으러 갑니다", a.loop)
        // 타이머 2
        val mainRep2 = Ui.numberField(c, b.mainRepeats)
        val offset2 = Ui.numberField(c, if (b.offsetMs % 1000 == 0) b.offsetMs / 1000 else b.offsetMs / 1000.0, signed = true)
        val (leadRow2, readLead2) = hmsRow(c, b.leadSec)
        val hm2 = Ui.Chips(c, listOf("분:초", "시:분"), if (b.twoIsHourMinute) 1 else 0)
        val (twoRow, twoSw) = Ui.switchRow(c, "타이머 2도 함께 보기", "두 타이머 중 먼저 끝나는 쪽의 대기 장소로 가서 그쪽 매크로를 실행합니다", b.enabled)
        val (keepRow, keepSw) = Ui.switchRow(c, "멈추거나 매크로를 바꿔도 실행", "한 번 읽은 타이머는 모든 매크로가 함께 씁니다. 정지했거나 다른 매크로를 돌리는 중이어도 시간이 되면 실행하고 하던 것으로 돌아갑니다 (모든 매크로 공통 설정)", config.keepTimers)
        val (cutRow, cutSw) = Ui.switchRow(c, "다른 타이머가 되면 끊고 넘어가기", "본 매크로가 도는 중에 다른 타이머가 0이 되면 바로 끊고 그쪽 매크로를 합니다. 끄면 끝까지 한 뒤 넘어갑니다", a.cutMain)
        /** '대기 장소로 여러 번 가기' 칸과, 입력을 t 에 옮기는 함수 (잘못된 값이면 안내 글) */
        fun againBlock(t: AutoTimer, head: String): Pair<View, (Int) -> String?> {
            val (row, sw) = Ui.switchRow(c, "대기 장소로 여러 번 가기", "위 매크로를 한 번만 하지 않고, 쉬었다가 다시 하기를 반복합니다", t.waitAgain)
            val (gapRow, readGap) = hmsRow(c, t.waitGapSec)
            val (untilRow, readUntil) = hmsRow(c, t.waitUntilSec)
            val more = Ui.column(c).apply {
                addView(Ui.label(c, "한 번 끝나고 다시 하기까지 쉬는 시간")); addView(gapRow)
                addView(Ui.label(c, "본 매크로 얼마 전까지 반복할지")); addView(untilRow)
                addView(Ui.hint(c, "이미 대기 장소에 가 있을 때 다시 눌러도 되는 매크로여야 합니다."))
                visibility = if (t.waitAgain) View.VISIBLE else View.GONE
            }
            sw.setOnCheckedChangeListener { _, on -> more.visibility = if (on) View.VISIBLE else View.GONE }
            return Ui.column(c).apply { addView(row); addView(more) } to { lead ->
                val gap = readGap()
                val until = readUntil()
                val hasRoute = t.waitMacro.isNotEmpty() || a.goMacro.isNotEmpty() || (t !== a && t.goMacro.isNotEmpty())
                when {
                    !sw.isChecked -> { t.waitAgain = false; null }
                    lead <= 0 -> "${head}대기 장소로 여러 번 가려면 '얼마나 먼저'를 0보다 크게 입력하세요"
                    !hasRoute -> "${head}여러 번 할 대기 장소 매크로를 고르세요"
                    gap == null || gap !in 1..86_400 -> "${head}쉬는 시간은 1초 이상으로 입력하세요"
                    until == null || until >= lead -> "${head}반복을 멈출 시간은 '얼마나 먼저'보다 짧게 입력하세요"
                    else -> { t.waitAgain = true; t.waitGapSec = gap; t.waitUntilSec = until; null }
                }
            }
        }
        val (againView, readAgain) = againBlock(a, "")
        val (againView2, readAgain2) = againBlock(b, "타이머 2: ")
        fun readSecond(): String? {
            val r = mainRep2.text.toString().toIntOrNull()
            val o = offset2.text.toString().ifBlank { "0" }.toDoubleOrNull()
            val l = readLead2()
            return when {
                r == null || r < 1 -> "타이머 2의 본 매크로 반복은 1 이상으로 입력하세요"
                o == null || o < -3600 || o > 3600 -> "타이머 2의 시작 보정은 -3600~3600초로 입력하세요"
                l == null || l !in 0..86_400 -> "타이머 2의 미리 가 있을 시간은 0~24시간으로 입력하세요"
                else -> readAgain2(l) ?: run {
                    b.enabled = twoSw.isChecked
                    b.mainRepeats = r
                    b.offsetMs = Math.round(o * 1000).toInt()
                    b.leadSec = l
                    b.twoIsHourMinute = hm2.index == 1
                    a.second = b
                    null
                }
            }
        }
        fun readAuto(): String? {
            if (twoSw.isChecked) readSecond()?.let { return it } else { b.enabled = false; if (b.hasRegion) a.second = b }
            val r = mainRep.text.toString().toIntOrNull()
            val o = offset.text.toString().ifBlank { "0" }.toDoubleOrNull()
            val w = settle.text.toString().ifBlank { "0" }.toDoubleOrNull()
            val t = retries.text.toString().ifBlank { "0" }.toIntOrNull()
            val l = readLead()
            return when {
                r == null || r < 1 -> "본 매크로 반복은 1 이상으로 입력하세요"
                o == null || o < -3600 || o > 3600 -> "시작 보정은 -3600~3600초로 입력하세요"
                w == null || w < 0 || w > 120 -> "화면 대기는 0~120초로 입력하세요"
                l == null || l !in 0..86_400 -> "미리 가 있을 시간은 0~24시간으로 입력하세요"
                t == null || t !in 0..1000 -> "재시도는 0~1000으로 입력하세요"
                else -> readAgain(l) ?: run {
                    a.mainRepeats = r
                    a.offsetMs = Math.round(o * 1000).toInt()
                    a.settleMs = Math.round(w * 1000).toInt()
                    a.retries = t
                    a.leadSec = l
                    a.twoIsHourMinute = hm.index == 1
                    a.loop = loopSw.isChecked
                    a.cutMain = cutSw.isChecked
                    config.keepTimers = keepSw.isChecked
                    null
                }
            }
        }
        fun step(n: Int, title: String, v: View, vararg more: View) = Ui.column(c).apply {
            addView(Ui.row(c).apply {
                setPadding(0, dp(14), 0, dp(6))
                addView(Ui.text(c, "$n", 12f, Color.WHITE, true).apply { gravity = Gravity.CENTER; background = Ui.round(Ui.ACCENT, dp(11).toFloat()) }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(8) })
                addView(Ui.text(c, title, 14f, Ui.INK, true))
            })
            addView(v, Ui.wide())
            more.forEach { addView(it, Ui.wide(dp(6))) }
        }
        fun regionText(t: AutoTimer) = if (t.hasRegion) "위치 다시 지정 (${t.right - t.left}×${t.bottom - t.top})" else "타이머 위치 지정"
        /** 다른 화면으로 넘어가기 전에, 이 창에 입력해 둔 시간 예약을 남겨 둔다 */
        fun keepInputs() {
            val list = rows.map { it.read() }
            if (list.none { it == null }) config.sessions = Store.sortSessions(list.filterNotNull())
            saveConfig()
        }
        var syncIdle = {}
        val others = Store.macroAutos(this).filterKeys { it != current }
        val saved = current.isNotEmpty() && current in Store.macroNames(this)
        val autoTab = Ui.column(c).apply {
            addView(Ui.hint(c, "화면에 있는 타이머 숫자를 앱이 읽어서, 0이 되는 시각에 매크로를 자동으로 실행합니다."))
            if (Build.VERSION.SDK_INT < 30) addView(Ui.hint(c, "처음에 화면 캡처 허용 창이 뜹니다. '다시 표시 안함'이 있으면 켜고 '시작하기'를 누르면 다음부터 묻지 않습니다."))
            addView(Ui.text(c, if (saved) "'$current' 매크로의 타이머 설정" else "지금 화면의 타이머 설정", 14f, Ui.ACCENT, true).apply { setPadding(0, dp(10), 0, 0) })
            addView(Ui.hint(c, if (saved) "이 매크로에만 저장됩니다. 다른 매크로는 각자 자기 설정을 씁니다."
            else "아직 저장하지 않은 매크로입니다. 매크로 → 현재 상태 저장을 하면 이 설정도 함께 저장됩니다."))
            if (others.isNotEmpty()) addView(Ui.button(c, "다른 매크로의 타이머 설정 가져오기") {
                val names = others.keys.toList()
                overlayDialog(
                    AlertDialog.Builder(c).setTitle("어느 매크로에서 가져올까요?")
                        .setItems(names.toTypedArray()) { _, i ->
                            keepInputs()
                            dialog?.dismiss()
                            // '이 매크로'는 그 매크로 자신을 뜻했으므로, 가져온 뒤에도 그대로 이 매크로 자신을 뜻한다
                            showScheduleDialog(1, others.getValue(names[i]))
                        }.setNegativeButton("취소", null)
                ).show()
            }, Ui.wide(dp(6)))
            addView(step(1, "타이머 화면까지 가는 매크로", pickerButton(c, none("이동 없음 (항상 보임)"), a.goMacro, "이동 매크로") { a.goMacro = it }))
            addView(step(2, "타이머 읽기", Ui.button(c, regionText(a)) {
                readAuto()?.let { Toast.makeText(this@ClickService, it, Toast.LENGTH_LONG).show(); return@button }
                keepInputs()
                saveAuto(a)
                dialog?.dismiss()
                pickRegion()
            }, Ui.row(c).apply {
                addView(Ui.text(c, "12:30 처럼 두 칸이면", 14f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(hm.view, LinearLayout.LayoutParams(dp(140), LinearLayout.LayoutParams.WRAP_CONTENT))
            }, Ui.stepRow(c, "화면 뜨는 시간 (초)", settle, 1, 0, 120), Ui.stepRow(c, "못 읽으면 재시도 (번)", retries, 1, 0, 1000)))
            addView(step(3, "원래 화면으로 돌아오는 매크로", pickerButton(c, none("복귀 없음"), a.backMacro, "복귀 매크로") { a.backMacro = it }))
            val selfName = if (saved) "이 매크로 ($current)" else "이 매크로"
            fun idleShown() = a.idleRun.let { if (it == null) AutoTimer.IDLE_NONE else it.ifEmpty { AutoTimer.IDLE_SELF } }
            val idleItems = { listOf(AutoTimer.IDLE_SELF to selfName, AutoTimer.IDLE_NONE to "가만히 대기") + Store.macroNames(this@ClickService).filter { it != current }.map { it to it } }
            val idleBtn = pickerButton(c, idleItems, idleShown(), "평소에 돌릴 매크로") { a.idleMacro = it }
            // 따로 고르지 않았으면 타이머가 실행할 매크로에 따라 달라지므로 글자도 맞춘다
            syncIdle = { val v = idleShown(); idleBtn.text = (idleItems().firstOrNull { it.first == v }?.second ?: "$v (없음)") + "  ▾" }
            addView(step(4, "평소에(기다리는 동안) 돌릴 매크로", idleBtn))
            addView(step(5, "미리 대기 장소에 가 있기", Ui.label(c, "본 매크로보다 얼마나 먼저 (모두 0 = 끔)"), leadRow,
                pickerButton(c, none("타이머를 읽은 위치로 (이동 매크로)"), a.waitMacro, "대기 장소로 가는 매크로") { a.waitMacro = it },
                againView,
                Ui.hint(c, "타이머가 이 시간보다 많이 남아 있으면 평소 매크로를 계속 돌고, 이 시간 안으로 들어오면 돌던 바퀴를 마치고 대기 장소로 갑니다.\n예: 20분으로 정하고 한 바퀴가 10분일 때, 타이머 33분 → 두 바퀴 돌고 13분 남았을 때 갑니다. 한 바퀴를 더 돌면 타이머를 놓칠 때는 돌지 않습니다.")))
            addView(step(6, "시간이 되면 실행할 매크로", pickerButton(c, none(if (saved) "이 매크로 ($current)" else "이 매크로"), a.mainMacro, "본 매크로") { a.mainMacro = it; syncIdle() },
                Ui.stepRow(c, "반복 (회)", mainRep, 1, 1), Ui.stepRow(c, "시작 보정 (초)\n-1 = 1초 먼저", offset, 1, -3600, 3600)))
            addView(twoRow, Ui.wide(dp(12)))
            addView(Ui.column(c).apply {
                addView(step(1, "타이머 2 화면까지 가는 매크로", pickerButton(c, none("같은 화면에 있음"), b.goMacro, "타이머 2 이동 매크로") { b.goMacro = it },
                    Ui.hint(c, "다른 화면에 있을 때만 고르세요. 타이머 1을 읽은 화면에서 출발합니다. 원래 화면으로 돌아오는 매크로는 이 화면에서도 돌아올 수 있어야 합니다.")))
                addView(step(2, "타이머 2 읽기", Ui.button(c, regionText(b)) {
                    readAuto()?.let { Toast.makeText(this@ClickService, it, Toast.LENGTH_LONG).show(); return@button }
                    keepInputs()
                    saveAuto(a)
                    dialog?.dismiss()
                    pickRegion(second = true)
                }, Ui.row(c).apply {
                    addView(Ui.text(c, "12:30 처럼 두 칸이면", 14f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(hm2.view, LinearLayout.LayoutParams(dp(140), LinearLayout.LayoutParams.WRAP_CONTENT))
                }))
                addView(step(3, "타이머 2의 대기 장소에 가 있기", Ui.label(c, "타이머 2의 매크로보다 얼마나 먼저 (모두 0 = 끔)"), leadRow2,
                    pickerButton(c, none("타이머 2를 읽은 위치로"), b.waitMacro, "타이머 2 대기 장소로 가는 매크로") { b.waitMacro = it }, againView2))
                addView(step(4, "타이머 2가 끝나면 실행할 매크로", pickerButton(c, none(if (saved) "이 매크로 ($current)" else "이 매크로"), b.mainMacro, "타이머 2 매크로") { b.mainMacro = it; syncIdle() },
                    Ui.stepRow(c, "반복 (회)", mainRep2, 1, 1), Ui.stepRow(c, "시작 보정 (초)\n-1 = 1초 먼저", offset2, 1, -3600, 3600)))
                addView(cutRow, Ui.wide(dp(12)))
                visibility = if (b.enabled) View.VISIBLE else View.GONE
                twoSw.setOnCheckedChangeListener { _, on -> visibility = if (on) View.VISIBLE else View.GONE; b.enabled = on; a.second = b; syncIdle() }
            })
            addView(loopRow)
            addView(keepRow)
            addView(Ui.button(c, "이동부터 읽기까지 시험하기") {
                val err = readAuto() ?: if (!a.hasRegion) "먼저 타이머 위치를 지정하세요" else if (a.timers.any { !it.hasRegion }) "타이머 2의 위치를 먼저 지정하세요" else null
                if (err != null) { Toast.makeText(this@ClickService, err, Toast.LENGTH_LONG).show(); return@button }
                keepInputs()
                saveAuto(a)
                dialog?.dismiss()
                startAuto(test = true)
            }, Ui.wide(dp(6)))
        }
        fun sync(i: Int) {
            timeTab.visibility = if (i == 0) View.VISIBLE else View.GONE
            autoTab.visibility = if (i == 1) View.VISIBLE else View.GONE
        }
        val tabs = Ui.Chips(c, listOf("시간 예약", "타이머 자동"), if (tab >= 0) tab else if (a.enabled) 1 else 0) { sync(it) }
        sync(tabs.index)
        val box = Ui.column(c).apply {
            bookText()?.let { t ->
                val box = Ui.column(c)
                box.addView(Ui.text(c, t, 14f, Ui.ACCENT, true).apply { setPadding(0, dp(6), 0, dp(6)) })
                box.addView(Ui.button(c, "잡힌 타이머 지우기") { clearBooking("직접 지움"); box.visibility = View.GONE; updateInfo(); updateScheduleView() })
                addView(box, Ui.wide(dp(4)))
            }
            addView(tabs.view, Ui.wide(dp(4)))
            addView(timeTab); addView(autoTab)
        }
        dialog = showForm("예약", box) {
            val list = rows.map { it.read() }
            val autoErr = readAuto()
            when {
                tabs.index == 0 && list.any { it == null } -> "시간은 0 이상, 횟수는 1 이상으로 입력하세요"
                tabs.index == 1 && autoErr != null -> autoErr
                tabs.index == 1 && !a.hasRegion -> "타이머 위치를 먼저 지정하세요"
                tabs.index == 1 && a.timers.any { !it.hasRegion } -> "타이머 2의 위치를 먼저 지정하세요"
                tabs.index == 1 && a.timers.any { it.mainMacro.isEmpty() } && config.points.isEmpty() -> "시간이 되면 실행할 매크로를 고르세요 (지금 매크로에는 포인트가 없습니다)"
                else -> {
                    a.enabled = tabs.index == 1
                    config.endMacro = "" // 종료 매크로 기능 제거: 예약 저장 시 항상 비운다
                    if (list.none { it == null }) config.sessions = Store.sortSessions(list.filterNotNull())
                    val kept = saveAuto(a)
                    rebuildMarkers()
                    Toast.makeText(this, when {
                        tabs.index == 0 -> sessionSummary(config.sessions)
                        kept -> "'$current' 매크로에 타이머 설정을 저장했습니다. ▶로 시작하세요"
                        else -> "타이머 자동을 켰습니다. 매크로로 저장하면 이 설정도 함께 저장됩니다"
                    }, Toast.LENGTH_LONG).show()
                    null
                }
            }
        }
    }

    /** 저장한 예약에 실행되지 않을 것이 있으면 알려준다. */
    private fun sessionSummary(list: List<RunSession>): String {
        if (list.isEmpty()) return "예약을 비웠습니다. ▶을 누르면 바로 실행됩니다"
        val blocked = list.indices.firstOrNull { it > 0 && list[it].afterPrev && list[it - 1].repeats == 0 }
        val same = list.filter { !it.afterPrev }.groupBy { it.startSec }.any { it.value.size > 1 }
        return when {
            blocked != null -> "저장했습니다. 단, ${blocked}번 예약이 무한이라 '앞 예약 끝나면'인 ${blocked + 1}번은 실행되지 않습니다"
            same -> "저장했습니다. 단, 시작 시간이 같은 예약은 마지막 것만 실행됩니다"
            else -> "예약 ${list.size}개 저장. ▶로 시작하세요"
        }
    }

    /** 화면에서 타이머 자리를 네모로 지정하고, 그 자리에서 바로 읽어 볼 수 있게 한다. */
    private fun pickRegion(second: Boolean = false) {
        fun one(a: AutoTimer) = if (second) a.second ?: AutoTimer().also { a.second = it } else a
        if (running || regionPicker != null) return
        CapturePermissionActivity.ensure(this) {
            if (running || regionPicker != null || panel == null) return@ensure
            panel?.visibility = View.GONE
            refreshScreenSize()
            regionPicker = RegionPicker(this, one(config.auto.dup()).regionFor(screenW, screenH), onTest = { r -> testRegion(one(config.auto.dup()), r) }) { r ->
                regionPicker = null
                panel?.visibility = View.VISIBLE
                applyMarkerVisibility()
                if (r != null) saveAuto(config.auto.dup().also { withRegion(one(it), r) })
                showScheduleDialog(1)
            }.also { it.start() }
            setMarkersVisibility(View.GONE)
            scheduleView?.visibility = View.GONE
        }
    }

    private fun withRegion(a: AutoTimer, r: Rect) = a.apply {
        refreshScreenSize()
        left = r.left; top = r.top; right = r.right; bottom = r.bottom
        screenW = this@ClickService.screenW; screenH = this@ClickService.screenH
    }

    private fun testRegion(a: AutoTimer, r: Rect) {
        val picker = regionPicker ?: return
        picker.info.text = "읽는 중…"
        readTimer(withRegion(a, r)) { _, text, reading, bmp ->
            bmp?.recycle()
            if (regionPicker !== picker) return@readTimer
            picker.info.text = if (reading != null) "읽었습니다: ${Ui.hms(reading.seconds.toLong())}  (보인 글자: ${text.take(30)})"
            else "시간을 찾지 못했습니다. 보인 글자: ${text.take(50).ifEmpty { "없음" }}"
        }
    }

    /** 저장된 매크로 목록: 누르면 불러오고, ★로 위로 올리고, ⋯에서 이름 바꾸기·복사·공유·삭제. */
    private fun showMacroDialog() {
        if (running) return
        val c = dialogTheme
        val list = Ui.column(c).apply { setPadding(dp(14), dp(4), dp(14), dp(8)) }
        val dialog = overlayDialog(
            AlertDialog.Builder(c)
                .setTitle("매크로")
                .setView(ScrollView(c).apply { addView(list) })
                .setPositiveButton("현재 상태 저장") { _, _ -> showSaveMacroDialog() }
                .setNeutralButton("가져오기") { _, _ -> showImportMacroDialog() }
                .setNegativeButton("닫기", null)
        )

        fun populate() {
            list.removeAllViews()
            val info = Store.macroInfo(this)
            val times = Store.macroCycleMs(this, config)
            val favs = Store.favoriteNames(this)
            // 즐겨찾기를 위로, 그 안에서는 이름순
            val ordered = info.keys.sorted().let { all -> all.filter { it in favs } + all.filter { it !in favs } }
            if (ordered.isEmpty()) {
                list.addView(Ui.hint(c, "아직 저장된 매크로가 없습니다.\n'현재 상태 저장'을 누르면 지금 포인트와 설정을 이름 붙여 저장합니다.").apply { setPadding(dp(8), dp(12), dp(8), dp(12)) })
                return
            }
            for (name in ordered) {
                val isFav = name in favs
                val current = name == config.currentMacro
                val r = dp(12).toFloat()
                list.addView(Ui.row(c).apply {
                    background = Ui.ripple(Ui.round(if (current) Ui.ACCENT_SOFT else Ui.FIELD, r), r)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    setOnClickListener { dialog.dismiss(); loadMacro(name) }
                    addView(Ui.text(c, if (isFav) "★" else "☆", 20f, if (isFav) Color.parseColor("#FFB020") else Color.parseColor("#B8C0D4")).apply {
                        gravity = Gravity.CENTER
                        contentDescription = "즐겨찾기"
                        setOnClickListener { Store.setFavorite(this@ClickService, name, !isFav); populate() }
                    }, LinearLayout.LayoutParams(dp(40), dp(44)))
                    addView(Ui.column(c).apply {
                        addView(Ui.text(c, name, 15f, if (current) Ui.ACCENT else Ui.INK, true).apply { maxLines = 2 })
                        addView(Ui.text(c, (if (current) "사용 중 · " else "") + info[name], 12f, Ui.SUB))
                        times[name]?.let { addView(Ui.text(c, "한 바퀴 약 " + Ui.duration(it), 12f, Ui.ACCENT)) }
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Ui.text(c, "⋯", 20f, Ui.SUB, true).apply {
                        gravity = Gravity.CENTER
                        contentDescription = "$name 더보기"
                        setOnClickListener { macroMenu(name) { populate() } }
                    }, LinearLayout.LayoutParams(dp(44), dp(44)))
                }, Ui.wide(dp(6)))
            }
        }

        populate()
        dialog.show()
    }

    private fun macroMenu(name: String, refresh: () -> Unit) {
        overlayDialog(
            AlertDialog.Builder(dialogTheme).setTitle(name)
                .setItems(arrayOf("이름 바꾸기", "복사해서 하나 더 만들기", "공유하기", "삭제")) { _, i ->
                    when (i) {
                        0 -> showRenameDialog(name, refresh)
                        1 -> {
                            val to = Store.copyMacro(this, name)
                            Toast.makeText(this, if (to != null) "'$to' 만들었습니다" else "복사하지 못했습니다", Toast.LENGTH_SHORT).show()
                            refresh()
                        }
                        2 -> exportMacro(name)
                        3 -> confirmDeleteMacro(name, refresh)
                    }
                }
        ).show()
    }

    private fun showRenameDialog(name: String, refresh: () -> Unit) {
        val c = dialogTheme
        val input = Ui.field(EditText(c)).apply { setSingleLine(); setText(name); setSelection(name.length) }
        val box = Ui.column(c).apply {
            addView(input, Ui.wide(dp(6)))
            addView(Ui.hint(c, "이 매크로를 쓰는 예약과 타이머 자동 설정도 새 이름으로 함께 바뀝니다."))
        }
        showForm("이름 바꾸기", box, save = "바꾸기") {
            val to = input.text.toString().trim()
            when {
                to.isEmpty() -> "이름을 입력하세요"
                to != name && to in Store.macroNames(this) -> "'$to'은(는) 이미 있는 이름입니다"
                !Store.renameMacro(this, name, to, config) -> "이름을 바꾸지 못했습니다"
                else -> {
                    booking?.let { b ->
                        b.auto.renameMacro(name, to)
                        if (b.owner == name) b.owner = to
                        Store.saveBooking(this, b)
                    }
                    updateInfo(); updateScheduleView(); refresh(); null
                }
            }
        }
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
            maxLines = 5
            setTextColor(Ui.SUB)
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
                    cm.setPrimaryClip(ClipData.newPlainText("몬워클리커 매크로", code))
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
                        // 보낸 기기의 화면 기록을 그대로 저장한다. 불러올 때 게임 화면에 맞춰 바뀐다
                        Store.saveMacro(this, name, parsed.config)
                        Toast.makeText(this, "'$name' 매크로를 가져왔습니다. 불러올 때 화면에 맞게 바뀝니다", Toast.LENGTH_LONG).show()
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
                        applyMarkerVisibility() // 이름에 따라 타이머 자동 안내가 달라진다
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
        cancelResume()
        // 저장된 매크로는 '현재 상태 저장'을 눌렀을 때만 바뀐다 (불러온 뒤 수정한 내용은 자동 저장하지 않음)
        if (!Store.applyMacro(this, name, config)) {
            Toast.makeText(this, "'$name'을(를) 불러오지 못했습니다", Toast.LENGTH_SHORT).show()
            return
        }
        deletedStack.clear() // 다른 매크로에서 지운 포인트가 이 매크로로 되살아나지 않게
        saveConfig()
        showOverSettings = true
        rebuildMarkers()
        val moved = Store.lastClampedCount
        Toast.makeText(
            this,
            (if (moved > 0) "'$name' 불러왔습니다 (화면 밖 포인트 ${moved}개를 안으로 옮김)" else "'$name' 불러왔습니다") +
                (if (Store.lastScaleInfo.isEmpty()) "" else "\n" + Store.lastScaleInfo),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun confirmDeleteMacro(name: String, refresh: () -> Unit) {
        val used = config.sessions.any { it.macro == name } || config.auto.usesMacro(name) || Store.macroAutos(this).values.any { it.usesMacro(name) }
        overlayDialog(
            AlertDialog.Builder(dialogTheme)
                .setTitle("'$name' 삭제할까요?")
                .setMessage(if (used) "이 매크로를 쓰는 예약이나 타이머 자동 설정이 있습니다. 삭제하면 그 부분은 실행되지 않습니다." else "삭제하면 되돌릴 수 없습니다.")
                .setPositiveButton("삭제") { _, _ ->
                    Store.deleteMacro(this, name)
                    if (config.currentMacro == name) {
                        config.currentMacro = ""
                        saveConfig()
                        updateInfo()
                        applyMarkerVisibility()
                    }
                    Toast.makeText(this, "'$name' 삭제했습니다", Toast.LENGTH_SHORT).show()
                    refresh()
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
            running -> { stop(); bookToast("정지했습니다") }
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
        if (!bookToast("화면 터치로 정지했습니다")) Toast.makeText(this, "화면 터치로 정지했습니다", Toast.LENGTH_SHORT).show()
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

    private fun start(plan: RunPlan? = null) {
        if (plan == null) { cancelResume(); Store.clearPlan(this) } // 옛 계획이 남아 엉뚱한 예약이 이어지지 않게
        // 승인되지 않은 기기는 실행을 막는다 (공유 대상만 사용)
        if (!License.isApproved(this)) {
            showLicenseBlock()
            // 방금 승인됐을 수 있으니 한 번 더 확인
            refreshLicense { if (License.isApproved(this)) Toast.makeText(this, "승인되었습니다. ▶를 다시 누르세요", Toast.LENGTH_LONG).show() }
            return
        }
        if (plan == null && config.auto.enabled) { startAuto(test = false); return }
        // 현재 매크로에 포인트가 없어도, 예약 세션이 저장된 다른 매크로를 불러오게 돼 있으면 실행할 수 있다
        // (매크로 목록 읽기는 느릴 수 있어 포인트가 없을 때만 확인한다)
        val sessions = plan?.sessions ?: config.sessions
        if (config.points.isEmpty() && Store.macroNames(this).let { saved -> sessions.none { it.macro in saved } }) {
            Toast.makeText(this, "＋ 버튼으로 터치할 위치를 먼저 추가하거나, 예약에 저장된 매크로를 지정하세요", Toast.LENGTH_SHORT).show()
            return
        }
        val waiting = sessions.isNotEmpty() || config.startDelaySec > 0
        enterRunning("포인트 ${config.points.size}개", waiting)
        planResumes = plan?.resumes ?: 0
        if (sessions.isNotEmpty()) {
            // 예약 세션 모드: 각 세션의 '절대 시각'(▶ 기준)에 그 매크로를 실행한다.
            // 다음 세션 시각이 되면 앞 매크로가 실행 중이라도 끊고(선점) 바로 그 매크로로 바꾼다.
            // '앞 예약이 끝나면' 예약은 앞 예약이 끝날 때 시각이 정해진다 (그 전에는 MAX).
            baseConfig = config
            scheduleSessions = sessions.map { it.copy() }
            val wall = System.currentTimeMillis()
            sessionFireAt = LongArray(scheduleSessions.size) { i ->
                if (plan != null) (if (plan.fireAt[i] == 0L) Long.MAX_VALUE else runBaseAt + (plan.fireAt[i] - wall))
                else if (scheduleSessions[i].afterPrev && i > 0) Long.MAX_VALUE
                else runBaseAt + scheduleSessions[i].startSec * 1000L
            }
            sessionDone = plan?.doneIdx ?: -1
            sessionIdx = sessionDone
            if (sessionDone >= 0) startAt = nextFireAfter(sessionDone)
            advanceSession()
            persistPlan()
            scheduleSessionTick()
        } else if (config.startDelaySec > 0) {
            // 시작 대기: 이 동안은 화면을 자유롭게 쓸 수 있고, 시간이 되면 매크로를 시작한다 (■로 취소)
            activeRepeat = config.repeat
            startAt = runBaseAt + config.startDelaySec * 1000L
            updateInfo()
            scheduleStartCountdown()
        } else {
            activeRepeat = config.repeat
            beginRun()
        }
    }

    /** 실행 상태로 들어간다 (일반·예약·타이머 자동 공통). waiting: 바로 클릭하지 않고 기다리는 구간이 있는가 */
    private fun enterRunning(what: String, waiting: Boolean) {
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
        runLog("▶ 시작 ($what, 최고속도=${config.maxSpeed}${if (waiting) ", 예약 대기 포함" else ""})")
        handler.removeCallbacks(heartbeat); handler.postDelayed(heartbeat, HEARTBEAT_MS)
        startPingThread()
        setBtn(playBtn, R.drawable.ic_stop, "정지")
        playBtn.background = playBackground(true)
        setKeepScreenOn(true) // 화면이 꺼지면 자동 터치가 멈추므로 실행(과 대기) 중에는 켜 둔다
        if (waiting) {
            showRunNotification()
            setMarkersTouchable(false)
            acquireWakeLock(bright = false)
            setScreenDimHint(true)
        } else {
            // 바로 시작: 첫 클릭이 늦어지지 않게 알림은 클릭이 시작된 뒤에 띄운다 (마커·화면 켜짐은 beginRun 이 처리)
            handler.postDelayed({ if (running) showRunNotification() }, 300)
        }
        runBaseAt = SystemClock.uptimeMillis()
    }

    /** idx 뒤에 있는 예약 중 가장 먼저 시작할 시각 (정해진 것만), 없으면 0 */
    private fun nextFireAfter(idx: Int): Long =
        sessionFireAt.filterIndexed { i, t -> i > idx && t != Long.MAX_VALUE }.minOrNull() ?: 0L

    /** 지금 돌던 매크로를 끝낸다. 남은 콜백·워치독이 대기 중에 다시 클릭하지 않게 무효화한다. */
    private fun endCurrentRun() {
        runEpoch++
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        runEndAt = 0L
        removeTouchCatchers()
    }

    /** 본 설정으로 돌아가 가만히 기다리는 상태로 만든다. */
    private fun waitUntil(at: Long) {
        startAt = at
        baseConfig?.let { if (config !== it) { config = it; rebuildMarkers() } }
        acquireWakeLock(bright = false)
        setScreenDimHint(true)
        updateInfo()
    }

    /** 다음 점검까지 1초. 그 전에 시작할 세션이 있으면 그 시각에 맞춰 늦지 않게 깨어난다. */
    private fun nextSessionTickDelay(): Long {
        val now = SystemClock.uptimeMillis()
        val next = sessionFireAt.filter { it > now }.minOrNull() ?: return 1000L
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
            startAt = nextFireAfter(-1)
            updateInfo()
            return
        }
        if (target <= sessionIdx) {
            if (startAt > 0) updateInfo() // 유휴 대기(반복을 일찍 끝냄) 중 카운트다운 갱신
            return
        }
        for (i in maxOf(sessionIdx, sessionDone) + 1 until target) runLog("세션${i + 1} 건너뜀 (다음 예약 시각이 먼저 됨)")
        // 새 세션 시각 도달 → (실행 중이면 선점하고) 그 매크로를 실행
        sessionIdx = target
        startAt = 0L
        applySessionMacro(scheduleSessions[target])
        activeRepeat = scheduleSessions[target].repeats
        val name = scheduleSessions[target].macro.ifEmpty { "현재 매크로" }
        // 세션 시작 알림은 진단(동작 진단)일 때만. 평소엔 아무 창도 띄우지 않는다(속도/방해 최소화).
        diag("세션${target + 1} 시작: $name (${if (activeRepeat == 0) "무한" else "${activeRepeat}회"})")
        runLog("세션${target + 1} 시작: $name (포인트 ${config.points.size}개, ${if (activeRepeat == 0) "무한" else "${activeRepeat}회"})")
        persistPlan()
        beginRun()
    }

    /** 세션이 지정한 매크로를 config에 올린다 (빈 이름이거나 없으면 본 매크로). */
    private fun applySessionMacro(s: RunSession) {
        if (s.macro.isEmpty()) {
            config = baseConfig ?: config
        } else {
            val c = loadRunMacro(s.macro)
            if (c != null) {
                config = c
            } else {
                runLog("⚠ 예약 매크로 '${s.macro}'이(가) 없어 현재 매크로로 대신 실행")
                Toast.makeText(this, "예약 매크로 '${s.macro}'을(를) 찾을 수 없어 현재 매크로를 실행합니다", Toast.LENGTH_LONG).show()
                config = baseConfig ?: config
            }
        }
        rebuildMarkers()
    }

    /** 저장된 매크로를 실행용으로 읽는다 (그 안의 예약·시작 대기는 무시). 빈 이름은 지금 매크로 자신. 없으면 null. */
    private fun loadRunMacro(name: String): Config? {
        val c = Store.load(this)
        val d = detached
        if (name.isEmpty() && d != null && !applySelf(d, c)) return null
        if (name.isEmpty()) { if (d == null) Store.fitToScreen(this, c) } else if (!Store.applyMacro(this, name, c)) return null
        c.sessions.clear()
        c.endMacro = ""
        c.startDelaySec = 0
        return c
    }

    /** 한 번의 실행(일반 또는 예약 세션 하나)이 끝났을 때. 세션이 남았으면 다음으로, 아니면 정지. */
    private fun onRunDone(message: String) {
        if (autoPhase != AutoPhase.NONE) {
            endCurrentRun()
            autoPhaseDone()
        } else if (scheduleSessions.isNotEmpty()) {
            // 이 세션 매크로가 자기 반복을 다 마쳤다.
            // 뒤에 세션이 더 있으면 그 시각까지 유휴 대기(틱이 선점 실행), 마지막이면 종료한다.
            sessionDone = sessionIdx
            planResumes = 0
            if (sessionIdx in 0 until scheduleSessions.size - 1) {
                endCurrentRun()
                val now = SystemClock.uptimeMillis()
                val n = sessionIdx + 1
                if (scheduleSessions[n].afterPrev && sessionFireAt[n] == Long.MAX_VALUE) {
                    sessionFireAt[n] = now + scheduleSessions[n].startSec * 1000L
                }
                persistPlan()
                val next = nextFireAfter(sessionIdx)
                if (next <= now) advanceSession() else waitUntil(next)
            } else {
                baseConfig?.let { config = it; rebuildMarkers() }
                finishOrEndMacro(message)
            }
        } else {
            finishOrEndMacro(message)
        }
    }

    // ------------------------------------------------------------- 타이머 자동 세팅
    /** 이동 → 타이머 읽기 → 복귀 → 대기 → 본 매크로 → 처음부터. test 면 읽기까지만 하고 결과를 보여준다. */
    private fun startAuto(test: Boolean, resumes: Int = 0) {
        if (running) return
        if (resumes == 0) cancelResume()
        val a = config.auto.dup()
        val missing = missingMacros(a)
        val problem = when {
            !a.hasRegion -> "⏰ 예약 → 타이머 자동에서 '타이머 위치'를 먼저 지정하세요"
            a.timers.any { !it.hasRegion } -> "⏰ 예약 → 타이머 자동에서 '타이머 2 위치'를 먼저 지정하세요"
            !test && a.timers.any { it.mainMacro.isEmpty() } && config.points.isEmpty() -> "⏰ 예약 → 타이머 자동에서 '시간이 되면 실행할 매크로'를 고르세요"
            missing.isNotEmpty() -> "저장된 매크로 '${missing[0]}'이(가) 없습니다. 타이머 자동 설정을 확인하세요"
            else -> null
        }
        if (problem != null) { Toast.makeText(this, problem, Toast.LENGTH_LONG).show(); return }
        CapturePermissionActivity.ensure(this) {
            if (running || panel == null) return@ensure
            auto = a
            autoTest = test
            autoTries = 0
            autoFireAt = 0L
            autoFires.fill(0L)
            autoIdx = 0
            autoPeek = false
            autoPeeking = false
            autoMained = false
            idleTimers = null
            enterRunning(if (test) "타이머 읽기 시험" else "타이머 자동", waiting = true)
            planResumes = resumes
            baseConfig = config
            when {
                // 잡아 둔 타이머가 곧 끝나 다시 읽을 틈이 없으면 읽지 않고 바로 이어서 기다린다
                !test && takeBooking() -> {
                    autoBackToIdle = true
                    if (resumes > 0 && a.backMacro.isNotEmpty()) autoRunMacro(AutoPhase.BACK, a.backMacro, null) else autoIdle()
                }
                // 죽었다가 이어하는 경우 어느 화면인지 모르므로 복귀부터 한다
                resumes > 0 -> autoRestart()
                else -> autoGo()
            }
            persistPlan()
        }
    }

    private fun enterPhase(p: AutoPhase): Int {
        autoPhase = p
        startAt = 0L
        updateInfo()
        return ++autoGen
    }

    /**
     * 단계 매크로를 실행한다. 이동·복귀는 끝나야 다음으로 넘어가므로 무한 반복이면 1회로 본다.
     * '시간 동안 반복' 매크로는 그 시간만큼 돌고 스스로 끝난다. 대기 중 매크로는 횟수처럼 그 시간과 실행 시간 제한도 무시하고 계속 돈다.
     */
    private fun autoRunMacro(phase: AutoPhase, name: String, repeats: Int?) {
        val c = loadRunMacro(name)
        if (c == null) { autoStop("매크로 '$name'을(를) 불러오지 못해 정지했습니다"); return }
        enterPhase(phase)
        if (phase == AutoPhase.IDLE) { c.maxRunSeconds = 0; c.maxRunMinutes = 0 }
        config = c
        rebuildMarkers()
        activeRepeat = repeats ?: if (c.maxRunSeconds > 0) c.repeat else c.repeat.coerceAtLeast(1)
        runLog("⏲ ${phase.label}: ${name.ifEmpty { "이 매크로" }} (${if (activeRepeat == 0) "무한" else "${activeRepeat}회"})")
        beginRun()
    }

    private fun autoGo() {
        autoIdx = 0
        autoReadBroken = false
        autoGoRead(0)
    }

    /** i번째 타이머가 보이는 화면으로 가서 읽는다. */
    private fun autoGoRead(i: Int) {
        autoReadIdx = i
        val go = auto.timers[i].goMacro
        if (go.isEmpty()) autoRead() else autoRunMacro(AutoPhase.GO, go, null)
    }

    /** 원래 화면으로 돌아간 다음 처음부터 다시 한다. */
    private fun autoRestart() {
        autoBackToIdle = false
        if (auto.backMacro.isEmpty()) autoGo() else autoRunMacro(AutoPhase.BACK, auto.backMacro, null)
    }

    private fun autoPhaseDone() {
        when (autoPhase) {
            AutoPhase.GO -> autoRead()
            AutoPhase.BACK -> if (autoBackToIdle) autoIdle() else autoGo()
            // 한 바퀴 더 돌 시간이 없거나, 대기 중 매크로가 시간 제한 등으로 먼저 끝남
            AutoPhase.IDLE -> when {
                autoPeek && !idleCut -> autoPeekAgain()
                target.leadSec > 0 -> autoGoWait()
                else -> waitUntil(autoFireAt)
            }
            AutoPhase.WAIT -> autoNextRoute()
            AutoPhase.MAIN -> {
                autoMained = true
                planResumes = 0
                persistPlan()
                when {
                    detached != null && !auto.loop && autoFires.none { it > 0L } -> finishDetached("잡힌 타이머 매크로를 마쳤습니다")
                    autoTakeOther() -> { autoBackToIdle = true; if (auto.backMacro.isEmpty()) autoIdle() else autoRunMacro(AutoPhase.BACK, auto.backMacro, null) }
                    auto.loop -> autoRestart()
                    detached != null -> finishDetached("잡힌 타이머 매크로를 마쳤습니다")
                    else -> autoStop("본 매크로까지 마쳤습니다")
                }
            }
            else -> Unit
        }
    }

    /**
     * 한 타이머의 본 매크로를 마친 뒤, 읽어 둔 다른 타이머로 바로 넘어갈지. 타이머를 다시 읽고 와도 늦지 않으면
     * 다시 읽는 쪽이 정확하므로 false (되풀이하지 않는 설정이면 다시 읽지 않으므로 항상 넘어간다).
     */
    private fun autoTakeOther(): Boolean {
        val i = autoFires.indices.filter { autoFires[it] > 0L }.minByOrNull { autoFires[it] } ?: return false
        val old = autoIdx
        autoIdx = i
        autoFireAt = autoFires[i]
        if ((auto.loop || detached != null) && SystemClock.uptimeMillis() + rereadMs() < leaveBy()) { autoIdx = old; autoFireAt = 0L; return false }
        runLog("⏲ 타이머 ${i + 1} 차례 (${Ui.hms((autoFireAt - SystemClock.uptimeMillis()).coerceAtLeast(0) / 1000)} 남음)")
        return true
    }

    /** 타이머를 다시 읽고 돌아오는 데 넉넉히 걸리는 시간(ms) */
    private fun rereadMs(): Long =
        2 * macroMs(auto.backMacro) + auto.timers.sumOf { macroMs(it.goMacro) + auto.settleMs + autoReadMs } + 10_000L

    /** 안 떠 있던 타이머를 다시 읽으러 간다. 읽어 둔 다른 타이머에 늦을 것 같으면 가지 않고 하던 대로 기다린다. */
    private fun autoPeekAgain() {
        planResumes = 0
        persistPlan()
        idleTimers = if (timerNext.any { it != Long.MAX_VALUE } || mainIdx.isNotEmpty()) timerNext.clone() to timerEnd.clone() else null
        endCurrentRun()
        if (autoFireAt > 0L && SystemClock.uptimeMillis() + rereadMs() >= leaveBy()) { autoIdle(); return }
        autoPeeking = true
        autoGo()
    }

    private fun autoStop(msg: String) {
        if (detached != null) { finishDetached(msg); return }
        lastStopReason = msg
        stop()
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /** 화면이 뜨기를 기다렸다가 타이머를 여러 번 읽어, 제대로 줄어드는 값일 때만 받아들인다. */
    private fun autoRead() {
        val gen = enterPhase(AutoPhase.READ)
        val tracker = TimerTracker()
        var lastText = ""
        val timer = auto.timers[autoReadIdx]
        // 타이머 2 가 같은 화면에 있으면 화면이 뜨기를 또 기다릴 필요가 없다
        val settle = if (autoReadIdx > 0 && timer.goMacro.isEmpty()) 0L else auto.settleMs.toLong()
        val deadline = SystemClock.uptimeMillis() + settle + AUTO_READ_TIMEOUT_MS
        // 전에도 안 떠 있던 타이머는 숫자가 하나도 안 보이면 오래 기다리지 않는다
        val glance = if (canPeek() && (autoPeeking || autoMained) && autoFires[autoReadIdx] == 0L) SystemClock.uptimeMillis() + settle + AUTO_PEEK_MS else Long.MAX_VALUE
        val readFrom = SystemClock.uptimeMillis() + settle
        var tries = 0
        var seen = false
        val hurry = hurryAt()
        fun givenUp(now: Long) = when {
            now >= hurry -> true // 이미 읽은 타이머에 늦지 않으려면 지금 가야 한다
            hurry != Long.MAX_VALUE && !seen && hurry - now < HURRY_MS && now > readFrom + AUTO_PEEK_MS -> true
            seen && tries < AUTO_READ_MIN_TRIES -> now > readFrom + AUTO_READ_LIMIT_MS
            now > deadline -> true
            else -> !seen && tries >= 3 && now > glance
        }
        fun again() {
            val began = SystemClock.uptimeMillis()
            readTimer(timer) { at, text, reading, bmp ->
                bmp?.recycle()
                if (!running || gen != autoGen) return@readTimer
                if (text.isNotEmpty()) lastText = text
                tries++
                if (reading != null) seen = true
                val end = reading?.let { tracker.add(at, it) }
                autoReadMs = maxOf(autoReadMs, SystemClock.uptimeMillis() - readFrom)
                when {
                    reading != null && end != null -> autoGotTimer(end, reading, text)
                    givenUp(SystemClock.uptimeMillis()) -> autoReadMissed(lastText)
                    else -> handler.postDelayed({ if (running && gen == autoGen) again() }, (1200 - (SystemClock.uptimeMillis() - began)).coerceAtLeast(50))
                }
            }
        }
        handler.postDelayed({ if (running && gen == autoGen) again() }, settle)
    }

    private fun autoGotTimer(end: Long, r: TimerReading, text: String) {
        val left = (end - SystemClock.uptimeMillis()).coerceAtLeast(0) / 1000
        runLog("⏲ ${autoTimerName(autoReadIdx)} 읽음: \"${text.take(40)}\" → ${Ui.hms(left)} 남음${if (r.hasSeconds) "" else " (분 단위)"}")
        autoFires[autoReadIdx] = end + auto.timers[autoReadIdx].offsetMs
        syncBooking()
        autoReadNext("")
    }

    /** 이번에 읽는 타이머 말고 이미 읽어 둔 타이머에 늦지 않으려면 늦어도 읽기를 그만둬야 하는 시각 (없으면 MAX) */
    private fun hurryAt(): Long = auto.timers.indices.filter { it != autoReadIdx && autoFires[it] > SystemClock.uptimeMillis() }
        .minOfOrNull { i -> autoFires[i] - macroMs(auto.backMacro) - (if (auto.timers[i].leadSec > 0) auto.waitRoute(i).sumOf { macroMs(it) } else 0L) - 3000L } ?: Long.MAX_VALUE

    private fun autoTimerName(i: Int) = if (auto.timers.size > 1) "타이머 ${i + 1}" else "타이머"

    /** 이번 타이머를 못 읽었다. 타이머가 둘이면 안 보이는 것은 건너뛰고 읽은 것만 쓴다 (전에 읽어 둔 시각이 아직 안 지났으면 그것을 쓴다). */
    private fun autoReadMissed(text: String) {
        if (text.startsWith("(화면")) autoReadBroken = true // 캡처 실패나 화면 방향이 다름
        if (auto.timers.size > 1) runLog("⏲ ${autoTimerName(autoReadIdx)} 못 읽음 (보인 글자: \"${text.take(60)}\")")
        if (autoFires[autoReadIdx] <= SystemClock.uptimeMillis()) autoFires[autoReadIdx] = 0L
        syncBooking()
        autoReadNext(text)
    }

    /** 다음 타이머를 읽거나, 다 읽었으면 먼저 끝나는 타이머를 고른다. */
    private fun autoReadNext(text: String) {
        if (autoReadIdx + 1 < auto.timers.size) {
            endCurrentRun()
            val from = autoReadIdx
            autoReadIdx++
            // 다음 타이머 화면까지 다녀올 틈이 없으면 읽은 타이머부터 한다
            if (autoTest || SystemClock.uptimeMillis() + macroMs(auto.timers[autoReadIdx].goMacro) < hurryAt()) { autoGoRead(autoReadIdx); return }
            runLog("⏲ 타이머 ${from + 1} 이(가) 곧 끝나 ${autoTimerName(autoReadIdx)} 은(는) 나중에 읽음")
        }
        val now = SystemClock.uptimeMillis()
        val best = auto.timers.indices.filter { autoFires[it] > 0L }.minByOrNull { autoFires[it] }
        val peeked = autoPeeking
        autoPeeking = false
        if (best == null) {
            if (autoTest || autoReadBroken || !canPeek()) { autoReadFailed(text); return }
            // 둘 다 아직 안 떠 있다: 평소 매크로를 돌고 와서 다시 읽는다
            autoTries = 0
            autoIdx = 0
            autoFireAt = 0L
            runLog("⏲ 타이머가 아직 없음" + if (detached == null) " → 평소 매크로를 돌고 다시 읽음" else "")
            if (!peeked && detached == null) Toast.makeText(this, "타이머가 아직 없어 평소 매크로를 돌고 다시 읽습니다", Toast.LENGTH_SHORT).show()
            autoBackToIdle = true
            if (auto.backMacro.isEmpty()) autoIdle() else autoRunMacro(AutoPhase.BACK, auto.backMacro, null)
            return
        }
        val known = autoFireAt > 0L && autoIdx == best
        fun left(i: Int) = Ui.hms((autoFires[i] - auto.timers[i].offsetMs - now).coerceAtLeast(0) / 1000)
        if (autoTest) {
            autoStop(if (auto.timers.size == 1) "읽기 성공: ${left(0)} 남음"
            else auto.timers.indices.joinToString("\n") { "타이머 ${it + 1}: " + if (autoFires[it] > 0L) "${left(it)} 남음" else "읽지 못함" })
            return
        }
        autoTries = 0
        autoIdx = best
        autoFireAt = autoFires[best]
        if (!known) Toast.makeText(this, "${autoTimerName(best)} ${left(best)} → '${target.mainLabel}' 예약", Toast.LENGTH_SHORT).show()
        if (auto.timers.size > 1) runLog("⏲ 타이머 ${best + 1} 이(가) 먼저 → '${target.mainLabel}'")
        autoBackToIdle = true
        // 지금은 마지막 타이머를 읽은 화면에 있다. 고른 타이머의 화면이기도 한가
        val here = target.waitMacro.isEmpty() && (best until auto.timers.lastIndex).all { auto.timers[it + 1].goMacro.isEmpty() }
        // 돌아가 봐야 한 바퀴도 못 돌고 다시 와야 하면, 타이머를 읽은 이 자리에서 그대로 기다린다
        if (target.leadSec > 0 && here &&
            !roomForCycle(SystemClock.uptimeMillis() + macroMs(auto.backMacro), if (detached != null) 0L else idleCycleMs() ?: 0L)) {
            runLog("⏲ 정한 시간 안이거나 한 바퀴 돌 시간이 없어 이 자리에서 대기 (${left(best)} 남음)")
            autoHold()
            return
        }
        if (auto.backMacro.isEmpty()) autoIdle() else autoRunMacro(AutoPhase.BACK, auto.backMacro, null)
    }

    /** 매크로를 끝까지 한 번 실행하는 데 걸리는 예상 시간(ms) */
    private fun macroMs(name: String): Long {
        val c = (if (name.isEmpty()) null else loadRunMacro(name)) ?: return 0L
        val limit = if (c.limitSec > 0) c.limitSec * 1000.0 else Double.MAX_VALUE
        if (c.repeat == 0 && c.maxRunSeconds > 0) return limit.toLong()
        return minOf((Store.cycleMs(c, c) ?: 0.0) * c.repeat.coerceAtLeast(1), limit).toLong()
    }

    /** 대기 중 매크로 한 바퀴의 예상 시간(ms). 매크로가 없거나 바퀴가 없으면 null */
    private fun idleCycleMs(): Long? =
        idleName()?.let { loadRunMacro(it) }?.let { Store.cycleMs(it, it)?.toLong() }

    /** 기다리는 동안 돌릴 매크로 (빈 문자열 = 이 매크로). 가만히 기다리거나 이 매크로에 포인트가 없으면 null */
    private fun idleName(): String? = auto.idleRun?.takeIf { it.isNotEmpty() || (baseConfig ?: config).points.isNotEmpty() }

    /** 타이머가 정한 시간(예: 20분) 안으로 들어오는 시각. 이때부터는 돌던 바퀴만 마치고 대기 장소로 간다 */
    private fun windowAt(): Long = autoFireAt - target.leadSec * 1000L

    /** 대기 장소까지 가서 본 매크로를 제때 시작하려면 늦어도 출발해야 하는 시각 */
    private fun mustLeaveAt(): Long = autoFireAt - auto.waitRoute(autoIdx).sumOf { macroMs(it) }

    private fun leaveBy(): Long = minOf(windowAt(), mustLeaveAt())

    /** at 에서 대기 중 매크로를 한 바퀴(one ms) 더 돌아도 되는가: 아직 정한 시간 밖이고, 돌고 와도 타이머를 놓치지 않을 때 */
    private fun roomForCycle(at: Long, one: Long) = at < windowAt() && at + one <= mustLeaveAt()

    /** 대기 중 매크로: 한 바퀴를 막 끝낸 시각 at 에서 이제 대기 장소로 갈 차례인가. */
    private fun lastIdleCycle(at: Long): Boolean {
        if (autoPhase != AutoPhase.IDLE || !idleByCycle || cycle <= 0) return false
        // 기기가 느려 예상보다 오래 걸리면 실제로 걸린 평균을 쓴다
        val one = maxOf(idleOneMs, (at - idleStartedAt) / cycle)
        if (roomForCycle(at, one)) return false
        idleCut = true
        runLog("⏲ ${cycle}바퀴 돌고 멈춤 (한 바퀴 ${Ui.hms(one / 1000)}, 본 매크로까지 ${Ui.hms((autoFireAt - at) / 1000)})")
        return true
    }

    /** 대기 장소로 간다. 가는 도중에 시간이 되면 도착한 다음 본 매크로를 실행한다. */
    private fun autoGoWait() {
        endCurrentRun()
        autoRouteLeft = auto.waitRoute(autoIdx)
        autoNextRoute()
    }

    private fun autoNextRoute() {
        val next = autoRouteLeft.firstOrNull() ?: return autoHold()
        autoRouteLeft = autoRouteLeft.drop(1)
        autoRunMacro(AutoPhase.WAIT, next, null)
    }

    /** 대기 장소에서 본 매크로 시각까지 가만히 기다린다. 되풀이하도록 정했으면 쉬었다가 다시 대기 장소로 간다. */
    private fun autoHold() {
        val gen = enterPhase(AutoPhase.WAIT)
        waitUntil(autoFireAt)
        autoTick()
        if (!running || !target.waitAgain) return
        val route = auto.waitRoute(autoIdx)
        val next = SystemClock.uptimeMillis() + target.waitGapSec * 1000L
        // 본 매크로에 늦을 만큼 오래 걸리면 다시 가지 않는다
        if (route.isEmpty() || next > autoFireAt - target.waitUntilSec * 1000L || next > mustLeaveAt()) return
        handler.postDelayed({ if (running && gen == autoGen) autoGoWait() }, target.waitGapSec * 1000L)
    }

    private fun autoReadFailed(text: String) {
        autoTries++
        runLog("⏲ 타이머를 읽지 못함 (${autoTries}번째, 보인 글자: \"${text.take(60)}\")")
        when {
            autoTest -> autoStop("읽지 못했습니다. 보인 글자: ${text.take(40).ifEmpty { "없음" }}")
            autoTries > auto.retries -> {
                autoStop("타이머를 ${autoTries}번 읽지 못해 정지했습니다")
                AutoEnable.notifyEnable(this, "타이머를 ${autoTries}번 읽지 못해 정지했습니다", toSettings = false)
            }
            else -> autoRestart()
        }
    }

    /** 안 떠 있는 타이머를 바퀴 사이에 다시 보러 갈 수 있는가: 타이머 2개를 쓰고, 평소 돌릴 매크로가 있을 때 */
    private fun canPeek() = auto.timers.size > 1 && (auto.loop || !autoMained) && if (detached != null) true else idleName()?.let { loadRunMacro(it) } != null

    /** 안 떠 있는 타이머가 있으면 대기 중 매크로를 몇 바퀴 돌고 다시 읽으러 갈지. 0 = 다시 읽지 않는다 */
    private fun peekRepeats(now: Long): Int {
        if (auto.timers.indices.none { autoFires[it] == 0L } || !canPeek()) return 0
        // 예약 포인트만 있어 바퀴가 없는 매크로는 1분쯤 돌린 것을 한 바퀴로 본다
        val one = (idleCycleMs() ?: AUTO_NO_CYCLE_MS).coerceAtLeast(1)
        val n = ((AUTO_PEEK_GAP_MS + one - 1) / one).coerceAtLeast(1)
        return if (autoFireAt == 0L || now + n * one + rereadMs() < leaveBy()) n.toInt() else 0
    }

    /** 본 매크로 시각까지 기다린다 (대기 중 매크로가 있으면 돌리면서). */
    private fun autoIdle() {
        val now = SystemClock.uptimeMillis()
        idleCut = false
        if (detached != null) {
            // 다음 타이머까지 멀면 하던 것으로 돌아가고, 가까우면 이 자리에서 이어서 기다린다
            if (autoFireAt == 0L || (autoMained && now + BOOK_STAY_MS < leaveBy())) { finishDetached("잡힌 타이머 매크로를 마쳤습니다"); return }
            if (target.leadSec > 0) { autoGoWait(); return }
            if (autoFireAt <= now) { autoMain(); return }
            enterPhase(AutoPhase.IDLE)
            waitUntil(autoFireAt)
            autoTick()
            return
        }
        val peek = peekRepeats(now)
        autoPeek = peek > 0
        if (autoFireAt == 0L) { // 둘 다 아직 안 떠 있음
            idleByCycle = false
            if (autoPeek) { autoRunMacro(AutoPhase.IDLE, idleName()!!, peek); peekLater() } else autoRestart()
            return
        }
        // 이미 시간이 됐어도, 대기 장소에서 시작하는 매크로라면 거기까지는 가서 실행한다
        if (autoFireAt <= now) { if (target.leadSec > 0) autoGoWait() else autoMain(); return }
        idleByCycle = false
        var cutAt = Long.MAX_VALUE // 바퀴를 셀 수 없으면 이 시각에 바로 끊고 대기 장소로 간다
        if (target.leadSec > 0) {
            val one = idleCycleMs()
            if (!roomForCycle(now, one ?: 0L)) { autoGoWait(); return }
            if (one == null) cutAt = leaveBy() else { idleByCycle = true; idleOneMs = one; idleStartedAt = now }
        }
        val idle = idleName()
        if (idle != null) autoRunMacro(AutoPhase.IDLE, idle, peek)
        else { enterPhase(AutoPhase.IDLE); waitUntil(autoFireAt) }
        if (autoPeek) peekLater()
        if (running) autoTick(cutAt)
    }

    /** 바퀴를 셀 수 없는 평소 매크로는 스스로 끝나지 않으므로, 정한 시간이 지나면 끊고 타이머를 다시 읽으러 간다. */
    private fun peekLater() {
        if (!running || idleCycleMs() != null) return
        val gen = autoGen
        handler.postDelayed({ if (running && gen == autoGen) autoPeekAgain() }, AUTO_NO_CYCLE_MS)
    }

    private fun autoTick(cutAt: Long = Long.MAX_VALUE) {
        val gen = autoGen
        fun tick() {
            if (!running || gen != autoGen) return
            val rest = autoFireAt - SystemClock.uptimeMillis()
            if (rest <= 0) { autoMain(); return }
            if (SystemClock.uptimeMillis() >= cutAt) { autoGoWait(); return }
            updateInfo()
            handler.postDelayed({ tick() }, minOf(rest, 1000L))
        }
        tick()
    }

    private fun autoMain() {
        autoFireAt = 0L
        autoFires[autoIdx] = 0L
        syncBooking()
        idleTimers = null
        endCurrentRun()
        autoRunMacro(AutoPhase.MAIN, target.mainMacro, target.mainRepeats)
        if (running && auto.cutMain) cutMainAtNext()
    }

    /** 본 매크로가 도는 중에 다른 타이머가 0이 되면 끊고 넘어간다. 거의 동시거나 이미 지나 있었다면 둘 다 하도록 끊지 않는다. */
    private fun cutMainAtNext() {
        val now = SystemClock.uptimeMillis()
        val next = autoFires.indices.filter { autoFires[it] > now + AUTO_SAME_MS }.minByOrNull { autoFires[it] } ?: return
        val gen = autoGen
        handler.postDelayed({
            if (!running || gen != autoGen) return@postDelayed
            runLog("⏲ 타이머 ${next + 1} 시간이 되어 '${target.mainLabel}'을(를) 끊고 넘어감")
            endCurrentRun()
            autoPhaseDone()
        }, autoFires[next] - now)
    }

    // ------------------------------------------------------------- 잡아 둔 타이머 (모든 매크로 공용)
    private var booking: Booking? = null
    /** 지금 매크로와 상관없이, 잡아 둔 타이머를 실행하는 중이면 그 타이머 */
    private var detached: Booking? = null
    /** 잡아 둔 타이머를 실행하느라 끊은 실행. 다 하면 이어서 한다 (null = 멈춰 있었음) */
    private class Back(val plan: RunPlan?, val auto: Boolean, val repeatLeft: Int, val endLeft: Long, val waitLeft: Long)
    private var goBack: Back? = null
    private var nextEndLeft = 0L
    /** 곧 하던 실행으로 돌아가려고 걸어 둔 작업. 그 사이 정지하거나 매크로를 바꾸면 취소한다 */
    private var pendingBack: Runnable? = null

    /** 지금 도는 타이머 자동이 잡아 둔 타이머를 스스로 챙기고 있는가 */
    private fun ownsBooking() = running && autoPhase != AutoPhase.NONE && !autoTest && (detached != null || booking?.auto == auto)

    private fun missingMacros(a: AutoTimer): List<String> {
        val names = Store.macroNames(this)
        return (listOf(a.backMacro, a.idleRun ?: "") + a.timers.flatMap { listOf(it.goMacro, if (it.leadSec > 0) it.waitMacro else "", it.mainMacro) }).filter { it.isNotEmpty() && it !in names }
    }

    /** 읽은 시각이 바뀌거나 본 매크로를 시작했을 때, 잡아 둔 타이머에도 옮긴다. */
    private fun syncBooking() {
        if (autoTest || !(baseConfig ?: config).keepTimers) return
        val old = booking
        if (autoFires.none { it > 0L }) {
            if (ownsBooking()) { booking = null; Store.saveBooking(this, null) }
            return
        }
        val d = detached
        val own = baseConfig ?: config
        val b = Booking(auto.dup(), d?.owner ?: own.currentMacro, d?.self ?: Store.snapshot(own), autoFires.clone())
        if (old != null && old.auto == b.auto) for (i in 0..1) b.held[i] = old.held[i] && kotlin.math.abs(old.fires[i] - b.fires[i]) < 3000L
        booking = b
        planBooking()
    }

    /** 타이머마다 언제 움직이기 시작할지 정하고, 저장하고, 시계를 건다. */
    private fun planBooking() {
        val b = booking ?: return
        val back = macroMs(b.auto.backMacro)
        for (i in 0..1) {
            val t = b.auto.timers.getOrNull(i)
            if (t == null) b.fires[i] = 0L
            b.departs[i] = if (t == null || b.fires[i] <= 0L) Long.MAX_VALUE else {
                val lead = t.leadSec * 1000L
                val latest = b.fires[i] - back - if (lead > 0) b.auto.waitRoute(i).sumOf { macroMs(it) } else 0L
                if (lead > 0 && !b.held[i]) minOf(latest, b.fires[i] - lead - back) else latest
            }
        }
        if (b.fires.none { it > 0L }) { booking = null; Store.saveBooking(this, null); return }
        Store.saveBooking(this, b)
        uiHandler.removeCallbacks(bookTick)
        uiHandler.post(bookTick)
    }

    private fun clearBooking(why: String) {
        if (booking == null) return
        runLog("⏰ 잡아 둔 타이머 지움 ($why)")
        booking = null
        Store.saveBooking(this, null)
        uiHandler.removeCallbacks(bookTick)
        if (!running) {
            hideRunNotification()
            setKeepScreenOn(false)
            releaseWakeLock()
            updateInfo()
            updateScheduleView()
        }
    }

    /** 타이머 설정을 고치면 그 매크로가 잡아 둔 타이머에도 바로 반영한다. */
    private fun rebook(name: String, a: AutoTimer) {
        val b = booking ?: return
        if (!config.keepTimers) { clearBooking("설정에서 끔"); return }
        if (b.owner != name) return
        if (!a.enabled) { clearBooking("타이머 자동을 끔"); return }
        for (i in 0..1) if (b.fires[i] > 0L) b.fires[i] += ((a.timers.getOrNull(i)?.offsetMs ?: 0) - (b.auto.timers.getOrNull(i)?.offsetMs ?: 0)).toLong()
        b.auto = a.dup()
        planBooking()
    }

    /** 멈춰 있어도 시간을 놓치지 않게 화면을 켜 두고 알림을 띄운다. */
    private fun keepAwakeForBooking() {
        if (running) return
        setKeepScreenOn(true)
        acquireWakeLock(bright = false)
        showRunNotification()
    }

    /**
     * 정지할 때: 잡아 둔 타이머는 그대로 두되, 이미 움직이던 타이머가 곧바로 다시 시작되지 않게 한다.
     * 미리 가서 기다리던 중이었으면 시간에 맞춰서만 다시 가고, 그럴 틈도 없으면 이번 것은 취소한다.
     */
    private fun holdBooking() {
        val b = booking ?: return
        if (!(baseConfig ?: config).keepTimers) { clearBooking("설정에서 끔"); return }
        if (!ownsBooking()) return
        val soon = SystemClock.uptimeMillis() + 3000L
        if (b.departs.none { it <= soon }) return
        for (i in 0..1) if (b.departs[i] <= soon) b.held[i] = true
        planBooking()
        for (i in 0..1) if (b.fires[i] > 0L && b.departs[i] <= soon) {
            runLog("⏰ 실행 직전에 정지해 이번 ${b.label(i)} 은(는) 취소")
            b.fires[i] = 0L
        }
        planBooking()
    }

    private fun bookLeft(): String {
        val b = booking ?: return ""
        if (!config.showTimers || ownsBooking()) return ""
        val at = b.fires.filter { it > 0L }.minOrNull() ?: return ""
        return "\n⏰" + Ui.hms((at - SystemClock.uptimeMillis() + 999).coerceAtLeast(0) / 1000)
    }

    /** 잡아 둔 타이머 안내. 지금 도는 타이머 자동이 이미 보여주고 있으면 null. */
    private fun bookText(): String? {
        val b = booking ?: return null
        if (ownsBooking()) return null
        return "잡힌 타이머\n" + b.fires.indices.filter { b.fires[it] > 0L }.sortedBy { b.fires[it] }
            .joinToString("\n") { "${Ui.hms((b.fires[it] - SystemClock.uptimeMillis() + 999).coerceAtLeast(0) / 1000)} 뒤 ${b.label(it)}" }
    }

    /** 정지했어도 잡아 둔 타이머가 남아 있으면 알려준다. */
    private fun bookToast(head: String): Boolean {
        val b = booking ?: return false
        val i = b.fires.indices.filter { b.fires[it] > 0L }.minByOrNull { b.fires[it] } ?: return false
        Toast.makeText(this, "$head\n${Ui.hms((b.fires[i] - SystemClock.uptimeMillis()).coerceAtLeast(0) / 1000)} 뒤 '${b.label(i)}'은(는) 실행됩니다 (지우기: 예약)", Toast.LENGTH_LONG).show()
        return true
    }

    private val bookTick: Runnable = object : Runnable {
        override fun run() {
            if (booking == null) return
            try {
                if (!ownsBooking()) {
                    checkBooking()
                    if (autoPhase != AutoPhase.READ) { updateInfo(); updateScheduleView() } // 캡처하느라 숨긴 표시를 되살리지 않게
                }
            } catch (e: Throwable) {
                recordTickError("잡아 둔 타이머", e)
            }
            val b = booking ?: return
            val left = (b.departs.minOrNull() ?: Long.MAX_VALUE) - SystemClock.uptimeMillis()
            uiHandler.removeCallbacks(this)
            uiHandler.postDelayed(this, if (left in 1L..999L) left else 1000L)
        }
    }

    private fun checkBooking() {
        val b = booking ?: return
        // 이어하기를 기다리거나, 녹화·위치 지정·시험·창 입력·설정 화면을 쓰는 중이면 끝날 때까지 미룬다
        if (panel == null || pendingResume != null || autoTest || recorder != null || regionPicker != null ||
            SettingsActivity.instance != null || dialogs.any { it.get()?.isShowing == true }) return
        val now = SystemClock.uptimeMillis()
        val i = b.departs.indices.minByOrNull { b.departs[it] } ?: return
        if (b.departs[i] > now) {
            if (b.departs[i] - now <= BOOK_WARN_MS && b.warned != b.departs[i]) {
                b.warned = b.departs[i]
                Toast.makeText(this, "잠시 뒤 잡힌 타이머 '${b.label(i)}'을(를) 시작합니다", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (b.fires[i] < now - BOOK_LATE_MS) {
            runLog("⏰ '${b.label(i)}' 시간이 ${(now - b.fires[i]) / 60_000}분 지나 실행하지 않음")
            Toast.makeText(this, "'${b.label(i)}' 시간이 많이 지나 실행하지 않습니다", Toast.LENGTH_LONG).show()
            b.fires[i] = 0L
            planBooking()
            if (booking == null && !running) { hideRunNotification(); setKeepScreenOn(false); releaseWakeLock() }
            return
        }
        fireBooking(b, i)
    }

    /** 하던 것을 끊고(멈춰 있었으면 그냥) 잡아 둔 i번째 타이머의 대기 장소·본 매크로를 실행한다. */
    private fun fireBooking(b: Booking, i: Int) {
        val problem = when {
            !License.isApproved(this) -> "승인되지 않은 기기입니다"
            missingMacros(b.auto).isNotEmpty() -> "저장된 매크로 '${missingMacros(b.auto)[0]}'이(가) 없습니다"
            b.auto.timers[i].mainMacro.isEmpty() && !applySelf(b, Store.load(this)) -> "실행할 매크로에 포인트가 없습니다"
            else -> null
        }
        if (problem != null) {
            clearBooking(problem)
            Toast.makeText(this, "잡힌 타이머를 실행하지 못했습니다: $problem", Toast.LENGTH_LONG).show()
            return
        }
        val now = SystemClock.uptimeMillis()
        val back = if (!running) null else Back(
            if (scheduleSessions.isNotEmpty()) currentPlan() else null,
            autoPhase != AutoPhase.NONE,
            if (activeRepeat == 0) 0 else (activeRepeat - cycle).coerceAtLeast(1),
            if (runEndAt > 0L) (runEndAt - now).coerceAtLeast(1) else 0L,
            if (startAt > 0L) (startAt - now).coerceAtLeast(1) else 0L,
        )
        runLog("⏰ 잡힌 타이머 '${b.label(i)}' 시작 (${Ui.hms((b.fires[i] - now).coerceAtLeast(0) / 1000)} 남음${if (back != null) ", 하던 매크로는 잠시 멈춤" else ""})")
        lastStopReason = "잡힌 타이머 시간이 됨"
        stop()
        cancelResume()
        detached = b
        goBack = back
        auto = b.auto.dup()
        autoTest = false
        autoTries = 0
        b.fires.copyInto(autoFires)
        autoIdx = i
        autoFireAt = b.fires[i]
        autoPeek = false
        autoPeeking = false
        autoMained = false
        idleTimers = null
        autoBackToIdle = true
        enterRunning("잡힌 타이머", waiting = true)
        planResumes = 0
        baseConfig = config
        // 어느 화면인지 모르므로 돌아오는 매크로부터 한다
        if (auto.backMacro.isEmpty()) autoIdle() else autoRunMacro(AutoPhase.BACK, auto.backMacro, null)
    }

    /** 잡아 둔 타이머를 다 했다: 하던 실행이 있었으면 이어서 하고, 멈춰 있었으면 다시 멈춘다. */
    private fun finishDetached(msg: String) {
        val back = goBack
        lastStopReason = msg
        stop()
        if (!bookToast(msg)) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        if (back == null) return
        val task = Runnable {
            pendingBack = null
            if (running || panel == null || recorder != null || regionPicker != null || SettingsActivity.instance != null || dialogs.any { it.get()?.isShowing == true }) return@Runnable
            runLog("⏰ 하던 매크로를 이어서 함")
            start(back.plan)
            if (!running || back.plan != null || back.auto) return@Runnable
            activeRepeat = back.repeatLeft
            when {
                back.waitLeft > 0L -> if (startAt > 0L) startAt = SystemClock.uptimeMillis() + back.waitLeft
                startAt > 0L -> { startAt = 0L; nextEndLeft = back.endLeft; beginRun() } // 시작 대기는 이미 했다
                back.endLeft > 0L -> { nextEndLeft = back.endLeft; beginRun() }
            }
            updateInfo()
        }
        pendingBack = task
        uiHandler.postDelayed(task, 500)
    }

    /** 타이머를 읽은 매크로 자신을 c 에 올린다. 지금도 그 매크로면 지금 내용, 아니면 저장된 것, 저장한 적이 없으면 읽을 때의 내용. */
    private fun applySelf(b: Booking, c: Config): Boolean {
        val ok = when {
            (baseConfig ?: config).currentMacro == b.owner && c.points.isNotEmpty() -> { Store.fitToScreen(this, c); true }
            b.owner.isNotEmpty() && Store.applyMacro(this, b.owner, c) -> true
            else -> Store.applySnapshot(this, b.self, b.owner, c)
        }
        return ok && c.points.isNotEmpty()
    }

    /** ▶을 눌렀을 때: 같은 타이머를 이미 잡아 뒀으면 그 시각을 이어 쓴다. 다시 읽을 틈이 없으면 true. */
    private fun takeBooking(): Boolean {
        val b = booking ?: return false
        val now = SystemClock.uptimeMillis()
        val old = b.auto.timers
        auto.timers.forEachIndexed { i, t -> if (i < old.size && b.fires[i] > now && t.sameTimer(old[i])) autoFires[i] = b.fires[i] + t.offsetMs - old[i].offsetMs }
        val i = autoFires.indices.filter { autoFires[it] > now }.minByOrNull { autoFires[it] } ?: return false
        syncBooking()
        autoIdx = i
        autoFireAt = autoFires[i]
        if (now + rereadMs() >= mustLeaveAt()) {
            runLog("⏲ 잡아 둔 타이머 ${i + 1} 이(가) 곧 끝나 다시 읽지 않음 (${Ui.hms((autoFireAt - now) / 1000)} 남음)")
            return true
        }
        autoIdx = 0
        autoFireAt = 0L
        return false
    }

    /** 타이머 자리를 한 번 캡처해 읽는다. 캡처하는 동안 우리 앱의 표시(원·패널 등)는 잠깐 숨긴다. */
    private fun readTimer(a: AutoTimer, done: (at: Long, text: String, reading: TimerReading?, bmp: android.graphics.Bitmap?) -> Unit) {
        refreshScreenSize()
        val region = a.regionFor(screenW, screenH)
        if (region == null) { uiHandler.post { done(SystemClock.uptimeMillis(), "(화면 방향이 위치를 지정할 때와 다름)", null, null) }; return }
        hideForCapture(region)
        uiHandler.postDelayed({
            val at = SystemClock.uptimeMillis()
            ScreenReader.capture(this, region) { bmp ->
                showAfterCapture()
                if (bmp == null) done(at, "(화면 캡처 실패)", null, null)
                else ScreenReader.read(bmp, a.twoIsHourMinute) { text, r -> done(at, text, r, bmp) }
            }
        }, 120)
    }

    /** 시스템 창(화면 캡처 허용)이 떠 있는 동안 우리 표시를 모두 숨긴다. */
    fun setOverlaysHidden(hidden: Boolean) {
        if (hidden) {
            panel?.visibility = View.GONE
            setMarkersVisibility(View.GONE)
            (previewMarkers + listOfNotNull(scheduleView)).forEach { it.visibility = View.GONE }
        } else if (recorder == null && regionPicker == null) {
            panel?.visibility = View.VISIBLE
            applyMarkerVisibility()
        }
    }

    private fun hideForCapture(region: Rect) {
        (markers.map { it.view } + previewMarkers + listOfNotNull(scheduleView, memView, diagView)).forEach {
            if (it.visibility == View.VISIBLE) it.visibility = View.INVISIBLE
        }
        regionPicker?.setHidden(true)
        panel?.let { v ->
            val r = Rect(panelParams.x, panelParams.y, panelParams.x + v.width, panelParams.y + v.height)
            if (Rect.intersects(r, region)) v.visibility = View.INVISIBLE
        }
    }

    private fun showAfterCapture() {
        regionPicker?.let { it.setHidden(false); return } // 위치 지정 중에는 패널·마커를 계속 숨겨 둔다
        panel?.visibility = View.VISIBLE
        memView?.visibility = View.VISIBLE
        diagView?.visibility = View.VISIBLE
        applyMarkerVisibility()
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
        if (autoPhase == AutoPhase.IDLE) resumeIdleTimers(SystemClock.uptimeMillis())
        // 실행 중에는 마커가 움직이지 않으므로 터치 좌표를 한 번만 계산한다 (상태바/노치 오프셋 보정)
        // 마커 뷰가 아직 배치되지 않았을 수 있으므로(종료 매크로처럼 방금 그린 경우) 저장된 좌표를 바로 쓴다.
        // 마커 중심 = 포인트 좌표(화면 좌표)이므로 그대로 터치 지점이 된다.
        // 화면 밖(음수·해상도 초과) 좌표가 있으면 GestureDescription이 'Path bounds must not be negative'로
        // 예외를 던져 앱이 죽는다(안드로이드 7 등). 화면 안으로 제한해 둔다.
        targets = Screens.targets(config, Screens.current(this))
        if (config.stopMode != StopMode.BUTTON_ONLY) addTouchCatchers()
        // 매크로 전체 실행 시간 제한: '시간 동안 반복'과 설정의 '실행 시간 제한' 중 먼저 끝나는 쪽
        val limitSec = config.limitSec
        runEndAt = if (limitSec > 0) SystemClock.uptimeMillis() + (if (nextEndLeft > 0L) nextEndLeft else limitSec * 1000L) else 0L
        nextEndLeft = 0L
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
                runEndAt = 0L
                when {
                    endingPass -> updateInfo() // 이미 종결 동작을 하는 중이면 마저 한다
                    reachedEnd() -> onRunDone("설정한 실행 시간이 지나 정지했습니다")
                    else -> {
                        // 시간으로 끝날 때도 종결 동작은 한 번 실행한다. 돌던 묶음은 dispatchBatch 가 무효로 만든다
                        timerNext.fill(Long.MAX_VALUE)
                        activeTimed = -1
                        timedRepeat = 0
                        mainResumeAt = 0L
                        updateInfo()
                        dispatchBatch()
                    }
                }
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
        @Suppress("NAME_SHADOWING")
        val bright = bright || !(baseConfig ?: config).dimWhileWaiting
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
        val level = if (dim && (baseConfig ?: config).dimWhileWaiting) 0.05f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (panelParams.screenBrightness == level) return
        panelParams.screenBrightness = level
        wm.updateViewLayout(view, panelParams)
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    /** 실행 중 '정지' 버튼이 있는 알림을 띄운다 (원격 조종 등 화면 버튼을 못 누를 때 대비). */
    private fun buildRunNotification(
        title: String = "몬워클리커 실행 중",
        text: String = "알림의 '정지'를 누르면 멈춥니다",
    ): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL, "몬워클리커", NotificationManager.IMPORTANCE_LOW)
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
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, if (running) "정지" else "지우기", stopPi).build())
            .build()
        return n
    }

    private fun showRunNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val n = if (running) buildRunNotification() else buildRunNotification("잡힌 타이머 기다리는 중", "시간이 되면 매크로를 실행합니다. '지우기'를 누르면 취소합니다")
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
            if (intent?.action != ACTION_STOP) return
            if (running) { lastStopReason = "알림의 정지 버튼"; stop() } else clearBooking("알림에서 지움")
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
        cancelResume()
        if (!running) return
        holdBooking()
        detached = null
        goBack = null
        nextEndLeft = 0L
        runLog("■ 정지: $lastStopReason (실행 ${(SystemClock.uptimeMillis() - runStartedAt) / 60_000}분, 보냄=$sentCount 완료=$doneCount 취소=$cancelCount)")
        Store.markRunning(this, false)
        Store.clearPlan(this)
        running = false
        autoPhase = AutoPhase.NONE
        autoGen++
        autoFireAt = 0L
        autoTest = false // 시험이 끝난 뒤에도 남으면 다음 실행의 이어하기 계획이 저장되지 않는다
        sessionDone = -1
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
        if (::playBtn.isInitialized) {
            setBtn(playBtn, R.drawable.ic_play, "시작")
            playBtn.background = playBackground(false)
        }
        markers.forEachIndexed { k, m -> m.view.background = markerBackground(false, isScheduled(k), config.points.getOrNull(k)?.ending == true) }
        // 이미 보낸 터치가 끝날 때까지 기다렸다가 마커를 다시 만질 수 있게 한다
        handler.postDelayed({ if (!running) setMarkersTouchable(true) }, STOP_GRACE_MS)
        applyMarkerVisibility()
        updateInfo()
        screenChanged() // 실행하는 동안 화면이 바뀌었으면 원을 맞춘다
        if (booking != null) keepAwakeForBooking()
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
        // 투명해도 창 크기만큼 그래픽 메모리를 쓴다. 화면보다 크게 덮으면(예전엔 사방 3배) 수백 MB가 잡혀
        // 시작이 늦어지고 앱이 강제 종료될 수 있으므로 화면 크기에 딱 맞춘다. 회전하면 retarget 이 다시 만든다.
        refreshScreenSize()
        catcherSize = screenW to screenH
        val whole = TouchRegion.supported
        val rects = if (whole) listOf(intArrayOf(0, 0, screenW, screenH)) else coverLimited(holes)
        for (r in rects) {
            val view = View(this)
            if (whole) TouchRegion.install(view) {
                Region(0, 0, r[2], r[3]).apply { holes.forEach { h -> op(h[0], h[1], h[2], h[3], Region.Op.DIFFERENCE) } }
            }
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
                if (whole) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            wm.addView(view, params)
            catchers.add(view)
            // 구멍 모양이 시스템에 전해지기 전에는 화면 전체가 막혀 우리 터치를 사용자 터치로 오해한다: 전해진 뒤에 켠다
            if (whole) armCatcher(view, params)
        }
    }

    private fun armCatcher(view: View, params: WindowManager.LayoutParams) {
        handler.postDelayed({
            if (view !in catchers) return@postDelayed
            if (!view.isLaidOut) { armCatcher(view, params); return@postDelayed }
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
        }, CATCHER_ON_MS)
    }

    private fun removeTouchCatchers() {
        catchers.forEach { wm.removeView(it) }
        catchers.clear()
    }

    /**
     * TouchRegion 을 못 쓰는 기기용: 이어지는 조각을 합치고 큰 조각부터 MAX_CATCHERS 개만 덮는다.
     * 원 사이의 좁은 틈은 눌러도 정지되지 않지만, 창이 수백 개가 되어 앱이 굳는 것보다 낫다.
     */
    private fun coverLimited(holes: List<IntArray>): List<IntArray> {
        val out = mutableListOf<IntArray>()
        for (r in coverRects(holes, 0, 0, screenW, screenH)) {
            val above = out.firstOrNull { it[0] == r[0] && it[2] == r[2] && it[3] == r[1] }
            if (above != null) above[3] = r[3] else out.add(r)
        }
        return out.sortedByDescending { (it[2] - it[0]) * (it[3] - it[1]) }.take(MAX_CATCHERS)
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

    /** 타이머를 다시 읽고 온 평소 매크로의 예약 포인트를 이어 간다. 그사이 여러 번 밀렸으면 한 번만 누른다. */
    private fun resumeIdleTimers(now: Long) {
        val (next, end) = idleTimers ?: return
        idleTimers = null
        if (next.size != timerNext.size) return
        timerNext = next
        timerEnd = end
        config.points.forEachIndexed { i, p ->
            val gap = p.intervalSec * 1000L
            if (gap > 0 && next[i] < now) next[i] += (now - next[i]) / gap * gap
            if (next[i] != Long.MAX_VALUE && next[i] >= end[i]) next[i] = Long.MAX_VALUE
        }
    }

    /** 시각 at까지 차례가 된 예약 포인트 중 번호가 가장 앞선 것, 없으면 -1 */
    private fun dueTimer(at: Long): Int = timerNext.indices.firstOrNull { timerNext[it] <= at } ?: -1

    /** 예약 포인트 한 번 실행을 마친 뒤 다음 실행 시각을 정한다 (한 번만이거나 기간이 끝나면 종료). */
    private fun finishTimerFire(i: Int) {
        val p = config.points[i]
        val next = if (p.intervalSec > 0) timerNext[i] + p.intervalSec * 1000L else Long.MAX_VALUE
        timerNext[i] = if (next < timerEnd[i]) next else Long.MAX_VALUE
    }

    /** 한 바퀴의 실행 순서를 정한다. from: 이번에 실행할 포인트 번호들 (기본 순서 또는 종결 목록). */
    private fun setCycle(from: List<Int>) {
        val spans = Loops.spans(config.points)
        // 종결 패스에서는 종결 포인트에서 시작한 구간만 적용한다 (기본 순서의 반복이 종결 동작까지 되풀이하지 않게)
        order = RunOrder(from, if (endingPass) spans.filter { config.points[it.from].ending } else spans)
        rolledIndex = -1
    }

    /** 지금 단계를 확률에 따라 실제로 누를지. 같은 단계에서는 처음 정한 값을 지킨다. */
    private fun rollStep(pi: Int): Boolean {
        if (rolledIndex != index) {
            rolledIndex = index
            val c = config.points[pi].chance
            rolledTap = c >= 100 || Random.nextInt(100) < c
        }
        return rolledTap
    }

    /** 전체 반복이 끝났을 때. 종결 포인트가 있으면 종결 패스를 시작하고 false, 끝이면 true. */
    private fun reachedEnd(): Boolean {
        if (!endingPass && endingIdx.isNotEmpty()) {
            endingPass = true
            setCycle(endingIdx)
            index = 0
            tapRepeat = 0
            pointStartAt = 0L
            return order.size == 0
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
            if (activeTimed < 0 && order.size == 0) {
                cycle++
                if (!endingPass && lastIdleCycle(now + t)) activeRepeat = cycle
                if (endingPass || activeRepeat in 1..cycle) {
                    if (reachedEnd()) { finished = true; break }
                    continue // 종결 패스 시작됨
                }
                setCycle(mainIdx)
                t += config.loopDelayMs
                if (order.size == 0) { t += 200L; break }
                continue
            }
            var breakAfter = false // 이번 동작을 넣은 뒤 묶음을 끊을지 (다른 위치로 넘어갈 때)
            val timed = activeTimed >= 0
            val pi = if (timed) activeTimed else order.pointAt(index)
            val point0 = config.points[pi]
            // 그룹 경계에서 묶음을 끊는다: 한 그룹(과 그 반복)이 모두 끝난 뒤에야 다음 그룹이 시작되도록,
            // 이번 묶음에 담긴 그룹과 다른 그룹이 나오면 여기서 끊어 다음 묶음으로 넘긴다.
            val stepGroup = if (timed) -1 else order.groupAt(index)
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
            // 예약 포인트·시간반복 포인트는 매번 자기 확률로, 기본 순서는 단계마다 한 번 정한 값으로 터치 여부를 정한다.
            val doTap = if (timed || point.repeatSec > 0) point.chance >= 100 || Random.nextInt(100) < point.chance
                        else rollStep(pi)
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
                    rolledIndex = -1
                    if (index >= order.size) {
                        index = 0
                        cycle++
                        if (!endingPass && lastIdleCycle(now + t + duration + gap)) activeRepeat = cycle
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
                        val nextPi = (if (index < order.size) order.pointAt(index) else null)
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
            // 다음 터치까지 간격이 충분하면 따로 보낸다. 한 제스처로 묶으면 첫 터치로 화면이 바뀔 때
            // 뒤 터치까지 취소될 수 있는데, 간격이 길 때는 묶어도 빨라지지 않는다 (메뉴 이동 매크로에 중요)
            if (!finished && gap >= 50) {
                val nextPi = if (activeTimed >= 0) activeTimed else (if (index < order.size) order.pointAt(index) else null)
                if (gap >= 300 || (nextPi != null && nextPi != pi)) breakAfter = true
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
        AutoEnable.notifyEnable(this, "접근성 연결이 끊겨 정지했습니다. 눌러서 '몬워클리커'를 껐다 다시 켜세요")
        Toast.makeText(this, "접근성 연결이 끊겨 정지했습니다 (접근성에서 껐다 켜세요)", Toast.LENGTH_LONG).show()
    }
}
