# 멀티 포인트 오토 클리커 — 상세 구현 문서

> 안드로이드 접근성(AccessibilityService) 기반 자동 터치/매크로 앱.
> 루팅 없이 다른 앱(주로 게임) 화면 위에 떠 있는 플로팅 패널로 여러 지점을 자동 터치/스와이프한다.
> 이 문서는 다른 AI/개발자에게 조언을 구하기 위한 전체 구현 설명서다.

---

## 1. 개요

- **플랫폼**: Android 7.0+ (루팅 불필요). iOS는 OS 제약으로 불가.
- **동작 원리**: `AccessibilityService` + `SYSTEM_ALERT_WINDOW`(오버레이)로 화면 위에 패널/마커를 띄우고,
  `dispatchGesture()`(접근성 제스처 주입)로 터치/스와이프를 수행한다.
- **배포**: GitHub Actions가 `android/` 변경 시 서명 APK를 빌드해 Release `v<번호>`로 올리고,
  앱이 **앱 내 업데이트**로 최신 Release를 받아 덮어 설치한다.
- **접근 제어**: 공유 대상(지인)만 쓰도록 GitHub의 `allowlist.json`(기기 ID 목록)으로 간단한 승인제를 둔다.

### 언어/기술
- Kotlin, 순수 Android SDK(서드파티 라이브러리 거의 없음), Gradle(KTS).
- UI는 XML 레이아웃이 아니라 **코드로 뷰를 생성**(오버레이 특성상)한다.

---

## 2. 파일 구조 (android/app/src/main/java/com/uvm/autoclicker/)

| 파일 | 줄수(대략) | 역할 |
|---|---|---|
| `ClickService.kt` | ~2475 | **핵심**. 접근성 서비스. 패널 UI, 마커, 실행 루프, 제스처 주입, 예약 세션, 모든 상호작용 |
| `Store.kt` | ~339 | 설정/매크로 영속화(SharedPreferences+JSON). `Config`/`ClickPoint`/`RunSession` 데이터 모델. 즐겨찾기, 매크로 공유 코드 |
| `SettingsActivity.kt` | ~593 | 설정 화면(일반 Activity): 전역 설정, 승인 상태, 업데이트 |
| `TurboEngine.kt` | ~260 | 터보 엔진. 탭만 있는 매크로를 여러 손가락으로 겹쳐, 전용 스레드에서 쉬지 않고 주입 |
| `BenchActivity.kt` | ~330 | 속도 측정 화면. 실제로 받은 터치 수를 세고, 가장 빠른 터보 조합을 자동 탐색해 저장 |
| `Updater.kt` | ~144 | GitHub Releases에서 최신 APK 확인/다운로드/설치(ContentProvider로 APK 전달) |
| `License.kt` | ~64 | 기기 승인 확인(allowlist.json을 받아 내 ANDROID_ID 포함 여부 검사) |
| `MainActivity.kt` | ~25 | 진입점. 접근성 켜져 있으면 패널만 열고, 아니면 설정 화면으로 |

기타: `AndroidManifest.xml`, `res/xml/accessibility_config.xml`, `.github/workflows/android-release.yml`, 루트 `allowlist.json`.

---

## 3. 데이터 모델 (Store.kt)

### ClickPoint — 터치 지점 하나
```kotlin
data class ClickPoint(
    var x: Int, var y: Int,            // 화면 좌표(마커 중심 = 실제 터치 지점)
    var delayMs: Long = 0,             // 이 포인트 터치 후 대기(ms)
    var taps: Int = 1,                 // 이 위치 연속 터치 횟수
    var action: Action = TAP,          // TAP / SWIPE_UP·DOWN·LEFT·RIGHT / BACK(전역 뒤로가기)
    var swipeDp: Int = 300,            // 밀기 거리(dp)
    var swipeMs: Long = 400,           // 밀기 시간(ms)
    var chance: Int = 100,             // 실행 확률(%) — 건너뛰어도 시간은 흐름
    var scheduled: Boolean = false,    // '예약 포인트' — 기본 순서에서 빠지고 타이머로 끼어듦
    var startSec: Int = 0,             // 예약 포인트: 실행 시작 후 첫 실행까지
    var intervalSec: Int = 0,          // 예약 포인트: 반복 간격(0=한 번만)
    var durationSec: Int = 0,          // 예약 포인트: 반복 기간(0=끝까지)
    var groupSize: Int = 1,            // 그룹 묶기: 이 포인트부터 N개를 한 묶음으로
    var groupRepeat: Int = 1,          // 묶음 반복 횟수
    var ending: Boolean = false,       // '종결 포인트' — 전체 반복 끝난 뒤 한 번 실행
    var randomPercent: Int = 0,        // 대기 시간을 ±%로 무작위로 흔듦
    var repeatSec: Int = 0,            // taps 대신 '이 시간(초) 동안' 반복
)
```

### Config — 매크로/전역 설정 한 벌
```kotlin
data class Config(
    points: MutableList<ClickPoint>,
    repeat: Int = 0,                   // 전체 순서 반복 횟수(0=무한)
    loopDelayMs: Long = 0,             // 한 바퀴 끝난 뒤 대기
    defaultDelayMs, stopMode,          // 정지 방법: BUTTON_ONLY/LONG_PRESS/ANY_TOUCH
    tapDurationMs: Long = 1,           // 한 번 누르고 있는 시간(연타 속도에 영향)
    maxRunMinutes, maxRunSeconds,      // 실행 시간 제한
    panelHorizontal,                   // 패널 가로/세로
    currentMacro: String,              // 마지막 불러온/저장한 매크로 이름
    startDelaySec: Int,                // ▶ 누르고 시작까지 대기(예약 세션 있으면 무시)
    endMacro: String,                  // 전체 반복 뒤 마지막에 한 번 실행할 매크로
    sessions: MutableList<RunSession>, // 예약 세션 목록
    keepAliveSec: Int,                 // 대기 중 1번 포인트를 눌러 게임 끊김 방지(전역)
    highlightRun, maxSpeed, swipeDebug,
)
```

### RunSession — 예약 세션 하나
```kotlin
data class RunSession(var startSec: Int, var repeats: Int, var macro: String)
// startSec: ▶ 누른 시점 기준 몇 초 뒤, repeats: 반복(0=무한), macro: 실행할 매크로(빈="현재")
```

### 영속화
- `SharedPreferences("autoclicker")`에 `config`(현재 상태)와 `macros`(이름→매크로 JSON 맵)를 JSON 문자열로 저장.
- 즐겨찾기(`macro_favorites`)는 이름 배열 JSON.
- `toJson/fromJson`으로 직렬화. 필드는 `optX(..., 기본값)`으로 읽어 **하위 호환** 유지.

---

## 4. 핵심 실행 엔진 (ClickService.kt)

### 4.1 오버레이 구성
- **패널(expandedView)**: 세로/가로 LinearLayout. 버튼들(▶시작, ＋추가, －삭제, 👁숨기기, 🔁반복, ⏰예약, 💾매크로, ⚙설정, ⇄방향, ✕닫기, ▲접기)과 정보 텍스트. 드래그로 이동(`makeDraggable`).
- **마커(markers)**: 각 ClickPoint마다 번호가 붙은 원형 오버레이 뷰. 드래그로 위치 이동, 탭하면 설정 다이얼로그. 실행 중에는 `FLAG_NOT_TOUCHABLE`로 바꿔 **주입된 탭이 통과**되게 한다.
- **예약 목록 오버레이(scheduleView)**: 패널과 **독립된 창**(터치 통과)으로, 눈 버튼이 '보이기'일 때 예약 세션 목록을 보여준다. 패널 크기에 영향 주지 않도록 별도 윈도우로 분리.
- 모든 오버레이는 `TYPE_ACCESSIBILITY_OVERLAY`.

### 4.2 제스처 주입 핵심 — `dispatchBatch()`
자동 터치의 심장. 여러 동작을 **하나의 GestureDescription으로 묶어**(batch) 보내 연타 지연을 줄인다.
- `cycleSteps`: 이번 바퀴에 실행할 (포인트, 실행여부) 목록. `setCycle()`이 그룹/확률을 펼쳐 만든다.
- 한 묶음(batch) 안에 여러 stroke를 쌓되, **다른 위치**의 탭이 나오면 거기서 끊어 **단독 제스처**로 보낸다(`breakAfter`). 이유: 한 제스처에 서로 다른 위치가 섞이면 첫 터치의 화면 전환으로 둘째가 취소돼 유실됨.
- `maxSpeed` 모드(기본 켜짐): 묶음 사이 쉼을 없애고 누르는 시간을 짧게(상한 5ms, 기본 1ms) → 연타 극대화. 주기적 쉼(breathe pause)은 일반 모드에만 있고 `maxSpeed`에서는 없다. 대신 정지 버튼 반응이 느려질 수 있어 볼륨 키 정지를 함께 쓴다.
- 이 방식의 한계: 스트로크를 항상 차례로만 넣어(누름 1ms + 대기 최소 1ms) 20탭짜리 제스처 하나가 약 40ms이고, 위치가 다르면 탭 하나가 제스처 하나가 된다. 이를 넘기 위한 것이 아래 4.5의 터보 엔진이다.
- 콜백(`onCompleted`/`onCancelled`) 후 다음 묶음을 이어서 `dispatchBatch()` 재귀. `runEpoch`로 세대를 관리해, 선점/정지 시 옛 콜백 체인을 무효화.
- 제스처 '취소'(게임의 입력 가로채기 등)로는 매크로를 멈추지 않음(오작동 방지). 화면 터치 정지는 별도 '감지층'이 담당.

### 4.3 정지 감지 — 터치 감지층(catchers)
- 실행 중 화면 전체를 투명 오버레이로 덮되, **마커 위치와 패널 위치에 '구멍'**을 남긴다(`coverRects`로 사각형 빼기).
- 구멍 밖을 사용자가 누르면(stopMode에 따라 탭/롱프레스) 정지. 주입된 탭은 구멍으로 통과.
- 볼륨 키로도 정지(`volumeReceiver`), 알림의 정지 액션으로도 정지.

### 4.4 타이머/반복 종류 정리
- **기본 순서 반복**: `mainIdx`(예약·종결 아닌 포인트) 순서대로, 전체를 `repeat`(또는 세션 repeats)만큼.
- **예약 포인트(scheduled)**: 기본 순서에서 빠지고, `startSec` 뒤 처음, `intervalSec`마다, `durationSec` 동안 끼어들어 실행. `timerNext/timerEnd`로 관리. `dueTimer(at)`가 '차례가 된 것 중 번호 앞선 것'을 고른다.
- **종결 포인트(ending)**: 전체 반복이 끝난 뒤 종결 포인트끼리 순서대로 한 번(`reachedEnd`→종결 패스).
- **그룹(groupSize/groupRepeat)**: 이 포인트부터 N개를 묶어 머리 확률로 실행 여부를 정하고 묶음을 repeat만큼. 그룹 경계에서 제스처 묶음을 끊어 순차 실행.
- **시간 기반 반복(repeatSec)**: taps 대신 그 시간 동안 같은 포인트 연타.

### 4.5 터보 엔진 — `TurboEngine.kt`
`config.turbo`가 켜져 있고 매크로가 탭만으로 이뤄져 있으면(`turboEligible()`: 확률 100, 그룹·예약·종결·시간 반복·밀기·뒤로가기 없음, 정지 방법이 '길게 누르기'가 아님) `beginRun()`이 `dispatchBatch()` 대신 터보 엔진을 시작한다. 조건에 안 맞으면 기존 방식 그대로다.
- **겹쳐 보내기**: 한 제스처의 스트로크를 손가락 수(`turboPointers`, 최대 10)만큼씩 묶어 같은 시각에 시작시킨다(멀티터치). 다음 묶음은 `turboTapMs + turboGapMs` 뒤에 시작한다. **간격은 반드시 1ms 이상**이다: 0이면 앞 묶음의 뗌과 다음 묶음의 누름이 같은 시각이 되어, 시스템(`MotionEventInjector.appendDownEvents`)이 누름 이벤트의 포인터 번호를 잘못 매긴 깨진 이벤트를 만든다(받는 앱이 죽을 수 있음). 같은 이유로 기존 방식의 `jitter()` 결과도 최소 1ms로 막았다. 동시 손가락은 10개까지: 시스템이 포인터 ID를 0~9까지만 구분해 준다. 제스처당 스트로크 수는 `getMaxStrokeCount()` 안에서 손가락 수의 배수.
- **위치가 달라도 쪼개지 않음**: 포인트 순서·횟수대로 위치를 돌려 가며 한 제스처에 담는다. 여러 자리가 동시에 눌릴 수 있고, `delayMs`/`loopDelayMs`는 무시한다.
- **전용 스레드**: `HandlerThread`에서 제스처를 만들고 보내며, 완료 콜백을 받으면 그 자리에서 다음 제스처를 보낸다. 완료 통지는 시스템이 메인 스레드를 한 번 거쳐 넘겨주므로, 터보 실행 중에는 메인 스레드에서 화면 갱신을 하지 않는다. 한 자리 연타는 제스처 객체를 한 번만 만들어 재사용한다.
- **취소됐을 때만 양보**: 손가락이 화면에 닿으면 주입 중인 제스처가 취소된다(`onCancelled`). 그때만 `turboYieldMs`(기본 250ms) 쉬어 정지 버튼의 터치가 전달되게 한다. 연속 취소에는 쉬지 않고, 10초 안에 5번 쉬었는데도 정지되지 않으면(사람 손이 아닌 취소) 그 실행에서는 쉬기를 끈다.
- **끝내기**: 반복 횟수가 있으면 `한 바퀴 터치 수 × 반복 횟수`만큼 보낸 뒤 `onRunDone()`. 시간 제한·정지·세션 선점은 기존 흐름(`scheduleTimeCheck`/`stop()`/`beginRun()`)이 `stopTurbo()`로 멈춘다.

### 4.6 속도 측정 — `BenchActivity.kt`
설정 화면의 '속도 측정 · 자동 탐색 열기'로 연다. 화면의 측정 영역이 받은 `ACTION_DOWN`/`ACTION_POINTER_DOWN` 수를 세어 '실제로 전달된' 초당 터치 수를 구한다.
- **자동 탐색**: 후보 조합(손가락 수·누름·간격)을 2초씩 `ClickService.benchStart()`로 주입해 재고, 전달 수가 가장 많은 조합을 `Config`의 `turbo*` 값으로 저장하면서 터보 엔진을 켠다.
- **터보 측정**: 저장된 조합으로 3초 측정. **받기만 측정**: 사용자가 패널의 ▶로 돌린 매크로(기존 방식 포함)가 초당 몇 번 들어오는지 5초간 센다.
- **결과 복사**: 기기·버전 정보와 측정 기록을 클립보드로. 볼륨 키나 화면 이탈로 측정을 멈춘다.

---

## 5. 예약 세션 (⏰) — 절대 시각 선점 모델

여러 매크로를 각각 다른 시각에 실행하는 기능. `config.sessions`가 비어있지 않으면 ▶ 시 이 모드로 동작.

- ▶ 누른 시점(`runBaseAt`)을 기준으로 각 세션의 **절대 실행 시각** `sessionFireAt[i] = runBaseAt + startSec*1000`을 고정.
- `scheduleSessionTick()`이 1초마다 `advanceSession()` 호출:
  - 지금까지 시각이 지난 세션 중 **가장 마지막 것**을 target으로 삼음.
  - target이 바뀌면(새 세션 시각 도달) 실행 중이던 매크로를 **끊고(선점)** 그 세션의 매크로를 `beginRun()`.
  - `applySessionMacro()`: 세션의 매크로를 `config`에 올림(빈 이름이면 baseConfig=현재 매크로). 세션 안 매크로가 또 예약을 돌리지 않게 `sessions.clear()`.
- `activeRepeat = session.repeats`(0=무한). 세션 반복은 **매크로 자체의 repeat를 덮어씀**.
- 세션이 자기 반복을 다 마치면: 뒤에 세션이 더 있으면 다음 시각까지 유휴 대기, 마지막이면 종료/종료 매크로.
- **대기 중 유지 탭(keepAliveSec)**: 유휴/시작 대기 동안 1번 포인트를 주기적으로 눌러 게임 세션 유지.
- **실행 중 예약 목록 표시**: 실행 중에는 `config.sessions`가 비므로(세션 매크로로 교체됨), 시작 때 고정한 `scheduleSessions`를 읽어 목록/카운트다운을 보여준다. 포맷: `N. [시간값] 매크로이름 횟수`, 시간값은 실행 중엔 `[M:SS 뒤]`/`[실행 중]`/`[완료]`, 정지 중엔 설정 시각.

---

## 6. 매크로 시스템

- **저장/불러오기**: 💾 다이얼로그. 현재 상태를 이름 붙여 저장, 눌러 불러오기, 길게 눌러 삭제.
- **즐겨찾기(★)**: 목록 상단 고정 + 별 표시. 토글 상태는 JSON으로 영속.
- **매크로 공유(내보내기/가져오기)**: 매크로 1개를 `ACMACRO1:` + base64(JSON 래퍼) **공유 코드**로 만들어 복사/공유 시트로 전달. 받는 쪽은 코드를 붙여넣어 저장(겹치지 않는 이름 자동 제안). 코드에 공백/줄바꿈이 섞여도 파싱.
- **종료 매크로**: 전체 반복이 끝난 뒤 그 매크로의 반복 횟수만큼 한 번 더 실행.

---

## 7. UI 디테일 (최근 작업들)

- **눈 버튼(👁/🙈)**: 마커 보이기/숨기기 토글(기본 보임, 앱 켤 때마다 보임으로 초기화). 실행 중에도 토글 가능(정지 버튼처럼 ACTION_DOWN에서 처리+소비해 '화면 터치 정지'로 새지 않게).
- **접기**: 접어도 ▶시작/정지, 👁숨기기 버튼은 남김. 마커 표시는 접기와 무관하게 눈 버튼 상태만 따름.
- **패널 방향**: 세로/가로 전환, 위치 저장.

---

## 8. 접근 제어 (License.kt + allowlist.json)

- 앱이 GitHub raw의 `allowlist.json`을 받아 **파일 안에 내 기기 ID("ANDROID_ID")가 큰따옴표로 들어있는지**(substring)만 검사.
- 형식: `"allowed": { "기기ID": "메모(누구인지)", ... }` — 키가 ID, 값이 메모. substring 검사라 메모를 넣어도 그대로 동작.
- 승인 결과를 캐시(네트워크 없어도 쓰다가, 다음 온라인 확인 때 목록에서 빠지면 차단). 클라이언트 검사라 우회 가능(지인 공유용 약한 게이트).

---

## 9. 빌드/업데이트 파이프라인

- `.github/workflows/android-release.yml`: `android/**` 푸시 → 서명 APK 빌드 → Release `v<run_number+1>` 생성(APK 첨부).
- `versionCode = run_number + 1`, 태그 `v<versionCode>`. 서명 키는 저장소 Secrets(`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`).
- **앱 내 업데이트(Updater.kt)**: GitHub API로 최신 Release 조회 → versionCode 비교 → APK 다운로드 → `ContentProvider`(ApkProvider)로 시스템 설치 화면 호출. 같은 서명 키면 덮어 설치(삭제 불필요).

---

## 10. 알려진 설계상 고려/이슈 (조언 받고 싶은 지점)

1. **제스처 유실/취소**: 서로 다른 위치를 한 제스처에 묶으면 첫 터치의 화면 전환으로 둘째가 취소됨 → 위치가 다르면 제스처를 쪼개고 최소 간격(`MIN_DISTINCT_TAP_MS`)을 둠. 더 견고한 방법이 있는지?
2. **정지 버튼 응답성 vs 속도**: `maxSpeed`에서 묶음 사이 쉼을 없애 연타를 높이면 정지 버튼/감지층 반응이 느려짐(일반 모드는 주기적 breathe pause로 타협). 터보 엔진은 '취소됐을 때만 양보'로 접근했으며, 기기별 실측 검증이 필요하다.
3. **실행 중 마커 터치 처리**: 실행 직전 `rebuildMarkers()`로 마커를 새로 만들면 기본이 '터치 가능'이라 주입 탭이 마커에 가로채여 editPoint가 열리고 첫 포인트 뒤 멈추는 버그가 있었음 → `beginRun()`/`rebuildMarkers()`에서 `setMarkersTouchable(false)`로 고정(해결). 구조적으로 더 깔끔한 방법?
4. **예약 세션의 선점 모델**: 세션 간격이 매크로 한 바퀴보다 짧으면 매번 index 리셋돼 1번만 눌리는 식의 혼란 가능. '절대 시각 선점'이 맞는 모델인지, '순차(앞이 끝나면 다음)' 모델이 더 직관적인지?
5. **dueTimer가 가장 앞 번호를 고름**(가장 이른 시각이 아니라) → 여러 예약 포인트가 겹칠 때 기아(starvation) 가능성.
6. **화면 캡처 없이 조건부 실행 불가**: 색/이미지 감지는 MediaProjection이 필요. 도입 시 아키텍처 영향?
7. **클라이언트측 승인제의 한계**: 디컴파일 우회. 더 강한(하지만 지인용으로 과하지 않은) 방법?

---

## 11. 상호작용 흐름 요약

1. 접근성 켜기 → 패널 표시(`buildPanel`) → 마커 그리기(`rebuildMarkers`).
2. ＋로 포인트 추가(마지막 포인트 설정 상속), 드래그로 위치, 탭해서 포인트별 설정.
3. 🔁로 전체 반복/시간 제한, ⏰로 예약 세션/유지 탭/종료 매크로, ⚙로 전역 설정.
4. ▶ → (예약 세션 있으면 세션 모드, 시작 대기 있으면 카운트다운, 아니면 즉시) → `beginRun` → `dispatchBatch` 루프.
5. 정지: ■ 버튼 / 화면 터치(stopMode) / 볼륨 키 / 알림 / 시간·횟수 도달.

---

*(이 문서는 코드 기준 요약이며, 정확한 상수/세부 로직은 `ClickService.kt`/`Store.kt` 참고.)*
