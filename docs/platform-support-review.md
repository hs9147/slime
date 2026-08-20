# 검토: Web·iOS 플랫폼 지원 가능성

**검토 대상:** `docs/slime-architecture.md`의 스택 결정 + `core/` 현재 구현
**검토일:** 2026년 8월 3일

## 결론

**두 플랫폼 모두 지원 가능하지만, 아키텍처 결정 2건의 수정이 선행되어야 한다.**

| 플랫폼 | 판정 | 핵심 조건 |
|---|---|---|
| **Web** | 조건부 가능 | 디바이스↔Hub 채널을 gRPC 양방향 스트림에서 추상화해야 함 — 브라우저는 gRPC 양방향 스트림을 지원하지 않는다 |
| **iOS (iPhone·Apple Watch·Vision Pro)** | 조건부 가능 | "폰 Hub 권위" 모델이 iOS에서는 성립하지 않는다 — iOS는 상시 백그라운드 서비스를 허용하지 않으므로 Hub 배치 전략 재결정 필요 |

> **2026-08-10 갱신 — iOS가 로드맵에 포함됐다.** §3.2의 "결정이 필요한 것" 중 최대 이슈였던 Hub 배치는 **클라우드 Hub 1차 승격**으로 방향이 정해졌다(ADR-1). `core`에 `iosArm64`·`iosSimulatorArm64`·`watchosArm64` 타깃과 `SlimeCore.framework` 산출을 선언했고, macOS 러너에서 컴파일을 검증한다. 어느 호스트에서나 도는 `linuxX64`를 함께 둬 JVM·JS 종속 혼입을 macOS 러너 없이도 잡는다.

의미 계층(계약 스키마)과 렌더러를 분리한 §3.1 설계 덕분에 **렌더러 추가 자체는 설계 의도대로 어댑터 작업**이다. 문제는 렌더러가 아니라 (1) 전송 채널과 (2) Hub 배치, 두 가지 인프라 결정에 있다.

---

## 1. 아키텍처 수준: 설계상 지원됨

- 모든 계약(`contracts/`)이 JSON Schema + CloudEvents로 언어 중립이다. SwiftUI 렌더러든 TypeScript 렌더러든 동일 스키마에서 타입을 생성해 소비할 수 있다.
- 아키텍처 원칙 P2·P3(에이전트 격리, 로컬 정책 게이트)는 플랫폼과 무관하게 성립한다. 정책이 **선컴파일된 데이터 테이블**로 배포되는 §5.1 설계는 App Store 정책(실행 코드 동적 다운로드 금지)과 충돌하지 않는다 — 정책 갱신이 앱 심사 없이 가능하다는 뜻이기도 하다.
- Variant Planner는 이미 미지의 표면을 관대하게 처리한다: `densityCap`과 `renderComponents`의 else 분기가 web/desktop을 자동으로 "detail 상한 + List/Detail + 행동 3개" 경로로 보낸다. 웹 표면 추가에 플래너 구조 변경은 불필요하다.

## 2. 코드 수준: core의 이식성 실측

KMP 전환 시 commonMain으로 갈 수 있는지를 현재 import 기준으로 분류했다.

| 모듈 | JVM 종속 | commonMain 가능 | 비고 |
|---|---|---|---|
| `PolicyModel`, `PolicyEngine` | 없음 | **즉시 가능** | 디바이스 로컬 게이트의 핵심 — web/iOS에서 그대로 필요 |
| `PolicyJson` | kotlinx만 | **즉시 가능** | kotlinx-serialization은 JS·Wasm·Native 전부 지원 |
| `PlanModel`, `VariantPlanner`, `PlanJson` | 없음 | **즉시 가능** | |
| `TaskGraph`, `TaskEvent` (도메인) | 없음 | **즉시 가능** | |
| `TaskGraphService`, `EventBus` | `@Synchronized` | 소규모 수정 | Hub 측 컴포넌트 — JVM에 남겨도 무방하나, 락을 `kotlinx-atomicfu`로 바꾸면 공통화 가능 |
| `ContinuityManager` | `java.time.Instant`, `"%06d".format`, `@Synchronized` | 소규모 수정 | Hub 측 — `kotlinx-datetime` + 수동 패딩으로 교체 가능 |
| `PolicyCompiler` | snakeyaml, `MessageDigest` | **불필요** | 의도된 JVM 전용 — 컴파일러는 Hub에서만 실행되고 디바이스는 테이블만 받는다 (§5.1) |

**요약: 디바이스 측에 필요한 코드(정책 평가기, 계획 모델)는 이미 100% 순수 Kotlin이다.** JVM 종속은 전부 Hub 측 컴포넌트에 있고, 그중 컴파일러는 설계상 이식할 필요가 없다.

## 3. iOS 상세

### 3.1 되는 것

- **core 로직**: Kotlin/Native가 iosArm64·watchosArm64를 타깃하므로 정책 게이트·계획 모델을 iOS 프레임워크로 컴파일 가능.
- **렌더러**: iPhone은 Compose Multiplatform(2025년 iOS 안정화) 또는 SwiftUI 중 선택. 계약 JSON을 소비하는 구조라 어느 쪽이든 의미 계층과 충돌 없음.
- **Vision Pro**: 제안서가 전반적으로 visionOS 가이드라인을 인용하고 있어 개념적 정합성이 높다. 글래스/XR 표면의 Apple 측 대응물로 자연스럽다.
- **정책 배포**: 데이터 테이블 + 서명 검증 방식이라 App Store 재심사 없이 정책 갱신 가능.

### 3.2 안 되는 것 / 결정이 필요한 것

| 문제 | 내용 | 영향 |
|---|---|---|
| **상시 Hub 불가 (최대 이슈)** | iOS는 Android의 foreground service 같은 상시 백그라운드 실행을 허용하지 않는다. 앱이 백그라운드로 가면 수 분 내 중단된다. | §3.1의 "폰 Hub 권위" 모델이 iPhone에서는 성립 불가. **클라우드 Hub(ADR-1의 2차 후보)를 iOS 사용자에게는 1차로 승격**하거나, "가장 활성인 장치가 Hub를 임시 수임"하는 Hub 선출 방식이 필요하다. |
| **백그라운드 gRPC 스트림 제한** | 앱이 백그라운드면 스트림이 끊긴다. 웨이크업은 APNs 푸시로만 가능. | 리스 하트비트(30초)가 백그라운드에서 유지 불가 → iOS 장치가 interactive 토큰 보유 중 백그라운드 진입 시 리스 만료가 정상 경로가 된다. 다행히 §4.3의 리스 설계가 이 상황을 이미 흡수한다(만료→suspended→재발급). **의도적 설계 검증 사례.** |
| **Apple Watch 채널** | 워치↔폰 통신은 Watch Connectivity 프레임워크 경유가 사실상 강제. gRPC 직결 불가. | Wear Data Layer를 백업 채널로 둔 §7 구조와 동형 — 채널 어댑터 1개 추가로 해결. |
| **watchOS·visionOS 렌더러** | Compose Multiplatform이 watchOS·visionOS UI를 지원하지 않는다. | **SwiftUI 네이티브 렌더러 필수.** 계약 소비형 어댑터라는 §3.1 원칙이 여기서 실질적 이득이 된다. |

## 4. Web 상세

### 4.1 되는 것

- **core 로직**: Kotlin/JS 및 Kotlin/Wasm 타깃으로 정책 평가기 컴파일 가능. 또는 TypeScript 렌더러가 계약 스키마에서 생성한 타입으로 직접 구현해도 된다(로컬 게이트는 평가기 재구현 필요 — 골든 케이스 20개가 언어 간 적합성 테스트로 재사용 가능).
- **렌더러**: List/Detail/StepFlow/SemanticAction 등 1차 패턴은 웹 구현이 가장 쉬운 축에 속한다.
- **로컬 저장**: SQLite → OPFS 기반 wasm SQLite 또는 IndexedDB로 대체 가능.

### 4.2 안 되는 것 / 결정이 필요한 것

| 문제 | 내용 | 영향 |
|---|---|---|
| **gRPC 양방향 스트림 불가 (최대 이슈)** | 브라우저는 HTTP/2 프레임에 직접 접근할 수 없어 grpc-web은 단방향(서버 스트리밍)까지만 지원한다. | §3.2의 채널 결정을 **전송 추상화(인터페이스) + 플랫폼별 구현(gRPC / WebSocket / WebTransport)**으로 수정해야 한다. 이벤트 봉투가 이미 CloudEvents JSON이므로 전송 교체 비용은 낮다. |
| **센서 부재** | 브라우저의 센서 접근은 제한적이고(iOS Safari는 DeviceMotion도 권한 프롬프트 필요), 걷기·손 가용성 같은 ContextFact를 웹에서 생산하기 어렵다. | 웹은 **Fact 생산자가 아니라 소비자**로 두는 것이 맞다. 멀티디바이스 역할표(제안서)의 "큰 화면은 분석" 역할 — 주로 `observe` grant + 검토·승인 표면. |
| **백그라운드 하트비트** | 탭이 백그라운드면 타이머가 스로틀되고 서비스 워커 수명도 짧다. | iOS와 동일하게 리스 만료가 정상 경로. 웹 탭이 interactive를 오래 쥐는 시나리오 자체를 피하는 UX가 바람직. |
| **surface enum에 값 없음** | `contracts/common.schema.json`의 surface enum은 `watch/foldable/glasses/phone/publicDisplay/drivingHUD`뿐이다. | `web`(또는 `desktop`) 추가 필요. enum 값 추가는 계약 버전 규칙상 **minor 증가(하위 호환)** — 파괴적 변경 아님. |

## 5. 필요한 변경 목록 (우선순위순)

1. **전송 추상화** — §3.2를 "채널 인터페이스 + 플랫폼 어댑터(gRPC/WebSocket/Watch Connectivity)"로 수정. 봉투가 CloudEvents JSON이라 파급 범위는 어댑터 계층에 한정.
2. **Hub 배치 재결정** — ADR-1을 앞당겨 결정 필요: iOS 지원 시점에 클라우드 Hub를 도입하거나 Hub 선출 프로토콜 설계. Android 단독 기간에는 현 구조 유지 가능.
3. **contracts minor 버전** — surface enum에 `web` 추가 (+ 필요 시 `desktop`).
4. **core의 KMP 전환** — `kotlin("jvm")` → `kotlin("multiplatform")`, 순수 모듈을 commonMain으로 이동. JVM 종속 3건(`Instant`→kotlinx-datetime, `format`→수동 패딩, `@Synchronized`→atomicfu)은 Hub 전용으로 남기면 지금 당장은 수정 불필요.
5. **렌더러** — iOS: SwiftUI(워치·Vision Pro 필수, iPhone 선택), Web: TypeScript 또는 Kotlin/Wasm. 골든 케이스 20개를 언어 간 정책 적합성 테스트로 공유.

## 6. ADR 반영

| ADR | 변경 |
|---|---|
| ADR-1 (Hub 클라우드 이전) | **범위 확장**: "언제"만이 아니라 "iOS 사용자에게는 클라우드 Hub가 1차"인지 결정. 기한을 M3 말 → iOS 착수 결정 시점으로 연동 |
| ADR-6 (신규) | 디바이스↔Hub 전송 추상화: WebSocket 단일화 vs 플랫폼별 어댑터 |
| ADR-7 (신규) | 웹 표면의 역할 제한: observe 전용 vs interactive 허용(웹에서 리스 보유 허용 여부) |

## 7. 판정 요약

- **지원 가능 여부: 예 (양쪽 다).** 의미 계층·계약·정책 데이터 배포라는 핵심 설계가 플랫폼 중립이어서, 이식 대상은 어댑터(전송·렌더러)에 국한된다.
- **web이 iOS보다 순서상 먼저가 유리하다.** 웹은 전송 어댑터 1개 + 렌더러만 있으면 되고 Hub 문제가 없다(폰 Hub에 접속하는 클라이언트로 동작). iOS는 Hub 배치라는 더 큰 결정이 걸려 있다.
- **1차 검증군(워치+폴더블+글래스, Android)** 계획은 그대로 유효하다. 이 검토는 그 다음 확장의 전제 조건을 확정하는 것이며, 지금 코드에서 바꿔야 할 것은 없다 — 단, KMP 전환 비용이 커지기 전에(렌더러·Hub 모듈 추가 전) 4번 리팩터링을 하는 것이 경제적이다.

---

## 8. STT 축 — 기기 내 음성 인식이 되는가 (2026-08-20 추가)

> **`IR-12` ①-가의 산출이다.** `ACC-1`이 *"손을 쓸 수 없을 때는 음성"*으로 확정되고 인식 방식이 **STT**로 정해지면서 새로 서는 축이다. iOS 배경 실행 제약을 이 문서로 확인했던 것과 같은 자리다.
> **묻는 것은 하나다 — 원문 오디오를 기기 밖으로 내보내지 않고 한국어를 받아쓸 수 있는가.**

### 8.1 플랫폼별 사실

| 표면 | 기기 내 STT | 한국어 | 확인한 것 |
|---|---|---|---|
| **iOS** | `SpeechAnalyzer` + `SpeechTranscriber` (iOS 26~) — 전면 온디바이스, 로케일 자산을 시스템이 내려받아 관리 | **된다** — `SpeechTranscriber.supportedLocales`에 `ko_KR`이 있다 | 문서 |
| **Android** | `SpeechRecognizer.createOnDeviceSpeechRecognizer()` (API 31+), 가용성은 `isOnDeviceRecognitionAvailable()`로 먼저 묻는다. API 33+는 설치된 언어를 조회할 수 있다 | **기기에 달렸다** — 기본 설치 언어가 영어뿐인 경우가 흔하고 한국어는 언어팩을 받아야 한다 | 문서 |
| **웹** | Chrome 139+가 `SpeechRecognition.available({langs, processLocally})`와 `install()`로 **처음으로 공식 온디바이스 모드**를 냈다. 그 전에는 서버 경유가 기본이라 오프라인에서 동작하지 않았다 | 조회로만 알 수 있다 | **실측** |

### 8.2 웹 실측 — API 표면은 있다. 가용성은 여기서 못 잰다

이 저장소의 검증 컨테이너(Chromium 141)에서 확인했다.

| | |
|---|---|
| `SpeechRecognition` | 있다 |
| `SpeechRecognition.available()` · `install()` | 있다 |
| 인스턴스 `processLocally` | 있다 |
| `speechSynthesis` · `navigator.vibrate` | 둘 다 있다 — **출력 쪽은 웹에서도 갖춰져 있다** |

**`available({langs:['ko-KR'], processLocally:true})` 조회는 이 컨테이너에서 응답하지 않는다.** 모델 가용성 질의가 바깥으로 나가는 경로로 보이고, 이 환경은 그것이 막혀 있다. **"한국어 온디바이스가 안 된다"는 뜻이 아니라 "여기서는 못 잰다"는 뜻이다** — 그 구분을 남긴다.

### 8.3 그래서 `IR-13` ③은 여기서 끝낼 수 없다

지시는 *"기기 내 STT를 한국어로 실제로 돌린다 — iOS·Android 각각. **대상 사용자가 쓸 수 있는 수준인가**가 판정"*이다.

| | |
|---|---|
| **되는가**(API·로케일 존재) | 위 표까지가 답이다 |
| **쓸 수 있는 수준인가**(정확도) | **실기기와 실제 발화가 필요하다.** 이 세션에는 iOS·Android 기기가 없고 마이크도 없다 |

**둘을 섞지 않는다.** `ko_KR`이 지원 목록에 있다는 것과 손을 쓸 수 없는 사용자가 그것으로 일을 마칠 수 있다는 것은 다른 사실이고, **후자를 재지 않은 채 앞의 것으로 대신하면 그것이 `IR-13` ③이 철회한 바로 그 실수다.**

> `HandoffBudget`에 적어 둔 것과 같다 — *"순서가 반대가 되면 측정되지 않은 숫자가 기준이 된다."*

### 8.4 판정

| | |
|---|---|
| **iOS** | 로케일 지원이 확인됐다. **정확도 미측정** |
| **Android** | API는 있으나 **한국어 언어팩 존재가 기기별로 갈린다.** 없을 때 무엇을 하는지가 설계 항목이 된다(`nontouch-input.md` §4) |
| **웹** | 표면은 확인됐고 **가용성·정확도 미측정** |

**공통으로 남는 것:** 기기 내 STT가 **안 되는 기기**가 반드시 존재한다(구형 Android, 언어팩 미설치, 온디바이스 미지원 브라우저). 그 경우의 처리가 `ADR-1` 축 나(인식 위치)와 만난다.
