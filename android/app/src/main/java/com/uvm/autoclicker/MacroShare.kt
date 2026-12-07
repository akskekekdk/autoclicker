package com.uvm.autoclicker

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * 저장소의 macros/ 폴더에 올라온 매크로를 받아온다.
 * 파일 이름은 "<6자리번호>.txt" 또는 "<6자리번호>_<이름>.txt", 내용은 '내보내기'로 만든 코드.
 * 앱은 목록에서 골라 받거나, 6자리 번호로 바로 받을 수 있다. (올리기는 tools/add_macro.sh)
 */
object MacroShare {
    private const val REPO = "akskekekdk/autoclicker"
    private const val BRANCH = "claude/periodic-screen-click-app-rfuhse"
    private const val RAW = "https://raw.githubusercontent.com/$REPO/refs/heads/$BRANCH/macros/"
    private const val LIST = "https://api.github.com/repos/$REPO/contents/macros?ref=$BRANCH"

    private val NUMBER = Regex("\\d{6}")

    /** file = 저장소 파일명, label = 목록에 보여줄 이름 */
    data class Entry(val file: String, val label: String)

    /** 입력이 6자리 번호인지 */
    fun isNumber(text: String): Boolean = NUMBER.matches(text.trim())

    private fun get(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    /** 백그라운드 스레드에서 호출. 올라온 매크로 목록(번호 순), 실패하면 null. */
    fun list(): List<Entry>? {
        val body = get("$LIST&t=${System.currentTimeMillis()}") ?: return null
        return try {
            val arr = JSONArray(body)
            val out = mutableListOf<Entry>()
            for (i in 0 until arr.length()) {
                val name = arr.getJSONObject(i).optString("name")
                if (!name.endsWith(".txt")) continue
                val stem = name.removeSuffix(".txt")
                val num = stem.substringBefore('_')
                val title = if ('_' in stem) stem.substringAfter('_') else ""
                out.add(Entry(name, if (title.isEmpty()) num else "$title ($num)"))
            }
            out.sortedBy { it.file }
        } catch (_: Exception) {
            null
        }
    }

    /** 백그라운드 스레드에서 호출. 파일의 코드 문자열, 없거나 실패면 null. */
    fun fetchFile(file: String): String? =
        get("$RAW$file?t=${System.currentTimeMillis()}")?.trim()?.ifEmpty { null }

    /** 백그라운드 스레드에서 호출. 6자리 번호로 받기 (이름이 붙은 파일도 찾는다). */
    fun fetch(number: String): String? {
        if (!isNumber(number)) return null
        val n = number.trim()
        val entry = list()?.firstOrNull { it.file.startsWith("${n}_") || it.file == "$n.txt" }
        return fetchFile(entry?.file ?: "$n.txt")
    }
}
