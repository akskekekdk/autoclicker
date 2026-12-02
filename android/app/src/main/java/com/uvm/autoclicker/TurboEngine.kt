package com.uvm.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/** 터보 설정 한 벌: 동시에 누르는 손가락 수, 누르는 시간(ms), 한 차례와 다음 차례 사이 간격(ms). */
data class TurboProfile(val pointers: Int, val tapMs: Long, val gapMs: Long)

/** 터보 실행 중 모은 숫자. 엔진 스레드에서 쓰고, 실행이 끝난 뒤에 읽는다. */
class TurboStats {
    /** 시스템이 받아 준 제스처에 담아 보낸 터치 수 */
    var attempted = 0L
    /** 시스템이 받아 준 제스처 수 */
    var gestures = 0L
    var completed = 0L
    var cancelled = 0L
    /** dispatchGesture가 거부한 횟수 */
    var refused = 0L
    /** 취소 뒤 정지 버튼이 눌리도록 쉰 횟수 */
    var yields = 0L
    /** 취소가 너무 잦아(사람 손이 아님) 쉬기를 끈 상태인가 */
    var yieldDisabled = false
    var startedAt = 0L
    var endedAt = 0L
    /** 제스처를 보낸 뒤 완료 통지를 받을 때까지 걸린 시간의 합(ms). 완료된 제스처만 더한다. */
    var gestureMsTotal = 0L
    /** 제스처 하나의 계획된 길이(ms). 위 값과의 차이가 제스처마다 드는 왕복 비용이다. */
    var plannedGestureMs = 0L
    var strokesPerGesture = 0
}

/**
 * 터보 엔진: 탭만 있는 매크로를 대기 시간 없이 최대 속도로 누른다.
 *
 * 기존 실행 방식(ClickService.dispatchBatch)과 다른 점:
 *  - 한 제스처 안에서 여러 터치를 시간상 겹쳐(=여러 손가락으로 동시에) 보낸다.
 *    차례로 20번 누르면 약 40ms가 걸리지만, 겹쳐 누르면 몇 ms면 끝난다.
 *  - 위치가 달라도 제스처를 쪼개지 않고 한 제스처에 담는다. 여러 자리가 동시에 눌릴 수 있다.
 *  - 제스처를 만들고 보내는 일을 전용 스레드에서 하고, 완료 통지를 받으면 그 자리에서 바로 다음 제스처를 보낸다.
 *    (완료 통지 자체는 시스템이 메인 스레드를 한 번 거쳐 넘겨준다. 그래서 터보 실행 중에는 메인 스레드에서
 *    화면 갱신 같은 일을 하지 않아야 한다.)
 *  - 주기적으로 쉬지 않는다. 손가락이 화면에 닿아 제스처가 취소됐을 때만 잠깐 쉬어
 *    정지 버튼이 눌릴 틈을 준다.
 *
 * xs/ys/counts 는 누를 순서대로의 위치와 그 위치를 연속으로 누를 횟수다.
 * onFinished 는 엔진 스레드에서 불린다. natural=true 는 횟수·시간을 다 채워 끝난 것,
 * false 는 시스템이 제스처를 계속 거부해 포기한 것이다. stop()으로 멈추면 불리지 않는다.
 */
class TurboEngine(
    private val service: AccessibilityService,
    private val xs: FloatArray,
    private val ys: FloatArray,
    private val counts: IntArray,
    profile: TurboProfile,
    private val spreadPx: Float,
    private val yieldMs: Long,
    /** 보낼 터치 수 상한. 0 = 제한 없음 */
    private val maxTaps: Long,
    /** 멈출 시각(uptime). 0 = 제한 없음 */
    private val endAt: Long,
    private val onFinished: (engine: TurboEngine, natural: Boolean) -> Unit,
) {
    companion object {
        /** 접근성 제스처 주입이 손가락을 구분해 다룰 수 있는 안전한 동시 개수 */
        const val MAX_POINTERS = 10
        /** 이 시간 안에 YIELD_LIMIT번 쉬었는데도 정지되지 않았으면 사람 손이 아니라고 보고 쉬기를 끈다 */
        private const val YIELD_WINDOW_MS = 10_000L
        private const val YIELD_LIMIT = 5
        /** 시스템이 제스처를 이만큼 연속으로 거부하면 포기한다 */
        private const val REFUSED_LIMIT = 50
        /** 같은 자리를 여러 손가락으로 누를 때 좌표가 완전히 겹치지 않게 주는 작은 어긋남 (spreadPx 배) */
        private val OFF_X = floatArrayOf(0f, 1f, -1f, 0f, 0f, 1f, -1f, 1f, -1f, 2f)
        private val OFF_Y = floatArrayOf(0f, 0f, 0f, 1f, -1f, 1f, -1f, -1f, 1f, 0f)
    }

    val stats = TurboStats()

    private val pointers = profile.pointers.coerceIn(1, MAX_POINTERS)
    private val tapMs = profile.tapMs.coerceAtLeast(1L)
    // 간격은 반드시 1ms 이상이어야 한다. 0이면 앞 차례가 끝나는 시각과 다음 차례가 시작하는 시각이 같아지는데,
    // 그때 시스템(MotionEventInjector)이 누름 이벤트의 손가락 번호를 잘못 매겨 깨진 터치 이벤트를 만든다.
    // 깨진 이벤트는 받는 앱을 죽게 할 수 있다.
    private val gapMs = profile.gapMs.coerceAtLeast(1L)
    private val maxStrokes = GestureDescription.getMaxStrokeCount().coerceAtLeast(1)
    /** 제스처 하나에 담는 터치 수: 시스템 상한 안에서 손가락 수의 배수로 맞춘다 */
    private val strokesPerGesture =
        if (maxStrokes >= pointers) maxStrokes / pointers * pointers else maxStrokes

    /** 누를 위치가 한 곳뿐인가 (그러면 제스처를 한 번만 만들어 계속 다시 보낸다) */
    private val singleSpot: Boolean = run {
        var same = true
        for (i in xs.indices) {
            if (xs[i] != xs[0] || ys[i] != ys[0]) same = false
        }
        same
    }
    private var cached: GestureDescription? = null

    // 다음에 누를 위치: 포인트 번호와 그 포인트에서 남은 횟수
    private var pointIdx = 0
    private var leftInPoint = if (counts.isNotEmpty()) counts[0].coerceAtLeast(1) else 1

    private val stopped = AtomicBoolean(false)
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var sentAt = 0L
    private var consecutiveCancels = 0
    private var consecutiveRefused = 0
    private val yieldTimes = LongArray(YIELD_LIMIT)
    private var yieldSeq = 0

    private val sendRunnable = Runnable { sendNext() }

    private val callback = object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
            if (stopped.get()) return
            stats.completed++
            stats.gestureMsTotal += SystemClock.uptimeMillis() - sentAt
            consecutiveCancels = 0
            sendNext()
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
            if (stopped.get()) return
            stats.cancelled++
            val h = handler ?: return
            val firstInARow = consecutiveCancels == 0
            consecutiveCancels++
            if (firstInARow && yieldMs > 0 && !stats.yieldDisabled) {
                // 손가락이 화면에 닿으면 주입 중인 제스처가 취소된다. 바로 다음 제스처를 보내면
                // 그 손가락 터치가 다시 취소되므로, 잠깐 쉬어 정지 버튼이 눌릴 틈을 준다.
                noteYield(SystemClock.uptimeMillis())
                h.postDelayed(sendRunnable, yieldMs)
            } else if (consecutiveCancels > 3) {
                // 취소가 계속 이어지면(손가락을 대고 움직이는 중 등) 헛돌지 않게 아주 조금 늦춘다
                h.postDelayed(sendRunnable, 8L)
            } else {
                sendNext()
            }
        }
    }

    /** 엔진을 시작한다. 한 번만 부를 수 있다. */
    fun start() {
        if (thread != null) return
        if (xs.isEmpty() || xs.size != ys.size || xs.size != counts.size) {
            if (stopped.compareAndSet(false, true)) onFinished(this, false)
            return
        }
        val t = HandlerThread("autoclicker-turbo", Process.THREAD_PRIORITY_URGENT_DISPLAY)
        t.start()
        val h = Handler(t.looper)
        thread = t
        handler = h
        val waves = (strokesPerGesture + pointers - 1) / pointers
        stats.strokesPerGesture = strokesPerGesture
        stats.plannedGestureMs = (waves - 1) * (tapMs + gapMs) + tapMs
        h.post {
            stats.startedAt = SystemClock.uptimeMillis()
            sendNext()
        }
    }

    /** 밖(메인 스레드)에서 멈춘다. 이미 시스템에 넘어간 제스처 하나는 끝까지 나간다(수 ms). */
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        stats.endedAt = SystemClock.uptimeMillis()
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
    }

    private fun finish(natural: Boolean) {
        if (!stopped.compareAndSet(false, true)) return
        stats.endedAt = SystemClock.uptimeMillis()
        onFinished(this, natural)
        thread?.quitSafely()
    }

    private fun sendNext() {
        if (stopped.get()) return
        val now = SystemClock.uptimeMillis()
        if (endAt > 0 && now >= endAt) {
            finish(true)
            return
        }
        var count = strokesPerGesture
        if (maxTaps > 0) {
            val left = maxTaps - stats.attempted
            if (left <= 0) {
                finish(true)
                return
            }
            if (left < count) count = left.toInt()
        }
        // 시스템이 이 제스처를 거부하면 순서를 되돌릴 수 있게, 만들기 전 위치를 기억해 둔다
        val savedIdx = pointIdx
        val savedLeft = leftInPoint
        val gesture = if (singleSpot && count == strokesPerGesture) {
            cached ?: buildGesture(count).also { cached = it }
        } else {
            buildGesture(count)
        }
        sentAt = now
        val accepted = try {
            service.dispatchGesture(gesture, callback, handler)
        } catch (e: Exception) {
            false
        }
        if (accepted) {
            consecutiveRefused = 0
            stats.attempted += count
            stats.gestures++
        } else {
            // 보내지 못했으니 누를 순서를 건너뛰지 않게 되돌린다
            pointIdx = savedIdx
            leftInPoint = savedLeft
            stats.refused++
            consecutiveRefused++
            if (consecutiveRefused >= REFUSED_LIMIT) {
                finish(false)
            } else {
                handler?.postDelayed(sendRunnable, 16L)
            }
        }
    }

    /**
     * 터치 count개를 담은 제스처를 만든다. 손가락 수만큼씩 묶어 한 차례에 동시에 누르고,
     * 다음 차례는 (누르는 시간 + 간격) 뒤에 시작한다.
     */
    private fun buildGesture(count: Int): GestureDescription {
        val builder = GestureDescription.Builder()
        val step = tapMs + gapMs
        var made = 0
        var wave = 0L
        while (made < count) {
            val startAt = wave * step
            var j = 0
            while (j < pointers && made < count) {
                val x = (xs[pointIdx] + OFF_X[j] * spreadPx).coerceAtLeast(0f)
                val y = (ys[pointIdx] + OFF_Y[j] * spreadPx).coerceAtLeast(0f)
                val path = Path()
                path.moveTo(x, y)
                builder.addStroke(GestureDescription.StrokeDescription(path, startAt, tapMs))
                advance()
                made++
                j++
            }
            wave++
        }
        return builder.build()
    }

    /** 다음에 누를 위치로 넘어간다 (각 포인트를 정해진 횟수만큼 누른 뒤 다음 포인트로, 끝나면 처음으로). */
    private fun advance() {
        leftInPoint--
        if (leftInPoint <= 0) {
            pointIdx++
            if (pointIdx >= xs.size) pointIdx = 0
            leftInPoint = counts[pointIdx].coerceAtLeast(1)
        }
    }

    private fun noteYield(now: Long) {
        stats.yields++
        yieldTimes[yieldSeq % YIELD_LIMIT] = now
        yieldSeq++
        if (yieldSeq >= YIELD_LIMIT) {
            // 방금 쓴 칸의 다음 칸이 최근 YIELD_LIMIT번 중 가장 오래된 기록이다
            val oldest = yieldTimes[yieldSeq % YIELD_LIMIT]
            if (now - oldest <= YIELD_WINDOW_MS) stats.yieldDisabled = true
        }
    }
}
