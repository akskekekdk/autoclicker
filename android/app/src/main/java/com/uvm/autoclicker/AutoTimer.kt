package com.uvm.autoclicker

import android.graphics.Rect
import org.json.JSONObject

/**
 * 타이머 자동 세팅: 이동 매크로 → 화면의 타이머 읽기 → 복귀 매크로 → (대기 중 매크로) → 시간이 되면 본 매크로 → 처음부터.
 * 매크로마다 따로 갖는다 (Config.auto). 그 매크로를 불러온 상태로 시작할 때만 쓴다.
 */
data class AutoTimer(
    var enabled: Boolean = false,
    /** 타이머가 보이는 화면까지 가는 매크로 (빈 문자열 = 이동 없이 바로 읽기) */
    var goMacro: String = "",
    /** 원래 화면으로 돌아오는 매크로 (빈 문자열 = 없음) */
    var backMacro: String = "",
    /** 기다리는 동안 계속 돌릴 매크로. IDLE_SELF = 이 매크로, IDLE_NONE = 가만히 대기, 빈 문자열 = 고르지 않음 ([idleRun] 참고) */
    var idleMacro: String = "",
    /** 타이머가 0이 되면 실행할 매크로 (빈 문자열 = 이 설정을 가진 매크로 자신) */
    var mainMacro: String = "",
    var mainRepeats: Int = 1,
    /** 타이머가 있는 자리 (화면 좌표)와 그때의 화면 크기 */
    var left: Int = 0, var top: Int = 0, var right: Int = 0, var bottom: Int = 0,
    var screenW: Int = 0, var screenH: Int = 0,
    /** 타이머 0초 기준으로 이만큼 늦게(+) 또는 먼저(-) 실행 (ms) */
    var offsetMs: Int = 0,
    /** 두 칸짜리(12:30)를 시:분으로 볼지 */
    var twoIsHourMinute: Boolean = false,
    /** 이동 매크로가 끝난 뒤 화면이 뜨기를 기다리는 시간 (ms) */
    var settleMs: Int = 1500,
    /** 못 읽었을 때 처음부터 다시 해보는 횟수 */
    var retries: Int = 3,
    /** 본 매크로가 끝나면 처음부터 되풀이할지 */
    var loop: Boolean = true,
    /** 본 매크로보다 이만큼(초) 전에는 대기 장소에 가 있는다. 0 = 끔 (시간이 될 때까지 대기 중 매크로를 돌린다) */
    var leadSec: Int = 0,
    /** 대기 장소로 가는 매크로 (빈 문자열 = 타이머를 읽은 위치, 곧 이동 매크로) */
    var waitMacro: String = "",
    /**
     * 타이머 2 (null = 없음, enabled = 쓰는 중). 두 타이머 중 먼저 끝나는 쪽의 대기 장소와 본 매크로를 쓴다.
     * 이동(goMacro: 타이머 1 화면에서 가는 길, 빈 문자열 = 같은 화면)·위치·보정·두 칸 형식·미리 가 있기·본 매크로만 쓰고 나머지는 타이머 1 의 것을 따른다.
     */
    var second: AutoTimer? = null,
    /** 한 타이머의 본 매크로가 도는 중에 다른 타이머가 0이 되면, 끊고 그쪽 본 매크로로 넘어갈지 */
    var cutMain: Boolean = true,
    /** 대기 장소로 가는 매크로를 한 번만 하지 않고, 끝난 뒤 waitGapSec 초를 쉬고 다시 하기를 본 매크로 waitUntilSec 초 전까지 되풀이할지 */
    var waitAgain: Boolean = false,
    var waitGapSec: Int = 60,
    var waitUntilSec: Int = 300,
) {
    /** 타이머 2 까지 따로 복사한다 */
    fun dup() = copy(second = second?.copy())

    /**
     * 기다리는 동안 실제로 돌릴 매크로 이름 (빈 문자열 = 이 매크로 자신), 가만히 기다리면 null.
     * 고르지 않았으면, 타이머마다 실행할 매크로가 따로 있을 때 이 매크로를 평소처럼 돌린다.
     */
    val idleRun: String? get() = when (idleMacro) {
        IDLE_NONE -> null
        IDLE_SELF -> ""
        "" -> if (timers.all { it.mainMacro.isNotEmpty() }) "" else null
        else -> idleMacro
    }

    /** 실제로 읽을 타이머들 */
    val timers: List<AutoTimer> get() = listOfNotNull(this, second?.takeIf { it.enabled })

    /** 본 매크로로 자기 자신(name)을 골랐으면 '이 매크로'로 바꾼 사본 (복사하거나 이름을 바꿔도 자기를 가리키게) */
    fun ownedBy(name: String): AutoTimer = dup().also { d ->
        for (t in listOfNotNull(d, d.second)) if (t.mainMacro == name) t.mainMacro = ""
        if (name.isNotEmpty() && d.idleMacro == name) d.idleMacro = IDLE_SELF
    }

    /** i번째 타이머의 대기 장소로 갈 때 차례로 돌릴 매크로들. 비어 있으면 움직일 필요가 없다 */
    fun waitRoute(i: Int): List<String> {
        val t = timers[i]
        return if (t.waitMacro.isNotEmpty()) listOf(t.waitMacro) else timers.take(i + 1).map { it.goMacro }.filter { it.isNotEmpty() }
    }

    val mainLabel get() = mainMacro.ifEmpty { "이 매크로" }

    /** 화면의 같은 타이머를 가리키는가 (복사한 매크로 등) */
    fun sameTimer(o: AutoTimer) = goMacro == o.goMacro && left == o.left && top == o.top && right == o.right && bottom == o.bottom

    val hasRegion get() = right - left >= 8 && bottom - top >= 8

    /** 지금 화면 크기에 맞춘 타이머 자리. 가로/세로 방향이 다르면 null. */
    fun regionFor(w: Int, h: Int): Rect? {
        if (!hasRegion) return null
        if (screenW <= 0 || screenH <= 0 || (screenW == w && screenH == h)) return Rect(left, top, right, bottom)
        if ((screenW > screenH) != (w > h)) return null
        return Rect(left * w / screenW, top * h / screenH, right * w / screenW, bottom * h / screenH)
    }

    fun usesMacro(name: String): Boolean = name == goMacro || name == backMacro || name == idleMacro || name == mainMacro || name == waitMacro ||
        second?.usesMacro(name) == true

    fun renameMacro(old: String, new: String) {
        if (goMacro == old) goMacro = new
        if (backMacro == old) backMacro = new
        if (idleMacro == old) idleMacro = new
        if (mainMacro == old) mainMacro = new
        if (waitMacro == old) waitMacro = new
        second?.renameMacro(old, new)
    }

    fun toJson(): JSONObject = JSONObject().put("second", second?.toJson())
        .put("enabled", enabled).put("go", goMacro).put("back", backMacro).put("idle", idleMacro)
        .put("main", mainMacro).put("mainRepeats", mainRepeats)
        .put("l", left).put("t", top).put("r", right).put("b", bottom).put("sw", screenW).put("sh", screenH)
        .put("offsetMs", offsetMs).put("hm", twoIsHourMinute).put("settleMs", settleMs)
        .put("retries", retries).put("loop", loop).put("lead", leadSec).put("wait", waitMacro).put("cutMain", cutMain)
        .put("waitAgain", waitAgain).put("waitGap", waitGapSec).put("waitUntil", waitUntilSec)

    companion object {
        // 매크로 이름과 겹치지 않는 값
        const val IDLE_SELF = "\u0001self"
        const val IDLE_NONE = "\u0001none"

        fun fromJson(o: JSONObject): AutoTimer = AutoTimer(
            o.optBoolean("enabled", false), o.optString("go"), o.optString("back"), o.optString("idle"),
            o.optString("main"), o.optInt("mainRepeats", 1).coerceAtLeast(1),
            o.optInt("l"), o.optInt("t"), o.optInt("r"), o.optInt("b"), o.optInt("sw"), o.optInt("sh"),
            o.optInt("offsetMs", 0).coerceIn(-3_600_000, 3_600_000), o.optBoolean("hm", false),
            o.optInt("settleMs", 1500).coerceIn(0, 120_000),
            o.optInt("retries", 3).coerceIn(0, 1000), o.optBoolean("loop", true),
            o.optInt("lead", 0).coerceIn(0, 86_400), o.optString("wait"),
            o.optJSONObject("second")?.let { fromJson(it) }, o.optBoolean("cutMain", true),
            o.optBoolean("waitAgain", false), o.optInt("waitGap", 60).coerceIn(1, 86_400), o.optInt("waitUntil", 300).coerceIn(0, 86_400),
        )
    }
}

/**
 * 읽어서 잡아 둔 타이머. 모든 매크로가 함께 쓴다: 다른 매크로로 바꾸거나 멈춰도 남아 있다가 시간이 되면 실행된다.
 * fires 는 타이머별 실행 시각(uptime, 0 = 없음). 저장할 때만 벽시계로 바꾼다.
 */
class Booking(
    var auto: AutoTimer,
    /** 타이머를 읽은 매크로 이름 (저장하지 않은 매크로면 빈 문자열) */
    var owner: String,
    /** 그때의 매크로 내용. 저장하지 않은 매크로를 '이 매크로'로 실행할 때 쓴다 */
    val self: String,
    val fires: LongArray,
    /** 대기 장소에 가 있던 중에 정지함: 미리 가지 않고 시간에 맞춰서만 간다 */
    val held: BooleanArray = BooleanArray(2),
) {
    /** 타이머마다 움직이기 시작할 시각 (uptime, 없으면 MAX) */
    val departs = LongArray(2) { Long.MAX_VALUE }
    var warned = 0L

    fun label(i: Int) = auto.timers.getOrNull(i)?.mainMacro?.ifEmpty { null } ?: owner.ifEmpty { "이 매크로" }
}

/**
 * 앱이 갑자기 죽어도 이어갈 수 있게 저장해 두는 예약 실행 상태. 시각은 모두 벽시계(ms)다.
 * fireAt[i] = 0 이면 앞 예약이 끝나야 정해지는(이어달리기) 예약.
 */
class RunPlan(
    val auto: Boolean,
    val sessions: List<RunSession>,
    val fireAt: LongArray,
    /** 끝까지 마친 마지막 예약 번호 (-1 = 없음) */
    val doneIdx: Int,
    /** 죽었다가 이어서 한 횟수. 이어하자마자 또 죽는 일이 되풀이되지 않게 센다 */
    val resumes: Int,
)
