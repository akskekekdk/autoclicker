package com.uvm.autoclicker

import java.net.HttpURLConnection
import java.net.URL

/**
 * 6자리 번호로 매크로를 받아온다.
 * 저장소의 macros/<번호>.txt 파일에 '내보내기'로 만든 코드가 들어 있고, 앱은 번호로 그 파일을 읽는다.
 * (파일 올리기는 저장소 관리자가 한다 — tools/add_macro.sh)
 */
object MacroShare {
    private const val BASE =
        "https://raw.githubusercontent.com/akskekekdk/autoclicker/refs/heads/claude/periodic-screen-click-app-rfuhse/macros/"

    private val NUMBER = Regex("\\d{6}")

    /** 입력이 6자리 번호인지 */
    fun isNumber(text: String): Boolean = NUMBER.matches(text.trim())

    /** 백그라운드 스레드에서 호출. 번호의 코드 문자열, 없거나 네트워크 실패면 null. */
    fun fetch(number: String): String? {
        if (!isNumber(number)) return null
        return try {
            // 매번 다른 URL로 요청해 GitHub CDN 캐시를 우회한다
            val conn = URL("$BASE${number.trim()}.txt?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            try {
                if (conn.responseCode != 200) null
                else conn.inputStream.bufferedReader().use { it.readText() }.trim().ifEmpty { null }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }
}
