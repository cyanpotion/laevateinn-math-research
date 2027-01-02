"""Render both store pages from one release and its localized history."""
import argparse
from html import escape
import json
from pathlib import Path
import re
import shutil
from string import Template
import sys
import hashlib

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import release_notes


def inline(text):
    # Only the inline markup used in the current release history.
    text = escape(text)
    text = re.sub(r"`([^`]+)`", r"<code>\1</code>", text)
    text = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", text)
    return re.sub(r"\[([^]]+)\]\((https://github\.com/[^ )]+)\)", r'<a href="\2">\1</a>', text)


def history(entries, lang):
    """The existing changelog pairs Chinese and English headings and groups the bullets by language."""
    en = lang == "en"
    label = "What’s new" if en else "更新日志"
    anchors = {version: "v" + version for version in entries}
    links = " ".join(f'<a href="#{anchor}">{v}</a>' for v, anchor in anchors.items())
    output = [f'<article id="notes"><span class="kicker">{label}</span>',
              f'<div class="versions">{links}</div>']
    for i, (version, entry) in enumerate(entries.items()):
        title, *sections = entry.split("\n### ")
        names = title.strip().split(" · ", 1)[1].split(" / ", 1)
        if len(names) != 2 or not all(name.strip() for name in names):
            raise ValueError(f"Missing translated title for {version}")
        output.append(f'<section id="{anchors[version]}"><h2>{version} · {escape(names[int(en)])}</h2>')
        for j, section in enumerate(sections):
            heading, *lines = section.strip().splitlines()
            heading = heading.split(" · ")[int(en)]
            items = [s[2:] for s in lines if s.startswith("- ")]
            # This preview assumes the current paired bullet format. Avoid guessing from the writing system.
            if not items or len(items) % 2:
                raise ValueError(f"Pair both translations for {version} {heading}")
            half = len(items) // 2
            bullets = items[half:] if en else items[:half]
            opened = " open" if i == j == 0 else ""
            output.append(f"<details{opened}><summary>{escape(heading)}</summary><ul>")
            output.extend(f"<li>{inline(s)}</li>" for s in bullets)
            output.append("</ul></details>")
        output.append("</section>")
    return "\n".join(output + ["</article>"])


SITE = "https://cyanpotion.github.io/laevateinn-math-research/"


def check_page(page, lang, version, entries):
    for mark in (f'lang="{lang}"', f'<link rel="canonical" href="{SITE}{lang}/">',
                 f'property="og:image" content="{SITE}assets/{lang}-bookmark.png"',
                 f'/releases/download/v{version}/Laevateinn-windows-x64.zip',
                 f'/releases/download/v{version}/Laevateinn-linux-x64.tar.gz',
                 *[f'id="v{v}"' for v in entries]):
        if mark not in page:
            raise ValueError(f"Missing {lang} field: {mark}")
    shots = re.findall(r'<img [^>]*src="([^"]+)"', page)
    if shots != [f"../assets/{lang}-{shot}.png" for shot in ("pool", "chat", "draft", "bookmark")]:
        raise ValueError(f"Wrong screenshot set for {lang}")
    if page.count("<summary>") != len(entries) * len(release_notes.SECTIONS):
        raise ValueError(f"Missing release sections for {lang}")


def build(folder, published=None):
    candidate, _ = release_notes.load()
    entries = release_notes.parse(release_notes.read("CHANGELOG.md"))
    version = published or candidate
    if version not in entries:
        raise ValueError(f"Unknown published release {version}")
    # Don't advertise later candidates or their download links.
    while next(iter(entries)) != version:
        del entries[next(iter(entries))]
    titles = json.loads((HERE.parent / "steam-copy.json").read_text("utf8"))
    html = {}
    for lang, key in (("zh-CN", "schinese"), ("en", "english")):
        template = Template((HERE / f"{lang}.html").read_text("utf8"))
        page = template.substitute(version=version, changelog=history(entries, lang))
        check_page(page, lang, version, entries)
        if f'<title>{escape(titles[key]["name"])}</title>' not in page:
            raise ValueError(f"Check {lang} game name against Steam copy")
        html[lang] = page

    # Refuse to merge into an existing tree, including a previous review copy.
    folder.mkdir(parents=True, exist_ok=False)
    assets = folder / "assets"
    assets.mkdir()
    shutil.copyfile(HERE / "index.html", folder / "index.html")
    for name in ("study.css", "switch.js"):
        shutil.copyfile(HERE / name, assets / name)
    studio = ROOT / release_notes.GAME / "src/main/resources/art/studio.png"
    shutil.copyfile(studio, assets / studio.name)
    shots = HERE.parent / "screenshots"
    for lang, page in html.items():
        for shot in ("pool", "chat", "draft"):
            name = f"{lang}-{shot}.png"
            shutil.copyfile(shots / "bilingual" / name, assets / name)
        capture = "bookmark-en.png" if lang == "en" else "bookmark-zh.png"
        shutil.copyfile(shots / "0.2.0" / capture, assets / f"{lang}-bookmark.png")
        (folder / lang).mkdir()
        (folder / lang / "index.html").write_text(page, encoding="utf8", newline="\n")
    manifest = {file.relative_to(folder).as_posix(): hashlib.sha256(file.read_bytes()).hexdigest()
                for file in sorted(folder.rglob("*")) if file.is_file()}
    (folder / "site.json").write_text(json.dumps({"version": version, "sha256": manifest},
                                               indent=2) + "\n", encoding="utf8", newline="\n")
    print(f"v{version}, {len(entries)} releases, 2 languages. Open {folder / 'index.html'}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path, help="New directory for the offline copy")
    parser.add_argument("--published", help="Latest public tag, including v")
    args = parser.parse_args()
    build(args.destination.resolve(), args.published.removeprefix("v") if args.published else None)
