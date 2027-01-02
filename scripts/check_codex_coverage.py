"""Require a single verification owner for each item in the bundled app-server protocol."""
from collections import Counter
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
GAME = ROOT / "src/laevateinn-math-research"


def check(folder):
    def names(file, field):
        source = (folder / (file + ".ts")).read_text("utf8").split("export type ", 1)[1]
        return set(re.findall(r'"' + field + r'"\s*:\s*"([^"]+)"', source))

    errors = (folder / "v2/CodexErrorInfo.ts").read_text("utf8").split("export type CodexErrorInfo =", 1)[1]
    expected = {
        "request": names("ServerRequest", "method"),
        "notification": names("ServerNotification", "method"),
        "item": names("v2/ThreadItem", "type"),
        "error": set(re.findall(r'"(\w+)"', errors)),
        # Numeric errors come from app-server/src/error_code.rs, outside the TS schema.
        "rpc": {"-32001", "-32600", "-32601", "-32602", "-32603"},
    }
    rows = (GAME / "docs/codex-roadmap.md").read_text("utf8").split("## 逐项索引", 1)[1]
    owners = {key: Counter() for key in expected}
    for line in rows.splitlines():
        if not line.startswith("| B"):
            continue
        batch, category, items = [part.strip() for part in line.split("|")[1:-1]]
        if not re.fullmatch(r"B(?:0[1-9]|10) [^|]+", batch):
            raise ValueError("Invalid verification group " + batch)
        owners[category].update(re.findall(r"`([^`]+)`", items))
    for category, actual in owners.items():
        if not expected[category] or actual != Counter(expected[category]):
            missing = expected[category] - actual.keys()
            extra = actual - Counter(expected[category])
            raise ValueError(f"{category} assignments changed. Missing {sorted(missing)}, extra {dict(extra)}")
        print(category, len(actual))


if __name__ == "__main__":
    check(Path(sys.argv[1]))
