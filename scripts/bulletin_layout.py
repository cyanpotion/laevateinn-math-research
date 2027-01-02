"""Typeset one bilingual issue for the archive and the book channel."""
from html import escape, unescape
from pathlib import Path
import re

import release_notes as notes

CSS = Path(__file__).with_name("bulletin.css")
KINDS = {"cover", "letter", "contents", "essay", "clock", "shot", "math", "faces", "credits", "end", "chapter"}
TEXT = {"text", "note", "strong", "pull", "sig", "time", "toc"}


def artwork(root, name):
    if not re.fullmatch(r"[a-z][a-z0-9-]*\.(png|svg)", name):
        raise ValueError("Choose a local PNG or vector diagram")
    path = (root / "art" / name).resolve()
    if not path.is_relative_to(root):
        raise ValueError("Artwork must live inside the issue")
    return path


def blocks(data):
    for page in data.get("pages", []):
        yield from page.get("body", [])


def validate(data):
    if not re.fullmatch(r"[0-9]{2,}", data["number"]):
        raise ValueError("Expected the issue number, e.g. 01")
    preview = data.get("sample", [])
    if any(type(n) is not int or n < 1 for n in preview) or len(set(preview)) != len(preview):
        raise ValueError("Invalid preview page selection")
    if not data.get("pages"):
        return
    if data["pages"][0].get("layout") != "cover" or sum("changes" in p for p in data["pages"]) != 1:
        raise ValueError("Include a cover and one release notes section")
    indexed = {row["id"] for row in data["steps"]}
    placed, annotated = [], []
    for page in data["pages"]:
        if "layout" in page:
            for lang in ("zh-CN", "en"):
                if len(page.get(lang, ())) != 2 or not all(isinstance(x, str) and x.strip() for x in page[lang]):
                    raise ValueError("Provide the heading and title in both languages")
        if "changes" in page:
            counts = page["changes"]
            if any(type(n) is not int or n <= 0 for n in counts) or sum(counts) != len(notes.SECTIONS):
                raise ValueError("Cover all change categories exactly once")
        elif "plate" in page:
            placed.append(page["plate"])
            if "aside" in page:
                annotated.append(page["aside"])
        elif page["layout"] not in KINDS:
            raise ValueError("Unknown page layout")
    for part in blocks(data):
        kind = part[0]
        if kind == "capture":
            placed.append(part[1])
        elif kind in TEXT:
            if len(part) != 3 or not all(isinstance(s, str) and s.strip() for s in part[1:]):
                raise ValueError("Supply text in both languages")
        elif kind not in ("art", "lines"):
            raise ValueError("Unknown page element")
    embedded = [part[1] for part in blocks(data) if part[0] == "capture"]
    if sorted(placed) != sorted(indexed) or sorted(annotated) != sorted(embedded):
        raise ValueError("Use each image once and keep its review caption")


def pages(data):
    if data.get("pages"):
        return data["pages"]
    return [{"layout": "cover", **{lang: ["", data[lang][0]] for lang in ("zh-CN", "en")},
             "body": [["text", data["zh-CN"][1], data["en"][1]]]},
            *({"plate": step["id"]} for step in data["steps"]), {"changes": [1] * len(notes.SECTIONS)}]


def render(root, data, lang, entry):
    en = lang == "en"
    def tr(zh, eng):
        return eng if en else zh

    series = tr("研究室手记", "Notes from the Study")
    number = data["number"]
    title, *sections = notes.localized(entry, lang).split("\n### ")
    version = data["version"]
    steps = {step["id"]: step[lang] for step in data["steps"]}
    sheets = []

    def capture(key):
        return f'<img src="{(root / lang / (key + ".png")).as_uri()}">'

    def element(part):
        kind = part[0]
        if kind == "lines":
            return '<div class="lines"></div>'
        if kind == "art":
            src = artwork(root, part[1])
            style = "graph" if src.suffix == ".svg" else "art"
            return f'<img class="{style}" src="{src.as_uri()}">'
        if kind == "capture":
            return capture(part[1])
        return f'<p class="{kind}">{escape(part[1 + en])}</p>'

    for page in pages(data):
        if "changes" in page:
            offset = 0
            for n, count in enumerate(page["changes"], 1):
                inner = []
                for section in sections[offset:offset+count]:
                    name, *lines = section.splitlines()
                    inner.append(f"<h2>{escape(name)}</h2>")
                    for line in lines:
                        if line.startswith("- "):
                            text = re.sub(r"\[([^\]]+)\]\(https://[^)]+\)", r"\1", line[2:])
                            inner.append("<p>" + escape(text.replace("**", "").replace("\x60", "")) + "</p>")
                offset += count
                label = tr("更新日志", "Release notes")
                sheets.append(("changes", f"{label}　/　{n:02}", title[3:].strip(), "".join(inner)))
        elif "plate" in page:
            key = page["plate"]
            name, text = steps[key]
            content = [capture(key), f'<p>{escape(text)}</p>']
            if "aside" in page:
                heading, note = steps[page["aside"]]
                content.append(f'<aside><b>{escape(heading)}</b><p>{escape(note)}</p></aside>')
            for part in page.get("body", []):
                content.append(element(part))
            sheets.append(("shot field", tr("实机复盘", "Field notes"), name, "".join(content)))
        else:
            label, name = page[lang]
            sheets.append((page["layout"], label, name, "".join(map(element, page["body"]))))
    out = [f'<!doctype html><html lang="{lang}"><meta charset="utf-8">',
           '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; img-src file:; style-src \'unsafe-inline\'">',
           f'<title>{series} {number}</title><style>{CSS.read_text("utf8")}</style><body>']
    for i, (kind, label, title, body) in enumerate(sheets, 1):
        section = f"{series}　/　{number}" if i == 1 else f"LÆVATEINN　/　{number}"
        left = tr("与莱雯婷博士一起的快乐数学研究时光", "Mathematical Days with Dr. Lævateinn") if i == 1 else series
        right = "XenoAmess" if i == 1 else f"{i:02}"
        label = label or tr("版本回顾", "Release review")
        out.append(f'<section class="{kind}"><header><span>{escape(label)}</span><span>{section}</span></header>'
                   f'<main><h1>{escape(title)}</h1>{body}</main>'
                   f'<footer><span>{left}　·　v{version}</span><i>{right}</i></footer></section>')
    return "".join(out) + "</body></html>"


def finish(pdf, html, target, number):
    import pymupdf as fitz
    titles = [unescape(x) for x in re.findall(r"<h1>(.*?)</h1>", html)]
    with fitz.open(stream=pdf, filetype="pdf") as book:
        if len(book) != len(titles):
            raise ValueError(f"Expected {len(titles)} pages, got {len(book)}")
        book.set_metadata({"title": titles[0], "author": "XenoAmess", "subject": "Notes from the Study " + number})
        book.set_toc([[1, title, index] for index, title in enumerate(titles, 1)])
        for index, (page, section) in enumerate(zip(book, html.split("<section ")[1:]), 1):
            text = page.get_text()
            if ("\ufffd" in text or page.get_links() or any(b[0] < -1 or b[1] < -1 or
                    b[2] > page.rect.width + 1 or b[3] > page.rect.height + 1 for b in page.get_text("blocks"))):
                raise ValueError(f"Check text, links and margins on page {index}")
            def compact(value):
                return re.sub(r"\s|[\u200b\u00ad]", "", value)
            visible = compact(text)
            for paragraph in re.findall(r"<(?:p|h1|h2|b)\b[^>]*>([^<]+)<", section):
                if compact(unescape(paragraph)) not in visible:
                    raise ValueError(f"Truncated or missing text on page {index}")
            for num in re.findall(r'<p class="toc">(\d+)\s', section):
                line = next((b for b in page.get_text("blocks") if b[4].strip().startswith(num)), None)
                if not line or not 0 < int(num) <= len(book):
                    raise ValueError(f"Invalid table of contents entry {num} on page {index}")
                page.insert_link({"kind": fitz.LINK_GOTO, "from": fitz.Rect(27, line[1]-4, page.rect.width-27, line[3]+4),
                                  "page": int(num)-1, "to": fitz.Point(0, 0)})
        result = book.tobytes(garbage=4, deflate=True)
    with fitz.open(stream=result, filetype="pdf") as check:
        links = [link for page in check for link in page.get_links()]
        if len(links) != html.count('class="toc"') or any(l["kind"] != fitz.LINK_GOTO for l in links):
            raise ValueError("Check internal navigation")
    with target.open("xb") as out:
        out.write(result)
