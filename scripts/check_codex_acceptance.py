"""Check that every bundled protocol item has a scoped, reproducible acceptance row."""
import argparse
from collections import Counter
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
GAME = ROOT / "src/laevateinn-math-research"
DOCS = GAME / "docs"
TESTS = GAME / "src/test/java/com/xenoamess/cyan_potion/laevateinn"
STATES = ("完整支持", "条件支持", "明确不支持", "未实现")
BATCHES = {f"B{i:02}" for i in range(1, 11)} | {"R01"}


def assignments():
    # check_codex_coverage.py independently compares this index to the generated schema.
    index = (DOCS / "codex-roadmap.md").read_text("utf8").split("## 逐项索引", 1)[1]
    expected = Counter()
    for line in index.splitlines():
        if line.startswith("| B"):
            batch, kind, items = (field.strip() for field in line.split("|")[1:-1])
            for item in re.findall(r"`([^`]+)`", items):
                expected[batch.split()[0], kind, item] += 1
    if not expected or any(count != 1 for count in expected.values()):
        raise ValueError("Missing or duplicate protocol assignments")
    return expected


def check(matrix, selected, ci_tests=None):
    expected = assignments()
    tests = {}
    for source in TESTS.rglob("*Test.java"):
        tests.setdefault(source.stem, []).append(source.relative_to(TESTS).with_suffix(""))
    batch = None
    actual = Counter()
    actions = set()
    selectors = set()
    native = set()
    summaries = {"普通": Counter(), "研究": Counter(), "阅读": Counter()}
    for number, line in enumerate(matrix.splitlines(), 1):
        if line.startswith("## "):
            batch = line.split()[1]
            continue
        if not line.startswith("|") or line.startswith(("| 类型 ", "|---")):
            continue
        fields = [field.strip() for field in line.strip("|").split("|")]
        scopes = ("阅读",) if batch == "R01" else ("普通", "研究")
        if batch not in BATCHES or len(fields) != len(scopes) + 4 or not all(fields):
            raise ValueError(f"Invalid acceptance row at line {number}")
        kind, name, *states, _, evidence = fields
        if kind == "操作":
            if (batch, name) in actions:
                raise ValueError(f"Duplicate operation at line {number}")
            actions.add((batch, name))
        elif re.fullmatch(r"`[^`]+`", name):
            actual[batch, kind, name[1:-1]] += 1
        else:
            raise ValueError(f"Expected one protocol name at line {number}")
        for scope, state in zip(scopes, states):
            if state not in STATES:
                raise ValueError(f"Unknown support state {state} at line {number}")
            if not selected or batch == selected:
                summaries[scope][state] += 1
        for entry in evidence.split("<br>"):
            if entry.startswith("人工 ") and entry[3:].strip():
                continue
            match = re.fullmatch(r"(离线|回环|原版) `(\w+Test)`", entry)
            if not match or len(tests.get(match[2], ())) != 1:
                raise ValueError(f"Missing or ambiguous test at line {number}: {entry}")
            selector = ".".join(tests[match[2]][0].parts)
            if match[1] == "原版":
                native.add(selector)
            if not selected or batch == selected:
                selectors.add(selector)
    if actual != expected:
        raise ValueError(f"Missing {list((expected - actual).elements())}, "
                         f"unexpected {list((actual - expected).elements())}")
    missing = BATCHES - {batch for batch, _ in actions}
    if missing:
        raise ValueError(f"No functional checks for {sorted(missing)}")
    if ci_tests is not None:
        if not native:
            raise ValueError("No native Codex acceptance checks")
        missing = native - set(ci_tests.split(","))
        if missing:
            raise ValueError(f"Bundled Codex CI is missing native tests: {sorted(missing)}")
    return selectors, summaries


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--batch", choices=sorted(BATCHES), help="restrict output to one group")
    parser.add_argument("--tests", action="store_true", help="print Maven test selectors only")
    parser.add_argument("--ci-tests", help="verify the bundled Codex CI selectors cover all native checks")
    args = parser.parse_args()
    matrix = "\n".join((DOCS / file).read_text("utf8") for file in ("codex-acceptance.md", "reading-acceptance.md"))
    names, counts = check(matrix, args.batch, args.ci_tests)
    if args.tests:
        print(",".join(sorted(names)))
    else:
        rows = sum(counts["普通"].values()) + sum(counts["阅读"].values())
        print(f"{args.batch or 'B01–B10, R01'}: {rows} rows, {len(names)} test classes")
        for label, totals in counts.items():
            if totals:
                print(label, *(f"{state} {totals[state]}" for state in STATES))
