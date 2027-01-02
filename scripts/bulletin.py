"""Compile a private, illustrated release issue. Commit only its verifiable receipt."""
import argparse
import hashlib
from html import escape
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import release_notes as notes

LANGS = ("zh-CN", "en")
DEFAULT = "F:/cyan_potion/publications/laevateinn" if Path("F:/cyan_potion").is_dir() else None


def digest(data):
    return hashlib.sha256(data).hexdigest()


def directory(version):
    base = os.getenv("LAEVATEINN_PUBLICATIONS", DEFAULT)
    if not base or not Path(base).is_absolute():
        raise ValueError("Set LAEVATEINN_PUBLICATIONS to a private absolute path outside the checkout")
    root = (Path(base) / "desk" / ("v" + version)).resolve()
    if root.is_relative_to(notes.ROOT):
        raise ValueError("Keep issue sources and PDFs outside the public checkout")
    return root


def receipt_path(version):
    return f"docs/bulletin/v{version}.json"


def validate(data, version, entry):
    if (set(data) != {"version", "changelog", "plates", "source", "pdf"}
            or data["version"] != version or data["changelog"] != notes.digest(entry)
            or type(data["plates"]) is not int or data["plates"] < 1
            or not isinstance(data["pdf"], dict) or set(data["pdf"]) != set(LANGS)):
        raise ValueError("Missing or stale issue. Run scripts/bulletin.py seal before freezing the tag")
    hashes = [data["source"], *data["pdf"].values()]
    if any(not isinstance(h, str) or not re.fullmatch("[0-9a-f]{64}", h) for h in hashes) or len(set(hashes)) != 3:
        raise ValueError("Expected distinct SHA-256 values for both editions and the source")


def check(version, entry, commit=None, local=False):
    data = json.loads(notes.read(receipt_path(version), commit))
    validate(data, version, entry)
    if local:
        root = directory(version)
        draft, fingerprint = sources(root, version, entry)
        if fingerprint != data["source"] or len(draft["steps"]) != data["plates"]:
            raise ValueError("The internal issue changed after sealing")
        for lang, expected in data["pdf"].items():
            if digest((root / fingerprint / (lang + ".pdf")).read_bytes()) != expected:
                raise ValueError("Private PDF changed: " + lang)
    return data


def initialize(root, version):
    root.mkdir(parents=True, exist_ok=True)
    for lang in LANGS:
        (root / lang).mkdir(exist_ok=True)
    example = {"id": "opening", "zh-CN": ["", ""], "en": ["", ""]}
    source = {"version": version, "zh-CN": ["", ""], "en": ["", ""], "steps": [example]}
    with (root / "source.json").open("x", encoding="utf8", newline="\n") as file:
        json.dump(source, file, ensure_ascii=False, indent=2)
        file.write("\n")


def sources(root, version, entry):
    data = json.loads((root / "source.json").read_text("utf8"))
    if data["version"] != version or not data["steps"]:
        raise ValueError("Expected at least one illustrated walkthrough for this version")
    fingerprint = hashlib.sha256(json.dumps(data, sort_keys=True).encode())
    fingerprint.update(notes.digest(entry).encode())
    fingerprint.update(Path(__file__).read_bytes().replace(b"\r\n", b"\n"))
    fingerprint.update((HERE / "bulletin.css").read_bytes().replace(b"\r\n", b"\n"))
    seen = set()
    for row in [data, *data["steps"]]:
        for lang in LANGS:
            pair = row[lang]
            if not isinstance(pair, list) or len(pair) != 2 or any(
                    not isinstance(x, str) or not x.strip() or notes.EMPTY.search(x) for x in pair):
                raise ValueError(f"Complete {lang} editorial copy and remove placeholders")
        if row is data:
            continue
        key = row["id"]
        if not re.fullmatch("[a-z][a-z0-9-]*", key) or key in seen:
            raise ValueError("Each plate needs a unique ID")
        seen.add(key)
        for lang in LANGS:
            image = root / lang / (key + ".png")
            if not image.resolve().is_relative_to(root):
                raise ValueError("Keep captures in this issue")
            payload = image.read_bytes()
            if not payload.startswith(b"\x89PNG\r\n\x1a\n"):
                raise ValueError("Use local PNG captures")
            fingerprint.update(digest(payload).encode())
    return data, fingerprint.hexdigest()


def render(root, data, lang, entry):
    en = lang == "en"
    label = "Research desk · Staff edition" if en else "研究室内刊 · 内部交流"
    heading, lead = map(escape, data[lang])
    title, *sections = notes.localized(entry, lang).split("\n### ")
    sheets = [f'<section class="cover"><h1>{heading}</h1><p>{lead}</p><b>{escape(title[3:].strip())}</b>']
    for step in data["steps"]:
        name, text = map(escape, step[lang])
        url = (root / lang / (step["id"] + ".png")).as_uri()
        sheets.append(f'<section><img src="{url}"><h2>{name}</h2><p>{text}</p>')
    for section in sections:
        name, *lines = section.splitlines()
        items = "".join(f"<li>{escape(line[2:])}</li>" for line in lines if line.startswith("- "))
        sheets.append(f'<section class="notes"><h1>{escape(name)}</h1><ul>{items}</ul>')
    css = (HERE / "bulletin.css").read_text("utf8")
    pages = "".join(f'{body}<footer>{label}　 /　 v{data["version"]}　 ·　 {i:02} / {len(sheets)}</footer></section>'
                    for i, body in enumerate(sheets, 1))
    return f'<!doctype html><html lang="{lang}"><meta charset="utf-8"><title>{label}</title><style>{css}</style>{pages}</html>'


def print_pdf(html, target):
    browser = (os.getenv("BULLETIN_CHROME") or shutil.which("google-chrome") or shutil.which("chromium")
               or "C:/Program Files/Google/Chrome/Application/chrome.exe")
    with tempfile.TemporaryDirectory(prefix="issue-") as work:
        page = Path(work) / "issue.html"
        page.write_text(html, "utf8")
        subprocess.run([browser, "--headless", "--disable-background-networking", "--no-first-run",
                        "--no-default-browser-check", "--no-pdf-header-footer", f"--user-data-dir={work}/profile",
                        f"--print-to-pdf={work}/issue.pdf", page.as_uri()], check=True, timeout=120,
                       capture_output=True)
        pdf = (Path(work) / "issue.pdf").read_bytes()
        if (not pdf.startswith(b"%PDF-") or b"file:///" in pdf
                or len(re.findall(rb"/Type\s*/Page\b", pdf)) != html.count("<section")
                or pdf.count(b"/Subtype /Image") < html.count("<img ")):
            raise ValueError("Check page breaks, local links and missing images in the print layout")
        with target.open("xb") as f:
            f.write(pdf)


def seal(root, version, entry):
    data, fingerprint = sources(root, version, entry)
    out = root / fingerprint
    out.mkdir(exist_ok=True)
    hashes = {}
    path = notes.ROOT / receipt_path(version)
    previous = json.loads(path.read_text("utf8")) if path.exists() else {}
    for lang in LANGS:
        target = out / (lang + ".pdf")
        if not target.exists():
            print_pdf(render(root, data, lang, entry), target)
        pdf = target.read_bytes()
        hashes[lang] = digest(pdf)
        if (not pdf.startswith(b"%PDF-") or pdf.count(b"/Subtype /Image") < len(data["steps"])
                or previous.get("source") == fingerprint and previous["pdf"][lang] != hashes[lang]):
            raise ValueError("Unverified cached PDF: " + lang)
    receipt = dict(version=version, changelog=notes.digest(entry), plates=len(data["steps"]),
                   source=fingerprint, pdf=hashes)
    validate(receipt, version, entry)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(receipt, indent=2) + "\n", "utf8", newline="\n")
    check(version, entry, local=True)
    print(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["init", "seal", "check", "verify"])
    parser.add_argument("--tag")
    parser.add_argument("--commit")
    args = parser.parse_args()
    if args.commit and args.action not in ("verify", "check"):
        parser.error("Use --commit only for read-only checks")
    version, entry = notes.load(args.tag, args.commit)
    if args.action == "init":
        initialize(directory(version), version)
        print(directory(version))
    elif args.action == "seal":
        seal(directory(version), version, entry)
    else:
        check(version, entry, args.commit, local=args.action == "verify")
    print("Internal issue v" + version, args.action, "OK")


if __name__ == "__main__":
    main()
