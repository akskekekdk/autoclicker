package com.uvm.autoclicker

import android.content.Context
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

    /** 번호 서버(Cloudflare Worker) 주소. 비어 있으면 서버 기능은 꺼져 있다. (tools/cloudflare-worker/README.md) */
    const val SERVER_URL = "https://uvm-macros.dv1dcamonthlymeeting.workers.dev"

    val serverReady get() = SERVER_URL.isNotBlank()

    /** 마지막 번호 서버 요청의 HTTP 상태 (403 = 이 기기는 서버 사용 승인 안 됨). 네트워크 실패면 0. */
    @Volatile var lastStatus = 0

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

    /** 번호 서버 GET: 기기 ID를 헤더로 보내 승인된 기기만 받게 한다. */
    private fun serverGet(ctx: Context, url: String): String? {
        lastStatus = 0
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("X-Device-Id", License.deviceId(ctx))
            try {
                lastStatus = conn.responseCode
                if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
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

    /** 백그라운드 스레드에서 호출. 매크로 코드를 서버에 올리고 6자리 번호를 받는다. 실패하면 null. */
    fun upload(ctx: Context, code: String): String? {
        val r = uploadImpl(ctx, code)
        Store.appendRunLog(ctx, "🌐 매크로 번호 업로드 " + if (r != null) "성공" else "실패(응답 코드 $lastStatus)")
        return r
    }

    private fun uploadImpl(ctx: Context, code: String): String? {
        if (!serverReady) return null
        lastStatus = 0
        return try {
            val conn = URL(SERVER_URL.trimEnd('/') + "/").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            conn.setRequestProperty("X-Device-Id", License.deviceId(ctx))
            try {
                conn.outputStream.use { it.write(code.toByteArray(Charsets.UTF_8)) }
                lastStatus = conn.responseCode
                if (conn.responseCode != 200) null
                else conn.inputStream.bufferedReader().use { it.readText() }.trim().takeIf { isNumber(it) }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 백그라운드 스레드에서 호출. 6자리 번호로 받기: 번호 서버 → 저장소(macros/) 순서로 찾는다. */
    fun fetch(ctx: Context, number: String): String? {
        val r = fetchImpl(ctx, number)
        Store.appendRunLog(ctx, "🌐 매크로 번호 받기 " + if (r != null) "성공" else "실패(응답 코드 $lastStatus)")
        return r
    }

    private fun fetchImpl(ctx: Context, number: String): String? {
        if (!isNumber(number)) return null
        val n = number.trim()
        if (serverReady) {
            serverGet(ctx, SERVER_URL.trimEnd('/') + "/" + n)?.trim()?.ifEmpty { null }?.let { return it }
        }
        val entry = list()?.firstOrNull { it.file.startsWith("${n}_") || it.file == "$n.txt" }
        return fetchFile(entry?.file ?: "$n.txt")
    }
}
