package com.uvm.autoclicker

import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject

/**
 * 타이머 자동 세팅: 이동 매크로 → 화면의 타이머 읽기 → 복귀 매크로 → (대기 중 매크로) → 시간이 되면 본 매크로 → 처음부터.
 * 설정은 하나지만, only 에 고른 매크로를 불러온 상태로 시작할 때만 쓴다 (always 면 언제나).
 */
data class AutoTimer(
    var enabled: Boolean = false,
    /** 타이머가 보이는 화면까지 가는 매크로 (빈 문자열 = 이동 없이 바로 읽기) */
    var goMacro: String = "",
    /** 원래 화면으로 돌아오는 매크로 (빈 문자열 = 없음) */
    var backMacro: String = "",
    /** 기다리는 동안 계속 돌릴 매크로 (빈 문자열 = 가만히 대기) */
    var idleMacro: String = "",
    /** 타이머가 0이 되면 실행할 매크로 */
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
    /** 어떤 매크로를 불러왔든 항상 타이머를 읽을지 */
    var always: Boolean = false,
    /** always 가 아닐 때, 이 매크로들을 불러온 상태로 시작할 때만 타이머를 읽는다 */
    var only: List<String> = emptyList(),
) {
    /** macro 를 불러온 상태로 ▶을 누르면 타이머를 읽는가 */
    fun activeFor(macro: String) = enabled && (always || (macro.isNotEmpty() && macro in only))

    /** macro 에서는 타이머를 읽지 않게 한다. 다른 매크로의 설정은 그대로 둔다. */
    fun turnOffFor(macro: String) {
        if (!activeFor(macro)) return
        if (always || only.size <= 1) enabled = false else only = only - macro
    }

    val hasRegion get() = right - left >= 8 && bottom - top >= 8

    /** 지금 화면 크기에 맞춘 타이머 자리. 가로/세로 방향이 다르면 null. */
    fun regionFor(w: Int, h: Int): Rect? {
        if (!hasRegion) return null
        if (screenW <= 0 || screenH <= 0 || (screenW == w && screenH == h)) return Rect(left, top, right, bottom)
        if ((screenW > screenH) != (w > h)) return null
        return Rect(left * w / screenW, top * h / screenH, right * w / screenW, bottom * h / screenH)
    }

    fun usesMacro(name: String) = name == goMacro || name == backMacro || name == idleMacro || name == mainMacro || name in only

    fun renameMacro(old: String, new: String) {
        if (goMacro == old) goMacro = new
        if (backMacro == old) backMacro = new
        if (idleMacro == old) idleMacro = new
        if (mainMacro == old) mainMacro = new
        only = only.map { if (it == old) new else it }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled).put("go", goMacro).put("back", backMacro).put("idle", idleMacro)
        .put("main", mainMacro).put("mainRepeats", mainRepeats)
        .put("l", left).put("t", top).put("r", right).put("b", bottom).put("sw", screenW).put("sh", screenH)
        .put("offsetMs", offsetMs).put("hm", twoIsHourMinute).put("settleMs", settleMs)
        .put("retries", retries).put("loop", loop)
        .put("always", always).put("only", JSONArray(only))

    companion object {
        fun fromJson(o: JSONObject) = AutoTimer(
            o.optBoolean("enabled", false), o.optString("go"), o.optString("back"), o.optString("idle"),
            o.optString("main"), o.optInt("mainRepeats", 1).coerceAtLeast(1),
            o.optInt("l"), o.optInt("t"), o.optInt("r"), o.optInt("b"), o.optInt("sw"), o.optInt("sh"),
            o.optInt("offsetMs", 0).coerceIn(-3_600_000, 3_600_000), o.optBoolean("hm", false),
            o.optInt("settleMs", 1500).coerceIn(0, 120_000),
            o.optInt("retries", 3).coerceIn(0, 1000), o.optBoolean("loop", true),
            // 이 구분이 없던 버전에서 만든 설정은 항상 읽는 것이었다
            if (o.has("always")) o.optBoolean("always") else o.optBoolean("enabled"),
            o.optJSONArray("only")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList(),
        )
    }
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
