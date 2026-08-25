# 진행 가능 목록 — slime

> 단독 구현 세션에서 **지금 착수해 검증까지 끝낼 수 있는 것**과 **막혀 있는 것**을 가른다.
> **기준일:** 2026-08-10
> **근거:** [총괄 목록](https://github.com/hs9147/chofam/blob/main/docs/feasible-scope.md) · [생태계 위치](ecosystem-position.md)

---

## 결론 — **기능 항목 없음. 단, 반입 준비가 비어 있었다**

**"할 일 없음"도 지시다.** 다른 저장소를 기다리게 하지 않기 위해 명시한다.

society 요청 구현은 완료됐고, 1차 계획에 slime **기능** 작업이 없다.

> ⚠️ **2026-08-25 — 이 절은 낡았다.** 아래 표의 `ADR-1`은 **축 가가 안 A로 확정되며 닫혔고**
> (총괄 `§47`), **Hub는 society에 섰다.** 그리고 *"기능 작업이 없다"*도 참이 아니게 됐다 —
> `core`의 JS 표면·`labels`·`surface` 검사·정책 산출물·**STT·고위험 확인**이 그 뒤에 섰다.
> [`ecosystem-position.md` §7](ecosystem-position.md)이 그 목록이다.
>
> **값을 덮어쓰지 않고 표를 남긴다** — 정정 전 문서를 읽은 사람과 갈라지지 않기 위해서다
> ([조율 절차 §5](https://github.com/hs9147/chofam/blob/main/docs/coordination-protocol.md)).

| ~~남은 것~~ | 성격 | 주체 | 시점 |
|---|---|---|---|
| ~~**ADR-1** 클라우드 Hub 배치 **시점·운영 주체**~~ | ~~결정이지 구현이 아니다~~ | ~~주관자~~ | **✅ 닫혔다 — 안 A**(`§47`) |

**~~ADR-1은 1차를 막지 않는다.~~** 현재 `hub-dev`는 프로덕션 Hub의 대역이며 인증·영속화·다중 사용자가 없고, 그 상태로 1차 범위를 충족한다. **— 그 셋은 이제 society Hub에 있다.**

> **2026-08-10 — iOS 포함이 확정되며 ADR-1의 방향이 정해졌다.** iOS는 상시 백그라운드 Hub 호스팅이 불가하므로 **클라우드 Hub가 1차로 승격**된다. 남은 것은 시점과 운영 주체뿐이다. 파생 작업 목록은 [질의서 Q1](open-questions.md)에 있고, 디바이스 측 `core`는 이미 순수 Kotlin이라 계약·코드 변경 없이 Apple 타깃을 선언했다.

### 다만 — 확정된 반입 형태를 만들 수 없는 상태였다 (해소함, 2026-08-10)

§5.1이 반입 형태를 확정하면서 `hub-dev`를 **shadowJar**로 적었는데, **그 태스크가 없었다.** `./gradlew :hub-dev:shadowJar`는 "task not found"로 실패했다. "서버에서 빌드하지 않는다"가 걸리는 저장소인데 반입물을 만들 수단이 없었다는 뜻이다.

확인하면서 배포 시 더 곤란했을 것 두 가지가 더 나왔다.

| 문제 | 배포 시 증상 | 조치 |
|---|---|---|
| `shadowJar` 태스크 없음 | 반입물을 만들 수 없다 | `com.gradleup.shadow` 추가 |
| **SLF4J 프로바이더 없음** | 모든 로그가 NOP으로 버려진다 — 서버에서 무슨 일이 나도 아무것도 안 남는다 | `logback-classic` + `logback.xml` |
| 정적 산출물 경로가 틀려도 조용함 | **빈 404만 보이고 단서가 없다** | 시작 시 해석된 경로를 로그로 남기고, 없으면 경고 |

셋이 겹치면 "jar를 올렸는데 404가 나고 로그가 비어 있다"가 된다. 지금은 이렇게 말한다.

```
WARN 정적 산출물이 없다: /srv/slime/renderer-web/build/dist/js/productionExecutable
     — 채널(/channel)은 동작하지만 페이지는 404다.
       -Dslime.webdist=로 jsBrowserDistribution 산출물 경로를 지정할 것
```

## 반입 절차

두 산출물을 따로 만들어 함께 올린다. 서버에서는 빌드하지 않는다.

```sh
./gradlew :renderer-web:jsBrowserDistribution :hub-dev:shadowJar
```

| 반입물 | 경로 |
|---|---|
| 정적 파일 | `renderer-web/build/dist/js/productionExecutable/` |
| 실행 아티팩트 | `hub-dev/build/libs/hub-dev-all.jar` (약 15MB) |

```sh
java -Dslime.port=8080 -Dslime.webdist=<정적 파일 경로> -jar hub-dev-all.jar
```

CI의 `artifact` job이 매 변경마다 이 절차를 그대로 밟는다 — 만들어지는 것만 보지 않고 **저장소 밖에서 실제로 뜨는지, 로그가 살아 있는지**까지 확인한다.

**JVM 상주 메모리 ~0.7GB**는 §4의 값 그대로다.

---

## 검증 기반 — 실행했다 (2026-08-10)

앞선 판에는 "이번 라운드에서 slime 테스트는 돌리지 않았다"고 적혀 있었다. 반입 준비를 고치면서 함께 돌렸으므로 실측으로 대체한다.

| 검증 | 명령 | 결과 |
|---|---|---|
| 계약 형식·예제 | `python3 contracts/validate.py` | 통과 |
| 계약 하위 호환 | `python3 contracts/compat.py --self-test` · `--base origin/main` | 통과 (8개 스키마, 위반 0) |
| 단위·통합 | `./gradlew :core:jvmTest :core:jsNodeTest :renderer-web:jsNodeTest :hub-dev:test --rerun-tasks` | **258건 전부 통과** |
| 브라우저 종단 | `node e2e/channel.mjs` | **17/17 통과** |
| 반입물 기동 | 저장소 밖에서 `java -jar` | 페이지·번들 모두 200 |

캐시 통과가 아니라 `--rerun-tasks`로 강제 재실행한 수다.

**Kotlin/Native는 CI에서 검증했다.** 구현 환경에서는 툴체인 배포처(`download.jetbrains.com`)가 네트워크 정책에 막혀 컴파일하지 못했고, CI가 대신 확인했다.

| CI job | 결과 |
|---|---|
| `native` (ubuntu, `linuxX64Test`) | 통과 — 디바이스 측 코드에 JVM·JS 종속이 없다 |
| `apple` (macos, iOS·watchOS 프레임워크 + 시뮬레이터 테스트) | **통과 — iOS 컴파일이 실증됐다** |
| `artifact` (반입물 빌드 + 저장소 밖 기동) | 통과 |

`apple` job의 통과가 플랫폼 검토 §2의 예측("디바이스 측에 필요한 코드는 이미 100% 순수 Kotlin")을 실측으로 바꾼다.

Gradle·Kotlin 빌드라 다른 저장소(Node·pnpm)와 준비물이 다르다 — [통합 계획 §5.1](https://github.com/hs9147/chofam/blob/main/docs/implementation-plan-build.md)의 **"서버에서 빌드하지 않는다"**가 이 저장소에 걸린다. 브라우저 종단 검증만 Node(Playwright)를 쓰며, 이는 개발·CI 전용이라 반입물에는 포함되지 않는다.
