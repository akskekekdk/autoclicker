package com.uvm.autoclicker

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** 앱 전체에서 같이 쓰는 색과 부품. */
object Ui {
    val INK = Color.parseColor("#131A2B")
    val SUB = Color.parseColor("#6B7488")
    val LINE = Color.parseColor("#E3E7F1")
    val FIELD = Color.parseColor("#F3F5FB")
    val ACCENT = Color.parseColor("#4F6BFF")
    val ACCENT_SOFT = Color.parseColor("#E8ECFF")
    val GREEN = Color.parseColor("#12A97C")
    val RED = Color.parseColor("#F04452")
    val RED_SOFT = Color.parseColor("#FDECEE")
    val PANEL = Color.parseColor("#F0161C2C")
    val PANEL_SUB = Color.parseColor("#9AA5BF")

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun round(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (strokeW > 0) setStroke(strokeW, stroke)
    }

    fun ripple(content: Drawable?, radius: Float, color: Int = 0x22000000): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(color), content, round(Color.WHITE, radius))

    /** 저장된 창 모양(둥근 모서리·강조색)을 적용한 컨텍스트 */
    fun dialogContext(c: Context) = ContextThemeWrapper(c, R.style.AppDialog)

    fun column(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    fun row(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun text(c: Context, s: CharSequence, size: Float = 14f, color: Int = INK, bold: Boolean = false) = TextView(c).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun hint(c: Context, s: CharSequence) = text(c, s, 12.5f, SUB).apply { setPadding(0, dp(c, 4), 0, dp(c, 4)); setLineSpacing(0f, 1.15f) }

    /** 입력 칸 위에 붙는 작은 제목 */
    fun label(c: Context, s: CharSequence) = text(c, s, 13f, SUB).apply { setPadding(0, dp(c, 12), 0, dp(c, 5)) }

    /** kind: 0 = 보통(연한 색), 1 = 강조(꽉 찬 색), 2 = 위험(빨강) */
    fun button(c: Context, s: CharSequence, kind: Int = 0, onClick: () -> Unit) = TextView(c).apply {
        text = s
        textSize = 14f
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(when (kind) { 1 -> Color.WHITE; 2 -> RED; else -> ACCENT })
        val r = dp(c, 12).toFloat()
        background = ripple(round(when (kind) { 1 -> ACCENT; 2 -> RED_SOFT; else -> ACCENT_SOFT }, r), r)
        minHeight = dp(c, 44)
        setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8))
        isClickable = true
        setOnClickListener { onClick() }
    }

    fun field(e: EditText): EditText = e.apply {
        textSize = 15f
        setTextColor(INK)
        background = round(FIELD, dp(context, 10).toFloat())
        minHeight = dp(context, 42)
        setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6))
    }

    fun numberField(c: Context, value: Any, signed: Boolean = false): EditText = field(EditText(c)).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL else 0
        imeOptions = EditorInfo.IME_ACTION_DONE
        setSingleLine()
        gravity = Gravity.CENTER
        setText(value.toString())
        setSelectAllOnFocus(true)
    }

    /** 왼쪽 설명 + 오른쪽 입력 칸 */
    fun fieldRow(c: Context, title: String, edit: View, width: Int = 96) = row(c).apply {
        setPadding(0, dp(c, 5), 0, dp(c, 5))
        addView(text(c, title).apply { setPadding(0, 0, dp(c, 8), 0) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(edit, LinearLayout.LayoutParams(dp(c, width), LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** 왼쪽 설명 + 오른쪽 [－ 숫자 ＋]. 키보드 없이 눌러서 바꿀 수 있고, 꾹 누르면 계속 바뀐다. */
    fun stepRow(c: Context, title: String, edit: EditText, step: Int = 1, min: Int = 0, max: Int = Int.MAX_VALUE) =
        fieldRow(c, title, stepper(c, edit, step, min, max), 156)

    fun stepper(c: Context, edit: EditText, step: Int = 1, min: Int = 0, max: Int = Int.MAX_VALUE): LinearLayout {
        fun bump(d: Int) {
            val v = edit.text.toString().toDoubleOrNull() ?: min.toDouble()
            edit.setText(num((v + d).coerceIn(min.toDouble(), max.toDouble())))
        }
        return row(c).apply {
            addView(stepButton(c, "－") { bump(-step) }, LinearLayout.LayoutParams(dp(c, 40), dp(c, 42)))
            addView(edit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(stepButton(c, "＋") { bump(step) }, LinearLayout.LayoutParams(dp(c, 40), dp(c, 42)))
        }
    }

    /** 소수점 아래가 없으면 정수로 보여준다. */
    fun num(v: Double): String = if (v % 1.0 == 0.0) v.toLong().toString() else (Math.round(v * 1000) / 1000.0).toString()

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun stepButton(c: Context, s: String, f: () -> Unit) = text(c, s, 17f, ACCENT, true).apply {
        gravity = Gravity.CENTER
        background = ripple(null, dp(c, 10).toFloat())
        contentDescription = if (s == "＋") "늘리기" else "줄이기"
        var held = false
        val again = object : Runnable {
            override fun run() { if (!isAttachedToWindow) return; held = true; f(); postDelayed(this, 70) }
        }
        setOnClickListener { if (!held) f() }
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { held = false; postDelayed(again, 450) }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> removeCallbacks(again)
            }
            false
        }
    }

    /** 자주 쓰는 값을 한 번에 넣는 작은 버튼 줄 */
    fun quickRow(c: Context, items: List<Pair<String, () -> Unit>>) = row(c).apply {
        items.forEachIndexed { i, (s, f) ->
            addView(text(c, s, 12.5f, ACCENT, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                minHeight = dp(c, 34)
                val r = dp(c, 10).toFloat()
                background = ripple(round(ACCENT_SOFT, r), r)
                setOnClickListener { f() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(c, 5) })
        }
    }

    /** 시간 입력: 단위(ms·초·분)를 눌러 바꿀 수 있어 3분을 180000 으로 적지 않아도 된다. */
    class MsField(c: Context, initial: Long) {
        private val units = listOf("ms" to 1L, "초" to 1000L, "분" to 60_000L)
        private var unit = 0
        val edit = numberField(c, "", signed = true)
        private val unitView = text(c, "", 13.5f, ACCENT, true).apply {
            gravity = Gravity.CENTER
            background = ripple(null, dp(c, 10).toFloat())
            contentDescription = "단위 바꾸기"
            setOnClickListener { val v = read(); unit = (unit + 1) % 3; show(v ?: 0) }
        }
        val view = row(c).apply {
            fun step(d: Int) {
                val k = units[unit].second
                val by = when (unit) { 0 -> 10L; 1 -> 500L; else -> k }
                show(((read() ?: 0) + d * by).coerceAtLeast(if (unit == 0) 1 else 0))
            }
            addView(stepButton(c, "－") { step(-1) }, LinearLayout.LayoutParams(dp(c, 36), dp(c, 42)))
            addView(edit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(unitView, LinearLayout.LayoutParams(dp(c, 36), dp(c, 42)))
            addView(stepButton(c, "＋") { step(1) }, LinearLayout.LayoutParams(dp(c, 36), dp(c, 42)))
        }
        init { set(initial) }

        /** 값에 어울리는 단위를 골라 보여준다. */
        fun set(ms: Long) {
            unit = if (ms >= 60_000 && ms % 60_000 == 0L) 2 else if (ms >= 1000 && ms % 100 == 0L) 1 else 0
            show(ms)
        }
        private fun show(ms: Long) { edit.setText(num(ms.toDouble() / units[unit].second)); unitView.text = units[unit].first }
        fun read(): Long? = edit.text.toString().toDoubleOrNull()?.let { Math.round(it * units[unit].second) }
    }

    /** 켜고 끄는 줄: 제목, 설명, 오른쪽 스위치 */
    fun switchRow(c: Context, title: String, desc: String?, checked: Boolean = false): Pair<LinearLayout, CompoundButton> {
        @Suppress("UseSwitchCompatOrMaterialCode")
        val sw = Switch(c).apply { isChecked = checked }
        val line = row(c).apply {
            setPadding(0, dp(c, 9), 0, dp(c, 9))
            addView(column(c).apply {
                addView(text(c, title))
                if (desc != null) addView(hint(c, desc).apply { setPadding(0, dp(c, 2), dp(c, 8), 0) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(sw)
            setOnClickListener { sw.toggle() }
        }
        return line to sw
    }

    /** 여러 개 중 하나를 고르는 알약 모양 버튼 줄. set 으로 고르고 get 으로 읽는다. */
    class Chips(c: Context, items: List<String>, selected: Int, val onChange: (Int) -> Unit = {}) {
        val view = row(c).apply { background = round(FIELD, dp(c, 12).toFloat()); setPadding(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3)) }
        var index = selected
            private set
        private val chips = items.mapIndexed { i, s ->
            text(c, s, 13.5f, SUB, true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(c, 38)
                setPadding(dp(c, 6), dp(c, 4), dp(c, 6), dp(c, 4))
                setOnClickListener { select(i) }
            }.also { view.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)) }
        }
        init { paint() }
        fun select(i: Int) { if (i == index) return; index = i; paint(); onChange(i) }
        private fun paint() = chips.forEachIndexed { i, t ->
            t.setTextColor(if (i == index) ACCENT else SUB)
            t.background = if (i == index) round(Color.WHITE, dp(t.context, 10).toFloat()) else null
            t.elevation = if (i == index) dp(t.context, 1).toFloat() else 0f
        }
    }

    fun check(c: Context, s: String, checked: Boolean) = CheckBox(c).apply { text = s; textSize = 14f; setTextColor(INK); isChecked = checked }

    fun space(c: Context, h: Int) = View(c).apply { layoutParams = LinearLayout.LayoutParams(1, dp(c, h)) }

    fun wide(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }

    /** 걸리는 시간을 말로: "1시간 2분 3초", 10초 미만은 "3.5초" */
    fun duration(ms: Double): String {
        if (ms < 9_950) return "%.1f초".format(java.util.Locale.US, ms / 1000).replace(".0초", "초").let { if (it == "0초") "0.1초 미만" else it }
        if (ms > 1e14) return "아주 오래"
        val s = Math.round(ms / 1000)
        return listOfNotNull(
            if (s >= 3600) "${s / 3600}시간" else null,
            if (s / 60 % 60 > 0) "${s / 60 % 60}분" else null,
            if (s % 60 > 0) "${s % 60}초" else null,
        ).joinToString(" ")
    }

    fun hms(sec: Long): String {
        val s = sec.coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
