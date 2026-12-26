package com.uvm.autoclicker

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

/** 앱 화면: 홈(권한·패널·업데이트) · 실행 설정 · 매크로 공유 · 기록. UI는 코드로 구성. */
class SettingsActivity : Activity() {

    companion object {
        /** 지금 화면에 떠 있는 설정창. 패널 ⚙ 버튼으로 토글해 닫기 위해 참조한다. (포그라운드일 때만 non-null) */
        @Volatile
        var instance: SettingsActivity? = null
    }

    /** 지금 카드를 붙이고 있는 탭 */
    private lateinit var page: LinearLayout
    private val pages = mutableListOf<View>()
    private val tabViews = mutableListOf<TextView>()
    private lateinit var saveBar: View

    private lateinit var statusText: TextView
    private lateinit var statusHint: TextView
    private lateinit var accessBtn: TextView
    private lateinit var panelBtn: TextView
    private lateinit var repeatEdit: EditText
    private lateinit var loopDelayEdit: EditText
    private lateinit var keepAliveEdit: EditText
    private lateinit var startHoursEdit: EditText
    private lateinit var startMinutesEdit: EditText
    private lateinit var startSecondsEdit: EditText
    private lateinit var limitHoursEdit: EditText
    private lateinit var limitMinutesEdit: EditText
    private lateinit var pointsBox: LinearLayout

    private lateinit var updateText: TextView
    private lateinit var updateBtn: TextView
    private var latest: Updater.Release? = null
    private var updating = false

    private var config = Config()
    private lateinit var defaultDelayEdit: EditText
    private lateinit var tapDurationEdit: EditText
    private lateinit var stopModeGroup: RadioGroup
    private lateinit var highlightCheck: CompoundButton
    private lateinit var maxSpeedCheck: CompoundButton
    private lateinit var swipeDebugCheck: CompoundButton
    private lateinit var showMemoryCheck: CompoundButton
    private lateinit var tapJitterCheck: CompoundButton
    private lateinit var splitTapsCheck: CompoundButton
    private lateinit var dimCheck: CompoundButton
    private lateinit var resumeCheck: CompoundButton
    private val delayEdits = mutableListOf<EditText>()
    private val tapsEdits = mutableListOf<EditText>()

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 알림 권한은 처음 들어왔을 때 한 번만 요청 (onResume에 두면 팝업이 반복돼 화면이 깜빡였음)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val body = FrameLayout(this)
        val names = listOf("홈" to R.drawable.ic_home, "실행" to R.drawable.ic_tune, "공유" to R.drawable.ic_folder, "기록" to R.drawable.ic_list)
        val builders = listOf(::buildHome, ::buildRun, ::buildShare, ::buildLog)
        builders.forEach { build ->
            page = Ui.column(this).apply {
                setPadding(dp(16), dp(4), dp(16), dp(20))
                isFocusableInTouchMode = true // 화면을 열자마자 입력칸이 잡혀 키보드가 뜨지 않게
            }
            build()
            val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
            pages.add(scroll)
            body.addView(scroll)
        }
        saveBar = Ui.button(this, "설정 저장", 1) {
            if (save()) Toast.makeText(this, "저장했습니다", Toast.LENGTH_SHORT).show()
        }
        val tabs = Ui.row(this).apply {
            setBackgroundColor(android.graphics.Color.WHITE)
            elevation = dp(8).toFloat()
            names.forEachIndexed { i, (name, icon) ->
                addView(Ui.text(this@SettingsActivity, name, 11.5f, Ui.SUB, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(8), 0, dp(8))
                    val d = getDrawable(icon)!!.mutate()
                    d.setBounds(0, 0, dp(22), dp(22))
                    setCompoundDrawables(null, d, null, null)
                    compoundDrawablePadding = dp(2)
                    background = Ui.ripple(null, 0f)
                    setOnClickListener { showTab(i) }
                    tabViews.add(this)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        setContentView(Ui.column(this).apply {
            fitsSystemWindows = true
            addView(Ui.row(this@SettingsActivity).apply {
                setPadding(dp(18), dp(14), dp(18), dp(12))
                addView(ImageView(this@SettingsActivity).apply { setImageResource(R.mipmap.ic_launcher) }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(10) })
                addView(Ui.text(this@SettingsActivity, getString(R.string.app_name), 21f, Ui.INK, true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(Ui.text(this@SettingsActivity, "v" + Updater.currentVersionCode(this@SettingsActivity), 13f, Ui.SUB, true))
            })
            addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(saveBar, Ui.wide().apply { setMargins(dp(16), dp(8), dp(16), dp(10)) })
            addView(tabs, Ui.wide())
        })
        showTab(savedInstanceState?.getInt("tab") ?: 0)
        checkUpdate()
    }

    private var tab = 0

    private fun showTab(i: Int) {
        tab = i
        currentFocus?.let { v ->
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
        }
        pages.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        tabViews.forEachIndexed { k, v ->
            val color = if (k == i) Ui.ACCENT else Ui.SUB
            v.setTextColor(color)
            v.compoundDrawables[1]?.setTint(color)
        }
        saveBar.visibility = if (i == 1) View.VISIBLE else View.GONE
        if (i == 3) fillLog()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    private fun copy(label: String, s: String, msg: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, s))
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun buildHome() {
        card(null).apply {
            statusText = Ui.text(this@SettingsActivity, "", 17f, Ui.INK, true)
            addView(statusText)
            statusHint = hint("")
            addView(statusHint)
            accessBtn = button("접근성 설정 열기", 1) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            addView(accessBtn, Ui.wide(dp(10)))
            panelBtn = button("플로팅 패널 열기", 1) { togglePanel() }
            addView(panelBtn, Ui.wide(dp(10)))
        }
        card("업데이트").apply {
            updateText = text("현재 버전 ${Updater.currentVersionName(this@SettingsActivity)}")
            addView(updateText)
            updateBtn = button("업데이트 확인") { onUpdateClicked() }
            addView(updateBtn, Ui.wide(dp(8)))
            addView(button("브라우저로 받기") { Updater.openLatestApkInBrowser(this@SettingsActivity) }, Ui.wide(dp(8)))
        }
        card("기기 승인").apply {
            val id = License.deviceId(this@SettingsActivity)
            fun statusLabel() = if (License.isApproved(this@SettingsActivity)) "승인됨" else "미승인 (관리자 승인 필요)"
            val statusLine = text(statusLabel())
            addView(statusLine)
            addView(hint("기기 ID: $id\n이 ID를 관리자에게 보내 승인받으면 사용할 수 있습니다."))
            addView(buttons(
                button("ID 복사") { copy("deviceId", id, "기기 ID를 복사했습니다") },
                button("다시 확인") {
                    Toast.makeText(this@SettingsActivity, "확인 중…", Toast.LENGTH_SHORT).show()
                    Thread {
                        License.refresh(this@SettingsActivity)
                        runOnUiThread {
                            statusLine.text = statusLabel()
                            Toast.makeText(this@SettingsActivity, statusLabel(), Toast.LENGTH_LONG).show()
                        }
                    }.start()
                },
            ))
        }
        card("사용 방법").apply {
            addView(hint(
                "1. 패널의 '추가'를 눌러 나온 원을 누르고 싶은 자리로 옮깁니다. '더보기 → 녹화'로 화면을 직접 누르며 만들 수도 있습니다.\n" +
                    "2. 원을 누르면 동작·대기 시간·횟수·순서를 바꿀 수 있습니다.\n" +
                    "3. '시작'을 누르면 번호 순서대로 반복합니다. 볼륨 버튼으로도 멈출 수 있습니다.\n" +
                    "4. '매크로'에서 지금 상태를 저장하고 불러옵니다. ⋯ 를 누르면 이름 바꾸기·복사·공유·삭제가 있습니다.\n" +
                    "5. '예약'에서 시간을 정해 여러 매크로를 이어 실행하거나, 화면의 타이머를 읽어 자동으로 맞출 수 있습니다.\n\n" +
                    "원 색: 빨강 = 순서대로, 파랑·초록 = 예약·실행 중, 검정 = 종결 동작"
            ))
        }
        card("문제가 생겼을 때").apply {
            addView(hint("패널이 저절로 꺼지거나 멈추거나 느리면, 그 일이 생긴 뒤에 눌러 복사해서 보내 주세요."))
            addView(button("디버깅 로그 복사", 1) { copy("debug", DebugInfo.text(this@SettingsActivity), "디버깅 로그를 복사했습니다") }, Ui.wide(dp(8)))
        }
    }

    private fun buildRun() {
        card("반복과 시간").apply {
            repeatEdit = numberEdit()
            loopDelayEdit = numberEdit()
            addView(row("반복 횟수 (0 = 무한)", repeatEdit))
            addView(row("반복 사이 대기 (ms)", loopDelayEdit, 100))
            limitHoursEdit = numberEdit()
            limitMinutesEdit = numberEdit()
            addView(hmsLabelRow("실행 시간 제한 (0 = 없음)", listOf(limitHoursEdit to "시간", limitMinutesEdit to "분")))
            startHoursEdit = numberEdit()
            startMinutesEdit = numberEdit()
            startSecondsEdit = numberEdit()
            addView(hmsLabelRow("시작 대기 (0 = 바로)", listOf(startHoursEdit to "시간", startMinutesEdit to "분", startSecondsEdit to "초")))
            keepAliveEdit = numberEdit()
            addView(row("대기 중 유지 탭 (초)\n0 = 끔", keepAliveEdit, 10))
            addView(hint("반복 횟수와 시간 제한 중 먼저 끝나는 쪽에서 멈춥니다. 예약을 쓰면 '시작 대기'는 무시됩니다. 유지 탭은 기다리는 동안 1번 포인트를 눌러 게임이 끊기지 않게 합니다."))
        }
        card("속도").apply {
            tapDurationEdit = numberEdit()
            addView(row("터치 누르는 시간 (ms)", tapDurationEdit, 5, 1))
            defaultDelayEdit = numberEdit()
            addView(row("새 포인트 기본 대기 (ms)", defaultDelayEdit, 10, 1))
            addView(hint("누르는 시간이 짧을수록 연타가 빨라집니다. 가끔 안 먹히면 50~100으로 늘리세요."))
            maxSpeedCheck = switch("최고 속도 모드", "누르는 시간을 자동으로 줄입니다. 정지 버튼이 느려지니 볼륨 버튼으로 멈추세요")
            splitTapsCheck = switch("위치마다 따로 보내기", "여러 포인트 중 첫 포인트만 눌릴 때 켜세요. 느려집니다")
            tapJitterCheck = switch("클릭 위치 흔들기", "원 안쪽에서 매번 조금씩 다른 곳을 누릅니다")
        }
        card("멈추는 방법").apply {
            stopModeGroup = RadioGroup(this@SettingsActivity)
            StopMode.entries.forEach { mode ->
                stopModeGroup.addView(RadioButton(this@SettingsActivity).apply {
                    id = View.generateViewId()
                    text = mode.label
                    textSize = 14f
                    setTextColor(Ui.INK)
                    tag = mode
                }, Ui.wide())
            }
            addView(stopModeGroup)
            addView(hint("어느 쪽을 골라도 볼륨 버튼으로 언제든 멈출 수 있습니다."))
        }
        card("화면과 안정성").apply {
            resumeCheck = switch("꺼져도 예약 이어하기", "실행 중 앱이 꺼졌다 켜지면 남은 예약을 이어서 실행합니다")
            dimCheck = switch("기다리는 동안 화면 어둡게", "예약 시간을 기다릴 때 배터리를 아끼려고 화면 밝기를 낮춥니다. 화면이 꺼지지는 않습니다")
            highlightCheck = switch("실행 중 포인트 강조", "지금 누르는 원의 색을 바꿉니다. 끄면 깜빡임이 없습니다")
            showMemoryCheck = switch("메모리 표시", "패널 아래에 메모리 사용량을 보여줍니다")
            swipeDebugCheck = switch("동작 진단 표시", "실행한 포인트 번호와 밀기 결과를 보여줍니다. 특정 포인트가 안 눌릴 때 켜세요")
        }
        card("포인트 목록").apply {
            addView(hint("대기 시간과 횟수를 한 번에 바꿉니다. 위치·동작·순서는 화면의 원을 눌러 바꾸세요."))
            pointsBox = Ui.column(this@SettingsActivity)
            addView(pointsBox)
        }
    }

    private fun buildShare() {
        card("매크로 보내고 받기").apply {
            addView(hint("저장된 매크로 전체를 6자리 번호나 코드로 보냅니다. 화면 크기가 다른 기기에서는 좌표가 자동으로 맞춰집니다."))
            addView(button("매크로 모두 내보내기", 1) { exportAllMacros() }, Ui.wide(dp(8)))
            addView(button("매크로 가져오기") { showImportMacros() }, Ui.wide(dp(8)))
        }
        card("포인트 복구").apply {
            addView(hint("다른 해상도에서 만들어 화면 밖으로 나간 포인트를 화면 안으로 끌어옵니다."))
            addView(button("화면 밖 포인트 끌어오기") { rescuePoints() }, Ui.wide(dp(8)))
        }
    }

    private lateinit var logPage: LinearLayout

    private fun buildLog() { logPage = page }

    /** 기록 탭을 열 때마다 최신 내용으로 다시 채운다. */
    private fun fillLog() {
        page = logPage
        logPage.removeAllViews()
        Store.lastCrash(this)?.let { crash ->
            card("지난 오류").apply {
                addView(hint("복사해서 개발자에게 보내 주세요."))
                addView(buttons(
                    button("오류 복사") { copy("crash", crash, "오류를 복사했습니다") },
                    button("지우기", 2) { Store.clearCrash(this@SettingsActivity); fillLog() },
                ))
                addView(text(crash).apply { textSize = 11f; setTextColor(Ui.RED); setTextIsSelectable(true) })
            }
        }
        card("실행·연결 기록").apply {
            val log = Store.runLog(this@SettingsActivity)
            if (log.isNullOrBlank()) { addView(hint("아직 기록이 없습니다.")); return@apply }
            addView(hint("멈추거나 이상할 때 마지막 줄들을 보면 이유를 알 수 있습니다."))
            addView(buttons(
                button("기록 복사") { copy("runlog", log, "복사했습니다") },
                button("지우기", 2) { Store.clearRunLog(this@SettingsActivity); fillLog() },
            ))
            addView(text(log).apply { textSize = 11f; setTextIsSelectable(true); setPadding(0, dp(8), 0, 0) })
        }
    }

    // ------------------------------------------------------------- updates
    private fun checkUpdate() {
        updateText.text = "현재 버전 ${Updater.currentVersionName(this)} · 확인 중..."
        Thread {
            val result = runCatching { Updater.fetchLatest() }
            runOnUiThread {
                val current = Updater.currentVersionName(this)
                val release = result.getOrNull()
                latest = release
                when {
                    result.isFailure -> {
                        updateText.text = "현재 버전 $current · 업데이트 확인 실패 (인터넷 연결 확인)\n사유: ${result.exceptionOrNull()?.message ?: result.exceptionOrNull()?.javaClass?.simpleName}"
                        updateBtn.text = "업데이트 확인"
                    }
                    release != null && release.versionCode > Updater.currentVersionCode(this) -> {
                        updateText.text = "현재 버전 $current · 새 버전 ${release.tag} 있음"
                        updateBtn.text = "업데이트 설치 (${release.tag})"
                    }
                    else -> {
                        updateText.text = "현재 버전 $current · 최신 버전입니다"
                        updateBtn.text = "업데이트 확인"
                    }
                }
            }
        }.start()
    }

    private fun onUpdateClicked() {
        if (updating) return
        val release = latest
        if (release == null || release.versionCode <= Updater.currentVersionCode(this)) {
            checkUpdate()
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "'이 출처 허용'을 켠 뒤 다시 눌러주세요", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
            return
        }
        updating = true
        updateBtn.isEnabled = false
        Thread {
            val result = runCatching {
                Updater.download(this, release.apkUrl) { pct ->
                    runOnUiThread { updateText.text = "다운로드 중... $pct%" }
                }
            }
            runOnUiThread {
                updating = false
                updateBtn.isEnabled = true
                if (result.isSuccess) {
                    updateText.text = "설치 화면에서 '업데이트'를 눌러주세요"
                    runCatching { Updater.openInstaller(this) }.onFailure {
                        updateText.text = "설치 화면을 열지 못했습니다: ${it.message}\n'브라우저로 받기'를 눌러 직접 설치하세요"
                    }
                } else {
                    updateText.text = "다운로드 실패: ${result.exceptionOrNull()?.message}\n'브라우저로 받기'를 눌러 직접 설치하세요"
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        instance = this
        refresh()
        ClickService.instance?.onSettingsVisibility()
    }

    /** 패널에서 설정이 바뀌었을 때 호출. 여기서 입력 중인 내용이 없을 때만 새 값으로 다시 그린다. */
    fun refreshIfClean() {
        if (formState() == savedForm) refresh()
    }

    private fun refresh() {
        config = Store.load(this)
        repeatEdit.setText(config.repeat.toString())
        loopDelayEdit.setText(config.loopDelayMs.toString())
        keepAliveEdit.setText(config.keepAliveSec.toString())
        startHoursEdit.setText((config.startDelaySec / 3600).toString())
        startMinutesEdit.setText((config.startDelaySec / 60 % 60).toString())
        startSecondsEdit.setText((config.startDelaySec % 60).toString())
        limitHoursEdit.setText((config.maxRunMinutes / 60).toString())
        limitMinutesEdit.setText((config.maxRunMinutes % 60).toString())
        defaultDelayEdit.setText(config.defaultDelayMs.toString())
        for (i in 0 until stopModeGroup.childCount) {
            val rb = stopModeGroup.getChildAt(i) as RadioButton
            if (rb.tag == config.stopMode) rb.isChecked = true
        }
        highlightCheck.isChecked = config.highlightRun
        maxSpeedCheck.isChecked = config.maxSpeed
        swipeDebugCheck.isChecked = config.swipeDebug
        showMemoryCheck.isChecked = config.showMemory
        tapJitterCheck.isChecked = config.tapJitter
        splitTapsCheck.isChecked = config.splitDistinctTaps
        dimCheck.isChecked = config.dimWhileWaiting
        resumeCheck.isChecked = config.autoResume
        tapDurationEdit.setText(config.tapDurationMs.toString())
        renderPoints()
        renderStatus()
        savedForm = formState()
    }

    /** 화면에 보이는 입력값 전체. 사용자가 여기서 무언가 바꿨는지 비교하는 용도. */
    private fun formState(): String {
        val edits = listOf(
            repeatEdit, loopDelayEdit, keepAliveEdit, startHoursEdit, startMinutesEdit, startSecondsEdit,
            limitHoursEdit, limitMinutesEdit, defaultDelayEdit, tapDurationEdit,
        ) + delayEdits + tapsEdits
        val checks = listOf(highlightCheck, maxSpeedCheck, swipeDebugCheck, showMemoryCheck, tapJitterCheck, splitTapsCheck, dimCheck, resumeCheck)
        return edits.joinToString("|") { it.text.toString() } + "#" + checks.joinToString("|") { it.isChecked.toString() } +
            "#" + stopModeGroup.checkedRadioButtonId
    }

    private var savedForm = ""

    override fun onPause() {
        super.onPause()
        if (instance === this) instance = null
        ClickService.instance?.onSettingsVisibility()
        // 바꾼 게 없으면 저장하지 않는다. 저장하면 실행 중인 매크로가 멈추고,
        // 설정창을 띄워 둔 채 패널에서 불러온 매크로가 옛 입력값으로 덮어써진다.
        if (formState() != savedForm) save()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun renderStatus() {
        val service = ClickService.instance
        val on = service != null
        statusText.text = if (on) "사용할 준비가 됐습니다" else "접근성 권한이 필요합니다"
        statusText.setTextColor(if (on) Ui.GREEN else Ui.RED)
        statusHint.text = if (on) "패널을 열고 게임 화면에서 사용하세요."
        else "화면을 대신 누르려면 접근성에서 '${getString(R.string.app_name)}'를 켜야 합니다.\n회색으로 막혀 있으면 앱 정보 → ⋮ → '제한된 설정 허용'을 누른 뒤 다시 켜세요."
        accessBtn.visibility = if (on) View.GONE else View.VISIBLE
        panelBtn.visibility = if (on) View.VISIBLE else View.GONE
        panelBtn.text = if (service?.isPanelShown == true) "플로팅 패널 닫기" else "플로팅 패널 열기"
    }

    private fun togglePanel() {
        val service = ClickService.instance ?: return
        if (formState() != savedForm) save()
        if (service.isPanelShown) {
            service.hidePanel()
        } else {
            service.showPanel()
            moveTaskToBack(true) // 패널을 바로 쓸 수 있도록 앱을 뒤로 보낸다
        }
        renderStatus()
    }

    private fun renderPoints() {
        pointsBox.removeAllViews()
        delayEdits.clear()
        tapsEdits.clear()
        if (config.points.isEmpty()) {
            pointsBox.addView(text("등록된 포인트가 없습니다. 플로팅 패널의 ＋ 로 추가하세요."))
            return
        }
        config.points.forEachIndexed { i, p ->
            val edit = numberEdit().apply { setText(p.delayMs.toString()) }
            delayEdits.add(edit)
            val tapsEdit = numberEdit().apply { setText(p.taps.toString()) }
            tapsEdits.add(tapsEdit)
            val del = button("삭제", 2) {
                if (!sameMacro(Store.load(this))) { // 그사이 패널에서 포인트가 바뀌었으면 번호가 다른 포인트를 가리킬 수 있다
                    refresh()
                    Toast.makeText(this, "포인트가 바뀌어 목록을 새로 고쳤습니다. 다시 눌러 주세요", Toast.LENGTH_SHORT).show()
                    return@button
                }
                // 입력한 값이 잘못됐으면 저장 안내만 하고 지우지 않는다 (번호가 어긋나는 것 방지)
                if (!save() || i !in config.points.indices) return@button
                Store.removePoint(config.points, i)
                Store.save(this, config)
                ClickService.instance?.reload()
                renderPoints()
                savedForm = formState()
            }
            val tag = (if (p.action == Action.TAP) "" else " · ${p.action.label}") + (if (p.scheduled) " · 예약" else "") + (if (p.ending) " · 종결" else "")
            pointsBox.addView(Ui.text(this, "${i + 1}번$tag", 13.5f, Ui.INK, true).apply { setPadding(0, dp(12), 0, dp(4)) })
            pointsBox.addView(Ui.row(this).apply {
                fun lp(w: Float) = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w)
                addView(hint("대기 ms "))
                addView(edit, lp(1.2f))
                addView(hint("  횟수 "))
                addView(tapsEdit, lp(1f))
                addView(del, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
            })
        }
    }

    /** 입력값을 검증해 저장. 잘못된 값이 있으면 false. */
    private fun save(): Boolean {
        val repeat = repeatEdit.text.toString().toIntOrNull()
        val loopDelay = loopDelayEdit.text.toString().toLongOrNull()
        val startH = startHoursEdit.text.toString().ifBlank { "0" }.toIntOrNull()
        val startM = startMinutesEdit.text.toString().ifBlank { "0" }.toIntOrNull()
        val startS = startSecondsEdit.text.toString().ifBlank { "0" }.toIntOrNull()
        if (startH == null || startM == null || startS == null || startH < 0 || startM < 0 || startS < 0) {
            Toast.makeText(this, "시작 대기는 0 이상의 숫자로 입력하세요", Toast.LENGTH_SHORT).show()
            return false
        }
        val limitHours = limitHoursEdit.text.toString().ifBlank { "0" }.toIntOrNull()
        val limitMinutes = limitMinutesEdit.text.toString().ifBlank { "0" }.toIntOrNull()
        if (limitHours == null || limitHours < 0 || limitMinutes == null || limitMinutes < 0) {
            Toast.makeText(this, "실행 시간 제한은 0 이상의 숫자로 입력하세요", Toast.LENGTH_SHORT).show()
            return false
        }
        val defaultDelay = defaultDelayEdit.text.toString().toLongOrNull()
        val tapDuration = tapDurationEdit.text.toString().toLongOrNull()
        if (tapDuration == null || tapDuration !in 1..2000) {
            Toast.makeText(this, "터치 누르는 시간은 1~2000 사이로 입력하세요", Toast.LENGTH_SHORT).show()
            return false
        }
        val delays = delayEdits.map { it.text.toString().toLongOrNull() }
        val taps = tapsEdits.map { it.text.toString().toIntOrNull() }
        if (repeat == null || repeat < 0 || loopDelay == null || loopDelay < 0 ||
            defaultDelay == null || defaultDelay < 1 ||
            delays.any { it == null || it < 1 } || taps.any { it == null || it < 1 }
        ) {
            Toast.makeText(this, "숫자를 올바르게 입력하세요 (포인트 대기 1 이상, 횟수 1 이상)", Toast.LENGTH_SHORT).show()
            return false
        }
        // 서비스에서 마커를 옮겼을 수 있으므로 최신 좌표를 다시 읽어 대기값만 덮어쓴다
        val latest = Store.load(this)
        // 입력하는 사이 패널에서 다른 매크로를 불러왔거나 포인트를 고쳤으면, 매크로마다 다른 값은 건드리지 않는다
        val same = sameMacro(latest)
        if (same) {
            latest.points.forEachIndexed { i, p ->
                p.delayMs = delays[i]!!
                p.taps = taps[i]!!
            }
            latest.repeat = repeat
            latest.loopDelayMs = loopDelay
            latest.maxRunMinutes = Store.hmsToSec(limitHours, limitMinutes, 0) / 60
            latest.startDelaySec = Store.hmsToSec(startH, startM, startS)
        }
        val keepAlive = keepAliveEdit.text.toString().ifBlank { "0" }.toIntOrNull()
        if (keepAlive == null || keepAlive < 0) {
            Toast.makeText(this, "유지 탭 간격은 0 이상의 숫자로 입력하세요", Toast.LENGTH_SHORT).show()
            return false
        }
        if (keepAlive != config.keepAliveSec) latest.keepAliveSec = keepAlive // 여기서 바꿨을 때만 (예약 창에서도 바꿀 수 있다)
        latest.defaultDelayMs = defaultDelay
        latest.stopMode = (stopModeGroup.findViewById<RadioButton>(stopModeGroup.checkedRadioButtonId)?.tag as? StopMode)
            ?: StopMode.ANY_TOUCH
        latest.highlightRun = highlightCheck.isChecked
        latest.maxSpeed = maxSpeedCheck.isChecked
        latest.swipeDebug = swipeDebugCheck.isChecked
        latest.showMemory = showMemoryCheck.isChecked
        latest.tapJitter = tapJitterCheck.isChecked
        latest.splitDistinctTaps = splitTapsCheck.isChecked
        latest.dimWhileWaiting = dimCheck.isChecked
        latest.autoResume = resumeCheck.isChecked
        if (same) latest.tapDurationMs = tapDuration
        Store.save(this, latest)
        config = latest
        ClickService.instance?.reload()
        if (same) savedForm = formState() else refresh()
        return true
    }

    /** 이 화면을 채운 뒤로 매크로가 그대로인가 (화면이 바뀌어 좌표만 옮겨진 것은 같은 것으로 본다) */
    private fun sameMacro(now: Config): Boolean {
        fun key(c: Config) = listOf(c.currentMacro, c.repeat, c.loopDelayMs, c.points.map { it.copy(x = 0, y = 0) })
        return key(now) == key(config)
    }

    // ------------------------------------------------------------- widgets
    /** 흰 카드를 만들어 지금 탭에 붙인다. */
    private fun card(titleText: String?): LinearLayout = Ui.column(this).apply {
        background = Ui.round(android.graphics.Color.WHITE, dp(18).toFloat())
        setPadding(dp(18), dp(16), dp(18), dp(16))
        if (titleText != null) addView(Ui.text(context, titleText, 16f, Ui.INK, true).apply { setPadding(0, 0, 0, dp(6)) })
        page.addView(this, Ui.wide().apply { bottomMargin = dp(12) })
    }

    private fun LinearLayout.switch(title: String, desc: String): CompoundButton {
        val (row, sw) = Ui.switchRow(context, title, desc)
        addView(row)
        return sw
    }

    private fun hint(s: String) = Ui.hint(this, s)
    private fun text(s: String) = Ui.text(this, s)
    private fun button(s: String, kind: Int = 0, onClick: () -> Unit) = Ui.button(this, s, kind, onClick)

    /** 버튼을 같은 너비로 나란히 */
    private fun buttons(vararg list: View) = Ui.row(this).apply {
        setPadding(0, dp(8), 0, dp(4))
        list.forEachIndexed { i, b -> addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(8) }) }
    }

    /** '라벨' 아래에 '[입력]단위 [입력]단위' 한 줄. */
    private fun hmsLabelRow(label: String, fields: List<Pair<EditText, String>>) = Ui.column(this).apply {
        addView(text(label).apply { setPadding(0, dp(8), 0, dp(6)) })
        addView(Ui.row(context).apply {
            fields.forEach { (e, unit) ->
                addView(e, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(hint(unit).apply { setPadding(dp(5), 0, dp(10), 0) })
            }
        })
    }

    // ---------- 매크로 공유(설정 창) ----------
    private fun exportAllMacros() {
        val names = Store.macroNames(this)
        if (names.isEmpty()) {
            Toast.makeText(this, "저장된 매크로가 없습니다", Toast.LENGTH_SHORT).show(); return
        }
        val code = Store.exportAllMacrosCode(this)
        if (code == null) {
            Toast.makeText(this, "내보내지 못했습니다", Toast.LENGTH_SHORT).show(); return
        }
        val field = EditText(this).apply {
            setText(code); setSelectAllOnFocus(true); isSingleLine = false; textSize = 11f
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("모든 매크로 공유 (${names.size}개)")
            .setView(field)
            .setPositiveButton("복사") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("매크로", code))
                Toast.makeText(this, "복사했습니다", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("번호 받기") { _, _ ->
                if (!MacroShare.serverReady) {
                    Toast.makeText(this, "번호 서버가 아직 설정되지 않았습니다", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "번호 받는 중…", Toast.LENGTH_SHORT).show()
                    Thread {
                        val n = MacroShare.upload(this, code)
                        runOnUiThread {
                            if (n == null) Toast.makeText(this, (if (MacroShare.lastStatus == 403) "이 기기는 번호 서버를 쓸 수 없습니다 (승인된 기기만 가능)" else "번호를 받지 못했습니다 (인터넷 확인)"), Toast.LENGTH_LONG).show()
                            else android.app.AlertDialog.Builder(this)
                                .setTitle("공유 번호")
                                .setView(TextView(this).apply {
                                    text = n; textSize = 40f; gravity = Gravity.CENTER
                                    setPadding(dp(20), dp(16), dp(20), dp(8))
                                })
                                .setMessage("받는 기기의 '가져오기'에 이 번호를 입력하세요. (7일간 유효)")
                                .setPositiveButton("닫기", null)
                                .show()
                        }
                    }.start()
                }
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun rescuePoints() {
        val svc = ClickService.instance
        if (svc == null) {
            Toast.makeText(this, "접근성 서비스가 꺼져 있습니다", Toast.LENGTH_SHORT).show()
            return
        }
        val moved = svc.rescueOffscreenPoints()
        when {
            moved < 0 -> Toast.makeText(this, "실행 중에는 할 수 없습니다 (먼저 정지)", Toast.LENGTH_SHORT).show()
            moved == 0 -> Toast.makeText(this, "화면 밖 포인트가 없습니다", Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(this, "${moved}개 포인트를 화면 안으로 옮겼습니다", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showImportMacros() {
        val field = EditText(this).apply { hint = "매크로 코드 또는 6자리 번호"; isSingleLine = false }
        android.app.AlertDialog.Builder(this)
            .setTitle("매크로 가져오기")
            .setView(field)
            .setPositiveButton("불러오기") { _, _ ->
                val input = field.text.toString()
                if (MacroShare.isNumber(input)) {
                    Toast.makeText(this, "번호로 불러오는 중…", Toast.LENGTH_SHORT).show()
                    Thread {
                        val code = MacroShare.fetch(this, input)
                        runOnUiThread {
                            if (code == null) Toast.makeText(this, (if (MacroShare.lastStatus == 403) "이 기기는 번호 서버를 쓸 수 없습니다 (승인된 기기만 가능)" else "그 번호의 매크로를 찾지 못했습니다 (번호·인터넷 확인)"), Toast.LENGTH_LONG).show()
                            else importMacroText(code)
                        }
                    }.start()
                } else {
                    importMacroText(input)
                }
            }
            .setNeutralButton("서버 목록") { _, _ -> showServerMacroList() }
            .setNegativeButton("취소", null)
            .show()
    }

    /** 저장소에 올라온 매크로 목록을 보여주고, 고르면 바로 가져온다. */
    private fun showServerMacroList() {
        Toast.makeText(this, "목록 불러오는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val list = MacroShare.list()
            runOnUiThread {
                if (list == null) {
                    Toast.makeText(this, "목록을 불러오지 못했습니다 (인터넷 확인)", Toast.LENGTH_LONG).show()
                } else if (list.isEmpty()) {
                    Toast.makeText(this, "올라온 매크로가 없습니다", Toast.LENGTH_LONG).show()
                } else {
                    android.app.AlertDialog.Builder(this)
                        .setTitle("서버 매크로 (눌러서 가져오기)")
                        .setItems(list.map { it.label }.toTypedArray()) { _, which ->
                            Thread {
                                val code = MacroShare.fetchFile(list[which].file)
                                runOnUiThread {
                                    if (code == null) Toast.makeText(this, "받지 못했습니다", Toast.LENGTH_LONG).show()
                                    else importMacroText(code)
                                }
                            }.start()
                        }
                        .setNegativeButton("닫기", null)
                        .show()
                }
            }
        }.start()
    }

    private fun importMacroText(txt: String) {
        val n = Store.importMacrosBundle(this, txt)
        if (n >= 0) {
            Toast.makeText(this, "매크로 ${n}개를 가져왔습니다", Toast.LENGTH_SHORT).show()
            return
        }
        val parsed = Store.parseMacroCode(txt)
        if (parsed == null) {
            Toast.makeText(this, "올바른 매크로 코드가 아닙니다", Toast.LENGTH_SHORT).show()
        } else {
            val base = parsed.name.ifBlank { "가져온 매크로" }
            val existing = Store.macroNames(this)
            var cand = base; var k = 2
            while (cand in existing) { cand = "$base ($k)"; k++ }
            // 보낸 기기의 화면 기록을 그대로 저장한다. 불러올 때 게임 화면에 맞춰 바뀐다
            Store.saveMacro(this, cand, parsed.config)
            Toast.makeText(this, "'$cand' 가져왔습니다. 불러올 때 화면에 맞게 바뀝니다", Toast.LENGTH_LONG).show()
        }
    }

    private fun numberEdit() = Ui.numberField(this, "")

    private fun row(label: String, edit: EditText, step: Int = 1, min: Int = 0) = Ui.stepRow(this, label, edit, step, min)
}
