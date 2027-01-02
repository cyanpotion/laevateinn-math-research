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

sys.path.insert(0, str(HERE))
import feature_tour


def inline(text):
    # Only the inline markup used in the current release history.
    text = escape(text)
    text = re.sub(r"`([^`]+)`", r"<code>\1</code>", text)
    text = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", text)
    return re.sub(r"\[([^]]+)\]\((https://github\.com/[^ )]+)\)", r'<a href="\2">\1</a>', text)


def history(entries, lang):
    """Use the same localized entries as the distribution pipeline."""
    en = lang == "en"
    label = "What’s new" if en else "更新日志"
    anchors = {version: "v" + version for version in entries}
    links = " ".join(f'<a href="#{anchor}">{v}</a>' for v, anchor in anchors.items())
    output = [f'<article id="notes"><span class="kicker">{label}</span>',
              f'<div class="versions">{links}</div>']
    for i, (version, entry) in enumerate(entries.items()):
        title, *sections = release_notes.localized(entry, lang).split("\n### ")
        name = title.strip().split(" · ", 1)[1]
        output.append(f'<section id="{anchors[version]}"><h2>{version} · {escape(name)}</h2>')
        for j, section in enumerate(sections):
            heading, *lines = section.strip().splitlines()
            bullets = [s[2:] for s in lines if s.startswith("- ")]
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
    has_tour = feature_tour.VERSION in entries
    html = {}
    for lang, key in (("zh-CN", "schinese"), ("en", "english")):
        template = Template((HERE / f"{lang}.html").read_text("utf8"))
        guide = "Illustrated guide" if lang == "en" else "功能图册"
        link = f'<a class="button alt" href="tour.html">{guide}</a>' if has_tour else ""
        page = template.substitute(version=version, changelog=history(entries, lang), tour=link)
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
        clip = f"seats-30s.{lang}.mp4"
        trailer = HERE.parent / "video" / clip
        if f'src="../assets/{clip}"' not in page or trailer.stat().st_size < 100_000:
            raise ValueError(f"Missing localized video for {lang}")
        shutil.copyfile(trailer, assets / clip)
        capture = "bookmark-en.png" if lang == "en" else "bookmark-zh.png"
        shutil.copyfile(shots / "0.2.0" / capture, assets / f"{lang}-bookmark.png")
        (folder / lang).mkdir()
        (folder / lang / "index.html").write_text(page, encoding="utf8", newline="\n")
    if has_tour:
        feature_tour.build(folder, studio.parent, SITE)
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
