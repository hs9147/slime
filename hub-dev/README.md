# hub-dev — 개발용 Hub 하네스

웹 렌더러가 **실제 채널로 Hub에 붙는 것**을 확인하기 위한 최소 서버다.
프로덕션 Hub(`hub-android`)의 대역이며 인증·영속화·다중 사용자는 없다.

계획 수립은 Hub에서만 일어나고 렌더러는 승인된 UIPlan을 그리기만 한다 (아키텍처 §3).

## 실행

```sh
./gradlew :renderer-web:jsBrowserDistribution   # 웹 산출물 빌드
./gradlew :hub-dev:run                          # http://localhost:8080
```

`-Dslime.port=`로 포트를, `-Dslime.webdist=`로 정적 산출물 경로를 바꿀 수 있다.

## 채널 프로토콜

WebSocket `/channel`, 봉투는 CloudEvents 구조화 모드(`EnvelopeCodec`).

| 방향 | type | data | 의미 |
|---|---|---|---|
| Hub→ | `slime.render.context` | `grant`, `confirmed` | 렌더 컨텍스트. **항상 계획보다 먼저** 보낸다 |
| Hub→ | `slime.ui-plan` | UIPlan | 정책 게이트를 통과한 계획 |
| Hub→ | `slime.ui-blocked` | `explanations` | 전 후보 차단 — 기존 UI 유지 |
| →Hub | `slime.context.fact` | `walking` | 맥락 변화 (데모 토글) |
| →Hub | `slime.user.setting` | `observing`, `highRisk`, `layoutLock` | 사용자 설정·상황 시뮬레이션 |
| →Hub | `slime.user.override` | `action`: `undo`\|`takeover`\|`confirm` | 사용자 개입 |

`observing` 토글은 `ContinuityManager`의 실제 인계를 수행한다 — 웹의 grant가
`observe`로 강등되어 렌더러가 입력을 차단하고 "가져오기"를 제시한다.
