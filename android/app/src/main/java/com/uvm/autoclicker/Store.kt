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
data class RunSession(var startSec: Int = 0, var repeats: Int = 1, var macro: String = "")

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
    /**
     * 그룹 묶기: groupSize>1이면 이 포인트부터 groupSize개를 한 묶음으로 본다.
     * 묶음은 전체를 groupRepeat번 반복하고, 묶음 안 각 포인트는 자기 확률(chance)로 터치 여부를 따로 정한다.
     * 묶음에 속한 뒤 포인트들은 개별 차례에서 실행되지 않는다.
     */
    var groupSize: Int = 1,
    var groupRepeat: Int = 1,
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
    /** 예약/시작 대기 중 게임이 끊기지 않도록 이 간격(초)마다 1번 포인트를 한 번 터치. 0 = 끔 */
    var keepAliveSec: Int = 0,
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
)

object Store {
    private const val PREFS = "autoclicker"
    private const val KEY = "config"
    private const val MACROS_KEY = "macros"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): Config {
        // 새 설치는 이미 빠른 기본값이므로 마이그레이션 표시만 해 둔다(이후 사용자가 끄면 유지)
        val raw = prefs(ctx).getString(KEY, null) ?: return Config().also { it.fastDefaultsApplied = true }
        val cfg = try {
            fromJson(JSONObject(raw))
        } catch (e: Exception) {
            Config()
        }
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
        // 현재 화면 해상도를 기록해 둔다 (다른 해상도 기기로 옮길 때 변환 기준)
        val (w, h) = curScreen(ctx)
        if (w > 0 && h > 0) { cfg.screenW = w; cfg.screenH = h; cfg.screenReal = true }
        prefs(ctx).edit().putString(KEY, toJson(cfg).toString()).apply()
    }

    /** 현재 화면 픽셀 크기 (포인트 좌표가 사는 공간의 근사값). */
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

    /** cfg의 포인트 좌표를 cfg.screenW/H(만든 해상도)에서 현재 화면으로 비율 변환한다. */
    fun scaleToCurrent(ctx: Context, cfg: Config) {
        // 예전 방식으로 기록된 매크로(screenReal=false)는 예전 기준(앱 영역 크기)으로 비교해 같은 기기에서 어긋나지 않게 한다
        val (cw, ch) = if (cfg.screenReal) curScreen(ctx) else legacyScreen(ctx)
        val sw = cfg.screenW
        val sh = cfg.screenH
        lastScaleInfo = when {
            sw <= 0 || sh <= 0 -> "보낸 화면 정보 없음 → 변환 안 됨"
            sw == cw && sh == ch -> "화면 ${cw}x${ch} 동일 → 변환 없음"
            else -> "화면 ${sw}x${sh} → ${cw}x${ch} 로 변환"
        } + if (cfg.screenReal) "" else " (옛 기록)"
        scalePoints(cfg, cw, ch)
    }

    /** 가장 최근 변환 결과 설명 (진단 표시용) */
    @Volatile var lastScaleInfo = ""


    /** (순수 계산) cfg 포인트를 cfg.screenW/H 기준 비율로 cw x ch 화면에 맞춘다. 해상도 모르면(0) 그대로 둔다. */
    internal fun scalePoints(cfg: Config, cw: Int, ch: Int) {
        val sw = cfg.screenW
        val sh = cfg.screenH
        if (sw <= 0 || sh <= 0 || cw <= 0 || ch <= 0 || (sw == cw && sh == ch)) return
        cfg.points.forEach { p ->
            p.x = (p.x.toLong() * cw / sw).toInt().coerceIn(0, cw - 1)
            p.y = (p.y.toLong() * ch / sh).toInt().coerceIn(0, ch - 1)
        }
        cfg.screenW = cw
        cfg.screenH = ch
    }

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
    /** i번 포인트가 속한 묶음의 머리 번호 (묶음이 아니면 i 자신). 화면의 묶음 번호와 같은 기준. */
    private fun groupHead(points: List<ClickPoint>, i: Int): Int {
        var h = 0
        while (h < points.size) {
            val size = points[h].groupSize.coerceAtLeast(1)
            if (i < h + size) return h
            h += size
        }
        return i
    }

    /**
     * i번 포인트를 지우고, 묶음에 속해 있었으면 묶음 크기도 하나 줄인다.
     * (안 그러면 묶음 밖에 있던 다음 포인트가 묶음으로 딸려 들어온다.) 되돌리는 함수를 함께 돌려준다.
     */
    fun removePoint(points: MutableList<ClickPoint>, i: Int): () -> Unit {
        val head = groupHead(points, i)
        val headPoint = points[head]
        val p = points.removeAt(i)
        if (headPoint.groupSize <= 1) return { points.add(i.coerceIn(0, points.size), p) }
        if (head != i) {
            headPoint.groupSize--
            return {
                points.add(i.coerceIn(0, points.size), p)
                if (points.any { it === headPoint }) headPoint.groupSize++
            }
        }
        // 머리를 지우면 다음 포인트가 묶음의 새 머리가 된다
        val next = points.getOrNull(i) ?: return { points.add(i.coerceIn(0, points.size), p) }
        val oldSize = next.groupSize
        val oldRepeat = next.groupRepeat
        next.groupSize = p.groupSize - 1
        next.groupRepeat = p.groupRepeat
        return {
            next.groupSize = oldSize
            next.groupRepeat = oldRepeat
            points.add(i.coerceIn(0, points.size), p)
        }
    }

    /** 남은 포인트 수보다 크게 잡힌 묶음을 실제 크기로 줄인다 (새 포인트가 묶음에 저절로 들어가지 않게). */
    fun trimLastGroup(points: List<ClickPoint>) {
        if (points.isEmpty()) return
        val h = groupHead(points, points.lastIndex)
        points[h].groupSize = points[h].groupSize.coerceAtMost(points.size - h).coerceAtLeast(1)
    }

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

    fun saveMacro(ctx: Context, name: String, cfg: Config) {
        val (w, h) = curScreen(ctx)
        if (w > 0 && h > 0) { cfg.screenW = w; cfg.screenH = h; cfg.screenReal = true } // 만든 해상도 기록
        val all = macros(ctx).put(name, toJson(cfg))
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
    }

    fun deleteMacro(ctx: Context, name: String) {
        val all = macros(ctx).apply { remove(name) }
        prefs(ctx).edit().putString(MACROS_KEY, all.toString()).apply()
        setFavorite(ctx, name, false) // 삭제한 매크로는 즐겨찾기에서도 뺀다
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
        val m = try {
            fromJson(o)
        } catch (e: Exception) {
            return false
        }
        // 다른 해상도에서 만든 매크로면 포인트 좌표를 현재 화면에 맞게 변환
        m.screenW = o.optInt("screenW", 0)
        m.screenH = o.optInt("screenH", 0)
        m.screenReal = o.optBoolean("screenReal", false)
        scaleToCurrent(ctx, m)
        // 화면 밖으로 나간 포인트는 불러올 때 자동으로 화면 안으로 끌어온다 (저장된 매크로 자체는 그대로)
        lastClampedCount = clampToScreen(ctx, m)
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
        cfg.screenW = m.screenW
        cfg.screenH = m.screenH
        cfg.screenReal = m.screenReal
        // keepAliveSec(유지 탭 간격)은 앱 전체 설정이라 매크로를 불러와도 그대로 둔다
        cfg.currentMacro = name
        return true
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
                p.optInt("groupSize", 1).coerceAtLeast(1),
                p.optInt("groupRepeat", 1).coerceIn(1, 100_000),
                p.optBoolean("ending", false),
                p.optInt("randomPercent", 0).coerceIn(0, 100),
                p.optInt("repeatSec", 0).coerceAtLeast(0),
                p.optLong("tapDurationMs", 0L).coerceIn(0, 2000),
            )
        }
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
                val a = o.optJSONArray("sessions") ?: JSONArray()
                MutableList(a.length()) { i ->
                    val so = a.getJSONObject(i)
                    RunSession(so.optInt("startSec", 0).coerceAtLeast(0), so.optInt("repeats", 1).coerceAtLeast(0), so.optString("macro", ""))
                }
            },
            o.optInt("keepAliveSec", 0).coerceAtLeast(0),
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
        )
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
                    .put("groupSize", it.groupSize).put("groupRepeat", it.groupRepeat)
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
            .put("sessions", JSONArray().apply {
                cfg.sessions.forEach { put(JSONObject().put("startSec", it.startSec).put("repeats", it.repeats).put("macro", it.macro)) }
            })
            .put("keepAliveSec", cfg.keepAliveSec)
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
            .put("showMemory", cfg.showMemory)
            .put("tapJitter", cfg.tapJitter)
            .put("highlightOffApplied", cfg.highlightOffApplied)
    }
}
