package com.uvm.autoclicker

import android.content.Context
import android.provider.Settings
import java.net.HttpURLConnection
import java.net.URL

/**
 * 공유 대상(승인된 기기)만 앱을 쓰게 하는 간단한 승인제.
 * 앱이 GitHub의 허용목록(allowlist.json)을 받아 이 기기의 ID가 들어 있는지 확인한다.
 * - 승인된 기기만 ▶ 시작이 동작한다.
 * - 한 번 승인되면 캐시되어 네트워크가 없어도 쓸 수 있고, 목록에서 빼면 다음 온라인 확인 때 차단된다.
 * 주의: 클라이언트 검사는 디컴파일로 우회될 수 있어 "완벽 차단"은 아니다(지인 공유용으로 충분).
 */
object License {
    /** 승인된 기기 ID 목록(JSON 문자열 배열). 저장소에 commit 해서 관리한다. */
    private const val ALLOWLIST_URL =
        "https://raw.githubusercontent.com/akskekekdk/autoclicker/refs/heads/claude/periodic-screen-click-app-rfuhse/allowlist.json"
    private const val PREFS = "license"
    private const val KEY_APPROVED = "approved"
    private const val KEY_CHECKED = "checked"

    /** 이 기기의 고유 ID (관리자에게 보내 승인받는 값). */
    fun deviceId(ctx: Context): String =
        (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: "").ifBlank { "unknown" }

    /** 지금까지 확인된 승인 여부(캐시). 네트워크 없이도 바로 쓴다. */
    fun isApproved(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_APPROVED, false)

    /** 서버 확인에 한 번이라도 성공한 적이 있는지 (첫 사용 안내용). */
    fun everChecked(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_CHECKED, false)

    /**
     * 백그라운드 스레드에서 호출. 허용목록을 받아 승인 여부를 갱신한다.
     * 성공 시 true/false, 네트워크 실패 시 null(이때 기존 캐시는 그대로 둔다).
     */
    fun refresh(ctx: Context): Boolean? {
        return try {
            // 매번 다른 URL로 요청해 GitHub CDN 캐시(최대 5분)를 우회한다
            val conn = URL("$ALLOWLIST_URL?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Cache-Control", "no-cache")
            conn.setRequestProperty("Pragma", "no-cache")
            if (conn.responseCode != 200) {
                val code = conn.responseCode
                conn.disconnect()
                Store.appendRunLog(ctx, "🌐 승인 확인 실패: 서버 응답 코드 $code")
                return null
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val id = deviceId(ctx)
            val approved = id != "unknown" && id.isNotBlank() && text.contains("\"$id\"")
            prefs(ctx).edit().putBoolean(KEY_APPROVED, approved).putBoolean(KEY_CHECKED, true).apply()
            Store.appendRunLog(ctx, "🌐 승인 확인 성공: ${if (approved) "승인됨" else "미승인"}")
            approved
        } catch (e: Exception) {
            Store.appendRunLog(ctx, "🌐 승인 확인 실패(인터넷 연결?): ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
