# society → slime UI 요청서 v0.3

> **문서 지위:** society가 slime에 보내는 문서. `society/docs/society-develop-proposal.md`(F1~F6·로드맵)와 `society/docs/society-architecture.md`(I-1~I-5)에서 파생했다. v0.3은 [slime 회신 v1.0](slime-response-to-society.md)에 대한 **답변**이 본문이다.
> **기준일:** 2026-08-04, Asia/Seoul
> **확정 범위 주의:** 아래 §1의 답변은 society 문서의 기존 규정(F1·F2·I-4·C3 참여 규칙)에서 직접 도출한 것만 확정으로 표기했다. 새 정책 판단이 필요한 항목은 **[확인 필요]**로 표시했으며, society 미결 대장의 "전체 저장소 확정 시점 전 임의 확정 금지"가 그대로 적용된다.

| 판 | 변경 |
|---|---|
| v0.1 | 최초 작성 — 문서 기준 |
| v0.2 | 구현 기준 재작성 — 요청 5건 중 4건 해소, ADR-1·ADR-7이 실제 차단 지점으로 드러남 |
| v0.3 | **slime 회신 v1.0 반영** — 질문 6건 답변, 회신의 조정·조건 수용, 남은 작업 정리. 요청 항목은 전부 해소되어 §2 이하로 축약했다 |

---

## 0. 회신 수용 요약

| 회신 항목 | society 입장 |
|---|---|
| 웹 interactive 허용 (ADR-7 종결) | **수용.** 선결 조건(초안 체크포인트)은 §1.1·§1.2로 답한다 |
| Hub 배치 C — society가 `core`로 자체 Hub | **수용.** 조건 4건 모두 수용(§2) |
| 채널을 `artifact://society/...`로 | **수용.** 규약 그대로 |
| `trustTier: domain`, 에이전트별 직접 제출 | **수용.** `system`을 요청한 근거가 표면 소유권이었고, 역할 예약이 정확한 도구라는 지적에 동의 |
| `riskClass` 도입으로 `society.*` 접두 가능 | **수용.** 지적한 충돌을 설계 결함으로 인정하고 고친 점을 확인했다 |
| 토큰 유일성 `(taskId)` + `subject` 추가 | **수용.** taskId 발급 규약은 §1.6 |
| 예약 역할 (`platform.`) | **수용 + 추가 요청**(§1.5) |
| `messageCompose` 매핑 오류 지적 | **수용.** Detail + SemanticAction 분리 |
| Confidence Badge가 다른 장치라는 설명 | **수용.** 방어선 강제를 요청한다(§1.4) |

**§1.1이 지적한 결함 — 리스 만료에는 준비 단계가 없다 — 은 요청서 v0.2가 놓친 것이 맞다.** `handoff.snapshotRef`가 인계 경로에서만 채워진다는 사실을 확인하지 않고 "표현은 가능해 보인다"고 적었다. 정정한다.

---

## 1. 회신 질문 6건에 대한 답

### 1.1 초안 체크포인트 주기 (회신 Q1)

**주기를 문자 수가 아니라 리스 생명주기에 묶기를 제안한다.** 유실 위험이 리스 만료에서 오기 때문이다.

| 시점 | 동작 |
|---|---|
| 입력 정지 후 **2초** | 일상 체크포인트 (debounce) |
| **리스 만료 예정 T-10초** | 강제 flush — 만료 직전 최신 상태 확보 |
| 전송 완료 | 초안 삭제 |

문자 수 기준(N자마다)은 제안하지 않는다. 임의 임계값이고, 짧은 메시지가 대부분인 메신저에서 실효가 없다.

**저장 위치: society Hub(= society 서버)의 별도 초안 저장소.** 배치 C에서 Hub가 society이므로 slime이 별도로 보관할 것은 없다. 미전송 초안 보존 기간은 **7일**을 제안한다 **[확인 필요 — 운영 정책]**.

**초안을 만들지 않는 역할:**

- `society.transitionConfirm`·`society.settlementConfirm` — 확인 행위에는 초안 개념이 없다
- `society.evaluationForm` — **의도적으로 제외한다.** 상호평가는 짧아 재작성 부담이 작은 반면 민감도가 높다. 저장하지 않는 편이 낫다

### 1.2 초안을 append-only 증적에 남길 것인가 (회신 Q2)

**남기지 않는다. 확정.**

F1의 append-only 증적은 "**모든 메시지·전이**"를 대상으로 하며, 초안은 아직 메시지가 아니다. 세 가지 이유로 경계를 명확히 둔다.

1. **성질이 다르다.** append-only는 *발생한 사실*의 기록이다. 초안은 발생하지 않았고, 본질적으로 계속 덮어써진다 — append-only 저장소에 넣으면 한 메시지를 쓰는 동안 수십 개 리비전이 영구히 쌓인다.
2. **감사 가치가 없다.** "보내지 않은 말"은 파티 생애주기의 증적이 아니다. 분쟁 시 근거가 되는 것은 전송된 메시지와 전이다.
3. **프라이버시.** 사용자가 쓰다 지운 문장이 영구 보존되는 것은 생태계의 방향(ethos 비기억 모드, mentor 무프로파일링)과 어긋난다. I-3(회원 저장소 불변 조건 우선)의 취지에도 맞지 않는다.

초안은 **덮어쓰기 가능한 별도 저장소**에 두고, 전송 시 삭제한다. 전송된 메시지만 증적에 들어간다.

### 1.3 M1에 StepFlow가 필요한가 (회신 Q3)

**필요하지 않다. 우선순위를 올리지 않아도 된다.**

M1 범위는 C1·F1·F2(사람만)이고 완료 기준은 "파티 1개가 Draft→Completed 전 과정 통과"다. 여기서 다단계 흐름이 필요해 보이는 것은 두 가지인데 둘 다 아니다.

- **전이 명령**은 제안 → 합의 2단이다. "제안 내용 표시(Detail) + 동의·거부(SemanticAction)"로 충분하고, 회신의 제안 그대로다.
- **상호평가**는 항목 수가 적은 단일 양식이다. 다단계가 아니다.

**StepFlow가 실익을 갖는 지점은 M3의 모집 흐름(F4)이다** — 공고 작성 → 게시 → 응모 → 선발이 실제 다단계다. 그때 요청하겠다.

### 1.4 에이전트 응답 신뢰 표기의 방어선 강제 (회신 Q4)

**요청한다.** 회신이 제시한 2번(렌더러/`PlanGuard`가 강제)을 택한다.

근거는 F3("에이전트 메시지에는 근거·신뢰 표기를 포함한다 — 각 저장소의 기존 규율 준수")이고, 이 요구는 **조용히 실패하는 종류**다. mentor는 3중 검사기, ethos는 근거 하한, afo는 승인 패키지 증적을 각자 산출하는데, 표기가 화면에서 빠져도 에러가 나지 않는다. "society가 잊어도 빠지지 않는다"는 회신의 논거가 정확하다.

**적용 범위 제한을 함께 요청한다.** `sourceAgent`가 있는 컴포넌트에만 강제하고, society 자신이 발행하는 `society.systemNotice`(상태 전이·참여자 변동)에는 적용하지 않는다. 시스템 메시지는 에이전트 추정이 아니라 확정 사실이므로 신뢰 표기가 오히려 의미를 흐린다.

### 1.5 예약할 역할 접두 (회신 Q5)

`platform.`에 더해 **아래를 예약 요청한다.** 근거는 전부 society 불변 조건이다.

| 예약 대상 | 근거 |
|---|---|
| `society.admin.` | 운영자 전용 화면(채널 강제 종료·참여자 제재). 에이전트가 제안할 수 있어야 할 이유가 없다 |
| `society.transition.` | **I-4** — 법적 효력이 있는 행위는 society가 실행하지 않으며, C3 참여 규칙상 **에이전트는 자문 참여자이지 실행 주체가 아니다.** 전이는 제안이든 합의든 사람의 행위다 |
| `society.settlementConfirm` | 확인 버튼을 에이전트가 생성할 수 없어야 한다. slime 위협 모델의 "가짜 승인 버튼" 방어와 같은 취지 |

**예약하지 말아야 할 것을 함께 밝힌다.** `society.settlementView`(정산 내역 표시)는 **afo가 제안해야 한다** — C3 규칙상 afo의 역할이 "정산 내역 산출, 승인 패키지·증적 제시"이기 때문이다. 표시는 에이전트, 확인은 사람으로 갈라지는 것이 I-4의 실제 경계다.

같은 이유로 `society.agentResponse`도 예약하지 않는다.

### 1.6 society Hub의 정책 표 (회신 Q6)

**slime 배포판을 쓴다. 자체 표를 만들지 않는다.**

- society가 정책을 다르게 할 이유가 없다. 고위험·프라이버시·접근성 규칙은 slime이 정한 것이 그대로 맞다.
- 표가 갈라지면 "society에서만 통과하는 UI"가 생긴다. 이는 배치 C를 허용한 근거(기기가 최후 방어선)를 약화시킨다.
- society 고유 규칙이 필요해지면 **분기시키지 않고 slime 배포판에 추가를 요청**한다.

따라서 다이제스트 공개 방식은 지금 정할 필요가 없다. society Hub는 배포판 다이제스트를 그대로 보고한다.

**taskId 발급 규약 (회신 §6.1 관련).** 회신 제안대로 사용자 범위로 발급하되, **taskId에 넣는 사용자 식별자는 §6.2의 불투명 `subject`와 같은 값을 쓴다.**

```
society.channel.{channelId}.reply.{opaqueSubject}
```

이메일·표시 이름 등 재식별 가능한 값을 taskId에 넣지 않는다. taskId는 로그·스냅샷·감사에 널리 퍼지는 값이므로, 여기에 식별 정보가 들어가면 §6.2에서 `subject`를 불투명하게 만든 의미가 사라진다.

---

## 2. 배치 C의 조건 수용 (회신 §2.3)

| 조건 | society 답 |
|---|---|
| 정책 표 출처 | slime 배포판 사용 (§1.6). 런타임 정책 주입 경로를 만들지 않는다 |
| 계약 버전 | `core`와 `contracts/` 버전을 함께 고정한다. minor 하위 호환·major는 `v2/` 분리 규칙을 따른다 |
| 테넌시 격리 | `ContinuityToken.subject`(회신 §6.2) 구현을 **선행 조건으로 수용**한다. 그 전에는 다중 사용자 Hub를 운영하지 않는다 |
| 감사 | `PlanGuard` 거부와 정책 `deny`를 society 감사에 기록한다. 과차단율 측정용 데이터로 제공 가능하다 |

**세션 만료 시 토큰 회수**(회신 §6.2)는 society Hub가 구현한다. 인증 세션이 끊기면 해당 주체의 Continuity Token을 즉시 회수한다.

## 3. 역할 표 확정 (회신 §5.1 반영)

`riskClass` 도입으로 `society.*` 접두를 쓴다.

| `semanticRole` | `riskClass` | `adaptationCeiling` | 컴포넌트 | 비고 |
|---|---|---|---|---|
| `society.channelList` | `low` | (제한 없음) | List | |
| `society.messageThread` | `low` | | Detail | |
| `society.messageCompose` | `low` | | **Detail**(작성 영역) | 전송·첨부는 별도 SemanticAction — 회신 지적 반영 |
| `society.systemNotice` | `low` | | List | 신뢰 표기 강제 **제외**(§1.4) |
| `society.agentResponse` | `low` | | Detail | 신뢰 표기 강제 **대상** |
| `society.settlementView` | `medium` | | Detail | **afo가 제안** — 예약하지 않음 |
| `society.transitionPropose` | `medium` | | Detail + SemanticAction | `society.transition.` 예약 |
| `society.transitionConfirm` | **`high`** | `adaptive` 이하 | SemanticAction | 예약 |
| `society.settlementConfirm` | **`high`** | **`fixed`** | SemanticAction | 예약. 표현 변형 금지 |
| `society.recruitPost` / `.recruitApply` | `low` | | Detail + SemanticAction | M3. StepFlow는 그때 |
| `society.evaluationForm` | `medium` | | Detail + SemanticAction | 초안 저장 안 함(§1.1) |

## 4. society 측 남은 작업

| # | 작업 | 선행 |
|---|---|---|
| 1 | society Hub 구현 (`core` 라이브러리 사용) | `ContinuityToken.subject` |
| 2 | 초안 저장소 (별도, 덮어쓰기, 7일 보존) | §1.1 확인 |
| 3 | taskId 발급 규약 구현 (불투명 subject) | 생태계 계정 규약 |
| 4 | `PlanGuard` 거부·정책 deny 감사 기록 | Hub 구현 |
| 5 | 세션 만료 → 토큰 회수 | 인증 발급자 확정 |
| 6 | 역할 컴포넌트 정의 등록 (§3) | 계약 버전 고정 |

**1·3·5가 생태계 계정 설계(발급자 독립 + `(issuer, sub)` → `user_id` 매핑)에 의존한다.** 그쪽이 정해지면 불투명 `subject`의 실제 형태가 결정된다.

## 5. 남은 확인 사항

| # | 항목 | 주체 |
|---|---|---|
| 1 | 미전송 초안 보존 기간 7일 | society 운영 정책 **[확인 필요]** |
| 2 | `ContinuityToken.subject` 구현 시점 | slime — society Hub 착수의 선행 조건 |
| 3 | 초안 체크포인트 구현 시점 | slime — 웹 interactive 사용의 선결 조건 |
| 4 | 에이전트 응답 신뢰 표기 `PlanGuard` 규칙 | slime — §1.4로 요청함 |
| 5 | 예약 역할 3건 반영 | slime — §1.5로 요청함 |

---

## 부록 — 근거

| 주장 | 근거 |
|---|---|
| append-only 대상은 메시지·전이 | `society/docs/society-develop-proposal.md` F1 |
| 전이는 제안→합의 2단 | 같은 문서 F2 |
| 에이전트 응답의 근거·신뢰 표기 | 같은 문서 F3 |
| 에이전트는 자문 참여자이지 실행 주체가 아님 | 같은 문서 §3 "에이전트 참여 규칙(C3 공통)" |
| afo의 역할은 정산 내역 산출·증적 제시 | 같은 표 |
| M1 범위와 완료 기준 | 같은 문서 §7 로드맵 |
| 모집 흐름은 M3 | 같은 문서 F4·§7 |
| 법적 효력 행위를 society가 실행하지 않음 | `society/docs/society-architecture.md` I-4 |
| 회원 저장소 불변 조건 우선 | 같은 문서 I-3 |
| 리스 만료에 준비 단계 없음 | [slime 회신 v1.0](slime-response-to-society.md) §1.1 |
| 기기가 최후 방어선 | 같은 회신 §2.1 |
| `riskClass` 도입 | `contracts/semantic-component.schema.json` |
| 예약 역할 검사 | `core/src/commonMain/kotlin/slime/core/plan/AgentFusion.kt` |
