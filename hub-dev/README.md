# hub-dev — 개발용 Hub 하네스

웹 렌더러가 **실제 채널로 Hub에 붙는 것**을 확인하기 위한 최소 서버다.
프로덕션 Hub(`hub-android`)의 대역이며 인증·영속화·다중 사용자는 없다.

계획 수립은 Hub에서만 일어나고 렌더러는 승인된 UIPlan을 그리기만 한다 (아키텍처 §3).

## 실행

```sh
./gradlew :renderer-web:jsBrowserDistribution   # 웹 산출물 빌드
./gradlew :hub-dev:run                          # http://localhost:8080
```

`-Dslime.port=`로 포트를, `-Dslime.webdist=`로 정적 산출물 경로를, `-Dslime.lease=`로
리스 길이(기본 180초)를 바꿀 수 있다. 리스를 줄이면 만료·경고 전이를 초 단위로 관찰할 수 있다.

## 채널 프로토콜

WebSocket `/channel`, 봉투는 CloudEvents 구조화 모드(`EnvelopeCodec`).

| 방향 | type | data | 의미 |
|---|---|---|---|
| Hub→ | `slime.render.context` | `grant`, `confirmed`, `leaseUntil`, `restoreFocus` | 렌더 컨텍스트. **항상 계획보다 먼저** 보낸다 |
| Hub→ | `slime.channel.list` | `selected`, `channels[]`(`channelId`·`kind`·`label`) | 연결된 채널 = **메뉴**. 셸이 계획을 담으므로 **계획보다 먼저** 보낸다 |
| Hub→ | `slime.ui-distribution` | 배치 사실 | 어느 기기에 어떤 역할로 배치했는가 |
| Hub→ | `slime.ui-plan` | UIPlan | 정책 게이트를 통과한 계획 (기기별로 하나씩) |
| Hub→ | `slime.ui-blocked` | `explanations` | 전 후보 차단 — 기존 UI 유지 |
| →Hub | `slime.context.fact` | `walking`, `uncertain`, `bystander`, `oneHand`, `eyesBusy`, `loud`, `checkingWeather` | 맥락 변화 (데모 토글) |
| →Hub | `slime.user.setting` | `observing`, `highRisk`, `layoutLock`, `evaluationForm` | 사용자 설정·상황 시뮬레이션 |
| →Hub | `slime.channel.select` | `channelId` | 메뉴에서 고른 채널. 모르는 id·같은 id는 재계획하지 않는다 |
| →Hub | `slime.user.override` | `action`: `undo`\|`takeover`\|`confirm` | 사용자 개입 |
| →Hub | `slime.user.action` | `actionId` | 행동 실행. `act.send`는 초안을 즉시 지운다 |
| →Hub | `slime.render.focus` | `componentId` | 지금 있는 자리. 인계 시 토큰에 실린다 |
| →Hub | `slime.continuity.heartbeat` | — | 리스 갱신. **끊기면 소유권이 회수된다** |
| →Hub | `slime.draft.checkpoint` | `componentId`, `text`, `reason` | 미전송 초안 저장 |

`slime.render.focus`·`slime.continuity.heartbeat`·`slime.draft.checkpoint`는 **계획을 다시 밀지 않는다.**
저장하거나 리스를 갱신할 때마다 화면을 다시 그리면 타이핑 중에 입력란이 갈린다.

초안 저장소는 **upsert만** 한다 — 이력·tombstone 없이, 감사와 이벤트 스트림에도 싣지 않는다.
같은 초안의 체크포인트가 append 의미로 쌓이면 그것만으로 타자 리듬이 복원되기 때문이다.

**메뉴는 계약 밖이다.** 연결된 채널은 `UIPlan`이 아니므로 계획 봉투에 싣지 않는다 —
`taskId`도 `revertToken`도 없는 것을 계획이라 부르면 방어선이 지키는 것이 형식만 남는다.
`contracts/`에 스키마가 늘지 않고, 렌더러 쪽은 `MenuShell`이 `HtmlRenderer`와 **다른 파일**에서
그린다. 채널 이름은 society가 실어 보내고 `kind`(`C1`~`C4`)를 말로 바꾸는 표는 두지 않는다(`V-4`).

**채널은 되돌리기 스냅샷 안에 있다** — "원래대로"가 고르기 전 채널로 돌아가면 메뉴의 선택 표시도
함께 돌아온다. 그래서 `slime.channel.list`는 매 변경마다 다시 나간다.

`observing` 토글은 `ContinuityManager`의 실제 인계를 수행한다 — 웹의 grant가
`observe`로 강등되어 렌더러가 입력을 차단하고 "가져오기"를 제시한다.
