# society → slime UI 요청서 v0.1

> **문서 지위:** society가 slime에 요청하는 사항을 정리한 문서. `society/docs/society-develop-proposal.md`(F6·M1 로드맵)와 `society/docs/society-architecture.md`(I-1, D-4)에서 파생했다. **확정 사양이 아니라 요청이며**, society 미결 대장의 "전체 저장소 확정 시점 전 임의 확정 금지" 규정에 따라 slime의 회신과 양측 합의로 확정한다.
> **기준일:** 2026-08-04, Asia/Seoul
> **대응 문서:** [slime UI 기획](slime-ui-proposal.md) — 본 요청은 그 계약·컴포넌트 모델을 전제로 한다.

| 판 | 변경 |
|---|---|
| v0.1 | 최초 작성 — 계약 확정 요청, 채널 컴포넌트 초안, 웹·데스크톱 표면 요청, 계정 표면 요구 |

---

## 1. 배경 — society가 slime에 의존하는 이유

society 아키텍처 불변 조건 I-1이 다음을 규정한다.

> **society는 자체 UI를 만들지 않는다. 모든 사용자 표면은 slime의 UI 계약(`UI Intent Proposal`)으로 노출한다. society 코어는 headless다.**

따라서 society의 사용자 표면 전부 — 채널·메시지·전이 명령, 그리고 **로그인·계정 화면까지** — 가 slime을 통해 나온다. society 미결 대장 D-4(slime UI 계약 버전)가 이 의존을 명시하고 있고, M1(메시징 코어) 로드맵에 "slime UI(F6)는 M1부터 병행"으로 적혀 있다.

**society 측 완화 장치:** society 로드맵은 "slime 계약 미확정 구간에서는 **개발용 최소 웹 뷰로 대체할 수 있다**(출시 표면은 slime)"를 이미 허용한다. 즉 **society 개발은 slime을 기다리지 않지만, 출시 표면은 slime이어야 한다.** 본 요청서는 그 출시 표면을 위한 것이다.

---

## 2. 요청 사항

### 요청 1 — `slime.ui-intent/1.0` 계약을 확정해 달라

[slime UI 기획](slime-ui-proposal.md) "인터페이스 계약"에 JSON 스펙 전문이 이미 있다. society가 필요한 것은 **새 설계가 아니라 그 스펙을 버전 고정하는 행위**다.

- society D-4(slime UI 계약 버전 확정)가 이 확정만 기다린다.
- society D-10(에이전트 신원·버전 레지스트리)도 계약의 `agent.id/version/trustTier`에 대응하도록 설계돼 있어 함께 풀린다.
- 확정 시 **변경 정책**(호환 파괴 시 버전 증가 규칙)을 함께 명시해 달라 — society는 계약 위에 채널·전이 표현을 얹으므로 무단 변경에 취약하다.

**우선순위: 최우선.** 아래 요청 2~5가 전부 이것에 종속된다.

### 요청 2 — 채널·메시지 Semantic Component 정의

society의 데이터 모델(`CHANNEL`, `CHANNEL_MEMBER`, `MESSAGE`, `TRANSITION_EVENT`)과 채널 유형 C1~C4를 slime Semantic Component로 표현해야 한다. **아래는 society가 제안하는 초안이며, 명명·구조는 slime 규약에 맞춰 조정해 달라.**

| 제안 `componentId` | 용도 | 제안 `semanticRole` | 대응하는 slime 패턴 |
|---|---|---|---|
| `society.channel.list` | 채널 목록(C1~C4 구분 표기) | `navigationList` | — |
| `society.channel.thread` | 메시지 스트림(append-only) | `messageStream` | Progressive Reveal |
| `society.message.compose` | 메시지 작성 | `textEntry` | — |
| `society.message.system` | 상태 전이·참여자 변동 알림 | `systemNotice` | — |
| `society.message.agent` | 에이전트 응답 | `agentResponse` | **Confidence Badge**(필수, 아래) |
| `society.transition.propose` | 전이 제안 | `stateProposal` | Semantic Action |
| `society.transition.confirm` | 전이 합의 | **`highRiskConfirmation`** | 아래 고위험 규칙 |
| `society.settlement.confirm` | 정산 내역 확인 | **`highRiskConfirmation`** | 아래 고위험 규칙 |
| `society.recruit.post` / `.apply` | C4 모집 공고·응모 | `formEntry` | — |
| `society.evaluation.form` | 상호평가(비공개) | `privateForm` | **Privacy Veil** |

**에이전트 메시지에 Confidence Badge를 필수로 요청한다.** society F3이 "에이전트 메시지에는 근거·신뢰 표기를 포함한다(각 저장소의 기존 규율 준수)"를 요구하고, mentor·ethos·afo가 각자 근거·신뢰 등급을 산출한다. slime의 Confidence Badge 패턴("추정과 사실 구분", "낮은 신뢰도에서 실행 차단")이 정확히 대응하므로, `society.message.agent`에서 이 표기를 **생략 불가**로 고정해 달라.

**Privacy Veil이 필요한 지점을 명시한다.** C1 파티 채널에는 afo가 산출한 **정산 내역**이 게시되고 상호평가가 비공개로 수집된다. 공유 화면·주변인 상황에서 기본 은폐가 필요하다.

### 요청 3 — 고위험 액션의 `adaptationCeiling` 고정

society F6이 "정산 확인 등 고위험 액션은 slime 기획서의 `adaptationCeiling` 규칙에 따라 검증된 표현만 허용(예: `payment.confirm` 유형)"을 이미 명시했다. 구체화를 요청한다.

`society.transition.confirm`·`society.settlement.confirm`에 대해 [컴포넌트 메타데이터 예](slime-ui-proposal.md)의 `payment.confirm`과 **동급 제약**을 적용해 달라.

```json
{
  "componentId": "society.settlement.confirm",
  "semanticRole": "highRiskConfirmation",
  "adaptationCeiling": "fixed",
  "forbiddenSurfaces": ["publicDisplay", "drivingHUD"],
  "confirmationPolicy": { "explicit": true, "doubleCheckFields": ["amount", "recipient"] },
  "requiredStates": ["settlementPosted"]
}
```

**근거:** society 불변 조건 I-4는 "법적 효력이 있는 행위(자산 이동, 계약 최종 체결)는 society가 실행하지 않는다"이고, afo 불변 조건은 자금 이체를 금지한다. 즉 이 화면들은 **실행이 아니라 확인·증적 제출**이다. 그럼에도 사용자가 "이체가 실행된다"고 오인할 여지가 있으므로, 표현 변형을 금지하고 확인 절차를 고정하는 것이 안전하다.

`biometric` 요구는 society 측에서 판단하지 않는다 — 인증 수준은 요청 5와 함께 결정한다.

### 요청 4 — 웹·데스크톱 표면을 로드맵에 명시해 달라

**현재 slime 로드맵의 렌더러 항목은 폴더블·워치(2026-11)와 스마트 글래스·XR(2027-01)뿐이다. 웹·데스크톱 렌더러 항목이 없다.**

society F6은 첫 검증 표면을 **"폴더블/데스크톱급 메신저 뷰 + 워치 글랜스(알림·승인)"**로 이미 한정했다. 워치 글랜스는 로드맵에 대응 항목이 있으나, **"데스크톱급"이 폴더블 렌더러에 포함되는지가 불분명하다.**

요청은 둘 중 하나다.

| 선택 | 내용 |
|---|---|
| **A** | 폴더블 렌더러가 데스크톱급 화면(넓은 화면·키보드·마우스)을 포함함을 명시 |
| **B** | 웹·데스크톱 렌더러를 별도 항목으로 로드맵에 추가 |

**society는 B를 선호하나 A로도 무방하다.** 어느 쪽이든 **명시**가 필요하다 — 지금은 항목이 없어 "언젠가 나온다"가 성립하지 않는다.

**난도에 대한 society 측 관측:** 웹 표면은 slime 렌더러 중 제약이 가장 적다. 폴더블의 `availableRegion`·`occlusionRegion`·`curvature`, 워치의 저전력 예산, 글래스의 시야각 같은 난제가 없고 표준 접근성 도구를 쓸 수 있다. **Variant Planner를 우회한 고정 매핑(semanticRole → 컴포넌트) 최소본**으로 시작해도 society M1 검증에는 충분하다. 판단은 slime에 맡긴다.

### 요청 5 — 계정·인증 표면의 처리 방침

I-1에 따라 **로그인·회원가입·계정 설정 화면도 slime이 렌더링한다.** 이는 slime 기획의 보안 위협 모델과 직접 만난다.

> **악성 UI 인젝션** — "에이전트가 가짜 승인 버튼·**로그인 UI** 생성" / 방어: 허용 컴포넌트 목록, 고위험 UI 서명

요청은 다음 세 가지다.

1. **인증 표면을 에이전트 제안 경로에서 분리해 달라.** 로그인·계정 화면은 `UI Intent Proposal`로 생성되는 것이 아니라 **플랫폼 고정 컴포넌트**여야 한다. 어떤 에이전트도 인증 화면을 제안할 수 없어야 한다.
2. **세션과 Continuity Token의 관계를 정의해 달라.** slime은 Continuity Manager로 장치 간 작업 이동을 다루고, Device Handoff 패턴이 "인증 요구 변화 / 동일 Continuity Token 사용"을 규정한다. society 입장에서 **인증 상태(세션)와 작업 연속성(Continuity Token)은 생명주기가 다르다** — 후자가 살아 있어도 전자가 만료될 수 있다. 두 토큰의 관계와 만료 시 동작을 명시해 달라.
3. **장치별 인증 수준(step-up) 요구를 계약에 표현할 수 있는지 알려 달라.** 디바이스 제약표가 자동차를 "긴 인증·입력 부적합"으로, 멀티디바이스 역할 분담을 "휴대폰은 인증"으로 규정한다. 고위험 액션(요청 3)이 재인증을 요구할 때, 그것을 계약에 담을지(예: `confirmationPolicy.stepUp`) 아니면 렌더러가 판단할지 결정이 필요하다.

**배경:** CHOFAM 생태계의 계정 관리는 별도 발급자(IdP)를 두고 각 제품이 `(issuer, sub)` → 내부 `user_id` 매핑을 갖는 방향으로 검토 중이다. slime의 다중 장치 세션 모델이 이 설계의 입력이 된다.

---

## 3. society가 요청하지 않는 것

slime의 범위가 넓어지지 않도록 명시한다. 아래는 **society MVP에 필요 없다.**

| 항목 | 사유 |
|---|---|
| XR·스마트 글래스 렌더러 | 채널 렌더링에 불필요. slime 자체 로드맵으로 진행 |
| IoT·로봇·자동차 어댑터 | 동일 |
| 생성형 UI (검증된 컴포넌트 조합 생성) | society는 고정 컴포넌트로 충분. 오히려 요청 3·5의 안전 요구와 충돌 소지 |
| 다중감각 모달리티 (햅틱·후각·온열·바이오피드백) | `slime-human-interface.md` 연구 트랙 소관. society MVP 범위 밖 |
| Variant Planner·Policy Engine 전체 | 최소본(고정 매핑)으로 시작 가능 (요청 4) |
| 감정·주의 추정 | society는 요구하지 않는다. 규제 위험(EU AI Act 고지 의무)만 늘어난다 |

---

## 4. 우선순위와 의존

| 순위 | 요청 | 차단하는 것 | 비고 |
|---|---|---|---|
| 1 | 요청 1 — 계약 확정 | society D-4·D-10, 요청 2~5 전부 | 스펙은 이미 존재. 확정 행위만 |
| 2 | 요청 4 — 웹·데스크톱 표면 명시 | society 출시 표면 | 로드맵 항목 추가 또는 포함 명시 |
| 3 | 요청 2 — 채널 컴포넌트 정의 | society M1 출시 | 초안 제공됨 |
| 4 | 요청 3 — 고위험 `adaptationCeiling` | society M2(afo 정산) | M1에는 불필요 |
| 5 | 요청 5 — 계정·인증 표면 | society 진입점 결정 | 생태계 계정 설계와 연동 |

**society M1(사람만, 에이전트 없음)에 필요한 최소치는 요청 1·2·4다.** 요청 3은 정산이 들어오는 M2부터, 요청 5는 society가 진입점 역할을 맡는 시점부터 필요하다.

---

## 5. slime에 묻는 것

회신이 필요한 항목이다.

| # | 질문 |
|---|---|
| 1 | `slime.ui-intent/1.0`을 지금 버전 고정할 수 있는가? 남은 설계 항목이 있다면 무엇인가 |
| 2 | 웹·데스크톱 표면은 A(폴더블 렌더러에 포함)인가 B(별도 항목)인가 |
| 3 | Variant Planner를 우회한 고정 매핑 최소본이 slime 설계상 허용되는가 |
| 4 | 요청 2의 `componentId` 명명 규약이 slime 규약과 맞는가 (`society.*` 접두 사용 가부) |
| 5 | 인증 표면을 에이전트 제안 경로에서 분리하는 것이 계약 수준에서 가능한가 |
| 6 | 세션 ↔ Continuity Token의 관계를 slime이 정의하는가, 소비 저장소가 정의하는가 |

---

## 부록 — 근거

| 주장 | 근거 |
|---|---|
| society가 자체 UI를 만들지 않음 | `society/docs/society-architecture.md` I-1 |
| 개발용 최소 웹 뷰 대체 허용 | `society/docs/society-develop-proposal.md` §7 로드맵 주석 |
| F6 첫 검증 표면 한정 | 같은 문서 F6 — "폴더블/데스크톱급 메신저 뷰 + 워치 글랜스" |
| 에이전트 메시지의 근거·신뢰 표기 | 같은 문서 F3 |
| 고위험 액션의 `adaptationCeiling` 요구 | 같은 문서 F6 |
| 정산은 실행이 아니라 확인 | 같은 문서 F2, 아키텍처 I-4 |
| 데이터 모델 | 같은 문서 §6 |
| D-4·D-10 | `society/docs/society-architecture.md` §6 미결 대장 |
| 계약 스펙·컴포넌트 메타데이터 | [slime-ui-proposal.md](slime-ui-proposal.md) 인터페이스 계약, 컴포넌트 메타데이터 예 |
| 로드맵 렌더러 항목 | 같은 문서 연구·제품 로드맵 간트 |
| 악성 UI 인젝션 위협 | 같은 문서 보안 위협 모델 |
| Continuity Token·Device Handoff | 같은 문서 디자인 패턴, 에이전트 책임 분담 |
