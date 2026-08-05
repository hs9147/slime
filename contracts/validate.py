#!/usr/bin/env python3
"""contracts/ 스키마·예제 검증기.

1. 모든 *.schema.json이 JSON Schema 2020-12 메타스키마에 부합하는지 확인한다.
2. examples/<name>.example.json을 <name>.schema.json으로 검증한다.
3. 추가 불변조건: 예제의 additionalProperties 위반은 스키마가 잡고,
   여기서는 negative 케이스(필수 필드 제거)가 실제로 실패하는지 표본 확인한다.

사용법: python3 contracts/validate.py
종료 코드: 0 = 전체 통과, 1 = 실패 있음
"""
import json
import sys
from pathlib import Path

from jsonschema import Draft202012Validator, FormatChecker
from referencing import Registry, Resource

ROOT = Path(__file__).parent
BASE_URI = "https://slime.dev/contracts/v1/"


def load_schemas():
    schemas = {}
    for path in sorted(ROOT.glob("*.schema.json")):
        schemas[path.name] = json.loads(path.read_text())
    return schemas


def build_registry(schemas):
    resources = [
        (BASE_URI + name, Resource.from_contents(schema))
        for name, schema in schemas.items()
    ]
    return Registry().with_resources(resources)


def main():
    failures = []
    schemas = load_schemas()
    registry = build_registry(schemas)

    # 1. 메타스키마 검증
    for name, schema in schemas.items():
        try:
            Draft202012Validator.check_schema(schema)
            print(f"ok   schema  {name}")
        except Exception as e:
            failures.append(f"{name}: 메타스키마 위반 — {e}")
            print(f"FAIL schema  {name}")

    # 2. 예제 검증
    for example_path in sorted((ROOT / "examples").glob("*.example.json")):
        schema_name = example_path.name.replace(".example.json", ".schema.json")
        if schema_name not in schemas:
            failures.append(f"{example_path.name}: 대응 스키마 {schema_name} 없음")
            continue
        validator = Draft202012Validator(
            schemas[schema_name], registry=registry, format_checker=FormatChecker()
        )
        instance = json.loads(example_path.read_text())
        errors = sorted(validator.iter_errors(instance), key=lambda e: list(e.path))
        if errors:
            for e in errors:
                failures.append(f"{example_path.name}: {'/'.join(map(str, e.path))}: {e.message}")
            print(f"FAIL example {example_path.name}")
        else:
            print(f"ok   example {example_path.name}")

    # 3. negative 표본: 필수 필드를 하나씩 제거하면 반드시 실패해야 한다
    negative_targets = {
        "ui-plan.schema.json": ("ui-plan.example.json", ["policyDecision", "adaptation"]),
        "context-fact.schema.json": ("context-fact.example.json", ["confidence", "validUntil"]),
        "continuity-token.schema.json": ("continuity-token.example.json", ["leaseUntil", "grant"]),
    }
    for schema_name, (example_name, fields) in negative_targets.items():
        validator = Draft202012Validator(
            schemas[schema_name], registry=registry, format_checker=FormatChecker()
        )
        base = json.loads((ROOT / "examples" / example_name).read_text())
        for field in fields:
            broken = {k: v for k, v in base.items() if k != field}
            if validator.is_valid(broken):
                failures.append(
                    f"{schema_name}: 필수 필드 {field} 제거가 통과됨 — required 누락 의심"
                )
                print(f"FAIL negative {schema_name} -{field}")
            else:
                print(f"ok   negative {schema_name} -{field}")

    # 3-1. 작성 영역의 draft 값은 열거된 둘 중 하나여야 한다.
    #      오타가 통과하면 렌더러가 "보관 안 함"으로 읽어 조용히 다르게 동작한다.
    plan_validator = Draft202012Validator(
        schemas["ui-plan.schema.json"], registry=registry, format_checker=FormatChecker()
    )
    plan_base = json.loads((ROOT / "examples" / "ui-plan.example.json").read_text())
    for value, should_pass in [("persisted", True), ("notPersisted", True), ("kept", False)]:
        instance = json.loads(json.dumps(plan_base))
        instance["components"][0]["implementation"] = "composeField"
        instance["components"][0]["draft"] = value
        if plan_validator.is_valid(instance) != should_pass:
            failures.append(f"ui-plan: draft={value} 판정이 기대와 다름")
            print(f"FAIL draft   {value}")
        else:
            print(f"ok   draft   {value}")

    # 4. 조건부 규칙: 고위험은 이름 접두가 아니라 riskClass로도 강제되어야 한다
    #    (네임스페이스 접두를 쓰는 소비자가 이름 규약을 못 쓰기 때문)
    sc_validator = Draft202012Validator(
        schemas["semantic-component.schema.json"], registry=registry, format_checker=FormatChecker()
    )
    base_component = json.loads((ROOT / "examples" / "semantic-component.example.json").read_text())
    conditional_cases = [
        ({"semanticRole": "society.settlementConfirm", "riskClass": "high",
          "adaptationCeiling": "generative"}, False,
         "riskClass=high인데 generative가 통과됨"),
        ({"semanticRole": "society.settlementConfirm", "riskClass": "high",
          "adaptationCeiling": "fixed"}, True,
         "네임스페이스 역할 + riskClass=high + fixed가 거부됨"),
        ({"semanticRole": "society.channelList", "riskClass": "low",
          "adaptationCeiling": "fluid"}, True,
         "저위험 컴포넌트의 fluid가 거부됨"),
    ]
    for overrides, should_pass, message in conditional_cases:
        instance = {**base_component, **overrides}
        passed = sc_validator.is_valid(instance)
        label = f"{overrides['semanticRole']}/{overrides['adaptationCeiling']}"
        if passed != should_pass:
            failures.append(f"semantic-component: {message}")
            print(f"FAIL conditional {label}")
        else:
            print(f"ok   conditional {label}")

    if failures:
        print(f"\n{len(failures)}건 실패:", file=sys.stderr)
        for f in failures:
            print(f"  - {f}", file=sys.stderr)
        return 1
    print("\n전체 통과")
    return 0


if __name__ == "__main__":
    sys.exit(main())
