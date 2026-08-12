# SLIME 유동 UI 시스템 아키텍처 설계

**기준 문서:** `docs/slime-ui-proposal.md` (FICUS 제안서), `docs/slime-ui-proposal-review.md` (검토 의견)
**설계일:** 2026년 8월 3일
**적용 범위:** 1차 검증 디바이스군 — **워치 + 폴더블 + 스마트 글래스** (자동차·로봇·IoT는 어댑터 확장점만 정의)

## 1. 설계 목표와 비목표

### 목표

| # | 목표 | 검증 방법 |
|---|---|---|
| G1 | 동일 작업을 3개 디바이스군에서 의미 손실 없이 렌더링 | 의미 모델 출구 기준 (제안서 §단계별 출구 기준) |
| G2 | 디바이스 간 작업 인계 1초 이내 가시적 인계 | Continuity 통합 테스트 |
| G3 | 모든 자동 적응에 이유·되돌리기·고정 제공 | Explain/Undo/Pin 패턴 E2E 테스트 |
| G4 | 안전·접근성 규칙을 네트워크·모델과 무관하게 로컬 실행 | 오프라인 조건 테스트 |
| G5 | 에이전트가 UI 트리에 직접 접근할 수 없는 구조적 격리 | 계약 스키마 검증 + 코드 리뷰 게이트 |

### 비목표 (1차 범위 제외)

- 생성형 UI (2028년 이후, 제안서 로드맵 준수)
- 자동차·로봇 실제 제어 연결 (독립 안전 평가 전 금지)
- 롤러블·스트레처블 연속 Capability Model (스키마 확장점만 예약)
- 강화학습 기반 장기 개인화

## 2. 아키텍처 원칙

제안서의 하드 제약을 아키텍처 결정으로 번역한 것이다. 모든 설계 검토는 이 원칙 위반 여부를 먼저 확인한다.

| 원칙 | 아키텍처적 강제 수단 |
|---|---|
| **P1. Task Graph가 권위 상태** | 렌더러·에이전트는 Task Graph의 읽기 전용 뷰만 수신. 상태 변경은 `TaskEvent`로만 제출 |
| **P2. 에이전트는 UI를 만지지 않는다** | 에이전트 SDK에 UI API 자체가 없음. 출력 타입은 `UIIntentProposal` 하나 |
| **P3. Policy Gate는 결정적·로컬** | 정책은 선컴파일된 규칙 테이블로 각 디바이스에 배포. 평가에 모델·네트워크 호출 금지 |
| **P4. 우선순위 고정** | `Emergency > Legal·Safety > Accessibility > User Pin > Task Integrity > Privacy > Context Opt > Learned > Aesthetic` — Policy Engine의 평가 순서로 하드코딩 |
| **P5. 모든 자동 변경은 가역** | UI Plan 적용 전 스냅샷 필수. 스냅샷 없는 Plan은 렌더러가 거부 |
| **P6. 추정은 사실이 아니다** | ContextFact에 confidence·validUntil 필수 필드. 만료된 Fact를 읽으면 런타임 오류 |
| **P7. 계약은 버전 관리된 스키마** | 모든 메시지는 JSON Schema 검증 통과 필수. `specVersion` 없는 메시지는 버스에서 폐기 |

## 3. 시스템 구성

```mermaid
flowchart TB
    subgraph Device["디바이스 계층 (워치 · 폴더블 · 글래스)"]
        REN["Device Renderer<br/>(Compose / Wear Compose / Glimmer)"]
        LPG["Local Policy Gate<br/>(선컴파일 규칙)"]
        SEN["Sensor Adapter"]
        LST["Local State Store<br/>(Task Graph 캐시 + 스냅샷)"]
    end

    subgraph Hub["SLIME Hub (사용자당 1개, 폰 또는 클라우드)"]
        TG["Task Graph Service<br/>(권위 상태)"]
        CG["Capability Registry"]
        CX["Context Fusion"]
        VP["Variant Planner"]
        PE["Policy Engine<br/>(규칙 컴파일러 포함)"]
        CM["Continuity Manager"]
        EB["Event Bus (CloudEvents)"]
        AU["Audit Log"]
    end

    subgraph Agents["에이전트 계층 (Hub 외부 프로세스)"]
        OR["Intent Orchestrator"]
        DA["Domain Agents"]
        AF["Agent Fusion"]
    end

    SEN -->|"SensorEvent"| EB
    EB --> CX
    CX -->|"ContextFact"| VP
    TG -->|"TaskView (RO)"| VP
    CG --> VP
    PE -->|"컴파일된 규칙"| LPG
    PE --> VP

    OR -->|"TaskEvent"| TG
    DA --> AF
    AF -->|"UIIntentProposal"| VP

    VP -->|"UIPlan 후보"| PE
    PE -->|"승인된 UIPlan"| EB
    EB -->|"UIPlan"| REN
    REN -->|"RenderReport / UserOverride"| EB
    CM <--> TG
    CM -->|"ContinuityToken"| REN
    EB --> AU
    REN --> LST
    LPG --> REN
```

### 3.1 배치 결정: Hub 중심 (서버 권위) 모델

**결정:** Task Graph의 권위 사본은 사용자당 1개의 Hub(1차 프로토타입에서는 **폰 앱 내 서비스**)가 보유하고, 각 디바이스는 읽기 캐시 + 이벤트 제출 방식으로 동작한다.

**근거와 트레이드오프:**

| 대안 | 장점 | 단점 | 판정 |
|---|---|---|---|
| CRDT 전체 P2P 동기화 | 오프라인 병합 강력 | 의미 충돌(승인 이벤트 병합 등) 해소 복잡, 감사 어려움 | 기각 |
| 클라우드 권위 | 다계정·다허브 확장 용이 | 단일 실패점, 지연, 프라이버시(G4 위반 소지) | 2차 후보 |
| **폰 Hub 권위 + 디바이스 캐시** | 로컬 우선(G4), 워치·글래스는 어차피 폰 페어링 전제, 감사 단일 지점 | 폰 부재 시 기능 축소 | **채택** |

폰 부재 시 각 디바이스는 **Degraded Mode Shell**(제안서 패턴)로 동작한다: 로컬 캐시된 Task 뷰 + 로컬 Policy Gate만으로 읽기와 저위험 행동을 허용하고, 쓰기 이벤트는 큐잉 후 재접속 시 멱등키로 반영한다.

### 3.2 이벤트 버스

- 형식: **CloudEvents 1.0** JSON, 페이로드는 JSON Schema 검증.
- 전송: Hub 내부는 인프로세스 버스. 디바이스↔Hub는 **채널 추상화(봉투 스트림 인터페이스) 위에 플랫폼 어댑터**로 구현한다 — Android는 gRPC 양방향 스트림, 웹은 WebSocket(브라우저는 gRPC 양방향 스트림 미지원, `docs/platform-support-review.md` §4.2), Apple Watch는 Watch Connectivity. Wear Data Layer는 지연 보장이 없어 실시간 채널로 부적합하며 페어링·저전력 백업 채널로만 사용한다.
- 모든 이벤트 공통 필드: `id`(멱등키), `source`, `type`, `time`, `specversion`, `dataschema`, 그리고 확장 속성 `slimetaskid`, `slimestateversion`.

## 4. 핵심 데이터 모델

### 4.1 Task Graph

```json
{
  "specVersion": "slime.task-graph/1.0",
  "taskId": "msg.reply.7f3a",
  "version": 12,
  "intent": "replyToMessage",
  "risk": "low",
  "nodes": [
    { "nodeId": "n1", "kind": "review",  "state": "done" },
    { "nodeId": "n2", "kind": "compose", "state": "active",
      "requires": ["n1"], "payloadRef": "artifact://msg/draft/7f3a" },
    { "nodeId": "n3", "kind": "confirm", "state": "pending",
      "requires": ["n2"], "risk": "medium" }
  ],
  "owner": { "userId": "u1", "activeDevice": "device:foldable.a" },
  "accessibilityProfile": "user-default",
  "createdBy": "agent:orchestrator@1.3"
}
```

- `version`은 단조 증가. 모든 쓰기 이벤트는 `expectedVersion`을 포함하며 불일치 시 거부(오래된 상태 덮어쓰기 방지, 제안서 §인터페이스 계약).
- 노드 `kind`는 폐쇄 열거형(`review | compose | confirm | monitor | select | input`)으로 시작한다. 확장은 스키마 버전 업으로만.

### 4.2 Semantic Component (렌더링 단위)

제안서의 Semantic Interaction Unit을 그대로 채택하되, 1차 라이브러리는 **12개 패턴으로 고정**한다: Semantic Action, Glance Capsule, Progressive Reveal, Privacy Veil, Device Handoff, Split Attention Guard, Confidence Badge, Explain & Undo Chip, Degraded Mode Shell, 그리고 기본 구조 3종(List, Detail, StepFlow). Anchor Shift·Parallel Agent Tray·Emergency Invariant는 XR·멀티에이전트 단계로 이연.

컴포넌트 메타데이터 스키마는 제안서 §컴포넌트 메타데이터 예를 정규화한 것을 사용한다 (`componentId`, `semanticRole`, `adaptationCeiling`, `allowedModalities`, `forbiddenSurfaces`, `confirmationPolicy`, `accessibility` 필수).

### 4.3 Continuity Token (검토 의견 §7 보강)

장치 간 인계의 소유권·레이스를 해소하는 권위 토큰. **Continuity Manager만 발급·이전할 수 있다.**

```json
{
  "specVersion": "slime.continuity/1.0",
  "tokenId": "ct-01J8...",
  "taskId": "msg.reply.7f3a",
  "holder": "device:foldable.a",
  "grant": "interactive",
  "stateVersion": 12,
  "issuedAt": "2026-08-03T10:00:00+09:00",
  "leaseUntil": "2026-08-03T10:00:30+09:00",
  "handoff": {
    "from": "device:watch.a",
    "reason": "inputComplexityExceeded",
    "snapshotRef": "snapshot://task/7f3a/v12"
  }
}
```

**수명주기와 경합 규칙:**

1. `grant`는 `interactive`(입력 가능) / `observe`(표시만) 2단계. **한 작업의 `interactive` 토큰은 항상 정확히 1개.** 다른 장치는 자동으로 `observe`로 강등된다 — 중복 입력 레이스의 구조적 차단.
2. 토큰은 30초 리스(lease)로 발급되며 보유 장치가 하트비트로 갱신한다. 리스 만료 시 Continuity Manager가 회수하고 작업은 `suspended` 상태가 된다 — 장치 크래시·연결 단절 시의 소유권 미아 방지.
3. 인계 절차: 목적지 장치가 `HandoffRequest` 제출 → CM이 현 보유 장치에 `HandoffPrepare`(현재 입력 커밋 또는 폐기) → 스냅샷 생성 → 토큰 이전 → 목적지가 `stateVersion` 일치 확인 후 렌더링. 각 단계 타임아웃 300ms, 전체 1초 예산(G2).
4. 사용자가 두 장치에서 동시에 조작을 시도하면, `interactive` 미보유 장치는 입력을 로컬에서 즉시 차단하고 "폴더블에서 작업 중 — 여기로 가져오기" 액션을 제시한다(암묵 강탈 금지, 명시 요청만).

### 4.4 ContextFact

제안서 §맥락 판단의 신뢰도 모델 스키마를 그대로 채택. 추가 규칙:

- Context Fusion만이 Fact를 생성한다. 센서 어댑터는 원시 `SensorEvent`만 제출.
- `validUntil` 경과 후 접근은 라이브러리 수준에서 `StaleContextError`(P6).
- `sensitivity: behavioral|biometric|environmental|social` 등급별로 버스 구독 권한이 분리된다. Domain Agent는 기본적으로 `environmental`만 구독 가능.

### 4.5 UIPlan (Variant Planner → 렌더러)

```json
{
  "specVersion": "slime.ui-plan/1.0",
  "planId": "up-01J8...",
  "taskId": "msg.reply.7f3a",
  "basedOn": { "stateVersion": 12, "contextFacts": ["cf-91", "cf-94"] },
  "target": "device:watch.a",
  "components": [
    { "componentId": "msg.summary", "pattern": "GlanceCapsule", "density": "summary" },
    { "componentId": "msg.replyAction", "pattern": "SemanticAction",
      "implementation": "button", "actionId": "act.reply", "risk": "low" }
  ],
  "adaptation": {
    "trigger": "handoff:watch",
    "explanation": "손목에서는 요약과 답장 버튼만 표시합니다",
    "revertToken": "snapshot://task/7f3a/v12",
    "minHoldMs": 3000
  },
  "policyDecision": { "gateVersion": "pol-2026-08-01", "verdict": "allow", "auditRef": "au-…" }
}
```

렌더러는 `policyDecision`이 없거나 `revertToken`이 없는 Plan을 **무조건 거부**한다(P3, P5의 이중 방어 — Hub가 오작동해도 디바이스가 최후 방어선).

## 5. Policy Engine 설계

### 5.1 2단 구조: 컴파일러 + 평가기

- **컴파일러(Hub):** 정책 소스(선언형 YAML)를 디바이스별 규칙 테이블로 컴파일해 서명 후 배포. 정책 변경은 반드시 컴파일·배포를 거친다 — 런타임 정책 주입 경로 없음(모델 공급망 위협 대응).
- **평가기(Hub + 각 디바이스):** 규칙 테이블을 P4 우선순위 순서로 평가하는 순수 함수. 동일 입력 → 동일 출력, 평가 시간 상한 10ms.

```yaml
# 정책 소스 예 — 접근성 잠금
- id: acc.layout-stability
  tier: accessibility            # P4 우선순위 계층
  when:
    userSetting.layoutStabilityLock: true
    # 숫자 임계는 ">= n" / "<= n" 문자열, fact 경로는 fact.<kind>.value|confidence
  deny: [reposition, densityChange]
  allow: [contentUpdate]         # 한 규칙에 여러 효과 가능 — 대상 adaptation은 서로소
  explanation: "레이아웃 고정 설정이 켜져 있습니다"
```

### 5.2 판정 결과와 과차단 계측 (검토 의견 §8 반영)

판정은 `allow | deny | requireConfirmation` 3종이며, 모든 `deny`는 Audit Log에 `{규칙 id, 입력 Fact, 차단된 Plan}`을 기록한다. 사용자가 차단 직후 수동으로 동일 행동을 수행하면 **과차단 후보 이벤트**로 태깅한다 — "정당한 요청이 차단된 비율" KPI의 데이터 소스.

## 6. 런타임 흐름

### 6.1 적응 전환 (제안서 상태 머신의 구현 매핑)

```mermaid
sequenceDiagram
    participant S as Sensor Adapter
    participant CX as Context Fusion
    participant VP as Variant Planner
    participant PE as Policy Engine
    participant R as Renderer

    S->>CX: SensorEvent (IMU, 걷기 패턴)
    CX->>CX: 신뢰도 계산 + 히스테리시스<br/>(2.5s 지속, conf 0.86)
    CX->>VP: ContextFact(walking)
    VP->>VP: 현 UIPlan 유지 비용 vs 전환 비용 평가
    VP->>PE: UIPlan 후보 (음성 모달리티 전환)
    PE->>PE: 규칙 평가 (10ms 내, 로컬)
    alt 저위험·가역
        PE->>R: UIPlan (Apply)
        R->>R: 스냅샷 저장 → 원자적 교체
        R-->>VP: RenderReport + Explain&Undo 칩 3초 노출
    else 중·고위험
        PE->>R: UIPlan (Propose)
        R->>R: 사용자 승인 대기 (타임아웃 시 현상 유지)
    end
```

히스테리시스 파라미터는 Fact 유형별로 Context Fusion에 선언한다: `minDurationMs`, `enterThreshold` / `exitThreshold`(상·하향 분리), `cooldownMs`(동일 유형 재전환 금지 시간). 초기값은 제안서 성능 예산 표를 따르고 파일럿에서 보정한다.

### 6.2 디바이스 핸드오프 (워치 → 폴더블)

```mermaid
sequenceDiagram
    participant W as 워치 Renderer
    participant CM as Continuity Manager
    participant TG as Task Graph
    participant F as 폴더블 Renderer

    F->>CM: HandoffRequest(taskId, target=foldable.a)
    CM->>W: HandoffPrepare (300ms 타임아웃)
    W->>TG: 미커밋 입력 커밋 (expectedVersion=12)
    TG-->>CM: version=13, snapshot 생성
    CM->>CM: interactive 토큰 이전<br/>watch → foldable, 워치는 observe 강등
    CM->>F: ContinuityToken(v13) + snapshotRef
    F->>F: stateVersion 일치 확인 → 렌더링
    F-->>W: (버스 경유) 워치는 "폴더블에서 계속" 표시
    Note over W,F: 전체 예산 1초. 실패 시 토큰은 원 보유자에 잔류,<br/>폴더블에 재시도 UI 표시
```

## 7. 기술 스택 (1차 프로토타입, 검토 의견 §4 반영)

| 계층 | 선택 | 근거 |
|---|---|---|
| Hub 코어 (Task/Context/Policy/Variant/Continuity) | **Kotlin Multiplatform 라이브러리** | 1차 Hub는 Android 폰 앱 내 서비스. KMP로 작성해 추후 클라우드(JVM)·데스크톱 이전 시 재사용 |
| 폴더블 렌더러 | Jetpack Compose + WindowSizeClass + 힌지 API | 플랫폼 가드레일 우선(제안서 권장) |
| 워치 렌더러 | Wear Compose + Tiles | 글랜서블·짧은 상호작용 패턴 기본 제공 |
| 글래스 렌더러 | Android XR / Compose Glimmer (M4부터) | 1~3개월차는 워치·폴더블 우선, 글래스는 스텁 어댑터 |
| 디바이스↔Hub 채널 | 채널 추상화 + 플랫폼 어댑터 (Android: gRPC 스트림, 웹: WebSocket, Wear Data Layer는 백업) | 실시간성 + 저전력 폴백 + 브라우저 호환 (§3.2) |
| 계약 | JSON Schema 2020-12, CloudEvents 1.0 | 제안서 권장. 스키마는 `contracts/` 디렉터리에서 단일 소스 관리, 코드 생성 |
| 에이전트 실행 | Hub 외부 프로세스, gRPC로 Proposal 제출 | P2 구조적 격리 — 같은 프로세스에 두지 않음 |
| 로컬 저장 | SQLite (Task 캐시·스냅샷·이벤트 큐) | 단순·검증됨 |
| 감사 로그 | 앱렌드 온리 JSONL + 일일 서명 | 결정 입력·정책·후보·결과 기록(제안서 위협 모델) |

**모델 사용 원칙:** 1차 프로토타입에는 LLM 추론 경로가 없다(조건 C: 유동형-규칙). 모델 훅은 Variant Planner의 후보 생성 인터페이스에만 예약해 두고 실제 연결은 검증 단계(조건 D) 이후에 한다.

## 8. 저장소·모듈 구조

```
slime/
├── contracts/            # JSON Schema 단일 소스 (ui-plan, intent-proposal, continuity, events)
├── core/                 # KMP: task-graph, context-fusion, policy-engine, variant-planner, continuity
├── hub-android/          # Hub 서비스 (폰 앱)
├── renderer-foldable/    # Compose 렌더러
├── renderer-wear/        # Wear Compose 렌더러
├── renderer-glasses/     # M4+ 스텁
├── renderer-web/         # Kotlin/JS 렌더러 + WebSocket 채널 어댑터
├── hub-dev/              # 개발용 Hub 하네스 (Ktor WebSocket) — hub-android의 대역
├── agents/               # 에이전트 SDK + 샘플 Domain Agent (일정·메시지)
├── testkit/              # 시나리오 시뮬레이터 (센서 리플레이, 접근성 회귀, 정책 골든 테스트)
└── docs/
```

CI 게이트: (1) 계약 스키마 하위 호환 검사, (2) 정책 골든 테스트(입력→판정 스냅샷), (3) 접근성 의미 트리 회귀 테스트, (4) 핸드오프 E2E 1초 예산 테스트.

현재 상태 (`.github/workflows/ci.yml`):

| 게이트 | 상태 |
|---|---|
| (1) 계약 하위 호환 | `contracts/compat.py` — 기준선 ref와 구조 비교. 검사기 자체 검증 포함 |
| (2) 정책 골든 | `PolicyGoldenTest` |
| (3) 접근성 의미 회귀 | **부분** — `PlanGuard`가 이름 없는 행동을 거부하고 `HtmlRendererTest`가 aria 산출을 고정하지만, 의미 트리 스냅샷 비교는 없다 |
| (4) 핸드오프 1초 예산 | **없음 — 의도적으로 없다.** 1초·300ms는 제안서 출처이고 실기기 측정 근거가 없다. **실측 전의 수치는 목표값이지 게이트가 아니다** — 측정이 이 수를 부정하면 수를 고친 뒤 게이트를 넣는다. 값은 `HandoffBudget`에 있고 전송 계층이 강제한다 (질의 회신 Q3) |

브라우저 종단 검증(`e2e/channel.mjs`)이 별도 job으로 돈다 — 번들·타이머·DOM 배선은 단위 테스트가 덮지 못하고 함께 조용히 실패한다.

## 9. 첫 3개월 구현 계획 (2026-08 ~ 2026-10)

**M3 데모 시나리오(성공 기준):** 워치에서 메시지 알림 확인(Glance Capsule) → "답장" 선택 → 폴더블로 핸드오프(1초 내) → 작성·전송 → 걷기 감지 시 폴더블 UI가 요약 모드로 전환되며 Explain & Undo 칩 표시 → Undo로 복귀.

| 월 | 산출물 | 검증 |
|---|---|---|
| M1 | `contracts/` 스키마 v1 (TaskGraph, UIPlan, ContinuityToken, ContextFact, IntentProposal) + core의 task-graph·policy-engine (인메모리) | 스키마 검증 테스트, 정책 골든 테스트 20케이스 |
| M2 | Hub 서비스 + 폴더블·워치 렌더러 (컴포넌트 12패턴 중 6개: GlanceCapsule, SemanticAction, List, Detail, StepFlow, Explain&Undo) | 단일 장치에서 Task 렌더링·상태 전이 E2E |
| M3 | Continuity Manager + 핸드오프 + Context Fusion(걷기·손 가용성 2종 Fact) + 데모 시나리오 완주 | 핸드오프 1초 예산, 히스테리시스 전환 테스트, 데모 시연 |

## 10. 열린 결정 사항 (ADR 필요)

| # | 결정 사항 | 기한 | 비고 |
|---|---|---|---|
| ADR-1 | Hub 배치 | **구조 결정 (2026-08-10)** | **iOS 포함으로 클라우드 Hub가 1차 승격.** 다만 **사용자당 Hub는 항상 하나다** — 폰 Hub와 클라우드 Hub는 동시 운용이 아니라 **계정 단위 택일**이고 옮기는 것은 명시적 이전이다. 단일 권위 불변조건이 사용자 단위로 유지되므로 멀티 Hub 정책도 선출 프로토콜도 필요 없다. 남은 것은 시점(신호: society S-5 배포)과 slime 자체 인스턴스 운영 주체(iOS 단독 사용자 수용과 함께 결정) |
| ADR-2 | 글래스 렌더러의 Glimmer vs 자체 최소 렌더러 | M3 말 | Android XR SDK 성숙도 재평가 |
| ~~ADR-3~~ | ~~스냅샷 보존 기간·용량 정책~~ | **닫힘 (2026-08-10)** | 초안은 `min(24시간, 세션 수명)`(`DraftCheckpoint.MAX_RETENTION_MS`). 일반 스냅샷은 **작업 종료 시 삭제** — 되돌리기의 존재 이유가 "자동 변경이 마음에 안 들 때"이고 작업이 끝나면 그 대상 화면이 사라지므로, 보존 기간도 용량 정책도 필요 없다. 직전 하나만 유지한다 |
| ADR-4 | 에이전트 trustTier별 버스 구독 범위 세분화 | M2 | ContextFact sensitivity와 교차 설계 |
| ADR-5 | 오버라이드율·과차단율의 목표 임계값 | 파일럿 후 | 검토 의견 §3 — 측정 후 설정 |
| ADR-6 | 디바이스↔Hub 전송: WebSocket 단일화 vs 플랫폼별 어댑터 유지 | Android 렌더러 착수 전 | 공통 기반(`EnvelopeChannel` + `EnvelopeCodec`)은 구현 완료 — 두 선택지가 공유하므로 결정을 미뤄도 상위 코드는 불변. 웹은 WebSocket 어댑터로 동작 중 |
| ~~ADR-7~~ | ~~웹 표면의 역할 제한~~ | **닫힘 (2026-08-04)** | **interactive를 허용한다.** 백그라운드 탭 문제는 리스 설계가 이미 다루는 상황이었다 — 하트비트가 끊기면 소유권이 회수되고, 회수 전에 초안이 체크포인트된다. 근거는 [회신 §1](society-ui-requirements-answer.md), 검증은 `e2e/channel.mjs` |
