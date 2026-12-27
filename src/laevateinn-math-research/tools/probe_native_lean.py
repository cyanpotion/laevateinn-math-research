"""Test Windows Lean with fixed arithmetic fixtures, without access to a paper or its build files."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

# Lake comparator also checks kernel primitives. New toolchains may require other
# exports. Fail on a protocol mismatch rather than accepting a partial judgement.
PRIMITIVES = (
    "Nat.add Nat.sub Nat.mul Nat.pow Nat.gcd Nat.div Nat.mod Nat.beq Nat.ble "
    "Nat.land Nat.lor Nat.xor Nat.shiftLeft Nat.shiftRight String.ofList Char.ofNat List "
    "eagerReduce Nat String String.mk Char optParam autoParam semiOutParam outParam "
    "Quot Quot.mk Quot.lift Quot.ind"
).split()
AXIOMS = ["propext", "Quot.sound", "Classical.choice"]
CONFIG = dict(challenge_module="Challenge", solution_module="Solution", theorem_names=["trial"],
              definition_names=[], permitted_axioms=AXIOMS)
CASES = {
    "Challenge": "theorem trial : (2 + 2 : Nat) = 4 := by sorry\n",
    "Solution": "theorem trial : (2 + 2 : Nat) = 4 := rfl\n",
    "Different": "theorem trial : (3 + 1 : Nat) = 4 := rfl\n",
}


def require(ok: bool, message: str) -> None:
    if not ok:
        raise ValueError(message)


def judgement(result: subprocess.CompletedProcess, name: str) -> str:
    data = json.loads(result.stdout)
    report = data["report"]
    require(data["sandboxed"] is False and report["config"] == CONFIG, "Unexpected comparator scope")
    for field in ["resolve_dependencies", "build_solution", "build_challenge",
                  "export_solution", "export_challenge"]:
        require(report[field]["judgement"] == "skipped", "Unexpected project action")
    if name == "Solution":
        require(result.returncode == 0 and data["judgement"] == "accepted"
                and report["compare_statements"]["judgement"] == "success"
                and report["check_axioms"]["judgement"] == "success"
                and report["kernel_reports"]["Lean default"]["judgement"] == "success",
                "Correct example did not pass all checks")
    else:
        require(result.returncode == 1 and data["judgement"] == "failure"
                and report["compare_statements"]["judgement"] == "failure"
                and "statement do not match" in report["compare_statements"]["output"]["str"]["string"],
                "Wrong-statement control was not rejected for the expected reason")
    return data["judgement"]


def trial(toolchain: Path, work: Path) -> dict:
    tools = toolchain.resolve(strict=True) / "bin"
    system = Path(os.environ["SystemRoot"])
    env = {"SystemRoot": str(system), "WINDIR": str(system), "LEAN_PATH": str(toolchain / "lib/lean")
           + os.pathsep + str(work), "HOME": str(work), "USERPROFILE": str(work),
           "TEMP": str(work), "TMP": str(work), "TMPDIR": str(work)}
    search = [tools, system / "System32"]
    for name in ["git.exe", "which.exe", "env.exe"]:
        exe = shutil.which(name, path=os.environ["PATH"])
        require(bool(exe), f"Missing {name} on PATH")
        search.append(Path(exe).resolve().parent)
    env["PATH"] = os.pathsep.join(map(str, dict.fromkeys(search)))

    def run(program: str, *args: str, check=True, output=subprocess.PIPE):
        completed = subprocess.run([tools / (program + ".exe"), *args], check=False, cwd=work,
                                   stdin=subprocess.DEVNULL, env=env, stdout=output, stderr=subprocess.PIPE,
                                   timeout=60)
        if check and completed.returncode:
            raise ValueError(f"{program} failed with code {completed.returncode}")
        return completed

    version = run("lean", "--version").stdout.decode().strip()
    lake = run("lake", "--version").stdout.decode().strip()
    match = re.search(r"version ([\d.]+(?:-rc\d+)?),", version)
    require(match is not None and ("Lean version " + match[1] + ")") in lake,
            "Lean and Lake must use the same release")
    (work / "comparator.json").write_text(json.dumps(CONFIG), encoding="utf-8")
    for module, source in CASES.items():
        (work / (module + ".lean")).write_text(source, encoding="utf-8")
        run("lean", "-o", module + ".olean", module + ".lean")
        with (work / (module + ".ndjson")).open("xb") as dest:
            run("leanexport", module, "--", *PRIMITIVES, "trial", *AXIOMS, output=dest)
    run("leanchecker", "--silent", "--from-export", "Solution.ndjson")
    base = ["comparator", "--json", "--challenge-from-export", "Challenge.ndjson",
            "--solution-from-export"]
    default = run("lake", *base, "Solution.ndjson", check=False)
    # This is deliberately independent of the game's publication and proof pipeline.
    # Only the three source strings above are compiled. Never take player exports as input.
    results = {}
    for name in ["Solution", "Different"]:
        result = run("lake", *base, name + ".ndjson", "--inadvisably-no-sandbox", check=False)
        results[name] = judgement(result, name)
    return dict(fixture_only=True, version=version, lake=lake, replay="passed",
                isolated_attempt_exit=default.returncode,
                linux_namespaces_required=b"Linux namespaces" in default.stderr,
                comparator=results, sandboxed=False, paper_verified=False, official=False)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", required=True, type=Path, help="Trusted Windows Lean root with bin and lib")
    args = parser.parse_args()
    if sys.platform != "win32":
        parser.error("Use this diagnostic on Windows.")
    try:
        with tempfile.TemporaryDirectory(prefix="lean-fixture-") as scratch:
            report = trial(args.toolchain.resolve(strict=True), Path(scratch))
        print(json.dumps(report, indent=2))
        return 0
    except (OSError, subprocess.SubprocessError, ValueError, TypeError, KeyError) as error:
        print(f"Native Lean fixture could not be verified: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
