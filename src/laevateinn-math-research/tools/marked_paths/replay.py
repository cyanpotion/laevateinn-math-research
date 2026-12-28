"""Recompile and replay marked-path proofs. No player papers or receipts."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
CONFIG = runpy.run_path(str(HERE.parent / "probe_native_lean.py"))
ALLOWED = set(CONFIG["AXIOMS"])
DEPENDENCIES = ("Paths", "Sum", "Weights", "Series", "MarkedSeries", "Alternation", "Triple", "Agreement")
MODULES = {"Extras": 9, "ChoosePositions": 3, "RestorePositions": 9,
           "ProductCount": 9, "FirstSum": 9, "ReversalSum": 22, "Nonfixed": 4, "Bivariate": 16,
           "Substitution": 18, "Complementary": 8, "Gaps": 13, "GapExamples": 19,
           "Pointing": 8, "FiniteCoefficients": 7}
AUDIT = re.compile(r"'([^']+)' (?:does not depend on any axioms|depends on axioms: \[([^\]]+)\])")


def audit(module: str, log: str) -> list[str]:
    source = (HERE / (module + ".lean")).read_text(encoding="utf-8")
    names = re.findall(r"^#print axioms (\S+)$", source, re.MULTILINE)
    if not len(names) == len(set(names)) == MODULES[module]:
        raise ValueError(f"Unexpected declaration count in {module}")
    seen = []
    for line in log.splitlines():
        match = AUDIT.fullmatch(line)
        if not match or (match[2] and not set(match[2].split(", ")) <= ALLOWED):
            raise ValueError(f"Unexpected Lean output in {module}: {line}")
        seen.append(match[1])
    if seen != names:
        raise ValueError(f"Incomplete axiom audit in {module}")
    return names


def check_export(path: Path, expected: list[str]) -> None:
    # In Lean's NDJSON, theorem names are references into an indexed name table.
    names = {0: ""}
    found = set()
    with path.open("rb") as stream:
        for line in stream:
            record = json.loads(line)
            if "in" in record:
                part = record.get("str", record.get("num"))
                if part is None:
                    raise ValueError("Unknown name encoding")
                head = names[part["pre"]]
                suffix = str(part["str"] if "str" in part else part["i"])
                names[record["in"]] = head + "." + suffix if head else suffix
            if "thm" in record:
                found.add(names[record["thm"]["name"]])
            if "axiom" in record and names[record["axiom"]["name"]] not in ALLOWED:
                raise ValueError("Unexpected axiom in export")
    if missing := set(expected) - found:
        raise ValueError(f"Missing theorems in export: {sorted(missing)}")
    # Check the routes in the exported dependency closure. All three proofs
    # use the same enumerations, but must not reuse the inversion mean.
    if path.stem in {"FirstSum", "ReversalSum", "Substitution"}:
        forbidden = {"D05.inversions", "D05.twice_sum", "D05.mean_inversions", "Coeff.twice_fixed",
                     "Coeff.fixed_rat", "Coeff.twice_total", "Coeff.A09", "MarkedSeries.coefficient"}
        if shortcuts := forbidden.intersection(names.values()):
            raise ValueError(f"Unexpected dependencies in {path.stem}: {sorted(shortcuts)}")


def replay(tools: Path, build: Path) -> None:
    env = dict(os.environ, LEAN_PATH=str(build), LEAN_NUM_THREADS="2", HOME=str(build),
               USERPROFILE=str(build), TEMP=str(build), TMP=str(build), TMPDIR=str(build))

    def run(program: str, *args, cwd=build, stdout=subprocess.PIPE):
        exe = tools / (program + (".exe" if os.name == "nt" else ""))
        return subprocess.run([exe, *args], cwd=cwd, env=env, stdin=subprocess.DEVNULL,
                              stdout=stdout, check=True, timeout=240).stdout

    print(run("lean", "--version").decode().strip(), flush=True)
    for module in (*DEPENDENCIES, *MODULES):
        log = run("lean", "-j1", "-o", build / (module + ".olean"), module + ".lean", cwd=HERE)
        if module not in MODULES:
            continue
        names = audit(module, log.decode("utf-8"))
        dest = build / (module + ".ndjson")
        with dest.open("xb") as out:
            run("leanexport", module, "--", *CONFIG["PRIMITIVES"], *names, *CONFIG["AXIOMS"], stdout=out)
        check_export(dest, names)
        run("leanchecker", "--silent", "--from-export", dest.name)
        print(f"{module}: {len(names)} theorems replayed", flush=True)
        dest.unlink()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", required=True, type=Path, help="Trusted Lean installation root")
    tools = parser.parse_args().toolchain.resolve(strict=True) / "bin"
    with tempfile.TemporaryDirectory(prefix="marked-paths-") as scratch:
        replay(tools, Path(scratch))
