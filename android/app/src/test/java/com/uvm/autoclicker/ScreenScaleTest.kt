package com.uvm.autoclicker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 다른 화면 크기로 옮겨도 포인트가 같은 '상대 위치'에 놓이는지 확인한다. */
class ScreenScaleTest {
    private fun cfg(w: Int, h: Int, vararg pts: Pair<Int, Int>) = Config().apply {
        screenW = w; screenH = h
        points.clear()
        pts.forEach { points.add(ClickPoint(it.first, it.second)) }
    }

    private fun frac(v: Int, size: Int) = v.toDouble() / size

    @Test fun sameRelativePositionOnDifferentAspect() {
        // 1080x2400 에서 (432,1680) = 가로 40%, 세로 70%
        val c = cfg(1080, 2400, 432 to 1680, 0 to 0, 1079 to 2399, 540 to 1200)
        val before = c.points.map { frac(it.x, 1080) to frac(it.y, 2400) }
        Store.scalePoints(c, 1440, 3200)      // 같은 비율, 큰 화면
        c.points.forEachIndexed { i, p ->
            assertEquals(before[i].first, frac(p.x, 1440), 0.002)
            assertEquals(before[i].second, frac(p.y, 3200), 0.002)
        }
    }

    @Test fun differentAspectRatioKeepsFractions() {
        val c = cfg(1080, 1920, 270 to 480, 810 to 1440)   // 25%/25%, 75%/75%
        Store.scalePoints(c, 1600, 2560)       // 비율이 다른 화면
        assertEquals(0.25, frac(c.points[0].x, 1600), 0.002)
        assertEquals(0.25, frac(c.points[0].y, 2560), 0.002)
        assertEquals(0.75, frac(c.points[1].x, 1600), 0.002)
        assertEquals(0.75, frac(c.points[1].y, 2560), 0.002)
    }

    @Test fun rotationPortraitToLandscape() {
        val c = cfg(1080, 2400, 216 to 1200)   // 가로 20%, 세로 50%
        Store.scalePoints(c, 2400, 1080)
        assertEquals(0.20, frac(c.points[0].x, 2400), 0.002)
        assertEquals(0.50, frac(c.points[0].y, 1080), 0.002)
    }

    @Test fun roundTripAtoBtoA() {
        val c = cfg(1080, 2400, 100 to 200, 900 to 2300, 540 to 1200)
        val orig = c.points.map { it.x to it.y }
        Store.scalePoints(c, 1440, 3120)
        c.screenW = 1440; c.screenH = 3120
        Store.scalePoints(c, 1080, 2400)
        c.points.forEachIndexed { i, p ->
            assertTrue(Math.abs(p.x - orig[i].first) <= 1)
            assertTrue(Math.abs(p.y - orig[i].second) <= 1)
        }
    }

    @Test fun sameSizeIsUntouchedAndUnknownSizeIsUntouched() {
        val a = cfg(1080, 2400, 300 to 400)
        Store.scalePoints(a, 1080, 2400)
        assertEquals(300 to 400, a.points[0].x to a.points[0].y)
        val b = cfg(0, 0, 300 to 400)          // 해상도 기록 없는 예전 매크로
        Store.scalePoints(b, 1440, 3200)
        assertEquals(300 to 400, b.points[0].x to b.points[0].y)
    }

    @Test fun offscreenPointsAreSpreadNearTheirEdgeNotStacked() {
        val c = cfg(0, 0, 100 to 100, 1200 to 500, 1500 to 500, 1900 to 500, 500 to -200, 500 to -50)
        val moved = Store.clampPoints(c, 1080, 2400)
        assertEquals(5, moved)
        assertEquals(100 to 100, c.points[0].x to c.points[0].y)        // 화면 안 점은 그대로
        val xs = c.points.subList(1, 4).map { it.x }
        assertTrue(xs.all { it in 972..1079 })                          // 오른쪽 띠 안
        assertTrue(xs[0] < xs[1] && xs[1] < xs[2])                      // 순서 유지, 한 점에 안 몰림
        val ys = c.points.subList(4, 6).map { it.y }
        assertTrue(ys.all { it in 0..240 })                             // 위쪽 띠 안
        assertTrue(ys[0] != ys[1])                                      // 멀리 나간 쪽이 더 가장자리
        assertTrue(c.points.all { it.x in 0..1079 && it.y in 0..2399 })
    }
}
