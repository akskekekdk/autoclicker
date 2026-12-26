package com.uvm.autoclicker

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** 한 번 터치할 때 누르고 있는 시간의 초기값(ms). 안드로이드 제스처는 최소 1ms라 0은 불가. */
const val DEFAULT_TAP_DURATION_MS = 1L

/** "새 포인트 기본 대기 시간"의 초기값 (설정 화면에서 바꿀 수 있음) */
const val DEFAULT_DELAY_MS = 1L

/** 실행을 멈추는 방법 */
enum class StopMode(val label: String) {
    BUTTON_ONLY("정지 버튼으로만"),
    LONG_PRESS("화면을 길게 누르면"),
    ANY_TOUCH("화면을 터치하면"),
}

/** 포인트 동작: 터치 또는 한 방향으로 밀기(스크롤) */
enum class Action(val label: String, val arrow: String) {
    TAP("터치", ""),
    SWIPE_UP("위로 밀기 (목록을 아래로 내림)", "↑"),
    SWIPE_DOWN("아래로 밀기 (목록을 위로 올림)", "↓"),
    SWIPE_LEFT("왼쪽으로 밀기", "←"),
    SWIPE_RIGHT("오른쪽으로 밀기", "→"),
    BACK("뒤로가기", "⤺"),
}

/** 예약 세션: ▶을 누르고 startSec초 뒤에 매크로 전체를 repeats번 반복 실행 */
/** 예약 세션 하나: startSec 뒤에 macro(빈 문자열=현재 매크로)를 repeats회 실행한다. */
/** afterPrev=true(이어달리기)면 앞 예약이 끝난 뒤 startSec 초 있다가 실행한다. */
data class RunSession(var startSec: Int = 0, var repeats: Int = 1, var macro: String = "", var afterPrev: Boolean = false)

const val DEFAULT_SWIPE_DP = 300
const val DEFAULT_SWIPE_MS = 400L

/**
 * 터치할 위치(화면 좌표, 마커 중심), 이 위치를 연속으로 터치할 횟수,
 * 매 터치 후 대기 시간. 동작이 밀기이면 이 위치에서 시작해 swipeDp만큼 swipeMs 동안 민다.
 */
data class ClickPoint(
    var x: Int,
    var y: Int,
    var delayMs: Long = DEFAULT_DELAY_MS,
    var taps: Int = 1,
    var action: Action = Action.TAP,
    var swipeDp: Int = DEFAULT_SWIPE_DP,
    var swipeMs: Long = DEFAULT_SWIPE_MS,
    /** 동작이 실제로 실행될 확률(%). 실행하지 않아도 시간은 그대로 흐른다 */
    var chance: Int = 100,
    /**
     * 예약 실행: true이면 기본 순서에서 빠지고, 실행 시작 startSec초 뒤에 처음 실행한 뒤
     * intervalSec초마다 반복한다 (0 = 한 번만). durationSec초 동안만 반복 (0 = 실행이 끝날 때까지).
     */
    var scheduled: Boolean = false,
    var startSec: Int = 0,
    var intervalSec: Int = 0,
    var durationSec: Int = 0,
    /** 이 포인트에서 시작하는 반복 구간들 (바깥 것부터). 구간 안에 구간을 넣을 수 있다. */
    var loops: List<Loop> = emptyList(),
    /** 종결 동작: 전체 반복이 끝난 뒤 한 번만, 종결 포인트끼리 순서대로 실행 */
    var ending: Boolean = false,
    /** 이 포인트의 대기 시간을 ±이 퍼센트만큼 무작위로 흔든다 (0 = 끔). 매크로마다 따로 저장된다. */
    var randomPercent: Int = 0,
    /** 이 포인트를 '연속 반복 횟수' 대신 이 시간(초) 동안 반복한다. 0 = 횟수(taps)를 사용. */
    var repeatSec: Int = 0,
    /** 이 포인트만의 누르는 시간(ms). 0 = 전체 설정(Config.tapDurationMs)을 따른다. */
    var tapDurationMs: Long = 0,
)

data class Config(
    val points: MutableList<ClickPoint> = mutableListOf(),
    /** 전체 순서 반복 횟수. 0 = 무한 */
    var repeat: Int = 0,
    /** 한 바퀴가 끝난 뒤 다음 반복까지 대기 시간 */
    var loopDelayMs: Long = 0,
    /** ＋로 새로 추가하는 포인트의 대기 시간 */
    var defaultDelayMs: Long = DEFAULT_DELAY_MS,
    /** 실행 중 사용자가 화면을 터치하면 정지 */
    var stopMode: StopMode = StopMode.ANY_TOUCH,
    /** 한 번 터치할 때 누르고 있는 시간 */
    var tapDurationMs: Long = DEFAULT_TAP_DURATION_MS,
    /** 최대 실행 시간(분). 0 = 제한 없음. 반복 횟수와 둘 중 먼저 도달하면 정지 */
    var maxRunMinutes: Int = 0,
    /** 플로팅 패널을 가로로 배치 */
    var panelHorizontal: Boolean = false,
    /** 마지막으로 저장하거나 불러온 매크로 이름 (없으면 빈 문자열) */
    var currentMacro: String = "",
    /** ▶을 누르고 실제로 시작하기까지 기다리는 시간(초). 0 = 바로 시작. (예약 세션이 있으면 무시) */
    var startDelaySec: Int = 0,
    /** 전체 반복이 끝난 뒤 마지막으로 한 번 실행할 종결 매크로 이름 (빈 문자열 = 없음) */
    var endMacro: String = "",
    /** 예약 세션 목록. 비어 있지 않으면 ▶을 누른 시점 기준으로 각 세션 시각에 매크로를 반복 실행 */
    var sessions: MutableList<RunSession> = mutableListOf(),
    /** 실행 중 지금 누르는 포인트를 초록으로 강조 표시 (빠른 연타에서 깜빡여 보일 수 있음) */
    var highlightRun: Boolean = false,
    /** 최고 속도 모드: 속도 제한(묶음 사이 쉼)을 없앤다. 정지 버튼이 느려지니 볼륨 키로 정지 */
    var maxSpeed: Boolean = true,
    /** 밀기 진단: 밀기 제스처가 완료/취소/전송실패인지 토스트로 표시 (문제 원인 파악용) */
    var swipeDebug: Boolean = false,
    /** 매크로 전체를 이 시간(초) 동안 반복 실행하고 멈춘다. 0 = 사용 안 함(횟수/분 제한을 따름). */
    var maxRunSeconds: Int = 0,
    /** 빠른 기본값(최고 속도·대기 0·누르는 시간 1)을 기존 설정에 한 번 적용했는지 */
    var fastDefaultsApplied: Boolean = false,
    /** 동작 진단을 기본 꺼짐으로 한 번 초기화했는지 (기존 사용자의 켜짐 상태를 끄기 위함) */
    var diagReset: Boolean = false,
    /** 이 설정(포인트 좌표)이 만들어진 화면 해상도. 다른 해상도에서 불러오면 비율대로 변환한다. 0=모름 */
    var screenW: Int = 0,
    var screenH: Int = 0,
    /**
     * 서로 다른 위치의 탭을 '위치마다 따로' 제스처로 보낼지.
     * false(기본)=여러 위치를 한 제스처에 시차를 두고 묶어 보냄 → 2개 이상 포인트도 빠름.
     * true=위치마다 제스처를 나눠 보냄(느리지만 안전) → 첫 탭의 화면 전환으로 뒤 탭이 취소되는 게임에서 사용.
     */
    var splitDistinctTaps: Boolean = false,
    /** screenW/H 가 '실제 화면 전체 크기'(내비게이션 바 포함)로 기록됐는지. false = 예전 방식(앱 영역 크기)으로 기록된 값 */
    var screenReal: Boolean = false,
    /** 패널 아래에 메모리 사용량 표시 (기본 꺼짐) */
    var showMemory: Boolean = false,
    /** 클릭 위치 흔들기: 포인트 안쪽에서 매번 조금씩 다른 위치를 누른다 (기본 켜짐) */
    var tapJitter: Boolean = true,
    /** 포인트 강조(깜빡임)를 기본 꺼짐으로 한 번 바꿨는지 */
    var highlightOffApplied: Boolean = false,
    /** 예약을 기다리는 동안 화면을 어둡게(밝기 5%) 할지. 화면이 꺼진 것으로 오해하기 쉬워 기본은 끔 */
    var dimWhileWaiting: Boolean = false,
    /** 앱이 갑자기 죽었다가 다시 켜지면 남은 예약을 이어서 실행할지 */
    var autoResume: Boolean = true,
    /** 패널 옆에 타이머 자동 안내와 남은 시간을 보여줄지 (패널의 시간숨김 버튼) */
    var showTimers: Boolean = true,
    /** 읽어 둔 타이머를 모든 매크로가 함께 써서, 매크로를 바꾸거나 멈춰도 시간이 되면 실행할지 */
    var keepTimers: Boolean = true,
    /** 이 매크로의 타이머 자동 세팅 (매크로마다 따로 저장된다) */
    var auto: AutoTimer = AutoTimer(),
) {
    /** 포인트 좌표의 기준 화면. null = 예전 기록이라 screenW/H/screenReal 로 짐작해야 함 */
    var spec: ScreenSpec? = null
    var source: PointSource? = null

    /** 실행을 끝낼 시간(초). '시간 동안 반복'과 '실행 시간 제한' 중 먼저 끝나는 쪽, 둘 다 없으면 0 */
    val limitSec: Int get() = listOf(maxRunSeconds, maxRunMinutes * 60).filter { it > 0 }.minOrNull() ?: 0

    fun stamp(now: ScreenSpec) {
        spec = now
        screenW = now.w; screenH = now.h; screenReal = true
    }
}

object Store {
    private const val PREFS = "autoclicker"
    private const val KEY = "config"
    private const val MACROS_KEY = "macros"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): Config {
        // 새 설치는 이미 빠른 기본값이므로 마이그레이션 표시만 해 둔다(이후 사용자가 끄면 유지)
        val raw = prefs(ctx).getString(KEY, null) ?: return Config().also {
            it.fastDefaultsApplied = true
            it.highlightOffApplied = true
            it.diagReset = true
        }
        val cfg = try {
            fromJson(JSONObject(raw))
        } catch (e: Exception) {
            Config()
        }
        migrateAuto(ctx, cfg)
        // 빠른 기본값을 기존 사용자 설정에 한 번만 적용한다 (이후엔 사용자가 자유롭게 바꿀 수 있음)
        if (!cfg.fastDefaultsApplied) {
            cfg.maxSpeed = true
            cfg.defaultDelayMs = 1
            cfg.tapDurationMs = 1
            cfg.fastDefaultsApplied = true
            save(ctx, cfg)
        }
        // 포인트 강조(깜빡임)는 기본 꺼짐: 기존 사용자도 한 번 끈다 (이후 직접 켜면 유지)
        if (!cfg.highlightOffApplied) {
            cfg.highlightRun = false
            cfg.highlightOffApplied = true
            save(ctx, cfg)
        }
        // 동작 진단은 기본 꺼짐: 기존에 켜져 있던 사용자도 한 번 끈다
        if (!cfg.diagReset) {
            cfg.swipeDebug = false
            cfg.diagReset = true
            save(ctx, cfg)
        }
        return cfg
    }

    fun save(ctx: Context, cfg: Config) {
        // 화면 기록은 좌표를 실제로 맞춘 곳(Screens.fit)에서만 바꾼다.
        // 여기서 덮어쓰면 설정 화면(세로)에서 저장할 때 게임(가로) 좌표에 엉뚱한 크기가 적힌다.
        if (cfg.screenW <= 0 || cfg.screenH <= 0) cfg.stamp(Screens.current(ctx))
        prefs(ctx).edit().putString(KEY, toJson(cfg).toString()).apply()
    }

    /** 앱이 쓰는 영역 크기 (실제 크기를 못 얻을 때만) */
    private fun legacyScreen(ctx: Context): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    /**
     * 실제 화면 전체 크기(내비게이션 바·노치 포함, 현재 회전 반영). 포인트 좌표와 터치는 이 좌표계를 쓴다.
     * 앱 영역 크기(legacyScreen)는 3버튼/제스처 내비게이션에 따라 높이가 달라져 비율이 어긋나므로 이것을 기준으로 한다.
     */
    internal fun curScreen(ctx: Context): Pair<Int, Int> {
        return try {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b = wm.maximumWindowMetrics.bounds
                b.width() to b.height()
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels to dm.heightPixels
            }
        } catch (_: Throwable) {
            legacyScreen(ctx)
        }
    }

    /** cfg의 포인트를 만든 화면에서 지금 화면으로 옮긴다 (해상도·방향·홈버튼 줄 고려). */
    fun fitToScreen(ctx: Context, cfg: Config): Screens.Fit = Screens.fit(cfg, Screens.current(ctx)).also { lastScaleInfo = it.info }

    /** 가장 최근 변환 결과 설명 (안내 표시용). 변환이 없었으면 빈 글자 */
    @Volatile var lastScaleInfo = ""

    /** 가장 최근 applyMacro 가 화면 안으로 끌어온 포인트 수 (안내 표시용) */
    @Volatile var lastClampedCount = 0

    /**
     * 화면 밖으로 나간 포인트를 화면 안으로 끌어온다 (해상도 정보가 없을 때의 구제용).
     * 전부 가장자리 한 점에 몰리지 않도록, 나간 쪽(왼/오른/위/아래)은 그대로 두고
     * 얼마나 멀리 나갔는지에 비례해 가장자리 띠(화면의 10%) 안에 순서대로 펼쳐 놓는다.
     * 화면 안에 있던 포인트는 건드리지 않는다.
     */
    fun clampToScreen(ctx: Context, cfg: Config): Int {
        val (cw, ch) = curScreen(ctx)
        return clampPoints(cfg, cw, ch)
    }

    /** (순수 계산) 범위 밖 포인트를 cw x ch 화면의 가장자리 띠 안으로 옮기고 옮긴 개수를 돌려준다. */
    internal fun clampPoints(cfg: Config, cw: Int, ch: Int): Int {
        if (cw <= 0 || ch <= 0) return 0
        val xs = fitAxis(cfg.points.map { it.x }, cw)
        val ys = fitAxis(cfg.points.map { it.y }, ch)
        var moved = 0
        cfg.points.forEachIndexed { i, p ->
            if (xs[i] != p.x || ys[i] != p.y) { p.x = xs[i]; p.y = ys[i]; moved++ }
        }
        return moved
    }

    /** 한 축(0 until size)의 좌표들에서 범위 밖 값만 가장자리 띠 안으로 비례해 옮긴다. */
    internal fun fitAxis(v: List<Int>, size: Int): List<Int> {
        val band = (size / 10).coerceAtLeast(1)
        val maxV = v.maxOrNull() ?: return v
        val minV = v.minOrNull() ?: return v
        val highSpan = (maxV - size + 1).coerceAtLeast(1) // 오른쪽/아래로 나간 최대 거리
        val lowSpan = (-minV).coerceAtLeast(1)             // 왼쪽/위로 나간 최대 거리
        return v.map { x ->
            when {
                x >= size -> {
                    val t = (x - size + 1).toDouble() / highSpan // (0,1], 멀수록 1
                    ((size - 1) - band * (1 - t)).toInt().coerceIn(0, size - 1)
                }
                x < 0 -> {
                    val t = (-x).toDouble() / lowSpan // (0,1], 멀수록 1
                    (band * (1 - t)).toInt().coerceIn(0, size - 1)
                }
                else -> x
            }
        }
    }

    // --------------------------------------------------------------- 묶음(그룹) 유지
    /**
     * i번 포인트를 지우고, 그 포인트가 든 반복 구간도 하나씩 줄인다.
     * (안 그러면 구간 밖에 있던 다음 포인트가 딸려 들어온다.) 되돌리는 함수를 함께 돌려준다.
     */
    fun removePoint(points: MutableList<ClickPoint>, i: Int): () -> Unit {
        fun state() = points.map { System.identityHashCode(it) to it.loops }
        val before = Loops.spans(points)
        val oldLoops = points.map { it.loops }
        val p = points.removeAt(i)
        Loops.set(points, before.mapNotNull { s ->
            when {
                s.to < i -> s
                s.from > i -> s.copy(from = s.from - 1, to = s.to - 1)
                s.from == s.to -> null
                else -> s.copy(to = s.to - 1)
            }
        })
        val after = state()
        return {
            val at = i.coerceIn(0, points.size)
            if (state() == after) {
                points.add(at, p)
                points.forEachIndexed { k, q -> q.loops = oldLoops[k] }
            } else {
                // 그 사이 다른 것이 바뀌었으면 지금 구간을 그대로 두고 자리만 끼워 넣는다
                val now = Loops.spans(points)
                points.add(at, p)
                Loops.set(points, now.map { s ->
                    if (s.to < at) s else if (s.from >= at) s.copy(from = s.from + 1, to = s.to + 1) else s.copy(to = s.to + 1)
                })
            }
        }
    }

    /** 순서를 바꾼다. 반복 구간은 번호에 붙어 있으므로(예: 1~3번) 그대로 두고 포인트만 옮긴다. */
    fun movePoint(points: MutableList<ClickPoint>, from: Int, to: Int) {
        val spans = Loops.spans(points)
        points.add(to, points.removeAt(from))
        Loops.set(points, spans)
    }

    /** 남은 포인트 수보다 크게 잡힌 구간을 실제 크기로 줄인다 (새 포인트가 구간에 저절로 들어가지 않게). */
    fun trimLoops(points: List<ClickPoint>) = Loops.set(points, Loops.spans(points))

    /** 시·분·초를 초로. 너무 큰 값은 숫자가 넘쳐 음수가 되지 않게 약 1년으로 제한한다. */
    fun hmsToSec(h: Int, m: Int, s: Int): Int =
        (h * 3600L + m * 60L + s).coerceIn(0L, 366L * 24 * 3600).toInt()

    // --------------------------------------------------------------- macros
    // 매크로 = 포인트 목록과 실행 설정(반복 횟수·반복 사이 대기·실행 시간 제한·누르는 시간·시작 대기)의 이름 붙은 사본.
    // 화면 터치 정지, 패널 방향 같은 앱 전체 설정은 매크로에 포함하지 않는다.

    private fun macros(ctx: Context): JSONObject =
        try {
            JSONObject(prefs(ctx).getString(MACROS_KEY, null) ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }

    fun macroNames(ctx: Context): List<String> = macros(ctx).keys().asSequence().toList().sorted()

    /** 목록에 보여줄 매크로별 짧은 설명 */
    fun macroInfo(ctx: Context): Map<String, String> {
        val all = macros(ctx)
        return all.keys().asSequence().associateWith { k ->
            val m = all.optJSONObject(k) ?: return@associateWith ""
            val n = m.optJSONArray("points")?.length() ?: 0
            val sec = m.optInt("maxRunSeconds", 0)
            val rep = m.optInt("repeat", 0)
            val sessions = m.optJSONArray("sessions")?.length() ?: 0
            "포인트 ${n}개 · " + (if (sec > 0) "${Ui.hms(sec.toLong())} 동안" else if (rep == 0) "무한" else "${rep}회") +
                (if (sessions > 0) " · 예약 ${sessions}개" else "") +
                if (m.optJSONObject("auto")?.optBoolean("enabled") == true) " · 타이머" else ""
        }
    }

    /**
     * 매크로별로 전체 순서를 한 바퀴 도는 데 걸리는 시간(ms). 반복 구간·연속 횟수·대기를 모두 포함한다.
     * 최고 속도 같은 앱 전체 설정은 app 의 것을 쓴다. 기본 순서가 없는 매크로(예약 포인트만 있음)는 빠진다.
     */
    fun macroCycleMs(ctx: Context, app: Config): Map<String, Double> {
        val all = macros(ctx)
        val out = mutableMapOf<String, Double>()
        for (k in all.keys()) {
            try { cycleMs(fromJson(all.getJSONObject(k)), app)?.let { out[k] = it } } catch (_: Exception) {}
        }
        return out
    }

    fun cycleMs(cfg: Config, app: Config): Double? {
        val main = cfg.points.indices.filter { !cfg.points[it].scheduled && !cfg.points[it].ending }
        if (main.isEmpty()) return null
        val tap = if (app.maxSpeed) minOf(cfg.tapDurationMs, ClickService.FAST_TAP_MS) else cfg.tapDurationMs
        val step = main.mapIndexed { n, i ->
            val p = cfg.points[i]
            val hold = when {
                p.action != Action.TAP && p.action != Action.BACK -> p.swipeMs.coerceIn(1, 60_000)
                p.tapDurationMs > 0 -> p.tapDurationMs
                else -> tap
            }
            val one = (hold + p.delayMs).toDouble()
            // 시간 반복은 정한 시간이 지난 뒤 시작한 한 번까지 누르고 넘어간다
            val ms = if (p.repeatSec > 0) (Math.ceil(p.repeatSec * 1000 / one) + 1) * one else one * p.taps
            val next = cfg.points[main[(n + 1) % main.size]]
            // 위치마다 따로 보내는 설정이면 다른 위치로 넘어갈 때 최소 간격이 있다
            val moves = app.splitDistinctTaps && (next.x != p.x || next.y != p.y)
            i to ms + if (moves) (ClickService.MIN_DISTINCT_TAP_MS - p.delayMs).coerceAtLeast(0) else 0
        }.toMap()
        return RunOrder(main, Loops.spans(cfg.points)).sum { step.getValue(it) } + cfg.loopDelayMs
    }

    fun saveMacro(ctx: Context, name: String, cfg: Config) {
        if (cfg.screenW <= 0 || cfg.screenH <= 0) cfg.stamp(Screens.current(ctx))
        val all = macros(ctx).put(name, toJson(cfg))
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
    }

    fun deleteMacro(ctx: Context, name: String) {
        val all = macros(ctx).apply { remove(name) }
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
        setFavorite(ctx, name, false) // 삭제한 매크로는 즐겨찾기에서도 뺀다
    }

    /** 겹치지 않는 매크로 이름을 만든다: "이름", "이름 (2)", "이름 (3)" … */
    fun freeMacroName(ctx: Context, base: String): String {
        val names = macroNames(ctx).toSet()
        if (base !in names) return base
        var n = 2
        while ("$base ($n)" in names) n++
        return "$base ($n)"
    }

    /** 저장된 매크로를 그대로 복사한다. 새 이름을 돌려주고, 원본이 없으면 null. */
    fun copyMacro(ctx: Context, name: String): String? {
        val all = macros(ctx)
        val src = all.optJSONObject(name) ?: return null
        val to = freeMacroName(ctx, "$name 복사본")
        all.put(to, JSONObject(src.toString()).put("currentMacro", to))
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
        return to
    }

    /**
     * 매크로 이름을 바꾸고, 그 매크로를 쓰는 예약(현재 설정·다른 매크로 안의 예약)과
     * 즐겨찾기·타이머 자동 세팅도 새 이름으로 바꾼다. 같은 이름이 이미 있으면 false.
     */
    fun renameMacro(ctx: Context, old: String, new: String, cfg: Config): Boolean {
        val all = macros(ctx)
        val src = all.optJSONObject(old) ?: return false
        if (old == new) return true
        if (all.has(new)) return false
        all.remove(old)
        all.put(new, src)
        all.keys().asSequence().toList().forEach { k ->
            val m = all.optJSONObject(k) ?: return@forEach
            if (m.optString("currentMacro") == old) m.put("currentMacro", new)
            m.optJSONObject("auto")?.let { ao ->
                val a = AutoTimer.fromJson(ao)
                if (a.usesMacro(old)) { a.renameMacro(old, new); m.put("auto", a.toJson()) }
            }
            val s = m.optJSONArray("sessions") ?: return@forEach
            for (i in 0 until s.length()) {
                val so = s.optJSONObject(i) ?: continue
                if (so.optString("macro") == old) so.put("macro", new)
            }
        }
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
        if (isFavorite(ctx, old)) { setFavorite(ctx, old, false); setFavorite(ctx, new, true) }
        cfg.auto.renameMacro(old, new)
        cfg.sessions.forEach { if (it.macro == old) it.macro = new }
        if (cfg.currentMacro == old) cfg.currentMacro = new
        save(ctx, cfg)
        return true
    }

    // ------------------------------------------------------------- favorites
    // 즐겨찾기(별★) 매크로 이름 집합. 목록에서 위로 올라오고 ★로 표시된다.
    private const val FAVORITES_KEY = "macro_favorites"

    fun favoriteNames(ctx: Context): Set<String> =
        try {
            val a = JSONArray(prefs(ctx).getString(FAVORITES_KEY, "[]"))
            (0 until a.length()).map { a.getString(it) }.toSet()
        } catch (e: Exception) {
            emptySet()
        }

    fun isFavorite(ctx: Context, name: String): Boolean = name in favoriteNames(ctx)

    fun setFavorite(ctx: Context, name: String, favorite: Boolean) {
        val set = favoriteNames(ctx).toMutableSet()
        if (favorite) set.add(name) else set.remove(name)
        prefs(ctx).edit().putString(FAVORITES_KEY, JSONArray(set.toList()).toString()).apply()
    }

    // --------------------------------------------------------- 매크로 공유(내보내기/가져오기)
    // 매크로 하나를 base64 코드로 바꿔 친구에게 전달하고, 붙여넣어 불러온다.
    private const val SHARE_PREFIX = "ACMACRO1:"

    /** 저장된 매크로를 공유용 코드 문자열로 만든다. 없으면 null. */
    fun exportMacroCode(ctx: Context, name: String): String? {
        val macroObj = macros(ctx).optJSONObject(name) ?: return null
        val wrapper = JSONObject()
            .put("app", "uvm.autoclicker")
            .put("name", name)
            .put("macro", macroObj)
        val bytes = wrapper.toString().toByteArray(Charsets.UTF_8)
        return SHARE_PREFIX + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    /** 공유 코드에 담긴 이름과 설정. */
    data class ImportedMacro(val name: String, val config: Config)

    // 여러 매크로를 한 코드로 묶어 보내는 번들
    private const val SHARE_ALL_PREFIX = "ACMACROS1:"

    /** 저장된 모든 매크로(+즐겨찾기)를 코드 하나로 묶는다. 없으면 null. */
    fun exportAllMacrosCode(ctx: Context): String? {
        val all = macros(ctx)
        if (all.length() == 0) return null
        val wrapper = JSONObject()
            .put("app", "uvm.autoclicker")
            .put("macros", all)
            .put("favorites", JSONArray(favoriteNames(ctx).toList()))
        val bytes = wrapper.toString().toByteArray(Charsets.UTF_8)
        return SHARE_ALL_PREFIX + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    /** 번들 코드(여러 매크로)를 가져와 기존 매크로에 병합한다. 가져온 개수, 번들이 아니면 -1. */
    fun importMacrosBundle(ctx: Context, code: String): Int {
        return try {
            val raw = code.trim()
            val start = raw.indexOf(SHARE_ALL_PREFIX)
            if (start < 0) return -1
            val b64 = raw.substring(start + SHARE_ALL_PREFIX.length).filter { !it.isWhitespace() }
            val json = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            val o = JSONObject(json)
            val incoming = o.optJSONObject("macros") ?: return -1
            val all = macros(ctx)
            var count = 0
            val keys = incoming.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val m = incoming.optJSONObject(name) ?: continue
                all.put(name, m)
                count++
            }
            prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
            // 즐겨찾기 병합
            val fav = favoriteNames(ctx).toMutableSet()
            val fa = o.optJSONArray("favorites") ?: JSONArray()
            for (i in 0 until fa.length()) fav.add(fa.optString(i))
            prefs(ctx).edit().putString(FAVORITES_KEY, JSONArray(fav.toList()).toString()).apply()
            count
        } catch (e: Exception) {
            -1
        }
    }

    /** 공유 코드를 해석한다. 형식이 아니거나 깨졌으면 null. */
    fun parseMacroCode(code: String): ImportedMacro? {
        return try {
            // 코드 앞뒤에 다른 글자가 섞여 와도 접두어부터 찾아 쓴다
            val raw = code.trim()
            val start = raw.indexOf(SHARE_PREFIX)
            if (start < 0) return null
            val b64 = raw.substring(start + SHARE_PREFIX.length).filter { !it.isWhitespace() }
            val json = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            val o = JSONObject(json)
            val macroObj = o.optJSONObject("macro") ?: return null
            ImportedMacro(o.optString("name", ""), fromJson(macroObj))
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------- 크래시 기록(진단용)
    // 로그캣을 못 보는 사용자 기기의 오류를 설정 화면에서 바로 읽을 수 있게 저장한다.
    private const val CRASH_KEY = "last_crash"

    // ------------------------------------------------------------- 실행 기록(멈춤 원인 확인용)
    // 세션 전환·워치독·정지 이유·30초마다의 생존 신호를 최근 60줄만 남겨 설정 화면에서 볼 수 있게 한다.
    private const val RUNLOG_KEY = "run_log"
    private const val RUNLOG_MAX_LINES = 600
    private const val FLAG_RUNNING = "was_running"
    private const val KEY_LAST_ALIVE = "last_alive_ms"
    private val runLogLock = Any()

    // 기록은 600줄을 통째로 다시 쓰므로 메인 스레드(클릭)를 막지 않게 전용 스레드에서 차례대로 쓴다
    private val runLogExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "uvm-runlog").apply { isDaemon = true }
    }

    /** now=true: 곧 앱이 죽는 상황(크래시)이라 그 자리에서 디스크까지 바로 쓴다. */
    fun appendRunLog(ctx: Context, msg: String, now: Boolean = false) {
        val at = java.util.Date()
        val app = ctx.applicationContext ?: ctx
        if (now) writeRunLog(app, msg, at, true)
        else try { runLogExecutor.execute { writeRunLog(app, msg, at, false) } } catch (_: Exception) {}
    }

    private fun writeRunLog(ctx: Context, msg: String, at: java.util.Date, flush: Boolean) {
        try {
            synchronized(runLogLock) {
                val t = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(at)
                val lines = (prefs(ctx).getString(RUNLOG_KEY, "") ?: "").split('\n').filter { it.isNotBlank() }.toMutableList()
                lines.add("$t $msg")
                while (lines.size > RUNLOG_MAX_LINES) lines.removeAt(0)
                val e = prefs(ctx).edit().putString(RUNLOG_KEY, lines.joinToString("\n"))
                if (flush) e.commit() else e.apply()
            }
        } catch (_: Exception) {}
    }

    /** 실행 중 표시: 서비스가 정상 정지 없이 사라졌는지(앱 강제종료·메모리 부족·재부팅 등) 다음 연결 때 알아내는 용도 */
    fun markRunning(ctx: Context, on: Boolean) {
        try { prefs(ctx).edit().putBoolean(FLAG_RUNNING, on).apply() } catch (_: Exception) {}
    }
    fun wasRunning(ctx: Context): Boolean = prefs(ctx).getBoolean(FLAG_RUNNING, false)
    fun setLastAlive(ctx: Context) {
        try { prefs(ctx).edit().putLong(KEY_LAST_ALIVE, System.currentTimeMillis()).apply() } catch (_: Exception) {}
    }
    fun lastExitSeen(ctx: Context): Long = prefs(ctx).getLong("last_exit_seen", 0L)
    fun setLastExitSeen(ctx: Context, at: Long) = prefs(ctx).edit().putLong("last_exit_seen", at).apply()
    fun lastAlive(ctx: Context): Long = prefs(ctx).getLong(KEY_LAST_ALIVE, 0L)

    fun runLog(ctx: Context): String? = prefs(ctx).getString(RUNLOG_KEY, null)?.takeIf { it.isNotBlank() }

    fun clearRunLog(ctx: Context) {
        try { prefs(ctx).edit().remove(RUNLOG_KEY).apply() } catch (_: Exception) {}
    }

    fun recordCrash(ctx: Context, text: String, now: Boolean = false) {
        try {
            val e = prefs(ctx).edit().putString(CRASH_KEY, text)
            if (now) e.commit() else e.apply()
        } catch (_: Exception) {}
    }

    fun lastCrash(ctx: Context): String? = prefs(ctx).getString(CRASH_KEY, null)

    fun clearCrash(ctx: Context) {
        try { prefs(ctx).edit().remove(CRASH_KEY).apply() } catch (_: Exception) {}
    }

    /** 저장된 매크로의 포인트와 실행 설정을 cfg에 덮어쓴다. 없으면 false. */
    fun applyMacro(ctx: Context, name: String, cfg: Config): Boolean {
        val o = macros(ctx).optJSONObject(name) ?: return false
        return applyJson(ctx, o, name, cfg)
    }

    /** 매크로 내용을 통째로 글자로 만든다. [applySnapshot] 으로 되살린다. */
    fun snapshot(cfg: Config): String = toJson(cfg).toString()

    fun applySnapshot(ctx: Context, raw: String, name: String, cfg: Config): Boolean =
        try { applyJson(ctx, JSONObject(raw), name, cfg) } catch (_: Exception) { false }

    private fun applyJson(ctx: Context, o: JSONObject, name: String, cfg: Config): Boolean {
        val m = try {
            fromJson(o)
        } catch (e: Exception) {
            return false
        }
        // 다른 해상도에서 만든 매크로면 포인트 좌표를 현재 화면에 맞게 변환
        m.screenW = o.optInt("screenW", 0)
        m.screenH = o.optInt("screenH", 0)
        m.screenReal = o.optBoolean("screenReal", false)
        // 화면 밖으로 나간 포인트는 불러올 때 자동으로 화면 안으로 끌어온다 (저장된 매크로 자체는 그대로)
        lastClampedCount = fitToScreen(ctx, m).clamped
        cfg.points.clear()
        cfg.points.addAll(m.points)
        cfg.repeat = m.repeat
        cfg.loopDelayMs = m.loopDelayMs
        cfg.maxRunMinutes = m.maxRunMinutes
        cfg.maxRunSeconds = m.maxRunSeconds
        cfg.tapDurationMs = m.tapDurationMs
        cfg.startDelaySec = m.startDelaySec
        cfg.endMacro = "" // 종료 매크로 기능 제거: 매크로를 불러와도 되살리지 않는다
        cfg.sessions = m.sessions.map { it.copy() }.toMutableList()
        cfg.auto = m.auto.dup()
        cfg.screenW = m.screenW
        cfg.screenH = m.screenH
        cfg.screenReal = m.screenReal
        cfg.spec = m.spec
        cfg.source = m.source
        cfg.currentMacro = name
        return true
    }

    private fun sessionsToJson(list: List<RunSession>) = JSONArray().apply {
        list.forEach {
            put(JSONObject().put("startSec", it.startSec).put("repeats", it.repeats).put("macro", it.macro).put("afterPrev", it.afterPrev))
        }
    }

    private fun sessionsFromJson(a: JSONArray?): MutableList<RunSession> = MutableList(a?.length() ?: 0) { i ->
        val so = a!!.getJSONObject(i)
        RunSession(
            so.optInt("startSec", 0).coerceAtLeast(0), so.optInt("repeats", 1).coerceAtLeast(0),
            so.optString("macro", ""), so.optBoolean("afterPrev", false),
        )
    }

    /**
     * 예약을 시작 시각 순으로 정렬한다. '앞 예약이 끝나면' 예약은 자기 앞 예약에 붙어서 함께 움직인다.
     * 맨 앞은 이어받을 예약이 없으므로 일반 예약(▶ 기준)으로 바꾼다.
     */
    fun sortSessions(list: List<RunSession>): MutableList<RunSession> {
        val blocks = mutableListOf<MutableList<RunSession>>()
        list.forEach { s ->
            if (s.afterPrev && blocks.isNotEmpty()) blocks.last().add(s)
            else blocks.add(mutableListOf(s.apply { afterPrev = false }))
        }
        return blocks.sortedBy { it[0].startSec }.flatten().toMutableList()
    }

    // ------------------------------------------------------------- 이어하기용 실행 상태
    private const val PLAN_KEY = "run_plan"

    fun savePlan(ctx: Context, p: RunPlan) {
        try {
            val o = JSONObject().put("auto", p.auto).put("sessions", sessionsToJson(p.sessions))
                .put("fireAt", JSONArray().apply { p.fireAt.forEach { put(it) } })
                .put("doneIdx", p.doneIdx).put("resumes", p.resumes)
            prefs(ctx).edit().putString(PLAN_KEY, o.toString()).apply()
        } catch (_: Exception) {}
    }

    fun loadPlan(ctx: Context): RunPlan? = try {
        prefs(ctx).getString(PLAN_KEY, null)?.let { raw ->
            val o = JSONObject(raw)
            val s = sessionsFromJson(o.optJSONArray("sessions"))
            val f = o.optJSONArray("fireAt") ?: JSONArray()
            if (f.length() != s.size) null
            else RunPlan(o.optBoolean("auto"), s, LongArray(s.size) { f.getLong(it) }, o.optInt("doneIdx", -1), o.optInt("resumes", 0))
        }
    } catch (_: Exception) {
        null
    }

    fun clearPlan(ctx: Context) {
        try { prefs(ctx).edit().remove(PLAN_KEY).apply() } catch (_: Exception) {}
    }

    private const val BOOK_KEY = "timer_booking"

    /** 잡아 둔 타이머를 저장한다 (null = 지움). 앱이 꺼졌다 켜져도 이어지게 시각은 벽시계로 남긴다. */
    fun saveBooking(ctx: Context, b: Booking?) {
        try {
            if (b == null) { prefs(ctx).edit().remove(BOOK_KEY).apply(); return }
            val shift = System.currentTimeMillis() - android.os.SystemClock.uptimeMillis()
            val o = JSONObject().put("auto", b.auto.toJson()).put("owner", b.owner).put("self", b.self)
                .put("fires", JSONArray().apply { b.fires.forEach { put(if (it > 0L) it + shift else 0L) } })
                .put("held", JSONArray().apply { b.held.forEach { put(it) } })
            prefs(ctx).edit().putString(BOOK_KEY, o.toString()).apply()
        } catch (_: Exception) {}
    }

    fun loadBooking(ctx: Context): Booking? = try {
        prefs(ctx).getString(BOOK_KEY, null)?.let { raw ->
            val o = JSONObject(raw)
            val shift = System.currentTimeMillis() - android.os.SystemClock.uptimeMillis()
            val f = o.getJSONArray("fires")
            val h = o.getJSONArray("held")
            // 켠 지 얼마 안 돼 uptime 이 0 이하가 될 만큼 지난 것은 이미 놓친 타이머다
            Booking(AutoTimer.fromJson(o.getJSONObject("auto")), o.optString("owner"), o.optString("self"),
                LongArray(2) { i -> f.getLong(i).let { if (it > 0L) (it - shift).coerceAtLeast(0L) else 0L } }, BooleanArray(2) { h.optBoolean(it) })
                .takeIf { b -> b.fires.any { it > 0L } }
        }
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------- 타이머 자동 세팅
    /** 저장된 매크로의 타이머 자동 세팅만 바꾼다 (포인트 등은 그대로). 그 매크로가 없으면 false. */
    fun saveMacroAuto(ctx: Context, name: String, a: AutoTimer): Boolean {
        val all = macros(ctx)
        val m = all.optJSONObject(name) ?: return false
        m.put("auto", a.toJson())
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
        return true
    }

    /** 타이머 위치까지 지정해 둔 매크로들의 세팅 (이름 → 세팅) */
    fun macroAutos(ctx: Context): Map<String, AutoTimer> {
        val all = macros(ctx)
        return all.keys().asSequence().mapNotNull { k ->
            all.optJSONObject(k)?.optJSONObject("auto")?.let { k to AutoTimer.fromJson(it) }
        }.filter { it.second.hasRegion }.sortedBy { it.first }.toMap()
    }

    /**
     * v208까지는 타이머 자동 세팅이 앱에 하나뿐이었다. 그것을 쓰던 매크로에 한 번만 옮긴다.
     * 고른 매크로가 있으면 거기에, '항상'이었으면 지금 불러온 매크로와 본 매크로에 넣는다.
     */
    private const val OLD_AUTO_KEY = "auto_timer"
    private fun migrateAuto(ctx: Context, cfg: Config) {
        val o = try { JSONObject(prefs(ctx).getString(OLD_AUTO_KEY, null) ?: return) } catch (_: Exception) { JSONObject() }
        val a = AutoTimer.fromJson(o)
        val only = o.optJSONArray("only")?.let { l -> List(l.length()) { l.optString(it) } } ?: emptyList()
        val always = if (o.has("always")) o.optBoolean("always") else a.enabled
        val all = macros(ctx)
        val to = if (always || only.isEmpty()) listOf(cfg.currentMacro, a.mainMacro) else only
        fun own(name: String) = a.copy(mainMacro = if (a.mainMacro == name) "" else a.mainMacro)
        if (a.hasRegion) {
            to.forEach { n -> all.optJSONObject(n)?.put("auto", own(n).toJson()) }
            if (always || only.isEmpty() || cfg.currentMacro in to) cfg.auto = own(cfg.currentMacro)
        }
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).putString(KEY, toJson(cfg).toString()).remove(OLD_AUTO_KEY).apply()
    }

    // ----------------------------------------------------------------- json
    private fun fromJson(o: JSONObject): Config {
        val arr = o.optJSONArray("points") ?: JSONArray()
        val points = MutableList(arr.length()) { i ->
            val p = arr.getJSONObject(i)
            ClickPoint(
                p.getInt("x"),
                p.getInt("y"),
                p.optLong("delayMs", DEFAULT_DELAY_MS).coerceAtLeast(1),
                p.optInt("taps", 1).coerceAtLeast(1),
                Action.entries.firstOrNull { it.name == p.optString("action") } ?: Action.TAP,
                p.optInt("swipeDp", DEFAULT_SWIPE_DP),
                p.optLong("swipeMs", DEFAULT_SWIPE_MS),
                p.optInt("chance", 100).coerceIn(0, 100),
                p.optBoolean("scheduled", false),
                p.optInt("startSec", 0).coerceAtLeast(0),
                p.optInt("intervalSec", 0).coerceAtLeast(0),
                p.optInt("durationSec", 0).coerceAtLeast(0),
                Loops.fromJson(p),
                p.optBoolean("ending", false),
                p.optInt("randomPercent", 0).coerceIn(0, 100),
                p.optInt("repeatSec", 0).coerceAtLeast(0),
                p.optLong("tapDurationMs", 0L).coerceIn(0, 2000),
            )
        }
        if ((0 until arr.length()).none { arr.getJSONObject(it).has("loops") }) Loops.dropIgnoredLegacy(points)
        return Config(
            points,
            o.optInt("repeat", 0),
            o.optLong("loopDelayMs", 0),
            o.optLong("defaultDelayMs", DEFAULT_DELAY_MS).coerceAtLeast(1),
            run {
                val name = o.optString("stopMode", "")
                StopMode.entries.firstOrNull { it.name == name }
                    // 이전 버전 호환: stopOnTouch(true=터치, false=버튼만)
                    ?: if (o.optBoolean("stopOnTouch", true)) StopMode.ANY_TOUCH else StopMode.BUTTON_ONLY
            },
            o.optLong("tapDurationMs", DEFAULT_TAP_DURATION_MS).coerceIn(1, 2000),
            o.optInt("maxRunMinutes", 0).coerceAtLeast(0),
            o.optBoolean("panelHorizontal", false),
            o.optString("currentMacro", ""),
            o.optInt("startDelaySec", 0).coerceAtLeast(0),
            endMacro = "", // 종료 매크로 기능 제거: 저장된 값이 있어도 무시한다
            run {
                sessionsFromJson(o.optJSONArray("sessions"))
            },
            o.optBoolean("highlightRun", false),
            o.optBoolean("maxSpeed", false),
            o.optBoolean("swipeDebug", false),
            o.optInt("maxRunSeconds", 0).coerceAtLeast(0),
            o.optBoolean("fastDefaultsApplied", false),
            o.optBoolean("diagReset", false),
            o.optInt("screenW", 0),
            o.optInt("screenH", 0),
            o.optBoolean("splitDistinctTaps", false),
            screenReal = o.optBoolean("screenReal", false),
            showMemory = o.optBoolean("showMemory", false),
            tapJitter = o.optBoolean("tapJitter", true),
            highlightOffApplied = o.optBoolean("highlightOffApplied", false),
            dimWhileWaiting = o.optBoolean("dimWhileWaiting", false),
            autoResume = o.optBoolean("autoResume", true),
            showTimers = o.optBoolean("showTimers", true),
            keepTimers = o.optBoolean("keepTimers", true),
            auto = o.optJSONObject("auto")?.let { AutoTimer.fromJson(it) } ?: AutoTimer(),
        ).apply {
            // 예전 앱을 거치며 screenW/H 만 바뀐 기록이면 spec 은 낡은 값이라 쓰지 않는다
            spec = ScreenSpec.fromJson(o.optJSONArray("spec"))?.takeIf { it.w == screenW && it.h == screenH }
            source = PointSource.fromJson(o.optJSONObject("source"))
        }
    }

    private fun toJson(cfg: Config): JSONObject {
        val arr = JSONArray()
        cfg.points.forEach {
            arr.put(
                JSONObject().put("x", it.x).put("y", it.y).put("delayMs", it.delayMs).put("taps", it.taps)
                    .put("action", it.action.name).put("swipeDp", it.swipeDp).put("swipeMs", it.swipeMs)
                    .put("chance", it.chance)
                    .put("scheduled", it.scheduled).put("startSec", it.startSec)
                    .put("intervalSec", it.intervalSec).put("durationSec", it.durationSec)
                    .put("loops", Loops.toJson(it.loops))
                    // 이전 버전에서 이 매크로를 받아도 바깥 구간은 돌게 한다
                    .put("groupSize", it.loops.firstOrNull()?.size ?: 1).put("groupRepeat", it.loops.firstOrNull()?.times ?: 1)
                    .put("ending", it.ending).put("randomPercent", it.randomPercent)
                    .put("repeatSec", it.repeatSec)
                    .put("tapDurationMs", it.tapDurationMs)
            )
        }
        return JSONObject()
            .put("points", arr)
            .put("repeat", cfg.repeat)
            .put("loopDelayMs", cfg.loopDelayMs)
            .put("defaultDelayMs", cfg.defaultDelayMs)
            .put("stopMode", cfg.stopMode.name)
            .put("tapDurationMs", cfg.tapDurationMs)
            .put("maxRunMinutes", cfg.maxRunMinutes)
            .put("panelHorizontal", cfg.panelHorizontal)
            .put("currentMacro", cfg.currentMacro)
            .put("startDelaySec", cfg.startDelaySec)
            .put("endMacro", cfg.endMacro)
            .put("sessions", sessionsToJson(cfg.sessions))
            .put("highlightRun", cfg.highlightRun)
            .put("maxSpeed", cfg.maxSpeed)
            .put("swipeDebug", cfg.swipeDebug)
            .put("maxRunSeconds", cfg.maxRunSeconds)
            .put("fastDefaultsApplied", cfg.fastDefaultsApplied)
            .put("diagReset", cfg.diagReset)
            .put("screenW", cfg.screenW)
            .put("screenH", cfg.screenH)
            .put("splitDistinctTaps", cfg.splitDistinctTaps)
            .put("screenReal", cfg.screenReal)
            .put("spec", cfg.spec?.toJson())
            .put("source", cfg.source?.toJson())
            .put("showMemory", cfg.showMemory)
            .put("tapJitter", cfg.tapJitter)
            .put("highlightOffApplied", cfg.highlightOffApplied)
            .put("dimWhileWaiting", cfg.dimWhileWaiting)
            .put("autoResume", cfg.autoResume)
            .put("showTimers", cfg.showTimers)
            .put("keepTimers", cfg.keepTimers)
            .put("auto", cfg.auto.toJson())
    }
}
