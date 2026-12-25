package com.uvm.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Path
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * 따라 하기 녹화: 화면을 덮은 투명한 층이 손가락 동작을 받아 포인트로 적고,
 * 같은 동작을 바로 아래 앱에 대신 보내 게임이 평소처럼 반응하게 한다.
 */
@SuppressLint("ClickableViewAccessibility")
class Recorder(private val s: ClickService, private val onDone: (List<ClickPoint>?) -> Unit) {
    private val points = mutableListOf<ClickPoint>()
    private val slop = ViewConfiguration.get(s).scaledTouchSlop
    private val layer = View(s)
    private val layerParams = s.overlayParams(0, 0).apply {
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
    }
    private val count = Ui.text(s, "녹화 중 · 0개", 13f, Color.WHITE, true)
    private val bar = Ui.row(s)
    private val barParams = s.overlayParams(0, s.dp(28)).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
    private var lastUpAt = 0L
    private var closed = false
    private var replayId = 0

    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var tracking = false

    fun start() {
        layer.setBackgroundColor(0x14F04452)
        layer.setOnTouchListener { _, e -> onTouch(e); true }
        s.wm.addView(layer, layerParams)
        bar.apply {
            background = Ui.round(Ui.PANEL, s.dp(22).toFloat())
            setPadding(s.dp(14), s.dp(6), s.dp(8), s.dp(6))
            addView(View(s).apply { background = Ui.round(Ui.RED, s.dp(5).toFloat()) }, LinearLayout.LayoutParams(s.dp(10), s.dp(10)).apply { rightMargin = s.dp(8) })
            addView(count)
            addView(barButton("뒤로가기") { back() })
            addView(barButton("취소") { close(null) })
            addView(barButton("완료", true) { close(points) })
        }
        s.makeDraggable(count, bar, barParams.apply { gravity = Gravity.TOP or Gravity.START; x = s.dp(16) })
        s.wm.addView(bar, barParams)
    }

    private fun barButton(t: String, main: Boolean = false, onClick: () -> Unit) = Ui.text(s, t, 13f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        minHeight = s.dp(36)
        setPadding(s.dp(12), 0, s.dp(12), 0)
        val r = s.dp(18).toFloat()
        background = Ui.ripple(Ui.round(if (main) Ui.ACCENT else 0x26FFFFFF, r), r, 0x44FFFFFF)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = s.dp(6) }
        setOnClickListener { onClick() }
    }

    private fun onTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downAt = SystemClock.uptimeMillis(); downX = e.rawX; downY = e.rawY; tracking = true }
            MotionEvent.ACTION_CANCEL -> tracking = false
            MotionEvent.ACTION_UP -> if (tracking) {
                tracking = false
                add(e.rawX, e.rawY, SystemClock.uptimeMillis())
            }
        }
    }

    private fun add(upX: Float, upY: Float, upAt: Long) {
        val held = (upAt - downAt).coerceAtLeast(1)
        closeGap(downAt)
        val dx = upX - downX
        val dy = upY - downY
        val p = ClickPoint(downX.toInt(), downY.toInt(), LAST_DELAY_MS)
        val path = Path().apply { moveTo(downX.coerceAtLeast(1f), downY.coerceAtLeast(1f)) }
        val duration: Long
        if (abs(dx) <= slop && abs(dy) <= slop) {
            duration = held.coerceIn(20, 2000)
            p.tapDurationMs = duration
        } else {
            duration = held.coerceIn(50, 10_000)
            val vertical = abs(dy) > abs(dx)
            p.action = when {
                vertical && dy < 0 -> Action.SWIPE_UP
                vertical -> Action.SWIPE_DOWN
                dx < 0 -> Action.SWIPE_LEFT
                else -> Action.SWIPE_RIGHT
            }
            val dist = if (vertical) abs(dy) else abs(dx)
            p.swipeDp = (dist / s.resources.displayMetrics.density).toInt().coerceAtLeast(10)
            p.swipeMs = duration
            // 저장되는 동작(상하좌우)과 똑같이 보내야 녹화한 결과와 재생이 같아진다
            if (vertical) path.lineTo(downX.coerceAtLeast(1f), upY.coerceAtLeast(1f)) else path.lineTo(upX.coerceAtLeast(1f), downY.coerceAtLeast(1f))
        }
        points.add(p)
        lastUpAt = upAt
        updateCount()
        replay(path, duration)
    }

    /** 앞 동작의 '누른 뒤 대기'를 이번 동작 시작까지의 실제 간격으로 맞춘다. */
    private fun closeGap(nextAt: Long) {
        points.lastOrNull()?.let { it.delayMs = (nextAt - lastUpAt).coerceIn(1, 3_600_000) }
    }

    private fun back() {
        val now = SystemClock.uptimeMillis()
        closeGap(now)
        points.add(ClickPoint(s.dp(40), s.dp(200), LAST_DELAY_MS, action = Action.BACK))
        lastUpAt = now
        updateCount()
        s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private fun updateCount() { count.text = "녹화 중 · ${points.size}개" }

    /** 녹화 층을 잠깐 통과 상태로 만들고, 방금 동작을 아래 앱에 대신 보낸다. */
    private fun replay(path: Path, duration: Long) {
        val id = ++replayId
        setPassThrough(true)
        val restore = { if (!closed && id == replayId) setPassThrough(false) }
        s.postUi(50) {
            if (closed) return@postUi
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
            val sent = s.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) = restore()
                override fun onCancelled(d: GestureDescription?) = restore()
            }, null)
            if (!sent) restore()
        }
        s.postUi(duration + 1500) { restore() } // 시스템이 결과를 안 알려줘도 녹화가 멈추지 않게
    }

    private fun setPassThrough(on: Boolean) {
        val f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        layerParams.flags = if (on) layerParams.flags or f else layerParams.flags and f.inv()
        try { s.wm.updateViewLayout(layer, layerParams) } catch (_: Exception) {}
    }

    fun close(result: List<ClickPoint>?) {
        if (closed) return
        closed = true
        try { s.wm.removeView(layer) } catch (_: Exception) {}
        try { s.wm.removeView(bar) } catch (_: Exception) {}
        onDone(result)
    }

    private companion object { const val LAST_DELAY_MS = 500L }
}

/** 화면에서 타이머가 있는 자리를 네모로 지정한다. */
@SuppressLint("ClickableViewAccessibility")
class RegionPicker(
    private val s: ClickService,
    initial: android.graphics.Rect?,
    private val onTest: (android.graphics.Rect) -> Unit,
    private val onDone: (android.graphics.Rect?) -> Unit,
) {
    private var rect = initial
    private val stroke = android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = s.dp(2).toFloat(); color = Ui.ACCENT }
    private val shade = android.graphics.Paint().apply { color = 0x66000000 }
    private val loc = IntArray(2)
    private val layer = object : View(s) {
        override fun onDraw(c: android.graphics.Canvas) {
            getLocationOnScreen(loc)
            val r = rect
            if (r == null) { c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade); return }
            val l = (r.left - loc[0]).toFloat(); val t = (r.top - loc[1]).toFloat()
            val rr = (r.right - loc[0]).toFloat(); val b = (r.bottom - loc[1]).toFloat()
            c.drawRect(0f, 0f, width.toFloat(), t, shade)
            c.drawRect(0f, b, width.toFloat(), height.toFloat(), shade)
            c.drawRect(0f, t, l, b, shade)
            c.drawRect(rr, t, width.toFloat(), b, shade)
            c.drawRect(l, t, rr, b, stroke)
        }
    }
    private val layerParams = s.overlayParams(0, 0).apply {
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
    }
    private val bar = Ui.column(s)
    private val barParams = s.overlayParams(0, 0)
    val info: TextView = Ui.text(s, "타이머 숫자만 딱 맞게 손가락으로 네모를 그리세요", 13f, Color.WHITE)
    private var closed = false

    fun start() {
        var sx = 0f
        var sy = 0f
        layer.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (abs(e.rawX - sx) > 8 && abs(e.rawY - sy) > 8) {
                    rect = android.graphics.Rect(
                        minOf(sx, e.rawX).toInt().coerceAtLeast(0), minOf(sy, e.rawY).toInt().coerceAtLeast(0),
                        maxOf(sx, e.rawX).toInt(), maxOf(sy, e.rawY).toInt(),
                    )
                    layer.invalidate()
                    if (e.actionMasked == MotionEvent.ACTION_UP) placeBar()
                }
            }
            true
        }
        s.wm.addView(layer, layerParams)
        fun b(t: String, kind: Int, f: () -> Unit) = Ui.button(s, t, kind, f)
        bar.apply {
            background = Ui.round(Ui.PANEL, s.dp(18).toFloat())
            setPadding(s.dp(14), s.dp(12), s.dp(14), s.dp(12))
            addView(info)
            addView(Ui.row(s).apply {
                setPadding(0, s.dp(10), 0, 0)
                val lp = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = s.dp(6) } }
                addView(b("취소", 0) { close(null) }, lp())
                addView(b("읽기 시험", 0) { rect?.let(onTest) ?: run { info.text = "먼저 네모를 그려 주세요" } }, lp())
                addView(b("저장", 1) { rect?.let { close(it) } ?: run { info.text = "먼저 네모를 그려 주세요" } }, lp())
            })
        }
        barParams.width = minOf(s.resources.displayMetrics.widthPixels - s.dp(24), s.dp(420))
        s.wm.addView(bar, barParams)
        placeBar()
    }

    /** 네모를 가리지 않게 조작 상자를 위나 아래로 옮긴다. */
    private fun placeBar() {
        val dm = s.resources.displayMetrics
        val low = (rect?.centerY() ?: 0) < dm.heightPixels / 2
        barParams.x = (dm.widthPixels - barParams.width) / 2
        barParams.y = if (low) (dm.heightPixels - s.dp(150)).coerceAtLeast(0) else s.dp(28)
        try { s.wm.updateViewLayout(bar, barParams) } catch (_: Exception) {}
    }

    /** 캡처하는 동안 이 화면이 찍히지 않게 숨긴다. */
    fun setHidden(hidden: Boolean) {
        val v = if (hidden) View.INVISIBLE else View.VISIBLE
        layer.visibility = v
        bar.visibility = v
    }

    fun close(result: android.graphics.Rect?) {
        if (closed) return
        closed = true
        try { s.wm.removeView(layer) } catch (_: Exception) {}
        try { s.wm.removeView(bar) } catch (_: Exception) {}
        onDone(result)
    }
}
