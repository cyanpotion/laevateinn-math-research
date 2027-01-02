"""Build all public announcements from the release commit, never from a later working tree."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PROJECT = "cyanpotion/laevateinn-math-research"
GAME = "src/laevateinn-math-research"
SECTIONS = ("新增 · Added", "改进 · Improved", "修复 · Fixed",
            "兼容性 · Compatibility", "已知问题 · Known issues")
SEMVER = r"(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)"
EMPTY = re.compile(r"(?i)\b(?:TODO|TBD|FIXME|placeholder)\b|待补充|待填写|稍后填写|待定|占位符")
HAN = re.compile(r"[\u3400-\u9fff]")


def read(path, commit=None):
    if not commit:
        return (ROOT / path).read_text("utf8")
    if not re.fullmatch("[a-f0-9]{40}", commit):
        raise ValueError("Use a full commit SHA")
    return subprocess.check_output(["git", "show", f"{commit}:{path}"], cwd=ROOT).decode("utf8").replace("\r\n", "\n")


def parse(text):
    entries = {}
    previous = None
    if "<!--" in text or "```" in text:
        raise ValueError("Use visible Markdown, without HTML comments or code fences")
    for block in re.split(r"(?m)^## ", text)[1:]:
        title, _, body = block.partition("\n")
        number, dot, description = title.partition(" · ")
        if not re.fullmatch(SEMVER, number) or not dot or not description.strip() or EMPTY.search(title):
            raise ValueError(f"Bad release heading: {title}")
        key = tuple(map(int, number.split(".")))
        if previous and previous <= key:
            raise ValueError(f"Duplicate or out-of-order version {number}")
        previous = key
        sections = re.split(r"(?m)^### (.+)\n", body)
        if tuple(sections[1::2]) != SECTIONS:
            raise ValueError(f"{number}: expected {SECTIONS}")
        for name, content in zip(sections[1::2], sections[2::2], strict=True):
            items = [line[2:].strip() for line in content.splitlines() if line.startswith("- ")]
            if (EMPTY.search(content) or not any(HAN.search(x) for x in items)
                    or not any(not HAN.search(x) and re.search(r"[a-zA-Z]{2,}", x) for x in items)):
                raise ValueError(f"{number} {name}: add Chinese and English notes, remove placeholders")
        entries[number] = "## " + block.strip() + "\n"
    if not entries:
        raise ValueError("No release notes in CHANGELOG.md")
    return entries


def load(tag=None, commit=None):
    version = ET.fromstring(read("pom.xml", commit)).findtext("{*}version")
    entries = parse(read("CHANGELOG.md", commit))
    settings = read("settings/LaevateinnSettings.x8l", commit)
    runtime = read(f"{GAME}/packaging/README-runtime.txt", commit)
    if (next(iter(entries)) != version or tag and tag != "v" + version
            or not re.search(r"(?m)^\s*gameVersion=" + re.escape(version) + r"\s*$", settings)
            or f"版本 {version}  ·  {{platform}} x64" not in runtime):
        raise ValueError("Tag, first changelog entry, pom.xml, runtime README and settings must match")
    for n in range(4):
        if f"0.1.{n}" not in entries:
            raise ValueError("Missing published release history")
    return version, entries[version]


def render(version, entry):
    base = f"https://github.com/{PROJECT}/releases/download/v{version}"
    github = entry + f"""
### 免费完整版 · Free downloads

- [Windows x64 ZIP]({base}/Laevateinn-windows-x64.zip) — `windows/Laevateinn.cmd`
- [Linux x64 tar.gz]({base}/Laevateinn-linux-x64.tar.gz) — `./linux/Laevateinn.sh`
- [源码与许可 · Sources and licenses]({base}/SOURCE-MATERIALS.md) · [SHA-256]({base}/ARCHIVES.sha256)

升级前退出游戏，备份玩家档案、论文库和工作目录，解压到新目录。联网研究使用你的 ChatGPT 方案，可能产生费用，可执行本机命令并向外部服务发送资料。请核查研究结论。
Back up your profile, papers and workspace before upgrading. Extract into a new folder. Online research uses your ChatGPT plan, may incur charges, run local commands and share data with external services. Verify the results independently.

[使用和隐私说明 · Terms and privacy](https://github.com/{PROJECT}/blob/v{version}/{GAME}/packaging/EULA.md)
"""
    steam = re.sub(r"(?m)^#{2,3} (.*)$", r"[h2]\1[/h2]", entry)
    steam = re.sub(r"\[([^\]]+)\]\((https://[^)]+)\)", r"[url=\2]\1[/url]", steam)
    steam = re.sub(r"\*\*(.+?)\*\*", r"[b]\1[/b]", steam).replace("`", "")
    return {"github.md": github, "itch.md": entry, "steam.bbcode": steam}


def digest(entry):
    return hashlib.sha256(entry.encode()).hexdigest()


def verify_announcements(report, app, version, entry):
    notes = report.get("announcements") or {}
    if notes.get("sha256") != digest(entry) or notes.get("version") != version:
        raise ValueError("Announcements must match this changelog and version")
    if not re.fullmatch(r"https://xenoamess\.itch\.io/laevateinn-math-research/devlog/[1-9]\d*/[\w-]+/?",
                        notes.get("itch", "")):
        raise ValueError("Provide the published itch.io devlog URL")
    if not app and (notes.get("steam") or report.get("steam_delivery") != "staged"):
        raise ValueError("Mark Steam staged and omit the Steam announcement until a production app is configured")
    if app and not re.fullmatch(rf"https://store\.steampowered\.com/news/app/{re.escape(app)}/view/[1-9]\d*/?",
                                notes.get("steam", "")):
        raise ValueError("Provide the Steam news URL for the production app")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--commit")
    parser.add_argument("--tag")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--check-announcements", action="store_true")
    args = parser.parse_args()
    version, entry = load(args.tag, args.commit)
    if args.check_announcements:
        verify_announcements(json.loads(os.environ["CHANNEL_RECEIPT"]), os.getenv("STEAM_RELEASE_APP_ID"),
                             version, entry)
    if args.out:
        args.out.mkdir(parents=True, exist_ok=True)
        for name, text in render(version, entry).items():
            (args.out / name).write_text(text, encoding="utf8", newline="\n")
    print(f"Changelog v{version} OK, SHA256 {digest(entry)}")


if __name__ == "__main__":
    main()
