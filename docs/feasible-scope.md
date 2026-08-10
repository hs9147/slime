# 진행 가능 목록 — slime

> 단독 구현 세션에서 **지금 착수해 검증까지 끝낼 수 있는 것**과 **막혀 있는 것**을 가른다.
> **기준일:** 2026-08-10
> **근거:** [총괄 목록](https://github.com/hs9147/chofam/blob/main/docs/feasible-scope.md) · [생태계 위치](ecosystem-position.md)

---

## 결론 — **진행 가능 항목 없음**

**"할 일 없음"도 지시다.** 다른 저장소를 기다리게 하지 않기 위해 명시한다.

society 요청 구현은 완료됐고, 1차 계획에 slime 작업이 없다.

| 남은 것 | 성격 | 주체 | 시점 |
|---|---|---|---|
| **ADR-1** Hub 클라우드 배치 | **결정이지 구현이 아니다** | 주관자 | society가 M3~M4에 도달해 실사용자를 받을 때 |

**ADR-1은 1차를 막지 않는다.** 현재 `hub-dev`는 프로덕션 Hub(`hub-android`)의 대역이며 인증·영속화·다중 사용자가 없고, 그 상태로 1차 범위를 충족한다.

---

## 검증 기반 — 실행하지 않았다

**이번 라운드에서 slime 테스트는 돌리지 않았다.** 1차 범위에 작업이 없어 검증할 변경이 없기 때문이며, **통과 여부를 확인했다는 뜻이 아니다.**

Gradle·Kotlin 빌드라 다른 저장소(Node·pnpm)와 준비물이 다르다는 점도 함께 기록해 둔다 — [통합 계획 §5.1](https://github.com/hs9147/chofam/blob/main/docs/implementation-plan-build.md)의 **"서버에서 빌드하지 않는다"**가 이 저장소에 걸리며, 반입 형태는 `renderer-web`은 `jsBrowserDistribution` 정적 파일, `hub-dev`는 실행 가능 아티팩트(shadowJar)로 확정돼 있다.
