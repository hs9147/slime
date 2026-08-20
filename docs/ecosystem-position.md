# CHOFAM 생태계에서 slime의 위치

> slime 바깥에서 확정된 결정 중 slime에 해당하는 것을 정리한다. **결론부터: 1차 구현 계획에 slime 작업이 없다.** society가 요구한 것은 이미 구현됐고, 남은 것은 배치 결정 하나다.
> **2026-08-20 갱신:** 이 결론은 IR-10으로 더 이상 참이 아니다 — §6.
> **기준일:** 2026-08-05

---

## 1. society가 요구한 것은 끝났다

[society → slime UI 요청서](society-ui-requirements.md)가 v0.5까지 왕복하며 합의됐고, slime이 구현을 완료했다.

| 항목 | 상태 |
|---|---|
| `ContinuityToken.subject` | 구현 |
| `DraftCheckpoint` — 초안 보존 `min(24시간, 세션 수명)` | 구현 |
| `PlanGuard` confidence 강제 · `factual` 선언 | 구현 |
| `riskClass` 필드 | 구현 |
| 예약 role 접두 (배포 설정) | 구현 |
| 경고 문구 3건 (§3.1) | 확정 |

**society 확정 결정서의 D-4(slime UI 계약 버전)가 이것으로 해소됐고**, 그것이 society 아키텍처를 v1.0으로 승격시킨 조건 중 하나였다. 통합 구현 계획의 저장소별 작업 목록에서 slime 행은 **"없음"**이다.

---

## 2. slime은 A2A 대상이 아니다

society가 ethos·afo·mentor·terra와의 소통을 **A2A**로 확정했다. slime은 그 넷에 없다.

| 연결 | 프로토콜 |
|---|---|
| society ↔ 자문 에이전트 4종 | A2A (JSON-RPC 2.0) |
| **society ↔ slime** | **CloudEvents 구조화 모드 / WebSocket `/channel`** |

**이유는 성격이 다르기 때문이다.** A2A는 agent↔agent 요청-응답이고, slime은 UI 렌더링 계약이다. slime은 자문하지 않는다 — 승인된 `UIPlan`을 그린다.

> **부수 효과 하나.** society가 A2A 봉투로 **CloudEvents 1.0 구조화 모드**를 택한 근거가 "slime이 이미 그것을 쓰고 있으므로 생태계에 봉투 형식을 둘 개 두지 않는다"였다. slime의 `EnvelopeCodec` 관례가 연합 이벤트 계약 `society.event/1.0`의 형식을 정한 셈이다.

---

## 3. 남은 것 하나 — Hub 배치 (ADR-1)

`hub-dev/README.md`가 스스로 적어 둔 대로다.

> 프로덕션 Hub(`hub-android`)의 대역이며 **인증·영속화·다중 사용자는 없다.**

**이것이 "1차 = 실운영"이라고 부를 수 있는 범위를 제한한다.** 1차 구현 계획은 실운영 범위를 mentor·ethos로 한정했고, society 채널의 UI 표면은 **연동 테스트까지만** 유효한 것으로 뒀다.

| 단계 | slime 표면 |
|---|---|
| society M1 | 개발용 최소 웹 뷰로 대체 가능 (society 개발 기획서 §7) |
| 인프라 Phase 2 (I-4) | hub-dev + renderer-web 연결 — **연동 테스트** |
| 실사용자 수용 | **ADR-1 결정 필요** |

→ **ADR-1(Hub 클라우드 배치)이 실사용자를 받는 시점의 선행 조건이다.** 1차를 막지는 않는다. 결정 시점은 society가 M3~M4에 도달해 실제 파티가 돌기 시작할 때다.

---

## 4. Phase 2 검증 기준

인프라 I-4 단계에서 slime이 검증되는 방식이다.

```sh
./gradlew :renderer-web:jsBrowserDistribution
./gradlew :hub-dev:run
```

- 브라우저가 `/channel` WebSocket에 연결
- **`slime.render.context`가 `slime.ui-plan`보다 먼저 도착** (README의 "항상 계획보다 먼저")
- UIPlan 렌더

**자체 서버 B 환경에서 hub-dev는 JVM 프로세스 ~0.7GB**를 차지한다.

---

## 5. 정리

| 항목 | 상태 |
|---|---|
| society 요청 구현 | **완료** |
| 1차 구현 계획의 작업 | **없음** |
| A2A | **해당 없음** — UI 계약이지 자문 에이전트가 아니다 |
| 남은 결정 | **ADR-1 Hub 배치** — 실사용자 수용 시점 |
| ADR-7 (web observe vs interactive) | 요청서 v0.5 범위에서 해소. 재론 시 society 입력 필요 |

**slime은 자기 로드맵대로 진행하면 된다.** 생태계가 slime을 기다리는 지점은 없고, slime이 생태계를 기다리는 지점도 ADR-1의 입력(실사용자 시점)뿐이다.

---

## 6. 갱신 — IR-10이 결론을 뒤집었다 (2026-08-20)

주관자가 society 앱의 구조를 확정했다: 메뉴 다섯(society·guild·mentor·afo·ethos), 그리고 `I-1`에 따라 **그 앱의 모든 사용자 표면은 slime이 그린다.** "1차 구현 계획에 slime 작업이 없다"는 위 결론은 2026-08-20 전까지의 사실이다.

| 위 문장 | 지금 |
|---|---|
| "1차 구현 계획의 작업 — 없음" | **IR-10 산출 둘** — ADR-1 [결정 재료](adr-1-materials.md), 메뉴의 계약 지위 판단([회신 §9](work-order-answer.md)) |
| "ADR-1은 실사용자 수용 시점의 선행 조건 — 1차를 막지는 않는다" | **메뉴 다섯 전부를 막는다** — 앱의 껍데기(인증·영속화·다중 사용자)가 여기서 나온다 |

메뉴를 그리는 일은 여전히 하지 않는다 — `ADR-1`과 `B5`가 서기 전에는 로그인할 곳도 사용자를 담을 곳도 없다.
