# society → slime UI 요청서 v0.2

> **문서 지위:** society가 slime에 요청하는 사항. `society/docs/society-develop-proposal.md`(F6·M1 로드맵)와 `society/docs/society-architecture.md`(I-1, D-4)에서 파생했다. **확정 사양이 아니라 요청이며**, society 미결 대장의 "전체 저장소 확정 시점 전 임의 확정 금지" 규정에 따라 slime의 회신과 양측 합의로 확정한다.
> **기준일:** 2026-08-04, Asia/Seoul
> **대응 문서:** [아키텍처](slime-architecture.md) · [계약 스키마](../contracts/README.md) · [UI 기획](slime-ui-proposal.md)

| 판 | 변경 |
|---|---|
| v0.1 | 최초 작성 — 문서(`slime-ui-proposal.md`) 기준 |
| v0.2 | **구현 기준으로 재작성.** `contracts/` v1 스키마·`core`·`renderer-web`·`hub-dev`가 들어오면서 v0.1 요청 5건 중 4건이 해소되거나 성격이 바뀌었다. 대신 Hub 배치(ADR-1)와 웹 표면 역할(ADR-7)이 society의 실제 차단 지점으로 드러났다 |

---

## 0. v0.1에서 해소된 것

v0.1은 문서만 있던 시점에 작성했다. 구현이 들어오면서 아래는 **요청할 필요가 없어졌다.**

| v0.1 요청 | 상태 | 근거 |
|---|---|---|
| 1. 계약 확정 | **해소** | `contracts/` v1 스키마 8종 + 버전 규칙(minor 하위호환·major는 `v2/` 분리) + `validate.py` + CI 하위 호환 검사. society D-4는 `slime.ui-intent/1.0` 고정으로 닫을 수 있다 |
| 3. 고위험 `adaptationCeiling` | **해소** | `semantic-component.schema.json`의 `allOf`가 `semanticRole`이 `^highRisk`인 컴포넌트에 `adaptationCeiling ∈ {fixed, responsive, adaptive}`를 **스키마 수준에서 강제**한다. society는 역할 이름을 `highRisk*`로 짓기만 하면 된다 |
| 4. 웹·데스크톱 표면 | **해소** | `common.schema.json`의 `surface` 열거형에 `web` 포함. `renderer-web`(HtmlRenderer·WebSocketChannel) 구현됨. `hub-dev`로 실채널 연결까지 확인 가능 |
| 5-③ 장치별 step-up | **부분 해소** | `semantic-component.schema.json`의 `confirmationPolicy.biometric`으로 표현 가능. 남은 것은 §5의 주체 문제 |

**추가로 확인된 정합성 두 가지.**

- `ui-intent-proposal.schema.json`의 `semanticComponents[].contentRef`가 `artifactRef`다. **콘텐츠 본문이 계약에 실리지 않고 참조만 오간다** — society 불변 조건 I-2("회원 저장소의 도메인 데이터를 복제·집중 저장하지 않는다. 참조와 계약 이벤트만")와 정확히 일치한다.
- 이벤트 버스가 **CloudEvents 1.0** JSON이고 공통 필드에 `id`(멱등키)·`source`·`dataschema`를 둔다. society Federation Bus의 봉투 규약을 여기에 맞출 수 있다.

---

## 1. society는 계약상 어디에 서는가

**가장 근본적인 미확정 사항이다.** 아래 요청 전부가 여기에 종속된다.

`ui-intent-proposal.schema.json`은 "**에이전트**가 제출하는 유일한 UI 관련 출력"이고, `agent.{id, version, trustTier}`가 필수다. `trustTier`는 `system | domain | community` 열거형이다.

society는 에이전트가 아니라 **연합 계층**이다. 채널·메시지·파티 생애주기를 소유하고, 그 안에 mentor·afo·ethos가 에이전트로 참여한다. 그럼에도 slime에 UI를 내보내려면 `UIIntentProposal`을 제출해야 하고, 그러려면 `agent` 신원을 가져야 한다.

**요청:**

1. society가 `UIIntentProposal` 제출자로 등록되는 것이 맞는지 확인해 달라. 아니라면 대안 경로를 알려 달라.
2. 맞다면 `trustTier`를 무엇으로 둘지 정해 달라. society 판단으로는 `system`(플랫폼 표면 전체를 담당)이 맞아 보이나, slime의 `trustTier` 정의와 ADR-4(trustTier별 버스 구독 범위)의 방향에 따라 달라진다.
3. society 안에서 대화하는 mentor·afo·ethos의 Proposal과 society 자신의 Proposal이 **구분되어야 한다.** society가 중개해 대신 제출하는지, 각 에이전트가 자기 신원으로 직접 제출하는지 결정이 필요하다.

**society 측 선호:** 각 에이전트가 자기 신원(`agent.id = mentor` 등)으로 직접 제출하는 쪽이다. society 아키텍처가 "society는 에이전트의 내부 상태를 갖지 않는다"(F3)를 규정하고, slime P2가 에이전트를 Hub 외부 프로세스로 격리하는 것과도 맞는다. 다만 society Agent Gateway가 mentor행 요청에 **비식별 변환**을 수행해야 하므로(F3), 요청 경로와 응답 경로가 갈릴 수 있다.

---

## 2. 최대 쟁점 — Hub 배치와 다중 사용자 (ADR-1)

### 2.1 구조적 불일치

| slime 현재 결정 | society 요구 |
|---|---|
| §3.1 — **Hub는 사용자당 1개**, 1차 프로토타입은 **폰 앱 내 서비스**. 클라우드 권위는 "2차 후보"(기각 사유: 단일 실패점·지연·프라이버시 G4) | 채널은 **본질적으로 다중 사용자 공유 상태**다. C1 파티 채널에 여러 사람이 동시에 있고, C2는 파티 간, C4는 길드 단위 상설 채널이다 |
| `hub-dev/README.md` — "프로덕션 Hub(`hub-android`)의 대역이며 **인증·영속화·다중 사용자는 없다**" | society는 서버 배포되는 웹 서비스다. 사용자가 각자 폰 Hub를 띄워야 채널을 볼 수 있다면 제품이 성립하지 않는다 |
| P1 — **Task Graph가 권위 상태** | 채널·메시지·전이의 권위는 society 서버다(append-only 감사 증적, F1) |

### 2.2 society가 제안하는 해석

**두 권위는 충돌하지 않는다 — 층이 다르기 때문이다.**

- slime Task Graph = **한 사용자의 작업 진행 상태** ("이 채널에서 답장을 쓰는 중")
- society 채널 상태 = **다중 사용자 도메인 상태** ("파티가 `Contracting`이고 메시지가 141개")

society 채널 내용은 Task가 아니라 **`contentRef`로 참조되는 artifact**로 다루면 P1을 위반하지 않는다. §0에서 확인한 대로 `contentRef`가 `artifactRef`이므로 이 해석은 계약과 이미 정합한다.

**요청:** 이 해석이 맞는지 확인해 달라. 맞다면 society 채널을 artifact 네임스페이스(예: `artifact://society/channel/{id}`)로 등록하는 규약이 필요하다.

### 2.3 그래도 남는 것 — 클라우드 Hub

해석이 맞아도 **Hub가 폰에만 있으면 society는 성립하지 않는다.** 사용자가 웹 브라우저로 society 채널에 접속하는 경로에서, Hub는 서버 측에 있어야 한다.

ADR-1이 "Hub의 클라우드 이전 시점"을 열어 두었고 iOS 지원을 계기로 잡고 있다. **society는 그 계기의 다른 축이 될 수 있다** — iOS가 아니라 "다중 사용자 웹 서비스"라는 요구로.

**요청:** ADR-1 논의에 society의 요구를 입력으로 포함해 달라. 구체적으로는 다음 중 어느 것이 slime의 방향인지 알려 달라.

| 선택 | society 영향 |
|---|---|
| **A.** 클라우드 Hub를 society용으로 별도 배치(사용자당 1 인스턴스 또는 멀티테넌트) | society가 그 Hub를 호스팅. 가장 명확하나 slime의 G4(로컬 우선) 완화가 필요 |
| **B.** society가 Hub를 거치지 않고 렌더러에 직접 UIPlan을 공급 | P3·P5(정책 게이트) 우회가 되어 **권하지 않는다** |
| **C.** society가 자체 Hub 구현을 갖는다(`core` 재사용) | `core`가 Kotlin Multiplatform이라 JVM 서버에서 재사용 가능. 정책 게이트·PlanGuard를 그대로 상속 |

**society 측 선호는 C다.** `core`의 `TaskGraphService`·`PolicyEngine`·`VariantPlanner`·`ContinuityManager`가 JVM에서 동작하므로, society 서버가 이들을 라이브러리로 안고 Hub 역할을 하면 slime의 정책·계약을 우회하지 않으면서 다중 사용자를 서빙할 수 있다. **다만 이는 slime의 배치 결정을 바꾸는 일이므로 slime 판단이 우선한다.**

---

## 3. ADR-7 — 웹 표면이 interactive를 가질 수 있는가

**society에 가장 직접적인 차단 지점이다.**

> ADR-7: 웹 표면의 역할 제한 — **observe 전용 vs interactive 허용**(웹의 리스 보유 여부). 기한: 웹 렌더러 착수 전. 비고: 브라우저 백그라운드 탭은 하트비트 유지 불가

society의 웹 표면은 **읽기 전용일 수 없다.** 메시지 작성(F1), 전이 명령 제안·합의(F2), 모집 응모(F4), 상호평가 제출(F2)이 전부 입력이다. `renderer-web/Main.kt`의 `ClientState.grant` 기본값이 `observe`이고 `observing` 토글이 실제 인계를 수행하는 것을 보면, 현재 구현은 두 모드를 다 다룰 수 있는 상태로 보인다.

**요청: 웹에 interactive 허용을 검토해 달라.** society가 감수할 수 있는 조건을 함께 제시한다.

- 백그라운드 탭에서 리스가 만료되어 `observe`로 강등되는 것은 **수용 가능하다.** 사용자가 탭으로 돌아와 "가져오기"를 누르는 흐름은 메신저에서 자연스럽다.
- 다만 강등 시점에 **작성 중이던 입력이 유실되지 않아야 한다.** `handoff.snapshotRef`와 `focusComponentId`가 이미 있으므로 표현은 가능해 보인다.

**대안이 필요한 경우:** 웹이 끝까지 observe 전용이라면 society는 출시 표면을 웹으로 삼을 수 없고, society 로드맵의 "개발용 최소 웹 뷰"가 사실상 영구화된다. 이는 I-1(자체 UI 금지)과 정면으로 어긋나므로 **society 아키텍처 재검토가 필요해진다.** 그 경우 미리 알려 달라.

---

## 4. 채널 semanticRole 등록

v0.1의 컴포넌트 초안을 실제 스키마 기준으로 다시 쓴다.

`ui-intent-proposal.schema.json`의 `semanticComponents[]`는 `role`(자유 문자열)·`contentRef`·`risk`·`privacy`를 **필수**로 갖는다. 실제 컴포넌트 정의는 `semantic-component.schema.json`의 라이브러리에 둔다.

| 제안 `semanticRole` | 용도 | `risk` | `privacy` | 대응 slime 컴포넌트(M2 6종) |
|---|---|---|---|---|
| `channelList` | 채널 목록(C1~C4) | `low` | `personal` | List |
| `messageThread` | 메시지 스트림(append-only) | `low` | `personal` | Detail |
| `messageCompose` | 작성 | `low` | `personal` | SemanticAction |
| `systemNotice` | 상태 전이·참여자 변동 | `low` | `personal` | List |
| `agentResponse` | 에이전트 응답 | `low` | `personal` | Detail + **Confidence Badge** |
| `transitionProposal` | 전이 제안 | `medium` | `personal` | StepFlow |
| **`highRiskTransitionConfirm`** | 전이 합의 | `high` | `personal` | SemanticAction |
| **`highRiskSettlementConfirm`** | 정산 확인 | `high` | `sensitive` | SemanticAction |
| `recruitPost` / `recruitApply` | C4 모집·응모 | `low` | `personal` | StepFlow |
| `evaluationForm` | 상호평가(비공개) | `medium` | `sensitive` | StepFlow |

**`highRisk` 접두를 쓴 두 역할은 스키마가 자동으로 `adaptationCeiling ≤ adaptive`를 강제한다**(§0). society는 여기에 더해 `highRiskSettlementConfirm`을 **`fixed`**로 고정하기를 요청한다 — 정산 확인은 표현이 바뀌면 안 된다.

**에이전트 응답의 Confidence Badge를 생략 불가로 요청한다.** society F3이 "에이전트 메시지에는 근거·신뢰 표기를 포함한다"를 요구하고, `ui-intent-proposal`에 이미 `confidence`가 필수 필드로 있다. 렌더러가 이 값을 반드시 표시하도록 고정해 달라.

**질문:** `semanticRole` 명명 규약이 있는가? society가 `society.*` 접두를 쓸지, 위처럼 접두 없이 쓸지 알려 달라. `^highRisk` 패턴 매칭이 있으므로 접두를 붙이면 규칙이 깨진다(`society.highRisk*`는 `^highRisk`에 매칭되지 않는다).

---

## 5. ContinuityToken에 주체(subject)가 없다

`continuity-token.schema.json`을 읽은 결과다.

```
holder: deviceRef      ← 장치
grant: interactive | observe
taskId, stateVersion, leaseUntil, handoff{from, reason, snapshotRef, focusComponentId}
```

**사용자·주체를 가리키는 필드가 없다.** 스키마 설명이 "한 작업의 interactive 토큰은 항상 정확히 1개"라고 하는데, 이는 **단일 사용자 Hub 전제**에서 성립하는 규칙이다(§2의 배치 결정과 일관된다).

society C1 채널은 여러 사람이 동시에 본다. "이 작업의 interactive 토큰 하나"가 채널 전체에 하나인지, 사용자별로 하나인지가 정의되지 않았다.

**요청:**

1. 다중 사용자 맥락에서 토큰의 유일성 범위를 정의해 달라 — `(taskId)` 단위인가 `(taskId, subject)` 단위인가.
2. 그 정의가 `(taskId, subject)`라면 토큰에 주체 참조가 필요하다. **어떤 형태의 식별자를 쓸지 알려 달라.**

**배경 — 생태계 계정 설계와의 연결.** CHOFAM 생태계는 발급자(IdP)를 독립시키고 각 제품이 `(issuer, sub)` → 내부 `user_id` 매핑을 갖는 방향으로 검토 중이다. slime이 토큰에 주체를 넣는다면 **원시 `sub`가 아니라 안정 식별자**를 받는 형태가 바람직하다. 세션(인증 상태)과 Continuity Token(작업 연속성)은 생명주기가 다르므로 — 후자가 `leaseUntil`까지 살아 있어도 전자가 만료될 수 있다 — 두 토큰의 관계 정의도 함께 필요하다.

---

## 6. 인증 표면 — 구조로 이미 방어된 것으로 보인다

v0.1의 요청("인증 UI를 에이전트 제안 경로에서 분리해 달라")은 **현 구조에서 이미 성립하는 것으로 읽힌다.** 확인만 요청한다.

- P2 — 에이전트 SDK에 UI API가 없고 출력 타입은 `UIIntentProposal` 하나
- `ui-plan.schema.json` — 렌더러는 `policyDecision` 또는 `adaptation.revertToken`이 없는 Plan을 **무조건 거부**(P3·P5 이중 방어)
- Policy Engine이 선컴파일된 규칙 테이블로 판정

즉 에이전트가 임의 로그인 화면을 그리는 경로가 구조적으로 없다. **확인 요청:** 로그인·계정 컴포넌트를 `semantic-component` 라이브러리에 두되 **에이전트 Proposal로는 요청할 수 없는 플랫폼 전용 역할**로 지정하는 것이 가능한가?

---

## 7. society가 요청하지 않는 것

slime 범위가 넓어지지 않도록 명시한다. **society MVP에 필요 없다.**

| 항목 | 사유 |
|---|---|
| 글래스·XR 렌더러 | 채널 렌더링에 불필요. slime 자체 로드맵으로 |
| IoT·로봇·자동차 어댑터 | 동일 |
| 생성형 UI (`adaptationCeiling: generative`) | society는 고정 컴포넌트로 충분. §4의 고위험 요구와 충돌 소지 |
| 다중감각 모달리티 | `slime-human-interface.md` 연구 트랙 소관 |
| 감정·주의 추정 | society는 요구하지 않는다. 규제 위험만 늘어난다 |
| 워치 글랜스 | **M1에는 불필요.** society F6이 "워치 글랜스(알림·승인)"를 첫 검증 표면에 포함했으나, M1(사람만·C1) 검증에는 웹만으로 충분하다 |

---

## 8. 우선순위

| 순위 | 항목 | 차단하는 것 |
|---|---|---|
| 1 | **§3 ADR-7 — 웹 interactive 허용 여부** | society 출시 표면 전체. 부정이면 society 아키텍처 I-1 재검토 |
| 2 | **§2 ADR-1 — Hub 배치·다중 사용자** | society 제품 성립 자체 |
| 3 | §1 society의 계약상 지위 | 아래 전부 |
| 4 | §4 채널 semanticRole 등록 | society M1 출시 |
| 5 | §5 ContinuityToken 주체 | 다중 사용자 동시 접속 |
| 6 | §6 인증 표면 확인 | society가 진입점을 맡는 시점 |

**1·2가 부정적으로 결론 나면 society는 slime을 출시 표면으로 쓸 수 없고, I-1을 포함한 아키텍처 재검토가 필요하다.** 그 경우 조기에 알려 주는 것이 양쪽 모두에 이롭다.

---

## 9. slime에 묻는 것

| # | 질문 | 관련 |
|---|---|---|
| 1 | 웹 표면에 interactive를 허용할 것인가 (ADR-7) | §3 |
| 2 | 다중 사용자 서비스를 위한 Hub 배치는 A·B·C 중 무엇인가 (ADR-1) | §2.3 |
| 3 | society 채널을 `artifactRef` 네임스페이스로 다루는 해석이 맞는가 | §2.2 |
| 4 | society의 `agent.trustTier`는 무엇인가. 에이전트별 직접 제출과 society 중개 중 어느 쪽인가 | §1 |
| 5 | `semanticRole` 명명 규약 — `society.*` 접두 사용 가부 (`^highRisk` 패턴과의 충돌) | §4 |
| 6 | ContinuityToken 유일성 범위와 주체 식별자 형태 | §5 |
| 7 | 로그인·계정 역할을 에이전트 제안 불가로 지정할 수 있는가 | §6 |

---

## 부록 — 근거

| 주장 | 근거 |
|---|---|
| 계약 v1 스키마·버전 규칙 | `contracts/README.md` |
| 고위험 `adaptationCeiling` 강제 | `contracts/semantic-component.schema.json` `allOf` 절 |
| `web` surface 지원 | `contracts/common.schema.json` `$defs.surface`, `renderer-web/` |
| `contentRef`가 artifact 참조 | `contracts/ui-intent-proposal.schema.json` |
| CloudEvents 1.0 버스 | `docs/slime-architecture.md` §3.2 |
| Hub는 사용자당 1개·폰 권위 | 같은 문서 §3.1 |
| hub-dev에 인증·다중 사용자 없음 | `hub-dev/README.md` |
| P1·P2·P3·P5·P7 | `docs/slime-architecture.md` §2 |
| ADR-1·ADR-7 | 같은 문서 §10 |
| M2 컴포넌트 6종 | 같은 문서 §9 |
| ContinuityToken 필드 | `contracts/continuity-token.schema.json` |
| society I-1·I-2 | `society/docs/society-architecture.md` §1 |
| society F1·F2·F3·F4·F6 | `society/docs/society-develop-proposal.md` §4 |
