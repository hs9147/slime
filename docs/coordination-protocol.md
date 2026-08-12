# 협업 프로토콜 — slime

> **정본은 chofam [`docs/coordination-protocol.md`](https://github.com/hs9147/chofam/blob/main/docs/coordination-protocol.md)다.** 이 문서는 **복사본이 아니다** — 규칙을 여기 옮겨 적으면 두 곳이 어긋나고, 이 생태계가 반복해서 확인한 것이 바로 그것이다.
> **여기 적는 것은 slime에 걸리는 것과 지금 상태다.**
> **기준일:** 2026-08-11 · **소관:** chofam(총괄)

---

## 1. 규칙은 정본에 있다

| 절 | 무엇 |
|---|---|
| [§1](https://github.com/hs9147/chofam/blob/main/docs/coordination-protocol.md) | 문서 종류와 **이름 규칙** — 파일명에 자기 저장소 이름을 접두로 붙이지 않는다 |
| [§2](https://github.com/hs9147/chofam/blob/main/docs/coordination-protocol.md) | 질의서 — **수신처·막는 것·기본 가정**을 적고 **회신을 기다리며 멈추지 않는다** |
| [§3](https://github.com/hs9147/chofam/blob/main/docs/coordination-protocol.md) | 회신 — 즉답과 이관을 가른다. **소관이 정본이다.** 자기 오류는 자기가 적는다 |
| [§4](https://github.com/hs9147/chofam/blob/main/docs/coordination-protocol.md) | 작업지시 — 완료 기준은 **검증 가능한 관측**. "할 일 없음"도 지시다 |
| [§5](https://github.com/hs9147/chofam/blob/main/docs/coordination-protocol.md) | 번호와 이력 — **질의서·답변서는 반영 뒤에도 지우지 않는다** |

**위 표는 목차이지 정본이 아니다.** 조항이 필요하면 링크를 따라간다.

---

## 2. slime 문서 이름 대조

| 종류 | 규칙 이름 | 이 저장소 | |
|---|---|---|---|
| 업무지시서 | `work-order.md` | **없음** | — |
| 구현 지시서 | `implementation-order.md` | **없음** | — |
| 진행 가능 목록 | `feasible-scope.md` | 있음 | ✓ |
| 생태계 내 위치 | `ecosystem-position.md` | 있음 | ✓ |
| **자유 질의** | `open-questions.md` · `open-questions-answer.md` | 있음 | ✓ **정본 §6에서 개명 완료** |

**업무지시서·구현 지시서가 없는 것은 정상이다** — 지금 요구되는 작업이 없는 저장소이고([chofam 저장소별 작업 목록](https://github.com/hs9147/chofam/blob/main/docs/implementation-plan-build.md) — *"slime | 없음 — 코어 구현 완료. hub 배치(ADR-1)는 실사용자 수용 시점 문제"*), 정본 §4-3이 *"할 일 없음도 지시다"*로 그 상태를 명시하게 했다. `ecosystem-position.md`가 그 자리다.

> **`open-questions.md`를 쓰는 것이 규칙대로다.** 정본 §1이 이 형식을 **"대상 문서가 없는 질의(예: slime — 지시서 없는 저장소)"**로 정의했고, slime이 그 예시 자체다.

**주제 문서(설계·검토·제안)는 규칙 밖이다** — `slime-architecture.md` · `slime-human-interface.md` · `slime-ui-guidelines.md` · `slime-ui-proposal.md` · `slime-ui-proposal-review.md` · `platform-support-review.md`. 역사적 접두를 소급 개명하지 않는다. **개명 비용(끊어지는 링크)이 이름 통일의 이득을 넘는 곳에서 멈춘다**(정본 §1).

---

## 3. 지금 어긋나는 것 — 하나

**`slime-response-to-society.md`가 절차 문서인데 접두를 달고 있고 `response`를 쓴다.**

문서 스스로 대상을 밝히고 있다.

```
# slime → society 회신 v1.2
> 대상: docs/society-ui-requirements.md v0.2 → v0.5 전 왕복
> 성격: 요청 7건에 대한 slime의 답변
```

| | 규칙 |
|---|---|
| 접두 `slime-` | **뗀다** — 저장소 안에 있으므로 중복이다 |
| `response` | 정본 §1은 답변서를 **`<대상>-answer.md`**로 정한다 |
| 대상 | 본문이 `society-ui-requirements.md`로 밝히고 있다 |

→ **`society-ui-requirements-answer.md`가 규칙대로의 이름이다.**

**다만 여기서 개명하지 않는다.** 정본 §4-4(**결정이 필요한 지점에서 임의로 정하지 않는다**)에 따른다 — 이 둘은 단순한 1회 왕복이 아니라 **v1.0→v1.2 · v0.2→v0.5의 다중 왕복**이고, 정본 §5의 번호 규칙(`-2`, `-3`…)을 소급 적용할지가 갈린다. **slime이 정하고 참조를 함께 고친다.**

> 참조처는 최소 두 곳이다 — `society-ui-requirements.md` 머리말의 링크, 그리고 society 저장소 쪽 참조. **정본 §6이 개명 시 교차 참조를 함께 고친 전례를 남겼다.**

---

## 4. 그 밖 — 어긋난 것 없음

`feasible-scope.md` · `ecosystem-position.md` · `open-questions.md` 짝까지 규칙대로다. **정본 §6의 slime 개명(`slime-open-questions.md` → `open-questions.md`)은 반영이 끝났다.**
