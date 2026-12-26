package com.uvm.autoclicker

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** 화면에서 읽은 남은 시간. hasSeconds=false 면 분 단위까지만 표시된 타이머다. */
data class TimerReading(val seconds: Int, val hasSeconds: Boolean)

/** 글자 인식 결과 문자열에서 남은 시간을 찾아낸다 (순수 계산). */
object TimerText {
    private const val SEP = "\\s*[:;.,·]\\s*"
    private val FOUR = Regex("(?<!\\d)(\\d{1,3})$SEP(\\d{1,2})$SEP(\\d{2})$SEP(\\d{2})(?!\\d)")
    private val THREE = Regex("(?<!\\d)(\\d{1,3})$SEP(\\d{2})$SEP(\\d{2})(?!\\d)")
    private val TWO = Regex("(?<!\\d)(\\d{1,3})$SEP(\\d{2})(?!\\d)")
    private val SPACED = Regex("(?<!\\d)(\\d{2})\\s+(\\d{2})\\s+(\\d{2})(?!\\d)")
    private val DAYS = Regex("(\\d{1,3})\\s*(?:일|days?|d)(?![a-z])", RegexOption.IGNORE_CASE)
    private val HOURS = Regex("(\\d{1,3})\\s*(?:시간|시|hours?|hrs?|h)(?![a-z])", RegexOption.IGNORE_CASE)
    private val MINS = Regex("(\\d{1,3})\\s*(?:분|minutes?|mins?|m)(?![a-z])", RegexOption.IGNORE_CASE)
    private val SECS = Regex("(\\d{1,3})\\s*(?:초|seconds?|secs?|s)(?![a-z])", RegexOption.IGNORE_CASE)

    /** 콜론이 없거나 인식되지 않은 숫자만 있는 경우: "46 15", "4615", "012345", "45"(초) */
    private val BARE = Regex("(\\d{1,2}?)\\s*(\\d{2})?\\s*(\\d{2})")

    /** twoIsHourMinute: "12:30"처럼 두 칸이면 시:분으로 볼지 (기본은 분:초) */
    fun parse(raw: String, twoIsHourMinute: Boolean = false): TimerReading? {
        val text = raw.replace('：', ':').replace('\n', ' ').trim()
        val fixed = fixDigits(text)
        return find(text, twoIsHourMinute) ?: find(fixed, twoIsHourMinute) ?: bare(fixed, twoIsHourMinute) ?: amongWords(fixed, twoIsHourMinute)
    }

    /**
     * 콜론이 안 보이는 숫자 옆에 다른 글자가 같이 잡힌 경우: "남은시간 2 08". 숫자가 한군데에만 모여 있고 세 자리 이상일 때만 본다.
     * 0 은 받지 않는다 (타이머가 아닌 '0'을 끝난 것으로 볼 수 있다). 줄어들지 않는 숫자는 TimerTracker 가 거른다.
     */
    private fun amongWords(t: String, twoIsHourMinute: Boolean): TimerReading? {
        val words = t.split(' ').filter { it.isNotEmpty() }
        fun num(w: String) = w.all { it in '0'..'9' }
        val from = words.indexOfFirst(::num)
        if (from < 0) return null
        val run = words.drop(from).takeWhile(::num)
        if (words.count(::num) != run.size || run.sumOf { it.length } < 3) return null
        return bare(run.joinToString(" "), twoIsHourMinute)?.takeIf { it.seconds > 0 }
    }

    private fun bare(t: String, twoIsHourMinute: Boolean): TimerReading? {
        if (t.length in 1..2 && t.all { it.isDigit() }) return TimerReading(t.toInt(), true)
        val (a, b, c) = BARE.matchEntire(t)?.destructured ?: return null
        return when {
            b.isNotEmpty() -> make(0, a.toInt(), b.toInt(), c.toInt(), true)
            twoIsHourMinute -> make(0, a.toInt(), c.toInt(), 0, false)
            c.toInt() < 60 -> TimerReading(a.toInt() * 60 + c.toInt(), true)
            else -> null
        }
    }

    /** 숫자와 붙어 있는 글자를 닮은 숫자로 바꾼다 (O→0, l→1 …). 숫자가 섞이지 않은 낱말은 건드리지 않는다. */
    internal fun fixDigits(text: String): String = text.split(' ').joinToString(" ") { word ->
        if (word.none { it.isDigit() || it == ':' }) word
        else word.map {
            when (it) {
                'O', 'o', 'Q', 'D' -> '0'
                'I', 'l', '|', 'i', '!' -> '1'
                'Z', 'z' -> '2'
                'S', 's' -> '5'
                'B' -> '8'
                else -> it
            }
        }.joinToString("")
    }

    private fun find(t: String, twoIsHourMinute: Boolean): TimerReading? {
        FOUR.find(t)?.let { m ->
            val (d, h, mi, s) = m.destructured
            return make(d.toInt(), h.toInt(), mi.toInt(), s.toInt(), true)
        }
        val days = DAYS.find(t)?.groupValues?.get(1)?.toInt() ?: 0
        (THREE.find(t) ?: SPACED.find(t))?.let { m ->
            val (h, mi, s) = m.destructured
            return make(days, h.toInt(), mi.toInt(), s.toInt(), true)
        }
        TWO.find(t)?.let { m ->
            val (a, b) = m.destructured
            return if (twoIsHourMinute) make(days, a.toInt(), b.toInt(), 0, false)
            else if (b.toInt() < 60) TimerReading(days * 86400 + a.toInt() * 60 + b.toInt(), true) else null
        }
        val h = HOURS.find(t)?.groupValues?.get(1)?.toInt()
        val mi = MINS.find(t)?.groupValues?.get(1)?.toInt()
        val s = SECS.find(t)?.groupValues?.get(1)?.toInt()
        if (h == null && mi == null && s == null) return null
        return TimerReading(days * 86400 + (h ?: 0) * 3600 + (mi ?: 0) * 60 + (s ?: 0), s != null)
    }

    private fun make(d: Int, h: Int, m: Int, s: Int, sec: Boolean): TimerReading? =
        if (m >= 60 || s >= 60) null else TimerReading(d * 86400 + h * 3600 + m * 60 + s, sec)
}

/**
 * 여러 번 읽은 값이 '실제로 줄어드는 타이머'일 때만 믿는다 (순수 계산).
 * 글자를 잘못 읽었거나 멈춰 있는 숫자면 예상 종료 시각이 서로 어긋나므로 버린다.
 */
class TimerTracker {
    private data class Sample(val at: Long, val r: TimerReading)
    private val samples = ArrayDeque<Sample>()

    /** 읽은 값을 더한다. 최근 3번이 서로 맞으면 타이머가 0이 되는 시각(at 과 같은 시계), 아니면 null. */
    fun add(at: Long, r: TimerReading): Long? {
        samples.addLast(Sample(at, r))
        while (samples.size > 3) samples.removeFirst()
        if (samples.size < 3 || samples.last().at - samples.first().at < MIN_SPAN_MS) return null
        if (samples.all { it.r.seconds == 0 }) return at
        if (samples.any { it.r.hasSeconds != r.hasSeconds }) return null
        val ends = samples.map { it.at + it.r.seconds * 1000L }
        val spread = ends.max() - ends.min()
        if (spread > if (r.hasSeconds) 1300L else 61_000L) return null
        // 화면 숫자는 내림한 값이라 실제 종료는 계산값보다 늦거나 같다. 가장 늦은 값이 가장 정확하다.
        return ends.max()
    }

    companion object { const val MIN_SPAN_MS = 2300L }
}

/** 화면 캡처와 글자 인식. 모든 함수는 메인 스레드에서 부르고 결과도 메인 스레드로 돌려준다. */
object ScreenReader {
    private val main = Handler(Looper.getMainLooper())
    private val onMain = java.util.concurrent.Executor { main.post(it) }
    @Volatile var projection: MediaProjection? = null
        private set

    /** 안드로이드 11+ 는 접근성 기능으로 바로 캡처한다. 그 아래는 '화면 캡처 허용'을 받아야 한다. */
    val ready get() = Build.VERSION.SDK_INT >= 30 || projection != null

    fun setProjection(p: MediaProjection?) {
        projection = p
        p?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { if (projection === p) projection = null }
        }, main)
    }

    fun release() {
        val p = projection
        projection = null
        try { p?.stop() } catch (_: Throwable) {}
    }

    /** 화면의 area 부분을 캡처한다. 실패하면 null. */
    fun capture(service: AccessibilityService, area: Rect, done: (Bitmap?) -> Unit) {
        var called = false
        val finish = { b: Bitmap? -> main.post { if (!called) { called = true; done(b) } else b?.recycle() }; Unit }
        try {
            if (Build.VERSION.SDK_INT >= 30) captureByService(service, area, finish) else captureByProjection(service, area, finish)
        } catch (e: Throwable) {
            Store.appendRunLog(service, "📷 화면 캡처 실패: ${e.javaClass.simpleName}: ${e.message}")
            finish(null)
        }
    }

    @androidx.annotation.RequiresApi(30)
    private fun captureByService(service: AccessibilityService, area: Rect, done: (Bitmap?) -> Unit) {
        service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val out = try {
                    val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    val full = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle()
                    full?.let { crop(it, area) }
                } catch (_: Throwable) {
                    null
                } finally {
                    result.hardwareBuffer.close()
                }
                done(out)
            }
            override fun onFailure(errorCode: Int) = done(null)
        })
    }

    private fun captureByProjection(ctx: Context, area: Rect, done: (Bitmap?) -> Unit) {
        val mp = projection ?: return done(null)
        val (w, h) = Store.curScreen(ctx)
        val thread = HandlerThread("uvm-capture").apply { start() }
        val bg = Handler(thread.looper)
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        var display: VirtualDisplay? = null
        var closed = false
        // 아래 close 는 캡처 스레드에서만 부른다
        fun close(b: Bitmap?) {
            if (closed) { b?.recycle(); return }
            closed = true
            try { display?.release() } catch (_: Throwable) {}
            try { reader.close() } catch (_: Throwable) {}
            thread.quitSafely()
            done(b)
        }
        reader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (_: Throwable) { null }
            if (img != null && !closed) {
                val b = try { toBitmap(img, area) } catch (_: Throwable) { null } finally { img.close() }
                // 첫 장이 빈(완전히 투명한) 화면으로 오는 기기가 있어 그때는 다음 장을 기다린다
                if (b != null) { if (isBlank(b)) b.recycle() else close(b) }
            }
        }, bg)
        display = mp.createVirtualDisplay(
            "uvm-timer", w, h, ctx.resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, bg,
        )
        bg.postDelayed({ close(null) }, 2500)
    }

    private fun isBlank(b: Bitmap): Boolean {
        for (y in 0 until b.height step (b.height / 6).coerceAtLeast(1))
            for (x in 0 until b.width step (b.width / 12).coerceAtLeast(1))
                if (b.getPixel(x, y) ushr 24 != 0) return false
        return true
    }

    private fun toBitmap(img: Image, area: Rect): Bitmap? {
        val plane = img.planes[0]
        val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(plane.buffer)
        return crop(full, Rect(area).apply { if (!intersect(0, 0, img.width, img.height)) setEmpty() })
    }

    private fun crop(full: Bitmap, area: Rect): Bitmap? {
        val r = Rect(area)
        if (!r.intersect(0, 0, full.width, full.height) || r.width() < 4 || r.height() < 4) { full.recycle(); return null }
        val out = Bitmap.createBitmap(full, r.left, r.top, r.width(), r.height())
        if (out !== full) full.recycle()
        return out
    }

    // ------------------------------------------------------------- 글자 인식 (기기 안에서만 처리)
    private var latin: TextRecognizer? = null
    private var korean: TextRecognizer? = null

    /** 읽은 글자와 남은 시간. 여러 방법으로 시도해 시간이 처음 나온 결과를 쓴다. */
    fun read(src: Bitmap, twoIsHourMinute: Boolean, done: (text: String, reading: TimerReading?) -> Unit) {
        val seen = LinkedHashSet<String>()
        fun step(i: Int) {
            if (i >= 4) { done(seen.joinToString(" / "), null); return }
            val rec: TextRecognizer
            val bmp: Bitmap
            try {
                rec = if (i < 3) latin ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also { latin = it }
                else korean ?: TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()).also { korean = it }
                bmp = prepare(src, contrast = i == 1 || i == 2, invert = i == 2)
                rec.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener(onMain) { r ->
                        bmp.recycle()
                        val t = r.text.replace('\n', ' ').trim()
                        if (t.isNotEmpty()) seen.add(t)
                        val p = TimerText.parse(t, twoIsHourMinute)
                        if (p != null) done(t, p) else step(i + 1)
                    }
                    .addOnFailureListener(onMain) { e -> bmp.recycle(); seen.add("오류:${e.message}"); step(i + 1) }
            } catch (e: Throwable) {
                done("인식 기능 오류: ${e.javaClass.simpleName} ${e.message}", null)
            }
        }
        step(0)
    }

    fun closeRecognizers() {
        try { latin?.close() } catch (_: Throwable) {}
        try { korean?.close() } catch (_: Throwable) {}
        latin = null; korean = null
    }

    /** 작은 글씨도 잘 읽히게 키우고 둘레에 여백을 둔다. */
    private fun prepare(src: Bitmap, contrast: Boolean, invert: Boolean): Bitmap {
        val scale = (110f / src.height).coerceIn(1f, 5f).coerceAtMost(2400f / src.width).coerceAtLeast(0.2f)
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        val pad = 32
        val out = Bitmap.createBitmap(w + pad * 2, h + pad * 2, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (contrast) {
            val k = if (invert) -2.2f else 2.2f
            val o = if (invert) 408f else -153f
            val l = floatArrayOf(0.33f * k, 0.5f * k, 0.17f * k)
            paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                l[0], l[1], l[2], 0f, o, l[0], l[1], l[2], 0f, o, l[0], l[1], l[2], 0f, o, 0f, 0f, 0f, 1f, 0f,
            )))
        }
        val c = Canvas(out)
        // 여백은 가장자리 색으로 채워 글자로 오해할 경계선이 생기지 않게 한다
        c.drawBitmap(src, Rect(0, 0, 1, 1), Rect(0, 0, out.width, out.height), paint)
        c.drawBitmap(src, null, Rect(pad, pad, pad + w, pad + h), paint)
        return out
    }

    fun now() = SystemClock.uptimeMillis()
}
