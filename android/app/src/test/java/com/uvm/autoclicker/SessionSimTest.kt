package com.uvm.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RConfig
import org.robolectric.shadows.ShadowAccessibilityService
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 예약 세션(a: 0초 무한, b: 일정 시간 뒤 1회 + 1ms 연타 포인트)을 안드로이드 7(API 25) 가상 시계로 돌려 본다.
 * 제스처 완료 콜백은 테스트가 흉내 낸다 (정상 / 늦음 / 유실 / 취소 등 시나리오별).
 */
@RunWith(RobolectricTestRunner::class)
@RConfig(sdk = [25], manifest = RConfig.NONE)
class SessionSimTest {
    private lateinit var ctx: Context
    private lateinit var svc: ClickService
    private lateinit var shadow: ShadowAccessibilityService
    private val main by lazy { Handler(Looper.getMainLooper()) }

    // ---- 리플렉션 도우미
    private fun <T> field(name: String): T {
        val f = ClickService::class.java.getDeclaredField(name); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") return f.get(svc) as T
    }
    private fun call(name: String) {
        val m = ClickService::class.java.getDeclaredMethod(name); m.isAccessible = true; m.invoke(svc)
    }
    private fun running(): Boolean = field("running")
    private fun state(): String = "running=${running()} sessionIdx=${field<Int>("sessionIdx")} startAt=${field<Long>("startAt")} " +
        "runEpoch=${field<Int>("runEpoch")} batchSeq=${field<Int>("batchSeq")} index=${field<Int>("index")} " +
        "cycle=${field<Int>("cycle")} activeTimed=${field<Int>("activeTimed")} watchdogFires=${field<Int>("watchdogFires")} " +
        "dispatchFailSince=${field<Long>("dispatchFailSince")} pts=${field<Any>("config").let { (it as com.uvm.autoclicker.Config).points.size }}"

    /** 테스트 스레드가 한 곳에서 오래 돌면(무한 루프) 스택을 찍어 준다. */
    private fun startStackWatch(sec: Long = 6) {
        val target = Thread.currentThread()
        Thread {
            try { Thread.sleep(sec * 1000) } catch (_: InterruptedException) { return@Thread }
            println("[STACK] " + target.stackTrace.take(25).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
        }.also { it.isDaemon = true }.start()
    }

    @Before fun setUp() {
        ctx = org.robolectric.RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("license", Context.MODE_PRIVATE).edit().putBoolean("approved", true).commit()
    }

    /** a(현재 매크로) + b(저장된 다른 매크로)를 예약으로 걸고 서비스를 띄운다. */
    private fun setup(bStartSec: Int, bRepeatSec: Int, maxSpeed: Boolean = true, stopMode: StopMode = StopMode.BUTTON_ONLY,
                      aRepeats: Int = 0, bRepeats: Int = 1, extraB: (ClickPoint) -> Unit = {}, bCfg: (Config) -> Unit = {}, aCfg: (Config) -> Unit = {}) {
        val b = Config().apply {
            points.add(ClickPoint(200, 200, delayMs = 1, repeatSec = bRepeatSec, tapDurationMs = 1).also(extraB))
            repeat = bRepeats
            tapDurationMs = 1
            bCfg(this)
        }
        Store.saveMacro(ctx, "B", b)
        val a = Config().apply {
            points.add(ClickPoint(100, 100, delayMs = 1))
            points.add(ClickPoint(150, 150, delayMs = 1))
            this.maxSpeed = maxSpeed
            this.stopMode = stopMode
            tapDurationMs = 1
            sessions = mutableListOf(RunSession(0, aRepeats, ""), RunSession(bStartSec, 1, "B"))
            aCfg(this)
        }
        Store.save(ctx, a)
        svc = Robolectric.setupService(ClickService::class.java)
        shadow = shadowOf(svc as AccessibilityService)
        val m = ClickService::class.java.getDeclaredMethod("onServiceConnected"); m.isAccessible = true; m.invoke(svc)
        call("start")
    }

    // ---- 제스처 콜백 시뮬레이터
    private class Inflight(val d: ShadowAccessibilityService.GestureDispatch, var run: Runnable?, var done: Boolean = false)

    private class Result(val stalledAtMs: Long?, val stallState: String?, val gestures: Int, val endedMs: Long, val log: List<String>)

    private fun clearDispatched() {
        try {
            val f = ShadowAccessibilityService::class.java.getDeclaredField("gesturesDispatched"); f.isAccessible = true
            (f.get(shadow) as MutableList<*>).clear()
        } catch (_: Throwable) {}
    }

    private fun gestureDuration(g: GestureDescription): Long {
        var end = 0L
        for (i in 0 until g.strokeCount) { val s = g.getStroke(i); end = maxOf(end, s.startTime + s.duration) }
        return end
    }

    /**
     * 가상 시간 totalMs 만큼 돌린다. 콜백 지연=latency±jitter, loseProb 확률로 콜백 유실, cancelOnOverlap 은 진행 중 제스처가
     * 있을 때 새 제스처가 오면 이전 것을 취소(안드로이드 동작). stallMs 이상 새 제스처가 없으면 멈춤으로 보고 상태를 돌려준다.
     */
    private fun pump(totalMs: Long, latency: Long = 8, jitter: Long = 6, loseProb: Double = 0.0, seed: Int = 1,
                     stallMs: Long = 8000, stopWhenNotRunning: Boolean = true, lateProb: Double = 0.0, lateMs: Long = 0,
                     cancelProb: Double = 0.0, blipAtMs: Long = -1, blipMs: Long = 0): Result {
        val rnd = Random(seed)
        val looper = shadowOf(Looper.getMainLooper())
        val t0 = SystemClock.uptimeMillis()
        var handled = 0
        var inflight: Inflight? = null
        var lastDispatchAt = t0
        var gestures = 0
        val log = mutableListOf<String>()
        var wasB = false
        while (SystemClock.uptimeMillis() - t0 < totalMs) {
            looper.idleFor(2, TimeUnit.MILLISECONDS)
            if (blipAtMs >= 0) {
                val el = SystemClock.uptimeMillis() - t0
                shadow.setCanDispatchGestures(!(el >= blipAtMs && el < blipAtMs + blipMs))
            }
            val list = shadow.gesturesDispatched
            if (handled > 2000) { clearDispatched(); handled = 0 } // 가상 환경이 제스처를 전부 쥐고 있어 메모리가 터지므로 비운다
            while (handled < list.size) {
                val d = list[handled++]
                gestures++
                lastDispatchAt = SystemClock.uptimeMillis()
                inflight?.let { f -> if (!f.done) { f.run?.let { main.removeCallbacks(it) }; f.done = true; main.post { f.d.callback()?.onCancelled(f.d.description()) } } }
                val fl = Inflight(d, null)
                val dur = gestureDuration(d.description())
                if (rnd.nextDouble() >= loseProb) {
                    val cancel = rnd.nextDouble() < cancelProb
                    val r = Runnable {
                        if (!fl.done) {
                            fl.done = true
                            if (cancel) d.callback()?.onCancelled(d.description()) else d.callback()?.onCompleted(d.description())
                        }
                    }
                    fl.run = r
                    val extra = if (rnd.nextDouble() < lateProb) lateMs else 0L
                    main.postDelayed(r, dur + latency + extra + (if (jitter > 0) rnd.nextLong(jitter) else 0))
                }
                inflight = fl
            }
            val idx = field<Int>("sessionIdx")
            if (idx == 1 && !wasB) { wasB = true; log.add("b 시작 @${SystemClock.uptimeMillis() - t0}ms (gestures=$gestures)") }
            if (!running() && stopWhenNotRunning) { log.add("정지됨 @${SystemClock.uptimeMillis() - t0}ms"); break }
            if (SystemClock.uptimeMillis() - lastDispatchAt > stallMs && running()) {
                return Result(SystemClock.uptimeMillis() - t0, state(), gestures, SystemClock.uptimeMillis() - t0, log)
            }
        }
        return Result(null, null, gestures, SystemClock.uptimeMillis() - t0, log)
    }

    private fun report(name: String, r: Result) {
        println("[SIM] $name: stall=${r.stalledAtMs} gestures=${r.gestures} ended=${r.endedMs}ms log=${r.log} ${r.stallState ?: ""}")
    }

    @Test fun normalCallbacks_bShort() {
        startStackWatch()
        setup(bStartSec = 30, bRepeatSec = 60)
        val r = pump(totalMs = 30_000L + 60_000L + 20_000L)
        report("normal b=60s", r)
        assertTrue("stall: ${r.stallState}", r.stalledAtMs == null)
        assertFalse("b가 끝난 뒤 정지해야 함: ${state()}", running())
    }

    @Test fun normalCallbacks_b30min() {
        setup(bStartSec = 60, bRepeatSec = 1800)
        val r = pump(totalMs = 60_000L + 1800_000L + 30_000L)
        report("normal b=1800s", r)
        assertTrue("stall: ${r.stallState}", r.stalledAtMs == null)
        assertFalse("b가 끝난 뒤 정지해야 함: ${state()}", running())
    }

    @Test fun lostCallbacks_bShort() {
        setup(bStartSec = 30, bRepeatSec = 60)
        val r = pump(totalMs = 30_000L + 60_000L + 30_000L, loseProb = 0.01, seed = 7)
        report("lost 1% b=60s", r)
        assertTrue("stall: ${r.stallState}", r.stalledAtMs == null)
    }

    @Test fun nonFastMode_bShort() {
        setup(bStartSec = 30, bRepeatSec = 60, maxSpeed = false)
        val r = pump(totalMs = 30_000L + 60_000L + 20_000L)
        report("nonfast b=60s", r)
        assertTrue("stall: ${r.stallState}", r.stalledAtMs == null)
    }

    private fun runCase(name: String, bStart: Int, bRep: Int, run: () -> Result, vararg setupArgs: Any): Result {
        val r = run()
        if (r.stalledAtMs != null) println("[SWEEP-STALL] $name -> ${r.stallState} log=${r.log}")
        return r
    }

    /** 지연/유실/취소/늦은 콜백/전송 순간 실패를 섞어 여러 시드로 돌려 멈춤이 한 번이라도 나는지 본다. */
    @Test fun sweep_randomized() {
        var stalls = 0
        var total = 0
        val configs = listOf(
            Triple("fast-lat0", 0L, 0L), Triple("fast-lat2", 2L, 3L), Triple("fast-lat8", 8L, 6L), Triple("fast-lat30", 30L, 20L), Triple("fast-lat120", 120L, 80L),
        )
        for ((label, lat, jit) in configs) for (seed in 1..8) {
            for (variant in 0..4) {
                total++
                val ms = seed * 137 + variant
                setup(bStartSec = 10 + (seed % 5), bRepeatSec = 20, maxSpeed = variant != 4)
                val loseP = if (variant == 1) 0.02 else 0.0
                val cancelP = if (variant == 2) 0.3 else 0.0
                val lateP = if (variant == 3) 0.02 else 0.0
                val r = pump(totalMs = 10_000L + 5_000L + 20_000L + 15_000L, latency = lat, jitter = jit, loseProb = loseP, cancelProb = cancelP,
                    lateProb = lateP, lateMs = 3000, seed = ms)
                if (r.stalledAtMs != null) { stalls++; println("[SWEEP-STALL] $label seed=$seed variant=$variant -> ${r.stallState} log=${r.log}") }
                else if (running()) { stalls++; println("[SWEEP-RUNNING] $label seed=$seed variant=$variant 끝났는데 계속 실행 중 ${state()} log=${r.log}") }
                svcCleanup()
            }
        }
        println("[SWEEP] total=$total stalls=$stalls")
        assertTrue("stalls=$stalls/$total", stalls == 0)
    }

    private fun svcCleanup() {
        try { if (running()) call("stop") } catch (_: Throwable) {}
    }

    @Test fun blip_shortRecovers() {
        setup(bStartSec = 10, bRepeatSec = 20)
        val r = pump(totalMs = 45_000, blipAtMs = 15_000, blipMs = 1_500)
        report("blip 1.5s", r)
        assertTrue("stall: ${r.stallState}", r.stalledAtMs == null)
    }

    @Test fun blip_longStopsAndReports() {
        setup(bStartSec = 10, bRepeatSec = 20)
        val r = pump(totalMs = 45_000, blipAtMs = 15_000, blipMs = 10_000)
        report("blip 10s", r)
        // 3초 넘게 전송이 안 되면 멈춰 있는 척하지 말고 정지해야 한다
        assertFalse("연결이 끊긴 채 running 으로 남음: ${state()}", running())
    }

    private fun expectCompletes(name: String, totalMs: Long, r: Result) {
        report(name, r)
        assertTrue("[$name] stall: ${r.stallState}", r.stalledAtMs == null)
        assertFalse("[$name] 끝나야 하는데 계속 실행 중: ${state()}", running())
    }

    @Test fun variant_bTapsCount() {
        // 시간이 아니라 '횟수'로 30분치 (여기서는 축소: 60초 ≈ 횟수 대신 repeatSec 0, taps 크게)
        setup(bStartSec = 10, bRepeatSec = 0, extraB = { it.taps = 4000 })
        expectCompletes("b taps=4000", 0, pump(totalMs = 10_000L + 120_000L))
    }

    @Test fun variant_bInfiniteWithTimeLimit() {
        setup(bStartSec = 10, bRepeatSec = 0, bRepeats = 0, bCfg = { it.maxRunSeconds = 60 })
        expectCompletes("b infinite + 60s limit", 0, pump(totalMs = 10_000L + 90_000L))
    }

    @Test fun variant_bMinuteLimit() {
        setup(bStartSec = 10, bRepeatSec = 0, bRepeats = 0, bCfg = { it.maxRunMinutes = 1 })
        expectCompletes("b infinite + 1min limit", 0, pump(totalMs = 10_000L + 90_000L))
    }

    @Test fun variant_bThreePoints() {
        setup(bStartSec = 10, bRepeatSec = 30, bCfg = {
            it.points.add(0, ClickPoint(50, 50, delayMs = 50))
            it.points.add(ClickPoint(250, 250, delayMs = 100, taps = 3))
        })
        expectCompletes("b 3 points", 0, pump(totalMs = 10_000L + 60_000L))
    }

    @Test fun variant_aFiniteEndsBeforeB() {
        setup(bStartSec = 40, bRepeatSec = 20, aRepeats = 5)
        expectCompletes("a finite then b", 0, pump(totalMs = 40_000L + 40_000L))
    }

    @Test fun variant_stopModes() {
        for (mode in listOf(StopMode.ANY_TOUCH, StopMode.LONG_PRESS)) {
            setup(bStartSec = 10, bRepeatSec = 20, stopMode = mode)
            expectCompletes("stopMode=$mode", 0, pump(totalMs = 10_000L + 40_000L))
            svcCleanup()
        }
    }

    @Test fun variant_highlightNonFast() {
        setup(bStartSec = 10, bRepeatSec = 20, maxSpeed = false, aCfg = { it.highlightRun = true })
        expectCompletes("highlight non-fast", 0, pump(totalMs = 10_000L + 40_000L))
    }

    @Test fun variant_keepAlive() {
        setup(bStartSec = 20, bRepeatSec = 20, aCfg = { it.keepAliveSec = 5 })
        expectCompletes("keepAlive 5s", 0, pump(totalMs = 20_000L + 40_000L))
    }

    @Test fun variant_bUsesLoopDelayAndRandom() {
        setup(bStartSec = 10, bRepeatSec = 20, extraB = { it.randomPercent = 100; it.chance = 60 }, bCfg = { it.loopDelayMs = 1 })
        expectCompletes("b random+chance", 0, pump(totalMs = 10_000L + 40_000L))
    }

    @Test fun variant_longPressOnly() {
        setup(bStartSec = 10, bRepeatSec = 20, stopMode = StopMode.LONG_PRESS)
        println("[SIM] longpress state after start: " + state())
        expectCompletes("stopMode=LONG_PRESS", 0, pump(totalMs = 10_000L + 40_000L))
    }

    @Test fun variant_anyTouchOnly() {
        setup(bStartSec = 10, bRepeatSec = 20, stopMode = StopMode.ANY_TOUCH)
        println("[SIM] anytouch state after start: " + state())
        expectCompletes("stopMode=ANY_TOUCH", 0, pump(totalMs = 10_000L + 40_000L))
    }

    private fun usedMb(): Long { repeat(3) { System.gc(); Thread.sleep(50) }; val r = Runtime.getRuntime(); return (r.totalMemory() - r.freeMemory()) / 1048576 }

    /** 오래 연타해도 힙이 계속 늘지 않는지(메모리 누수) 본다. */
    @Test fun leak_longRun() {
        setup(bStartSec = 100000, bRepeatSec = 0, aRepeats = 0)
        val marks = mutableListOf<Long>()
        pump(20_000, stopWhenNotRunning = false); marks.add(usedMb())
        for (i in 1..6) { pump(60_000, stopWhenNotRunning = false); marks.add(usedMb()) }
        println("[LEAK] used MB per minute: $marks")
        val first = marks[1]; val last = marks.last()
        assertTrue("heap grew $first -> $last MB: $marks", last - first < 8)
    }

    /** 설정 조합별로 몇 분 돌려 힙이 계속 느는지 본다 (앱 코드 쪽 누수 점검). */
    private fun leakCheck(name: String, aCfg: (Config) -> Unit) {
        setup(bStartSec = 100000, bRepeatSec = 0, aRepeats = 0, aCfg = aCfg)
        val marks = mutableListOf<Long>()
        for (i in 1..8) { pump(60_000, stopWhenNotRunning = false); marks.add(usedMb()) }
        // GC 시점에 따라 들쭉날쭉하므로 앞 3개와 뒤 3개의 평균을 비교한다
        val head = marks.take(3).average(); val tail = marks.takeLast(3).average()
        println("[LEAK2] $name: $marks (평균 ${"%.1f".format(head)} -> ${"%.1f".format(tail)})")
        assertTrue("$name leaks: $marks", tail - head < 8)
    }
    @Test fun leak_highlightAndDebug() = leakCheck("highlight+debug") { it.highlightRun = true; it.swipeDebug = true }
    @Test fun leak_swipesAndBack() = leakCheck("swipes") {
        it.points.add(ClickPoint(300, 600, delayMs = 1, action = Action.SWIPE_UP))
        it.points.add(ClickPoint(300, 600, delayMs = 1, action = Action.SWIPE_LEFT))
        it.swipeDebug = true
    }
    @Test fun leak_randomChance() = leakCheck("random+chance") {
        it.points.forEach { p -> p.randomPercent = 30; p.chance = 70 }
        it.points.add(ClickPoint(400, 400, delayMs = 3, taps = 3))
    }
    @Test fun leak_splitAndNormalSpeed() = leakCheck("split+normal") { it.splitDistinctTaps = true; it.maxSpeed = false }
    @Test fun leak_keepAliveAndSchedule() = leakCheck("keepalive+scheduled") {
        it.keepAliveSec = 3
        it.points.add(ClickPoint(500, 500, delayMs = 1, scheduled = true, startSec = 1, intervalSec = 2, durationSec = 0))
    }


    /** 예약 세션이 많고 매크로가 계속 바뀌는 상황(a→b→c→b…)에서 객체·화면 요소·힙이 쌓이지 않는지 본다. */
    @Test fun leak_manySessionSwitches() {
        listOf("B", "C").forEachIndexed { n, name ->
            Store.saveMacro(ctx, name, Config().apply {
                points.add(ClickPoint(200 + n * 50, 200, delayMs = 1, tapDurationMs = 1))
                points.add(ClickPoint(300, 300 + n * 50, delayMs = 1, repeatSec = 3, tapDurationMs = 1)) // 1ms 대기 + 1ms 누름을 시간 동안 반복
                repeat = 1; tapDurationMs = 1
            })
        }
        val sess = mutableListOf(RunSession(0, 0, ""))
        for (k in 1..120) sess.add(RunSession(k * 4, 1, if (k % 2 == 0) "B" else "C"))
        Store.save(ctx, Config().apply {
            points.add(ClickPoint(100, 100, delayMs = 1)); points.add(ClickPoint(150, 150, delayMs = 1))
            maxSpeed = true; tapDurationMs = 1; sessions = sess
        })
        svc = Robolectric.setupService(ClickService::class.java)
        shadow = shadowOf(svc as AccessibilityService)
        val m = ClickService::class.java.getDeclaredMethod("onServiceConnected"); m.isAccessible = true; m.invoke(svc)
        call("start")
        val marks = mutableListOf<Long>()
        val views = mutableListOf<String>()
        for (i in 1..8) {
            pump(60_000, stopWhenNotRunning = false); marks.add(usedMb())
            views.add("m${field<List<*>>("markers").size}/c${field<List<*>>("catchers").size}")
        }
        println("[LEAK3] sessions idx=${field<Int>("sessionIdx")} heap=$marks views=$views")
        assertTrue("session switching leaks: $marks $views", marks.takeLast(3).average() - marks.take(3).average() < 8)
        assertTrue("views grew: $views", views.toSet().size <= 3)
    }

    /** a(무한) 중 b가 1ms 대기·1ms 누름으로 30분 연타하는 전체 구간의 메모리·상태를 분 단위로 본다. */
    @Test fun leak_b30minFull() {
        setup(bStartSec = 10, bRepeatSec = 1800)
        val marks = mutableListOf<Long>()
        for (i in 1..33) {
            pump(60_000, stopWhenNotRunning = false); marks.add(usedMb())
            if (i == 1 || i == 15 || i == 28) println("[LEAK4] minute $i: ${state()}")
        }
        println("[LEAK4] heap per minute: $marks  running=${running()}")
        assertTrue("heap leaks over 30min: $marks", marks.takeLast(6).average() - marks.take(6).average() < 8)
    }
}
