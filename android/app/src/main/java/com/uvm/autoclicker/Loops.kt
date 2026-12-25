package com.uvm.autoclicker

import org.json.JSONArray
import org.json.JSONObject

/** 반복 구간: 이 포인트부터 size개를 times번 되풀이한다. 구간 안에 다른 구간을 넣을 수 있다. */
data class Loop(val size: Int, val times: Int)

/** 화면에 보이는 번호로 나타낸 반복 구간 (from·to 는 0부터 세고 to 를 포함). */
data class LoopSpan(val from: Int, val to: Int, val times: Int) {
    fun contains(o: LoopSpan) = from <= o.from && o.to <= to
    fun apart(o: LoopSpan) = to < o.from || o.to < from
}

object Loops {
    const val MAX_TIMES = 100_000

    /** 모든 구간을 바깥 것부터 순서대로. 범위를 벗어나거나 엇갈린 구간은 바깥 구간에 맞게 잘라낸다. */
    fun spans(points: List<ClickPoint>): List<LoopSpan> {
        val out = mutableListOf<LoopSpan>()
        val open = ArrayDeque<LoopSpan>()
        points.forEachIndexed { i, p ->
            while (open.isNotEmpty() && open.last().to < i) open.removeLast()
            p.loops.sortedByDescending { it.size }.forEach { l ->
                val limit = open.lastOrNull()?.to ?: points.lastIndex
                val s = LoopSpan(i, (i.toLong() + l.size - 1).coerceIn(i.toLong(), limit.toLong()).toInt(), l.times)
                out.add(s)
                open.addLast(s)
            }
        }
        return out
    }

    fun set(points: List<ClickPoint>, spans: List<LoopSpan>) {
        points.forEachIndexed { i, p ->
            p.loops = spans.filter { it.from == i }.map { Loop(it.to - it.from + 1, it.times) }.sortedByDescending { it.size }
        }
    }

    /** 서로 엇갈리는 두 구간 (한쪽이 다른 쪽을 완전히 품지도, 떨어져 있지도 않음). 없으면 null. */
    fun crossing(spans: List<LoopSpan>): Pair<LoopSpan, LoopSpan>? {
        for (i in spans.indices) for (j in i + 1 until spans.size) {
            val a = spans[i]
            val b = spans[j]
            if (!a.apart(b) && !a.contains(b) && !b.contains(a)) return a to b
        }
        return null
    }

    fun toJson(loops: List<Loop>) = JSONArray().apply { loops.forEach { put(JSONObject().put("n", it.size).put("x", it.times)) } }

    fun fromJson(p: JSONObject): List<Loop> {
        val a = p.optJSONArray("loops")
        if (a == null) {
            // 이전 버전: 묶음 하나만 저장돼 있다
            val size = p.optInt("groupSize", 1).coerceAtLeast(1)
            val times = p.optInt("groupRepeat", 1).coerceIn(1, MAX_TIMES)
            return if (size > 1 || times > 1) listOf(Loop(size, times)) else emptyList()
        }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Loop(it.optInt("n", 1).coerceAtLeast(1), it.optInt("x", 1).coerceIn(1, MAX_TIMES)) }
    }

    /** 이전 버전에서는 묶음 안에 또 있는 묶음이 무시됐다. 옛 매크로가 갑자기 다르게 돌지 않게 그 부분을 지운다. */
    fun dropIgnoredLegacy(points: List<ClickPoint>) {
        var until = 0
        points.forEachIndexed { i, p ->
            if (i < until) p.loops = emptyList()
            else p.loops.firstOrNull()?.let { until = i + it.size }
        }
    }
}

/**
 * 한 바퀴의 실행 순서. 반복을 모두 펼친 목록을 만들지 않고 n번째가 어느 포인트인지 계산하므로
 * 1000번 × 1000번처럼 겹쳐도 메모리를 쓰지 않는다.
 */
class RunOrder(from: List<Int>, spans: List<LoopSpan>) {
    /** pi >= 0 이면 포인트 하나, 아니면 kids 를 times 번 */
    private class Node(val pi: Int, val times: Int, val kids: List<Node>) {
        val once: Long = if (pi >= 0) 1L else kids.fold(0L) { s, k -> capped(s + k.total) }
        val total: Long = if (once != 0L && times > CAP / once) CAP else once * times
    }

    private val top: List<Node>

    init {
        // 구간에 드는 포인트가 하나도 없으면(모두 예약·종결) 그 구간은 없는 것으로 본다
        fun build(lo: Int, hi: Int, inner: List<LoopSpan>): List<Node> {
            val out = mutableListOf<Node>()
            var i = lo
            var k = 0
            while (i < hi) {
                while (k < inner.size && inner[k].to < from[i]) k++
                val s = inner.getOrNull(k)
                if (s == null || from[i] < s.from) { out.add(Node(from[i], 1, emptyList())); i++; continue }
                var end = i
                while (end < hi && from[end] <= s.to) end++
                // 이 구간 안에 든 다음 구간들
                var next = k + 1
                while (next < inner.size && s.contains(inner[next])) next++
                out.add(Node(-1, s.times, build(i, end, inner.subList(k + 1, next))))
                i = end
                k = next
            }
            return out
        }
        top = build(0, from.size, spans)
    }

    val size: Int = top.fold(0L) { s, n -> capped(s + n.total) }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** 한 바퀴를 도는 동안 각 포인트 단계의 값(ms)을 반복 횟수만큼 모두 더한 값 */
    fun sum(ms: (Int) -> Double): Double {
        fun of(n: Node): Double = if (n.pi >= 0) ms(n.pi) else n.kids.sumOf { of(it) } * n.times
        return top.sumOf { of(it) }
    }

    /** n번째에 실행할 포인트 번호 */
    fun pointAt(n: Int): Int {
        var rest = n.toLong()
        var list = top
        while (true) {
            var found: Node? = null
            for (k in list) { if (rest < k.total) { found = k; break }; rest -= k.total }
            val f = found ?: error("순서 범위 밖: $n / $size")
            if (f.pi >= 0) return f.pi
            rest %= f.once
            list = f.kids
        }
    }

    /** n번째가 속한 가장 바깥 구간 번호 (1부터, 구간 밖이면 0) */
    fun groupAt(n: Int): Int {
        var rest = n.toLong()
        top.forEachIndexed { i, k -> if (rest < k.total) return if (k.pi >= 0) 0 else i + 1; rest -= k.total }
        return 0
    }

    companion object {
        private const val CAP = Long.MAX_VALUE / 4
        private fun capped(v: Long) = v.coerceAtMost(CAP)
        val EMPTY = RunOrder(emptyList(), emptyList())
    }
}
