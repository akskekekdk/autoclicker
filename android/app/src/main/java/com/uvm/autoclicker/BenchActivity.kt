package com.uvm.autoclicker

import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 속도 측정 화면. 아래쪽 '측정 영역'이 실제로 받은 터치(누름) 수를 세어 초당 횟수를 보여준다.
 *  - 자동 탐색: 손가락 수·누르는 시간·간격 조합을 차례로 돌려 보고, 가장 많이 들어온 조합을
 *    터보 엔진 설정으로 저장한다.
 *  - 터보 측정: 지금 저장된 터보 설정으로 한 번 잰다.
 *  - 받기만 측정: 직접 패널의 ▶로 매크로를 돌려, 기존 방식이 초당 몇 번 들어오는지 잰다.
 * 지표는 '보낸 수'가 아니라 이 화면에 '실제로 전달된 수'다.
 */
class BenchActivity : Activity() {

    companion object {
        /** 자동 탐색에서 조합 하나를 재는 시간 */
        private const val SEARCH_MS = 2000L
        /** 조합 사이에 쉬는 시간 */
        private const val REST_MS = 500L
        /** '터보 측정' 한 번의 길이 */
        private const val SINGLE_MS = 3000L
        /** 주입이 끝난 뒤, 이미 시스템에 들어간 터치가 마저 도착하기를 기다리는 시간 */
        private const val SETTLE_MS = 400L
        /** '받기만 측정': 첫 터치부터 세는 시간, 첫 터치를 기다리는 최대 시간 */
        private const val PASSIVE_MS = 5000L
        private const val PASSIVE_WAIT_MS = 30_000L
    }

    /** 조합 하나를 잰 결과 */
    private class Result(
        val profile: TurboProfile,
        val stats: TurboStats,
        val received: Int,
        val maxPointers: Int,
        val tailMs: Long,
    ) {
        val seconds: Double get() = (stats.endedAt - stats.startedAt).coerceAtLeast(1L) / 1000.0
        val tps: Double get() = received / seconds
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var target: TextView
    private val actionButtons = mutableListOf<Button>()
    private val log = StringBuilder()

    // 받은 터치를 세는 값들 (모두 메인 스레드에서만 만진다)
    private var counting = false
    private var received = 0
    private var maxPointers = 0
    private var lastAt = 0L

    private var busy = false
    private var passive = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(Color.parseColor("#EEF1F5"))
        }
        setContentView(root)

        root.addView(TextView(this).apply {
            text = "속도 측정"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1A237E"))
        })
        root.addView(TextView(this).apply {
            text = "아래 회색 영역에 실제로 들어온 터치 수를 셉니다. 패널은 회색 영역 가운데를 가리지 않게 옆으로 옮겨 두세요. " +
                "측정 중에는 화면을 만지지 마세요. 멈추려면 볼륨 키를 누르세요."
            textSize = 12f
            setTextColor(Color.parseColor("#555555"))
            setPadding(0, dp(2), 0, dp(6))
        })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(actionButton("자동 탐색") { runSearch() }, weightParams())
        row1.addView(actionButton("터보 측정") { runSingle() }, weightParams())
        row2.addView(actionButton("받기만 측정") { runPassive() }, weightParams())
        row2.addView(Button(this).apply {
            text = "결과 복사"
            setOnClickListener { copyLog() }
        }, weightParams())
        root.addView(row1)
        root.addView(row2)

        logText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#222222"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        logScroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(logText)
        }
        root.addView(logScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(190)))

        target = TextView(this).apply {
            text = "측정 영역\n(주입한 터치가 이 가운데로 들어옵니다)"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#666666"))
            setBackgroundColor(Color.parseColor("#CFD8DC"))
        }
        // 받을 때는 숫자만 올린다. 화면을 다시 그리거나 글자를 바꾸면 측정값이 낮아진다.
        target.setOnTouchListener { _, e ->
            if (counting) {
                val a = e.actionMasked
                if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
                    received++
                    lastAt = SystemClock.uptimeMillis()
                    if (e.pointerCount > maxPointers) maxPointers = e.pointerCount
                    if (received == 1) onFirstTouch()
                }
            }
            true
        }
        root.addView(
            target,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) },
        )

        val c = Store.load(this)
        say(
            "지금 저장된 터보 설정: ${describe(TurboProfile(c.turboPointers, c.turboTapMs, c.turboGapMs))}" +
                " · 터보 엔진 ${if (c.turbo) "켜짐" else "꺼짐"}"
        )
        if (ClickService.instance == null) {
            say("접근성 서비스가 꺼져 있습니다. 설정 화면에서 접근성을 켠 뒤 다시 들어오세요.")
        }
    }

    override fun onPause() {
        super.onPause()
        // 화면을 떠나면 측정을 멈춘다 (다른 앱 위에서 터치가 계속 주입되지 않게)
        if (busy) abort("화면을 벗어나 측정을 멈췄습니다.")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 알림창이나 시스템 창이 위를 덮으면 주입한 터치가 그 창에 들어가므로 멈춘다.
        // ('받기만 측정'은 이 화면이 직접 주입하지 않고, 패널을 조작해야 하므로 멈추지 않는다.)
        if (!hasFocus && busy && !passive) abort("다른 창이 위에 떠서 측정을 멈췄습니다.")
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (busy && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            abort("볼륨 키로 측정을 멈췄습니다.")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ------------------------------------------------------------- 측정 흐름
    // 간격은 모두 1ms 이상이다. 간격 0은 시스템이 깨진 터치 이벤트를 만들게 하므로 쓰지 않는다 (TurboEngine 참고).
    private fun candidates(): List<TurboProfile> = listOf(
        TurboProfile(1, 1L, 1L), // 기존 방식과 같은 배치 (한 손가락, 1ms 누르고 1ms 쉬기)
        TurboProfile(2, 1L, 1L),
        TurboProfile(3, 1L, 1L),
        TurboProfile(5, 1L, 1L),
        TurboProfile(8, 1L, 1L),
        TurboProfile(10, 1L, 1L),
        TurboProfile(10, 2L, 1L),
        TurboProfile(10, 1L, 2L),
        TurboProfile(10, 2L, 2L),
    )

    private fun runSearch() {
        if (!begin()) return
        val list = candidates()
        val results = mutableListOf<Result>()
        say("자동 탐색 시작: 조합 ${list.size}개, 약 ${list.size * (SEARCH_MS + REST_MS + SETTLE_MS) / 1000}초 걸립니다.")
        measureNext(list, 0, results)
    }

    private fun measureNext(list: List<TurboProfile>, i: Int, results: MutableList<Result>) {
        if (i >= list.size) {
            finishSearch(results)
            return
        }
        measure(list[i], SEARCH_MS) { r ->
            if (r == null) {
                end()
            } else {
                results.add(r)
                say(line(r))
                handler.postDelayed({ measureNext(list, i + 1, results) }, REST_MS)
            }
        }
    }

    private fun finishSearch(results: List<Result>) {
        val best = results.maxByOrNull { it.tps }
        if (best == null || best.received == 0) {
            say("터치가 하나도 들어오지 않았습니다. 접근성 서비스가 켜져 있는지, 패널이 측정 영역을 가리지 않는지 확인하세요.")
            end()
            return
        }
        val cfg = Store.load(this)
        cfg.turbo = true
        cfg.turboPointers = best.profile.pointers
        cfg.turboTapMs = best.profile.tapMs
        cfg.turboGapMs = best.profile.gapMs
        Store.save(this, cfg)
        ClickService.instance?.reload()
        say("가장 빠른 조합: ${describe(best.profile)} → 초당 ${best.tps.toInt()}회")
        say("이 조합을 저장하고 터보 엔진을 켰습니다.")
        end()
    }

    private fun runSingle() {
        if (!begin()) return
        val c = Store.load(this)
        val profile = TurboProfile(c.turboPointers, c.turboTapMs, c.turboGapMs)
        measure(profile, SINGLE_MS) { r ->
            if (r != null) say(line(r))
            end()
        }
    }

    private val passiveTimeout = Runnable {
        if (passive && received == 0) {
            say("터치가 들어오지 않아 측정을 취소했습니다.")
            end()
        }
    }

    private fun runPassive() {
        if (!begin()) return
        say(
            "받기만 측정: 원(마커)을 회색 영역 위에 두고 패널의 ▶로 매크로를 시작하세요. " +
                "첫 터치부터 ${PASSIVE_MS / 1000}초 동안 센 뒤 결과를 보여줍니다. 끝나면 ■로 매크로를 멈추세요."
        )
        resetCounters()
        passive = true
        counting = true
        handler.postDelayed(passiveTimeout, PASSIVE_WAIT_MS)
    }

    /** 세기 시작한 뒤 첫 터치가 들어왔을 때 (받기만 측정의 시작점) */
    private fun onFirstTouch() {
        if (!passive) return
        handler.removeCallbacks(passiveTimeout)
        handler.postDelayed({
            if (passive) {
                val tps = received * 1000.0 / PASSIVE_MS
                say("받기만 측정 결과: 초당 ${tps.toInt()}회 | 받음 $received | 동시 손가락 최대 $maxPointers")
                end()
            }
        }, PASSIVE_MS)
    }

    /**
     * profile대로 durationMs 동안 측정 영역 가운데에 터치를 주입하고, 실제로 받은 수를 센다.
     * 측정하지 못했거나 중간에 멈췄으면 done(null).
     */
    private fun measure(profile: TurboProfile, durationMs: Long, done: (Result?) -> Unit) {
        val svc = ClickService.instance
        if (svc == null) {
            say("접근성 서비스가 꺼져 있습니다.")
            done(null)
            return
        }
        val loc = IntArray(2)
        target.getLocationOnScreen(loc)
        val x = loc[0] + target.width / 2
        val y = loc[1] + target.height / 2
        if (target.width == 0 || svc.benchBlocked(x, y)) {
            say("패널이 측정 영역 가운데를 가리고 있습니다. 패널을 옆으로 옮긴 뒤 다시 누르세요.")
            done(null)
            return
        }
        resetCounters()
        counting = true
        // 서비스가 죽는 등으로 끝났다는 통지가 오지 않으면, 버튼이 계속 잠겨 있지 않게 스스로 멈춘다
        val watchdog = Runnable { abort("측정이 제때 끝나지 않아 멈췄습니다.") }
        val started = svc.benchStart(x.toFloat(), y.toFloat(), profile, durationMs) { stats ->
            handler.removeCallbacks(watchdog)
            // 이미 시스템에 들어간 터치가 마저 도착하도록 잠깐 기다린 뒤 센 값을 읽는다
            handler.postDelayed({
                counting = false
                val ran = stats.endedAt - stats.startedAt
                if (stats.startedAt == 0L || ran < durationMs * 7 / 10) {
                    // 볼륨 키 등으로 중간에 멈춘 측정은 결과로 쓰지 않는다
                    say("측정이 중간에 멈췄습니다.")
                    done(null)
                } else {
                    val tail = if (lastAt > stats.endedAt) lastAt - stats.endedAt else 0L
                    done(Result(profile, stats, received, maxPointers, tail))
                }
            }, SETTLE_MS)
        }
        if (started) {
            handler.postDelayed(watchdog, durationMs + 2500L)
        } else {
            counting = false
            say("지금은 측정할 수 없습니다. 매크로가 실행 중이면 먼저 정지하세요.")
            done(null)
        }
    }

    private fun resetCounters() {
        received = 0
        maxPointers = 0
        lastAt = 0L
    }

    private fun begin(): Boolean {
        if (busy) return false
        if (ClickService.instance == null) {
            say("접근성 서비스가 꺼져 있습니다. 설정 화면에서 접근성을 켠 뒤 다시 들어오세요.")
            return false
        }
        busy = true
        actionButtons.forEach { it.isEnabled = false }
        return true
    }

    private fun end() {
        busy = false
        passive = false
        counting = false
        handler.removeCallbacks(passiveTimeout)
        actionButtons.forEach { it.isEnabled = true }
    }

    private fun abort(message: String) {
        ClickService.instance?.benchStop()
        handler.removeCallbacksAndMessages(null)
        say(message)
        end()
    }

    // ------------------------------------------------------------- 표시
    private fun describe(p: TurboProfile) = "손가락 ${p.pointers} · 누름 ${p.tapMs}ms · 간격 ${p.gapMs}ms"

    private fun line(r: Result): String {
        val s = r.stats
        val loss = if (s.attempted > 0) 100.0 * (s.attempted - r.received) / s.attempted else 0.0
        val perGesture = if (s.completed > 0) s.gestureMsTotal.toDouble() / s.completed else 0.0
        return "${describe(r.profile)} → 초당 ${r.tps.toInt()}회 | 보냄 ${s.attempted} 받음 ${r.received} " +
            "유실 ${"%.1f".format(loss)}% | 제스처 ${s.gestures}개(취소 ${s.cancelled}, 거부 ${s.refused}) " +
            "개당 ${"%.1f".format(perGesture)}ms(계획 ${s.plannedGestureMs}ms) | " +
            "동시 손가락 최대 ${r.maxPointers} | 정지 후 잔여 ${r.tailMs}ms"
    }

    private fun say(s: String) {
        log.append(s).append("\n\n")
        logText.text = log.toString()
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    @Suppress("DEPRECATION")
    private fun copyLog() {
        val hz = windowManager.defaultDisplay.refreshRate.toInt()
        val header = "기기: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "앱 버전: ${Updater.currentVersionName(this)} · 제스처당 스트로크 상한: ${GestureDescription.getMaxStrokeCount()}" +
            " · 화면 주사율: ${hz}Hz\n\n"
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("bench", header + log.toString()))
        Toast.makeText(this, "측정 결과를 복사했습니다", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------- 위젯
    private fun actionButton(label: String, onClick: () -> Unit): Button {
        val b = Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }
        actionButtons.add(b)
        return b
    }

    private fun weightParams() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
}
