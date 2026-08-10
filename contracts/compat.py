#!/usr/bin/env python3
"""계약 스키마 하위 호환 검사 (아키텍처 §8 CI 게이트 1).

기준선(git ref)의 스키마와 지금의 스키마를 비교해 두 방향을 각각 본다.

- **위반(BREAK)**: 기준선에서 통과하던 문서가 지금 스키마로는 거부된다.
  기존 데이터·기존 생산자가 깨지므로 minor 변경으로 낼 수 없다.
- **주의(NOTICE)**: 지금 스키마의 문서가 기준선 스키마로는 거부된다.
  닫힌 객체(`additionalProperties: false`)에 필드를 더할 때 생긴다. 데이터는
  안 깨지지만 **소비자가 먼저 올라가야 생산자가 그 필드를 보낼 수 있다** —
  society처럼 자기 Hub를 도는 소비자가 있으면 배포 순서가 생긴다.

이 검사는 구조 비교이지 스키마 포함관계 증명이 아니다. 아래 규칙 밖의 변경
(복합 `allOf`/`if-then` 재구성, `$ref` 대상 자체의 의미 변화 등)은 잡지 못하므로,
그런 변경은 사람이 판단해야 한다.

사용법:
    python3 contracts/compat.py [--base origin/main]
    python3 contracts/compat.py --self-test

종료 코드: 0 = 위반 없음, 1 = 위반 있음 (주의는 종료 코드를 바꾸지 않는다)
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).parent
REPO = ROOT.parent


def baseline(ref, relative_path):
    """기준선 ref의 파일 내용. 그 시점에 없던 파일이면 None."""
    result = subprocess.run(
        ["git", "show", f"{ref}:{relative_path}"],
        cwd=REPO, capture_output=True, text=True,
    )
    if result.returncode != 0:
        return None
    return json.loads(result.stdout)


def as_set(value):
    return set(value) if isinstance(value, list) else set()


def compare(old, new, path, breaks, notices):
    """두 스키마 노드를 재귀 비교한다. path는 사람이 읽는 위치 표시."""
    if not isinstance(old, dict) or not isinstance(new, dict):
        return

    # 1. required 추가 — 그 필드가 없던 기존 문서가 전부 거부된다
    added_required = as_set(new.get("required")) - as_set(old.get("required"))
    for field in sorted(added_required):
        breaks.append(f"{path}: required에 '{field}' 추가 — 이 필드가 없던 문서가 거부된다")

    # required 제거는 완화이므로 위반이 아니지만, 기존 스키마로는 여전히 필수다
    removed_required = as_set(old.get("required")) - as_set(new.get("required"))
    for field in sorted(removed_required):
        notices.append(f"{path}: required에서 '{field}' 제거 — 기준선 소비자는 여전히 요구한다")

    # 2. enum 축소 — 없어진 값을 쓰던 문서가 거부된다
    if "enum" in old and "enum" in new:
        removed = as_set(old["enum"]) - as_set(new["enum"])
        for value in sorted(map(str, removed)):
            breaks.append(f"{path}: enum에서 '{value}' 제거")
        added = as_set(new["enum"]) - as_set(old["enum"])
        for value in sorted(map(str, added)):
            notices.append(f"{path}: enum에 '{value}' 추가 — 기준선 소비자는 이 값을 거부한다")
    elif "enum" in new and "enum" not in old:
        breaks.append(f"{path}: enum 신설 — 목록 밖의 기존 값이 거부된다")

    # 3. type 변경
    if old.get("type") != new.get("type") and ("type" in old or "type" in new):
        breaks.append(f"{path}: type {old.get('type')} → {new.get('type')}")

    # 4. $ref 대상 변경
    if old.get("$ref") != new.get("$ref") and ("$ref" in old or "$ref" in new):
        breaks.append(f"{path}: $ref {old.get('$ref')} → {new.get('$ref')}")

    # 5. pattern 변경 — 넓어졌는지 좁아졌는지 증명할 수 없으므로 위반으로 본다
    if old.get("pattern") != new.get("pattern") and ("pattern" in old or "pattern" in new):
        breaks.append(f"{path}: pattern {old.get('pattern')!r} → {new.get('pattern')!r}")

    # 6. 범위 조임
    for key, tighter in [
        ("minimum", lambda a, b: b > a), ("exclusiveMinimum", lambda a, b: b > a),
        ("minLength", lambda a, b: b > a), ("minItems", lambda a, b: b > a),
        ("maximum", lambda a, b: b < a), ("exclusiveMaximum", lambda a, b: b < a),
        ("maxLength", lambda a, b: b < a), ("maxItems", lambda a, b: b < a),
    ]:
        if key in new and (key not in old or tighter(old[key], new[key])):
            breaks.append(f"{path}: {key} {old.get(key)} → {new[key]} (조임)")

    # 7. 열린 객체를 닫으면 여분 필드를 싣던 문서가 거부된다
    if old.get("additionalProperties") is not False and new.get("additionalProperties") is False:
        breaks.append(f"{path}: additionalProperties를 false로 닫음")

    # 8. 속성 증감
    old_props, new_props = old.get("properties", {}), new.get("properties", {})
    for name in sorted(set(old_props) - set(new_props)):
        # 닫힌 객체에서 속성을 없애면 그 필드를 싣던 문서가 거부된다
        if new.get("additionalProperties") is False:
            breaks.append(f"{path}: 속성 '{name}' 제거 (닫힌 객체)")
        else:
            notices.append(f"{path}: 속성 '{name}' 제거")
    for name in sorted(set(new_props) - set(old_props)):
        if old.get("additionalProperties") is False:
            notices.append(
                f"{path}: 속성 '{name}' 추가 — 기준선 소비자가 거부한다. "
                "소비자를 먼저 올린 뒤 생산자가 보낼 것"
            )
    for name in sorted(set(old_props) & set(new_props)):
        compare(old_props[name], new_props[name], f"{path}.{name}", breaks, notices)

    # 9. 하위 구조 — items·$defs도 같은 규칙으로 본다
    if isinstance(old.get("items"), dict) and isinstance(new.get("items"), dict):
        compare(old["items"], new["items"], f"{path}[]", breaks, notices)
    old_defs, new_defs = old.get("$defs", {}), new.get("$defs", {})
    for name in sorted(set(old_defs) - set(new_defs)):
        breaks.append(f"{path}: $defs '{name}' 제거 — 이를 참조하는 스키마가 깨진다")
    for name in sorted(set(old_defs) & set(new_defs)):
        compare(old_defs[name], new_defs[name], f"{path}/$defs/{name}", breaks, notices)


def check(base_ref):
    breaks, notices = [], []
    checked = 0

    for path in sorted(ROOT.glob("*.schema.json")):
        relative = path.relative_to(REPO).as_posix()
        old = baseline(base_ref, relative)
        if old is None:
            print(f"new  {path.name} — 기준선에 없음 (추가는 항상 호환)")
            continue
        checked += 1
        new = json.loads(path.read_text())

        before = len(breaks), len(notices)
        compare(old, new, path.name, breaks, notices)
        added = (len(breaks) - before[0], len(notices) - before[1])
        if added[0]:
            print(f"BREAK {path.name} — 위반 {added[0]}건")
        elif added[1]:
            print(f"ok   {path.name} — 호환 (주의 {added[1]}건)")
        else:
            print(f"ok   {path.name}")

    # 기준선에 있었는데 지금 없는 스키마
    listing = subprocess.run(
        ["git", "ls-tree", "--name-only", base_ref, "contracts/"],
        cwd=REPO, capture_output=True, text=True,
    )
    for line in listing.stdout.splitlines():
        if line.endswith(".schema.json") and not (REPO / line).exists():
            breaks.append(f"{line}: 스키마 삭제 — major 변경(v2/ 분리)이 필요하다")

    return checked, breaks, notices


SELF_TEST_CASES = [
    (
        "required 추가",
        {"type": "object", "properties": {"a": {"type": "string"}}},
        {"type": "object", "properties": {"a": {"type": "string"}}, "required": ["a"]},
        1, 0,
    ),
    (
        "enum 축소",
        {"enum": ["low", "high"]},
        {"enum": ["low"]},
        1, 0,
    ),
    (
        "닫힌 객체에 선택 필드 추가",
        {"type": "object", "additionalProperties": False, "properties": {"a": {"type": "string"}}},
        {"type": "object", "additionalProperties": False,
         "properties": {"a": {"type": "string"}, "b": {"type": "string"}}},
        0, 1,
    ),
    (
        "pattern 변경",
        {"type": "string", "pattern": "^a"},
        {"type": "string", "pattern": "^ab"},
        1, 0,
    ),
    (
        "범위 조임",
        {"type": "integer", "minimum": 0},
        {"type": "integer", "minimum": 1},
        1, 0,
    ),
    (
        "$defs 제거",
        {"$defs": {"x": {"type": "string"}}},
        {"$defs": {}},
        1, 0,
    ),
    (
        "변경 없음",
        {"type": "object", "properties": {"a": {"type": "string"}}},
        {"type": "object", "properties": {"a": {"type": "string"}}},
        0, 0,
    ),
]


def self_test():
    """검사기 자신이 위반을 실제로 잡는지 확인한다 — 아무것도 못 잡는 게이트는 게이트가 아니다."""
    failures = []
    for name, old, new, want_breaks, want_notices in SELF_TEST_CASES:
        breaks, notices = [], []
        compare(old, new, "t", breaks, notices)
        if len(breaks) != want_breaks or len(notices) != want_notices:
            failures.append(
                f"{name}: 위반 {len(breaks)}건(기대 {want_breaks}), "
                f"주의 {len(notices)}건(기대 {want_notices}) — {breaks + notices}"
            )
            print(f"FAIL self-test {name}")
        else:
            print(f"ok   self-test {name}")
    if failures:
        print("\n검사기 자체 실패:", file=sys.stderr)
        for f in failures:
            print(f"  - {f}", file=sys.stderr)
        return 1
    print("\n검사기 자체 통과")
    return 0


def main():
    parser = argparse.ArgumentParser(description="계약 스키마 하위 호환 검사")
    parser.add_argument("--base", default="origin/main", help="비교 기준 git ref")
    parser.add_argument("--self-test", action="store_true", help="검사기 자체 검증만 수행")
    args = parser.parse_args()

    if args.self_test:
        return self_test()

    checked, breaks, notices = check(args.base)

    if notices:
        print(f"\n주의 {len(notices)}건 — 배포 순서가 필요하다:")
        for n in notices:
            print(f"  · {n}")

    if breaks:
        print(f"\n호환 위반 {len(breaks)}건:", file=sys.stderr)
        for b in breaks:
            print(f"  - {b}", file=sys.stderr)
        print(
            "\nminor로 낼 수 없다. 완화하거나 contracts/v2/로 분리할 것.",
            file=sys.stderr,
        )
        return 1

    print(f"\n{checked}개 스키마 하위 호환 (기준선 {args.base})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
