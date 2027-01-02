"""Publish the illustrated guide with the matching game release."""
from html import escape
import json
from pathlib import Path
import re
import shutil
import struct
from string import Template

HERE = Path(__file__).resolve().parent
VERSION = "0.3.0"
LANGS = ("zh-CN", "en")


def build(folder, art, site):
    chapters = json.loads((HERE / "tour.json").read_text("utf8"))
    assets = folder / "assets"
    for name in ("tour.css", "tour.js"):
        shutil.copyfile(HERE / name, assets / name)
    shots = HERE.parent / "screenshots" / ("tour-" + VERSION)
    (assets / "tour").mkdir()
    shutil.copyfile(art / "studio-faces.png", assets / "tour/faces.png")
    for lang in LANGS:
        target = assets / "tour" / lang
        target.mkdir()
        ids = set()
        for chapter in chapters:
            for step in chapter["steps"]:
                key = step["id"]
                if not re.fullmatch("[a-z][a-z0-9-]*", key) or key in ids:
                    raise ValueError(f"Invalid or repeated tour step {key}")
                ids.add(key)
                if key == "faces":
                    continue
                source = shots / lang / (key + ".png")
                with source.open("rb") as file:
                    header = file.read(24)
                if header[:8] != b"\x89PNG\r\n\x1a\n" or struct.unpack(">II", header[16:]) != (1440, 900):
                    raise ValueError(f"Expected a 1440 × 900 PNG for {lang}/{key}")
                shutil.copyfile(source, target / source.name)
        page = render(chapters, lang, site)
        (folder / lang / "tour.html").write_text(page, encoding="utf8", newline="\n")


def highlight(box):
    if not box:
        return ""
    x, y, w, h = box
    if not (0 <= x < x + w <= 1440 and 0 <= y < y + h <= 900):
        raise ValueError(f"Tour highlight outside image: {box}")
    style = f"left:{x/14.4:.3f}%;top:{y/9:.3f}%;width:{w/14.4:.3f}%;height:{h/9:.3f}%"
    return f'<span class="mark" style="{style}"></span>'


def render(chapters, lang, site):
    def tr(zh, en):
        return en if lang == "en" else zh

    original = tr("打开原图", "Full image")
    title = tr("功能图册", "Illustrated guide")
    tabs, slides = [], []
    total = sum(len(c["steps"]) for c in chapters)
    for chapter in chapters:
        steps = chapter["steps"]
        name = escape(chapter[lang])
        first = steps[0]["id"]
        tabs.append(f'<a href="#{first}">{name}</a>')
        links = "".join(f'<li><a href="#{s["id"]}">{escape(s[lang][0])}</a></li>' for s in steps)
        for step in steps:
            key = step["id"]
            heading, body = map(escape, step[lang])
            if not heading or not body:
                raise ValueError(f"Missing tour copy for {lang}/{key}")
            version = chapter["version"]
            atlas = key == "faces"
            src = "../assets/tour/" + ("faces.png" if atlas else f"{lang}/{key}.png")
            size = 'width="1402" height="1122"' if atlas else 'width="1440" height="900"'
            label = tr("游戏原画", "Portrait sheet") if atlas else (
                tr("官网截图", "Website") if key == "web" else tr("游戏实机", "In game"))
            index = len(slides) + 1
            slides.append(f"""
<article id="{key}" data-chapter="{first}">
  <a class="frame" href="{src}" target="_blank" rel="noopener" aria-label="{original} · {heading}">
    <img src="{src}" {size} loading="lazy" alt="{heading}">
    {highlight(step.get('focus'))}
  </a>
  <div class="caption">
    <div class="eyebrow">{version} &nbsp; / &nbsp; {name} &nbsp; · &nbsp; {label}<span>{index:02} / {total}</span></div>
    <h2>{heading}</h2>
    <p>{body}</p>
    <ol>{links}</ol>
  </div>
</article>""")
    return Template((HERE / "tour.html").read_text("utf8")).substitute(
        lang=lang, alt_lang=tr("en", "zh-CN"), switch=tr("English", "简体中文"),
        site=site, title=title, game=tr("与莱雯婷博士一起的快乐数学研究时光", "Mathematical Days with Dr. Lævateinn"),
        tabs="".join(tabs), slides="".join(slides), version=VERSION,
        home=tr("返回官网", "Game site"), chapters=tr("按功能浏览", "Browse by feature"),
        previous=tr("上一张", "Previous"), following=tr("下一张", "Next"),
        focus=tr("标出位置", "Show highlights"), original=original,
        print=tr("打印整册 / 存为 PDF", "Print all / Save PDF"),
        notes=tr("更新日志", "Release notes"), tips=tr("回信与恢复指南", "Replies and recovery"),
        intro=tr("0.2.0 至 0.3.0 的功能，使用 0.3.0 无窗口游戏画面演示。对话由本地脚本提供，档案和论文为演示数据。标框仅用于图解。可用方向键翻页。",
                 "Features from 0.2.0 through 0.3.0, captured in 0.3.0 without a game window. Local scripts supplied the dialogue and sample data. Highlights are guide annotations. Use the arrow keys to browse."))
