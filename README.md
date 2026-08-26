# slime

상황에 따라 형태가 바뀌는 UI를 **에이전트가 제안하고, 정책이 승인하고, 기기가 검증해서** 그리는 런타임.

에이전트는 화면을 그리지 않는다. 무엇을 보여주고 싶은지 **의도**를 제안하면, Hub가 상황(걷는 중·주변인·소음·주의 여력)을 반영해 계획을 세우고, 정책 게이트가 판정하고, 기기가 마지막으로 검증한 뒤 렌더링한다. 이 순서가 깨지지 않는 것이 이 저장소의 전부다.

## 모듈

| 모듈 | 하는 일 |
|---|---|
| `contracts/` | JSON Schema 계약. 제안·계획·맥락·연속성 토큰의 형식이 여기서 정해진다 |
| `core/` | 정책 엔진, Variant Planner, Agent Fusion, 연속성 관리, **PlanGuard**. Kotlin Multiplatform |
| `renderer-web/` | 웹 렌더러 (Kotlin/JS) + 기본 스타일시트 + 메뉴 셸. 계획을 그리기만 하고 세우지 않는다 |
| `hub-dev/` | 개발용 Hub 하네스 (Ktor). 프로덕션 Hub의 대역 |
| `e2e/` | 브라우저에서 실제 채널을 구동하는 종단 검증 |

## 지켜지는 것

- **정책 판정 없는 계획은 그려지지 않는다.** `PlanGuard`가 렌더러 쪽에서 다시 검사하므로, Hub를 누가 돌리든 우회할 수 없다.
- **복귀 토큰 없는 자동 변경은 금지.** 이유(`explanation`)와 되돌릴 자리(`revertToken`)가 없으면 거부된다.
- **가린 내용은 보내지 않는다.** `PrivacyVeil`이 내용을 싣고 오면 그것은 가림이 아니라 이미 도착한 것이다.
- **센싱을 근거로 삼았으면 밝힌다.** 밝히지 않은 계획은 거부된다.
- **에이전트 추정에는 신뢰 표기가 따라온다.** 확정 사실은 `factual`로 선언한다.
- **누가 낸 말인지·어떤 등급인지·누가 비용을 지는지를 감추지 않는다.** 등급은 판정 시점과 함께 오고, 시점 없는 등급은 계약이 표현할 수 없다 — 만료된 공인이 화면에서 계속 공인이 되기 때문이다.
- **화면에 나갈 말을 렌더러가 만들지 않는다.** `certified`는 계약의 값이고 사람이 읽는 이름은 계획이 실어 온다. 표를 든 표면이 늘면 같은 에이전트가 화면마다 다르게 불린다.
- **미전송 입력의 운명을 밝힌다.** 작성 영역은 초안을 보관하는지 아닌지를 선언해야 한다.
- **사용자 설정이 상황 추정을 이긴다.** 추정으로 바꾼 것이 사용자가 정해 둔 것을 덮지 않는다.

## 메뉴는 계약 밖이다

연결된 채널이 곧 메뉴다 — 내가 속한 채널은 society가 아는 **사실**이고 누구도 "이리로 오라"를 제안하지 않는다. 메뉴가 계약이 되면 에이전트가 사용자를 화면 사이로 미는 손을 얻는데, **피싱은 콘텐츠보다 이동으로 이루어진다.**

그래서 셸은 `UIPlan`이 아니라 채널 프로토콜 봉투(`slime.channel.list`)로 오고, `MenuShell`이 `HtmlRenderer`와 **다른 파일에** 산다. 셸은 `PlanGuard`를 지나지 않으므로 계획이 하는 일(되돌리기·신뢰 표기)을 흉내 내지 않는다. 채널 이름은 society가 실어 보낸다 — `C1`~`C4`를 사람이 읽는 말로 바꾸는 표는 어디에도 없다.

## 세 층으로 나뉘는 적응

| 층 | 누가 정하는가 | 예 | 설명을 붙이는가 |
|---|---|---|---|
| 표면 특성 | **렌더러가 스스로 파악** | 터치 여부, 화면 폭, 다크 모드, 대비 선호, **모션 감소** | 아니다 — 사용자가 이미 자기 기기에 정해 둔 것이다 |
| 상황 추정 | 계획 | 걷는 중, 한 손, 화면을 볼 수 없음 | **그렇다** — 짐작으로 바꾼 것이므로 |
| 사용자 설정 | 사용자 | **화면 고정/가변**, 목표 크기 | 앞의 둘을 이긴다 |

`userSettings.adaptation`을 `fixed`로 두면 맥락 최적화가 멈춘다 — 계약의 `adaptationLevel` 어휘를 그대로 쓴다. **고정은 취향이고 가림·확인은 보호이므로, 고정이 보호를 끄지 못한다.** 표면 제약도 사실이라 손목에 상세를 밀어 넣지 못한다.

첫 층은 `renderer-web/src/jsMain/resources/slime-renderer.css`가 담당한다. 소비자는 그대로 쓰거나 `--slime-*` 토큰만 덮어쓴다.

이름이 곧 시각 언어다 — **계획이 바뀌면 화면은 다시 그려지는 것이 아니라 흘러 옮겨간다.** 같은 컴포넌트는 옛 자리에서 새 자리로 이동하고, 걷기 시작해 커진 버튼은 커지는 것이 보인다. 움직임은 설명의 연장이라 `explanation`의 문장과 화면이 같은 말을 하며, 사실(경고·출처·차단 사유)은 움직임을 기다리지 않는다. `prefers-reduced-motion`이면 전부 멈춘다 — 그것도 표면 특성이다. [지침 §10.1](docs/slime-ui-guidelines.md).

## 실행

```sh
./gradlew :renderer-web:jsBrowserDistribution   # 웹 산출물
./gradlew :hub-dev:run \
  -Dslime.webdist=renderer-web/build/dist/js/productionExecutable   # http://localhost:8080
```

왼쪽 토글로 맥락을 흔들어 계획이 어떻게 바뀌는지 볼 수 있다. `-Dslime.port=`·`-Dslime.lease=`로 포트와 리스 길이를 바꾼다.

> **`-Dslime.webdist=`를 빼면 페이지가 없다.** `run`에 기본값이 없어 정적 파일을 아예 팔지
> 않는다 — **채널(`/channel`)은 살아 있고 페이지만 404다.** 하네스가 시작 로그에 경고를 남긴다.

> ⚠️ **그리고 이대로 열면 «인증이 필요하다»에서 멈춘다.** 렌더러는 `6cd699c`부터
> `window.__slimeToken`이 없으면 붙지 않는데, **`jsBrowserDistribution`이 내는
> `index.html`은 그 값을 넣지 않는다.** 대역은 토큰을 **검사하지 않으므로**(`Main.kt` —
> *"여기서 흉내 내면 대역이 진짜인 척하게 된다"*) 아무 문자열이나 넣으면 된다.
> `e2e/channel.mjs`가 `addInitScript`로 `'e2e.dev.token'`을 넣는 것이 그것이다.
>
> 브라우저로 직접 보려면 산출물을 복사해 `index.html`의 `renderer-web.js` 앞에 한 줄을 넣고
> 그 디렉터리를 `-Dslime.webdist=`로 준다.
>
> ```html
> <script>window.__slimeToken = "hub-dev.local.token";</script>
> ```
>
> **`society` Hub는 다르다** — 발급자가 서명하고 `sub`가 Directory에 연결된 토큰을 요구한다.

## 검증

```sh
python3 contracts/validate.py                                    # 계약 형식·예제
python3 contracts/compat.py --base origin/main                   # 계약 하위 호환
./gradlew :core:jvmTest :core:jsNodeTest \
          :renderer-web:jsNodeTest :hub-dev:test                 # 단위·통합
(cd e2e && npm ci) && node e2e/channel.mjs                       # 브라우저 종단
```

`compat.py`는 두 방향을 나눠 본다 — **위반**은 기존 문서가 새 스키마로 거부되는 경우(minor로 낼 수 없다), **주의**는 닫힌 객체에 필드를 더해 소비자를 먼저 올려야 하는 경우다. 자기 Hub를 도는 소비자가 있으면 후자가 배포 순서를 만든다.

종단 검증은 Hub를 스스로 띄운다. 단위 테스트가 덮지 못하는 자리(번들·타이머·DOM 배선)만 보며, 이 셋은 함께 조용히 실패한다 — 렌더러 테스트가 모두 통과하는데 화면에는 옛 번들이 떠 있는 상황이 실제로 있었다. 로컬에 Chromium이 이미 있으면 `CHROMIUM_PATH=`로 지정한다.

## 반입

서버에서 빌드하지 않는다. 두 산출물을 만들어 함께 올린다.

```sh
./gradlew :renderer-web:jsBrowserDistribution :hub-dev:shadowJar
java -Dslime.port=8080 -Dslime.webdist=<정적 파일 경로> -jar hub-dev-all.jar
```

정적 산출물에는 `renderer-web.js`와 **`slime-renderer.css`**가 함께 들어간다. 스타일시트를 빼면 계획이 정한 등급(목표 크기 등)이 아무 효과가 없다 — 계약이 약속한 것을 실제로 지키는 파일이다.

정적 파일 경로가 틀리면 채널은 살아 있고 페이지만 404가 된다. 그 경우 시작 로그가 해석된 절대 경로와 함께 경고한다 — 조용히 넘어가면 배포한 쪽에서 원인을 찾을 방법이 없다.

## 문서

| 문서 | 내용 |
|---|---|
| [아키텍처](docs/slime-architecture.md) | Hub 배치, 전송 추상화, ADR |
| [ADR-1 결정 재료](docs/adr-1-materials.md) | Hub 프로세스가 어디 서는가. 축 가는 안 A로 닫혔고 축 나(음성 인식 위치)가 열려 있다 |
| [UI 가이드라인](docs/slime-ui-guidelines.md) | 화면이 지켜야 할 약속과 구현 대응표 |
| [플랫폼 지원 검토](docs/platform-support-review.md) | 웹·iOS 타당성, 기기 내 STT 축 |
| [society 요청서](docs/society-ui-requirements.md) · [회신](docs/society-ui-requirements-answer.md) | 소비자와의 계약 왕복 |
| [생태계 내 위치](docs/ecosystem-position.md) | 바깥에서 확정된 것 중 slime에 해당하는 것 |
| [질의서](docs/open-questions.md) | slime 안에서 결정할 수 없는 것 — 무엇이 있으면 되고, 없는 동안 어떻게 두는지 |
| [비터치 입력 설계](docs/nontouch-input.md) | 깨우는 말 → STT → 고위험만 확인. 손을 쓸 수 없는 사용자가 1차 대상이다 |
| [업무지시서](docs/work-order.md) · [회신](docs/work-order-answer.md) | 총괄 지시와 slime의 범위 판단 |
| [협업 프로토콜](docs/coordination-protocol.md) | 정본은 chofam에 있다. 여기에는 slime에 걸리는 것과 지금 상태만 |
