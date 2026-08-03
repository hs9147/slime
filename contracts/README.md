# SLIME 계약 스키마 (v1)

모든 컴포넌트 간 메시지의 단일 소스. 아키텍처 원칙 P7 — 스키마 검증을 통과하지 못한 메시지는 버스에서 폐기된다.

## 스키마 목록

| 스키마 | 생산자 → 소비자 | 강제하는 원칙 |
|---|---|---|
| `task-graph.schema.json` | Task Graph Service → 전체 (읽기 전용 뷰) | P1: Task Graph가 권위 상태 |
| `context-fact.schema.json` | Context Fusion → Variant Planner | P6: confidence·validUntil 필수 |
| `ui-intent-proposal.schema.json` | 에이전트 → Variant Planner | P2: 에이전트의 유일한 UI 출력 |
| `ui-plan.schema.json` | Policy Engine → 렌더러 | P3·P5: policyDecision·revertToken 필수 |
| `continuity-token.schema.json` | Continuity Manager → 렌더러 | 작업당 interactive 토큰 1개 |
| `semantic-component.schema.json` | 컴포넌트 라이브러리 정의 | adaptationCeiling으로 변형 범위 제한 |
| `common.schema.json` | 공통 `$defs` (열거형·참조 형식) | — |

## 버전 규칙

- 각 메시지는 `specVersion: "slime.<이름>/<major>.<minor>"`를 필수로 갖는다.
- **minor 증가(하위 호환):** 선택 필드 추가, 열거형 값 추가. 소비자는 모르는 minor를 수용해야 한다.
- **major 증가(호환 파괴):** 필수 필드 추가·제거, 의미 변경. 새 스키마 파일 디렉터리(`v2/`)로 분리한다.
- 스키마 변경 PR은 `validate.py` 통과가 필수이며, CI에서 하위 호환 검사(구버전 예제가 신버전 스키마를 통과하는지)를 수행한다.

## 검증

```sh
pip install jsonschema   # 최초 1회
python3 contracts/validate.py
```

`examples/`의 각 인스턴스는 대응 스키마로 검증되고, 핵심 필수 필드(정책 판정, 복귀 토큰, 신뢰도, 리스 만료 등)는 제거 시 실패하는 negative 테스트로 이중 확인한다.
