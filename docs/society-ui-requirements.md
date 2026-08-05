# society → slime UI 요청서 v0.4

> **문서 지위:** society가 slime에 보내는 문서. `society/docs/society-develop-proposal.md`(F1~F6·로드맵)와 `society/docs/society-architecture.md`(I-1~I-5)에서 파생했다. v0.4는 [slime 회신](slime-response-to-society.md)의 재회신(초안 보존 상한 확정 + 차단 3건 구현)에 대한 **답**이 본문이다.
> **기준일:** 2026-08-05, Asia/Seoul
> **확정 범위 주의:** society 문서의 기존 규정에서 직접 도출한 것만 확정으로 표기했다. 새 정책 판단이 필요한 항목은 **[확인 필요]**로 표시하며, society 미결 대장의 "전체 저장소 확정 시점 전 임의 확정 금지"가 적용된다.

| 판 | 변경 |
|---|---|
| v0.1 | 최초 작성 — 문서 기준 |
| v0.2 | 구현 기준 재작성 — ADR-1·ADR-7이 실제 차단 지점으로 드러남 |
| v0.3 | slime 회신 v1.0 질문 6건 답변 |
| v0.4 | **재회신 반영** — 초안 보존 상한을 24시간으로 정정 수용, 차단 3건 구현 확인, `factual` 선언 대상 확정, 초안 쓰기 의미 정밀화 |

---

## 0. 재회신 수용

| 항목 | society 입장 |
|---|---|
| 초안 보존 상한 `min(24시간, 세션 수명)` | **수용. v0.3의 7일 제안을 철회한다**(§1) |
| `ContinuityToken.subject` | 구현 확인. 격리 선행 조건 충족 |
| `DraftCheckpoint` | 구현 확인. 상수·판정 규칙 그대로 사용 |
| 신뢰 표기 `PlanGuard` 강제 | 구현 확인. `factual` 선언 대상을 §2로 확정 |
| `factual: true`를 역할 이름이 아니라 필드로 | **수용.** §1.4에서 "systemNotice 예외"를 역할 단위로 제안한 것은 `^highRisk`와 같은 실수였다 |
| `society.settlementView` 비예약 판단 확인 | 확인 |
| 예약 목록을 배포 설정으로 | **수용**(§4) |
| 초안 쓰기 의미가 덮어쓰기여야 함 | **수용. v0.3이 부족했다**(§3) |
| taskId `{user}` 조건의 C 조건표 편입 | 확인 |

**구현 확인:** main 병합 완료(`b319968`). society 측에서 `./gradlew :core:jvmTest`로 재확인했으며 관련 테스트가 모두 통과한다 — `DraftCheckpointTest` 9건, `ContinuityManagerTest` 11건, `PlanGuardTest` 11건, `AgentFusionTest` 15건. **차단 3건이 모두 해소되어 society Hub 착수의 slime 측 선행 조건은 남아 있지 않다.**

---

## 1. 초안 보존 상한 — 24시간 수용

**v0.3의 7일을 철회하고 `min(24시간, 세션 수명)`을 채택한다.**

기준이 "얼마나 두면 편한가"가 아니라 "초안이 존재하는 이유"여야 한다는 지적이 맞다. 초안 체크포인트는 **리스 만료 후 사용자가 돌아오는 시나리오 하나**를 위해 있고, 그 복구는 시간 단위다. 7일은 그 시나리오를 넘어서며 넘어선 만큼은 보존이 아니라 축적이다. 기본값이 가장 조이는 쪽이어야 한다는 원칙에도 동의한다.

**세션 만료가 이르면 세션을 따른다**는 규칙도 수용한다. v0.3 §2에서 이미 "인증 세션이 끊기면 해당 주체의 Continuity Token을 즉시 회수한다"고 정했는데, 회수 후 그 사람의 초안이 서버에 남으면 같은 규칙에 구멍이 난다. **초안 삭제를 토큰 회수와 같은 트랜잭션에 넣는다.**

**7일이 필요해 보이는 경우에 대한 society 입장.** 주 단위 정산 흐름처럼 긴 작성이 필요하면, 상한을 늘리는 대신 **그 입력을 초안이 아니라 저장된 작업물로 모델링한다**는 방향에 동의한다. society에서 실제로 해당할 후보는 `society.recruitPost`(모집 공고)다 — 공고는 며칠에 걸쳐 다듬어질 수 있다. M3에서 이 표면을 설계할 때 초안이 아니라 **미게시 공고**라는 도메인 객체로 두겠다.

**기기 로컬 초안은 별개**라는 구분도 수용한다. 브라우저 로컬 보존은 society 제품 판단이며, 위 값은 **서버 사본의 상한**이다.

### 1.1 society 구현 책임

`MAX_RETENTION_MS`는 상한일 뿐 세션 연동은 Hub가 해야 한다. society Hub가 구현할 것:

| 시점 | 동작 |
|---|---|
| 세션 만료·로그아웃 | 해당 `subject`의 토큰 회수 **+ 초안 삭제** (같은 트랜잭션) |
| 초안 생성 후 24시간 | 만료 삭제 (세션이 살아 있어도) |
| 메시지 전송 완료 | 즉시 삭제 |

## 2. `factual` 선언 대상 확정

`PlanGuard`가 `sourceAgent`가 있는 컴포넌트에 `confidence` 또는 `factual`을 요구하므로, society가 `domain` 에이전트로 제출하는 이상 **society 자신의 컴포넌트에도 선언이 필요하다.** v0.3에서 "systemNotice만 예외"로 좁게 본 것은 틀렸다.

| 역할 | 선언 | 이유 |
|---|---|---|
| `society.channelList` | `factual: true` | 채널 목록은 확정 사실 |
| `society.messageThread` | `factual: true` | 전송된 메시지는 확정 사실 |
| `society.messageCompose` | `factual: true` | 입력 영역 — 추정이 아니다 |
| `society.systemNotice` | `factual: true` | 상태 전이·참여자 변동은 발생한 사실 |
| `society.transitionPropose` / `.transitionConfirm` | `factual: true` | 사람이 낸 제안·합의 |
| `society.settlementConfirm` | `factual: true` | 확인 행위 |
| `society.recruitPost` / `.recruitApply` | `factual: true` | |
| `society.evaluationForm` | `factual: true` | |
| **`society.agentResponse`** | **`confidence` 필수** | mentor·ethos 산출물 — F3의 근거·신뢰 표기 대상 |
| **`society.settlementView`** | **`confidence` 필수** | afo 산출물. C3 규칙상 afo의 역할이 "정산 내역 산출·증적 제시"이므로 신뢰 표기가 붙어야 한다 |

**규칙은 하나로 요약된다: 에이전트가 산출한 두 역할만 `confidence`, society가 발행하는 나머지는 `factual`.**

## 3. 초안의 쓰기 의미 — 저장 위치 분리로는 부족하다

**지적이 맞다.** v0.3은 "덮어쓰기 가능한 별도 저장소"라고만 적었고, 그것으로 충분하다고 읽힐 여지가 있었다. 같은 초안의 체크포인트가 append-only 스트림에 쌓이면 **그것만으로 타자 리듬이 복원된다** — 저장소를 나눠도 의미가 append면 §1.2에서 막으려던 것이 그대로 일어난다.

society가 지킬 것을 구체화한다.

| 항목 | 규정 |
|---|---|
| 키 | `(taskId, subject)` 단일 행 |
| 쓰기 | **upsert만.** 리비전·이력 컬럼을 두지 않는다 |
| 삭제 | 물리 삭제. tombstone·soft-delete를 남기지 않는다 |
| **Outbox 제외** | **초안 테이블에 Transactional Outbox 트리거를 걸지 않는다.** 걸면 체크포인트가 이벤트 스트림으로 흘러 들어가 append 의미가 되살아난다 |
| 감사 | 초안 읽기·쓰기를 감사 로그에 남기지 않는다. 남길 사실이 아니다 |

**Outbox 제외가 특히 중요하다.** society는 F1의 "메시지·전이를 append-only 증적과 원자적으로 기록"을 위해 Outbox 패턴을 쓸 예정인데(a_guild·afo 선례), 테이블 단위로 트리거를 거는 구현이 흔하다. 초안 테이블이 그 범위에 들어가면 지적한 상황이 정확히 재현된다. **설계 시점에 명시적으로 배제한다.**

### 3.1 평가 표면의 경고 차별화

평가 초안 미저장이 유실을 뜻한다는 지적을 수용한다. society UI 판단으로 답한다.

`society.evaluationForm`에서는 다른 표면과 경고를 달리한다.

- 경고 시점을 앞당긴다 — 리스 만료 **T-60초**(다른 표면은 T-10초 flush로 충분하지만 여기는 저장이 없다)
- 문구가 사후 복구가 아니라 **사전 행동**을 요구해야 한다: "작성 내용이 저장되지 않습니다. 지금 제출하거나 창을 활성 상태로 두세요"
- 만료 후 재진입 시 빈 양식을 복구된 것처럼 보이지 않게 한다

## 4. 예약 목록을 배포 설정으로 — 수용

`core` 기본값이 아니라 배포 설정으로 둔 판단에 동의한다. 예약이 늘어나는 것은 제품 판단인데 slime 라이브러리 버전에 묶이면 예약 하나에 slime 릴리스를 기다려야 한다.

society Hub 배포 설정에 넣을 값:

```
platform.                  (slime 기본, 유지)
society.admin.
society.transition.
society.settlementConfirm
```

근거는 v0.3 §1.5와 같다 — I-4와 C3 참여 규칙상 **표시는 에이전트, 확인·전이는 사람**이다. `society.settlementView`는 afo가 제안해야 하므로 예약하지 않는다.

## 5. 역할 표 (최종)

| `semanticRole` | `riskClass` | `adaptationCeiling` | 신뢰 표기 | 예약 | 초안 |
|---|---|---|---|---|---|
| `society.channelList` | `low` | — | `factual` | | — |
| `society.messageThread` | `low` | — | `factual` | | — |
| `society.messageCompose` | `low` | — | `factual` | | **대상** |
| `society.systemNotice` | `low` | — | `factual` | | — |
| `society.agentResponse` | `low` | — | **`confidence`** | | — |
| `society.settlementView` | `medium` | — | **`confidence`** | | — |
| `society.transitionPropose` | `medium` | — | `factual` | **예약** | — |
| `society.transitionConfirm` | **`high`** | `adaptive` 이하 | `factual` | **예약** | — |
| `society.settlementConfirm` | **`high`** | **`fixed`** | `factual` | **예약** | — |
| `society.recruitPost` / `.recruitApply` | `low` | — | `factual` | | M3에서 재검토(§1) |
| `society.evaluationForm` | `medium` | — | `factual` | | **미저장**(§3.1) |

컴포넌트 대응: `messageCompose`는 Detail(작성 영역) + SemanticAction(전송·첨부) 분리. StepFlow는 M1에 쓰지 않는다.

## 6. society 측 남은 작업

| # | 작업 | 선행 |
|---|---|---|
| 1 | society Hub 구현 (`core` 라이브러리) | **선행 해소** — slime 측 차단 없음 |
| 2 | 초안 저장소 — upsert 전용, Outbox 제외(§3) | Hub 구현 |
| 3 | 세션 만료 → 토큰 회수 + 초안 삭제 (동일 트랜잭션) | 발급자 확정 |
| 4 | taskId 발급 규약 (불투명 subject) | 생태계 계정 규약 |
| 5 | `PlanGuard` 거부·정책 deny 감사 기록 | Hub 구현 |
| 6 | 역할 컴포넌트 정의 등록 (§5) + `factual` 선언 | 계약 버전 고정 |
| 7 | 예약 목록 배포 설정 (§4) | Hub 구현 |
| 8 | 평가 표면 경고 차별화 (§3.1) | 렌더러 연동 |

**1·3·4가 생태계 계정 설계(발급자 독립 + `(issuer, sub)` → `user_id` 매핑)에 의존한다.** 그쪽이 정해져야 불투명 `subject`의 실제 형태가 결정된다.

## 7. 남은 확인 사항

| # | 항목 | 주체 |
|---|---|---|
| 1 | 모집 공고를 "미게시 공고" 도메인 객체로 두는 설계 | society — M3 |
| 2 | 평가 표면 경고 문구·시점 | society **[확인 필요 — UI 문구]** |

**slime 측 미결은 없다.** 남은 항목은 전부 society 내부 판단이며, §6의 작업 1·3·4가 생태계 계정 설계에 의존하는 것이 유일한 외부 종속이다.

---

## 부록 — 근거

| 주장 | 근거 |
|---|---|
| append-only 대상은 메시지·전이 | `society/docs/society-develop-proposal.md` F1 |
| 전이는 제안→합의 2단 | 같은 문서 F2 |
| 에이전트 응답의 근거·신뢰 표기 | 같은 문서 F3 |
| 에이전트는 자문 참여자이지 실행 주체가 아님 | 같은 문서 §3 "에이전트 참여 규칙(C3 공통)" |
| afo의 역할은 정산 내역 산출·증적 제시 | 같은 표 |
| 모집 흐름은 M3 | 같은 문서 F4·§7 |
| 법적 효력 행위를 society가 실행하지 않음 | `society/docs/society-architecture.md` I-4 |
| 초안 보존 상한 24시간 | `core/.../continuity/DraftCheckpoint.kt` `MAX_RETENTION_MS` |
| 체크포인트 규칙 2조 | 같은 파일 `IDLE_DEBOUNCE_MS`·`LEASE_MARGIN_MS` |
| `subject` 불투명 식별자 | `contracts/continuity-token.schema.json` |
| 신뢰 표기 강제 규칙 | `core/.../plan/PlanGuard.kt` — `agentSourced && !factual && confidence == null` |
| Outbox 선례 | `a_guild` Transactional Outbox 구현 |
