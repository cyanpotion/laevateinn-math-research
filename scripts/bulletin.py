"""Compile a bilingual issue for staff and readers. Commit only its verifiable receipt."""
import argparse
import hashlib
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
import bulletin_layout as layout
from bulletin_layout import render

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
            raise ValueError("The issue changed after sealing")
        for lang, expected in data["pdf"].items():
            if digest((root / fingerprint / (lang + ".pdf")).read_bytes()) != expected:
                raise ValueError("Sealed PDF changed: " + lang)
    return data


def initialize(root, version, number="01"):
    root.mkdir(parents=True, exist_ok=True)
    for lang in LANGS:
        (root / lang).mkdir(exist_ok=True)
    example = {"id": "opening", "zh-CN": ["", ""], "en": ["", ""]}
    source = {"version": version, "number": number, "sample": [], "zh-CN": ["", ""], "en": ["", ""], "steps": [example]}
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
    fingerprint.update(Path(layout.__file__).read_bytes().replace(b"\r\n", b"\n"))
    layout.validate(data)
    text = json.dumps(data, ensure_ascii=False) + "\n" + entry
    if notes.EMPTY.search(text) or re.search(
            r"(?i)-----BEGIN [\w ]*PRIVATE KEY-----|\bsk-[\w-]{12,}|\bgh[pousr]_[\w]{12,}|"
            r"\bBearer\s+\S{12,}|[\w.+-]+@[\w.-]+\.\w+|\b[A-Z]:[\\/]|\bfile:/|\b(?:roadmap|prototype)\b|路线图|开发计划|未来提案|后续构想|下一版计划", text):
        raise ValueError("Review the issue for private data, unpublished plans or placeholder text")
    for part in layout.blocks(data):
        if part[0] == "art":
            path = layout.artwork(root, part[1])
            content = path.read_bytes()
            if path.suffix == ".svg" and re.search(rb"(?i)<script|<foreignObject|href\s*=|url\(|<!ENTITY", content):
                raise ValueError("Use a self-contained diagram")
            fingerprint.update(digest(content).encode())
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


def print_pdf(html, target, number):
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
                or pdf.count(b"/Subtype /Image") < html.count(".png\">")):
            raise ValueError("Check page breaks, local links and missing images in the print layout")
        layout.finish(pdf, html, target, number)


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
            print_pdf(render(root, data, lang, entry), target, data["number"])
        pdf = target.read_bytes()
        hashes[lang] = digest(pdf)
        if (not pdf.startswith(b"%PDF-") or len(re.findall(rb"/Subtype\s*/Image", pdf)) < len(data["steps"])
                or previous.get("source") == fingerprint and previous["pdf"][lang] != hashes[lang]):
            raise ValueError("Unverified cached PDF: " + lang)
    receipt = dict(version=version, changelog=notes.digest(entry), plates=len(data["steps"]),
                   source=fingerprint, pdf=hashes)
    validate(receipt, version, entry)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(receipt, indent=2) + "\n", "utf8", newline="\n")
    check(version, entry, local=True)
    print(out)



def pack(issues):
    """Export the same sealed files read in the studio. Never walk a private folder."""
    import io
    import zipfile
    import pymupdf as fitz

    products = {"book": {}, "sample": {}}
    for version, entry in issues:
        proof = check(version, entry, local=True)
        root = directory(version)
        draft, fingerprint = sources(root, version, entry)
        if fingerprint != proof["source"]:
            raise ValueError("The source changed while packaging")
        folder = root / fingerprint
        number = draft["number"]
        preview = draft.get("sample", [])
        for lang, expected in proof["pdf"].items():
            full = (folder / (lang + ".pdf")).read_bytes()
            if digest(full) != expected:
                raise ValueError("The PDF changed while packaging")
            name = f"Notes-from-the-Study-{number}-{lang}.pdf"
            if name in products["book"]:
                raise ValueError("Duplicate issue number")
            products["book"][name] = full
            if preview:
                with fitz.open(stream=full, filetype="pdf") as book, fitz.open() as sample:
                    if len(preview) >= len(book) or any(type(n) is not int or not 1 <= n <= len(book) for n in preview):
                        raise ValueError("Select a proper subset of the issue for the preview")
                    for n in preview:
                        sample.insert_pdf(book, from_page=n-1, to_page=n-1, links=False, annots=False)
                    products["sample"][f"Sample-{number}-{lang}.pdf"] = sample.tobytes(garbage=4, deflate=True)
    main = directory(issues[0][0])
    for channel, members in products.items():
        if not members:
            continue
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, "w") as bundle:
            for name, content in sorted(members.items()):
                bundle.writestr(zipfile.ZipInfo(name), content, compress_type=zipfile.ZIP_DEFLATED)
        with zipfile.ZipFile(stream) as bundle:
            if any(bundle.read(name) != content for name, content in members.items()):
                raise ValueError("ZIP differs from the sealed edition")
        payload = stream.getvalue()
        target = main / "delivery" / f"{channel}-{digest(payload)[:16]}.zip"
        target.parent.mkdir(exist_ok=True)
        if not target.exists():
            with target.open("xb") as file:
                file.write(payload)
        if target.read_bytes() != payload:
            raise ValueError("Invalid cached delivery")
        print(channel, target)


def issue(tag=None, commit=None, backfill=False):
    if not backfill:
        return notes.load(tag, commit)
    if not tag or not re.fullmatch("v" + notes.SEMVER, tag):
        raise ValueError("Choose the published version for a retrospective")
    entries = notes.parse(notes.read("CHANGELOG.md", commit))
    version = tag[1:]
    if version not in entries:
        raise ValueError("No matching release notes")
    return version, entries[version]

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["init", "seal", "check", "verify", "pack"])
    parser.add_argument("--tag")
    parser.add_argument("--commit")
    parser.add_argument("--number", help="Issue number for init, e.g. 02")
    parser.add_argument("--backfill", action="store_true", help="Use a historical changelog entry")
    parser.add_argument("--include", action="append", default=[], help="Also package this published tag")
    args = parser.parse_args()
    if args.backfill and args.commit:
        parser.error("Use --backfill in the current checkout")
    if args.include and args.action != "pack":
        parser.error("--include is only for pack")
    if args.action == "init" and not re.fullmatch(r"[0-9]{2,}", args.number or ""):
        parser.error("Use --number with the next issue number")
    if args.commit and args.action not in ("verify", "check"):
        parser.error("Use --commit only for read-only checks")
    version, entry = issue(args.tag, args.commit, args.backfill)
    if args.action == "init":
        initialize(directory(version), version, args.number)
        print(directory(version))
    elif args.action == "pack":
        pack([(version, entry), *(issue(tag, backfill=True) for tag in args.include)])
    elif args.action == "seal":
        seal(directory(version), version, entry)
    else:
        check(version, entry, args.commit, local=args.action == "verify")
    print("Notes from the Study v" + version, args.action, "OK")


if __name__ == "__main__":
    main()
