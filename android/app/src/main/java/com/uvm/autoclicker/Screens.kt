package com.uvm.autoclicker

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * 포인트 좌표가 기준으로 삼는 화면. w x h 는 홈버튼 줄까지 포함한 실제 화면 전체 크기.
 * left/right/bottom: 그 화면에 실제로 보이던 홈버튼 줄 두께(전체 화면 게임처럼 숨어 있으면 0).
 * bar: 기기에 홈버튼 줄이 있는가(숨어 있어도 1). -1 = 기록 없음(예전 버전).
 */
data class ScreenSpec(
    val w: Int, val h: Int,
    val left: Int = 0, val right: Int = 0, val bottom: Int = 0,
    val bar: Int = -1,
) {
    val known get() = w > 0 && h > 0

    /** 같은 기기로 보이는가 (회전은 무시) */
    fun sameDevice(o: ScreenSpec) =
        ((w == o.w && h == o.h) || (w == o.h && h == o.w)) && (bar < 0 || o.bar < 0 || bar == o.bar)

    fun label() = "${w}x$h" + if (left + right + bottom > 0) "(홈버튼)" else ""

    fun toJson(): JSONArray = JSONArray(listOf(w, h, left, right, bottom, bar))

    companion object {
        fun fromJson(a: JSONArray?): ScreenSpec? =
            if (a == null || a.length() < 6) null
            else ScreenSpec(a.optInt(0), a.optInt(1), a.optInt(2), a.optInt(3), a.optInt(4), a.optInt(5, -1)).takeIf { it.known }
    }
}

/** 변환의 출발점. 화면이 여러 번 바뀌어도 항상 처음 좌표에서 다시 계산해 오차가 쌓이지 않게 한다. */
class PointSource(val spec: ScreenSpec, val xy: List<Int>, val out: List<Int>) {
    fun toJson(): JSONObject = JSONObject().put("s", spec.toJson()).put("xy", JSONArray(xy)).put("out", JSONArray(out))

    companion object {
        fun fromJson(o: JSONObject?): PointSource? {
            val spec = ScreenSpec.fromJson(o?.optJSONArray("s")) ?: return null
            fun ints(k: String) = o!!.optJSONArray(k)?.let { a -> List(a.length()) { a.optInt(it) } } ?: emptyList()
            val xy = ints("xy")
            val out = ints("out")
            return if (xy.size == out.size) PointSource(spec, xy, out) else null
        }
    }
}

object Screens {
    /** 지금 보이는 홈버튼 줄 두께 [왼쪽, 오른쪽, 아래]. ClickService 가 재서 넣는다. null = 아직 모름 */
    @Volatile var visibleBars: IntArray? = null

    /** 이보다 얇은 줄(제스처 막대 등)은 홈버튼으로 치지 않는다 */
    private fun minBar(ctx: Context) = (36 * ctx.resources.displayMetrics.density).toInt()

    /** 지금 화면 */
    fun current(ctx: Context): ScreenSpec {
        val (w, h) = Store.curScreen(ctx)
        val fixed = fixedBars(ctx, w, h)
        val min = minBar(ctx)
        val v = (visibleBars ?: fixed).map { if (it >= min) it else 0 }
        // 두께가 말이 안 되면(회전 도중 값 등) 쓰지 않는다
        val ok = v[0] + v[1] < w / 4 && v[2] < h / 4
        val has = fixed.any { it >= min } || (ok && v.any { it > 0 })
        return if (ok) ScreenSpec(w, h, v[0], v[1], v[2], if (has) 1 else 0) else ScreenSpec(w, h, bar = if (has) 1 else 0)
    }

    /** 숨어 있는지와 상관없이 기기에 있는 홈버튼 줄 [왼쪽, 오른쪽, 아래] */
    private fun fixedBars(ctx: Context, w: Int, h: Int): IntArray = try {
        if (Build.VERSION.SDK_INT >= 30) {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val i = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
            intArrayOf(i.left, i.right, i.bottom)
        } else {
            val dm: DisplayMetrics = ctx.resources.displayMetrics
            intArrayOf(0, (w - dm.widthPixels).coerceAtLeast(0), (h - dm.heightPixels).coerceAtLeast(0))
        }
    } catch (_: Throwable) {
        IntArray(3)
    }

    /**
     * 예전 버전 기록을 읽어 원래 화면을 짐작한다.
     * full=false: 홈버튼 줄을 뺀 크기만 적혀 있던 아주 예전 기록.
     */
    internal fun upgrade(w: Int, h: Int, full: Boolean, points: List<ClickPoint>, now: ScreenSpec): ScreenSpec {
        var s = ScreenSpec(w, h)
        if (!full) {
            val long = maxOf(w, h)
            val short = minOf(w, h)
            val nl = maxOf(now.w, now.h)
            val ns = minOf(now.w, now.h)
            fun near(a: Int, b: Int) = a in (b * 90 / 100)..b
            val (rw, rh) = when {
                // 이 기기에서 홈버튼 줄만 빠진 크기
                (long == nl && near(short, ns)) || (short == ns && near(long, nl)) -> if (w > h) nl to ns else ns to nl
                // 16:9 화면에서 홈버튼 줄만 빠진 크기 (LDPlayer 등 에뮬레이터 대부분)
                near(long, short * 16 / 9) -> if (w > h) short * 16 / 9 to h else w to short * 16 / 9
                w > h && near(short, long * 9 / 16) -> w to long * 9 / 16
                else -> w to h
            }
            s = ScreenSpec(rw, rh)
            if (!s.sameDevice(now) && (rw > w || rh > h)) s = s.copy(right = rw - w, bottom = rh - h, bar = 1)
        }
        // 설정 화면(세로)에서 저장하면 게임(가로) 좌표에 세로 크기가 적히던 문제: 눕혀야만 모두 들어가면 눕힌다
        fun fits(a: Int, b: Int) = points.all { it.x in 0 until a && it.y in 0 until b }
        if (points.isNotEmpty() && s.w != s.h && !fits(s.w, s.h) && fits(s.h, s.w)) {
            s = ScreenSpec(s.h, s.w, 0, s.bottom, s.right, s.bar)
        }
        return s
    }

    /** 한 축의 좌표를 옮긴다. a0..a1: 게임이 보이던 구간, 그 바깥(홈버튼 줄)은 홈버튼 줄끼리 맞춘다. */
    private fun axis(v: Int, size: Int, a0: Int, a1: Int, toSize: Int, b0: Int, b1: Int): Int = when {
        v < a0 && b0 > 0 -> (v.toLong() * b0 / a0).toInt()
        v >= a1 && a1 < size && b1 < toSize -> b1 + ((v - a1).toLong() * (toSize - b1) / (size - a1)).toInt()
        v in a1 until size -> b1 - 1 // 옮길 화면에는 홈버튼 줄이 없음
        v in 0 until a0 -> b0
        else -> b0 + ((v - a0).toLong() * (b1 - b0) / (a1 - a0).coerceAtLeast(1)).toInt()
    }

    internal fun map(xy: List<Int>, from: ScreenSpec, to: ScreenSpec): List<Int> {
        if (from == to || (from.w == to.w && from.h == to.h && from.sameDevice(to))) return xy
        // 같은 기기를 돌린 것뿐이면 홈버튼 줄이 잠깐 보이든 말든 화면 전체 비율로만 옮긴다
        val a = if (from.sameDevice(to)) from.copy(left = 0, right = 0, bottom = 0) else from
        val b = if (from.sameDevice(to)) to.copy(left = 0, right = 0, bottom = 0) else to
        return xy.mapIndexed { i, v ->
            if (i % 2 == 0) axis(v, a.w, a.left, a.w - a.right, b.w, b.left, b.w - b.right)
            else axis(v, a.h, 0, a.h - a.bottom, b.h, 0, b.h - b.bottom)
        }
    }

    private fun coords(points: List<ClickPoint>) = points.flatMap { listOf(it.x, it.y) }

    private fun source(cfg: Config, now: ScreenSpec): PointSource {
        val xy = coords(cfg.points)
        cfg.source?.let { if (it.out == xy) return it }
        val spec = cfg.spec
            ?: if (cfg.screenW > 0 && cfg.screenH > 0) upgrade(cfg.screenW, cfg.screenH, cfg.screenReal, cfg.points, now) else now
        return PointSource(spec, xy, xy)
    }

    /** cfg 를 바꾸지 않고, 지금 화면에서 눌러야 할 좌표만 계산한다. */
    fun targets(cfg: Config, now: ScreenSpec): List<FloatArray> {
        val s = source(cfg, now)
        val out = map(s.xy, s.spec, now)
        return cfg.points.indices.map {
            floatArrayOf(
                out[it * 2].toFloat().coerceIn(1f, (now.w - 1f).coerceAtLeast(1f)),
                out[it * 2 + 1].toFloat().coerceIn(1f, (now.h - 1f).coerceAtLeast(1f)),
            )
        }
    }

    class Fit(val moved: Boolean, val clamped: Int, val info: String)

    /** cfg 의 포인트를 지금 화면에 맞춘다. 화면 밖에 남는 포인트는 안쪽 가장자리로 옮긴다. */
    fun fit(cfg: Config, now: ScreenSpec): Fit {
        if (!now.known) return Fit(false, 0, "")
        val before = coords(cfg.points)
        val s = source(cfg, now)
        val out = map(s.xy, s.spec, now)
        cfg.points.forEachIndexed { i, p -> p.x = out[i * 2]; p.y = out[i * 2 + 1] }
        val clamped = Store.clampPoints(cfg, now.w, now.h)
        val after = coords(cfg.points)
        cfg.stamp(now)
        cfg.source = if (s.spec == now && s.xy == after) null else PointSource(s.spec, s.xy, after)
        val info = if (s.xy == after) "" else "화면에 맞춤: ${s.spec.label()} → ${now.label()}"
        return Fit(before != after, clamped, info)
    }
}
