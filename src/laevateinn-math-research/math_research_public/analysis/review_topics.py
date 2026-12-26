"""按开题量表 v1.0 核对候选清单、计算分档并生成包含全部落选题的报告。"""
import argparse
import csv
from collections import Counter
from pathlib import Path

DIMENSIONS = ("问题动机", "新增内容", "数学后果", "适用范围", "文献排查", "先导证据", "证明路线", "形式化可行性")
CANDIDATES = ("编号", "题目", "来源")
REVIEWS = ("编号", *DIMENSIONS, "把握度", "冻结理由", "处置", "取舍依据", "复评条件", "证据")
INPUTS = {"candidates.tsv": CANDIDATES, "reviews.tsv": REVIEWS}
REPORT = "topic-review.md"
GRADES = ("A", "B", "C", "D", "X", "待补")
SECTIONS = {
    "优先审议": "优先审议",
    "条件预研": "有条件预研",
    "低分": "未入选 · D 档低分暂缓",
    "仅预研": "未入选 · C 档仅预研",
    "其他": "未入选 · 冻结、待补或其他原因",
}


def rate(points, frozen=False):
    """Return mathematical value, evidence, total and grade. None denotes missing evidence."""
    m, n, s, g, l, e, r, f = points
    veto = frozen or n == 0 or f == 0
    if None in points:
        return None, None, None, "X" if veto else "待补"
    v = 3*m + 4*n + 4*s + 3*g
    a = 2*l + 2*e + r + f
    if veto:
        grade = "X"
    elif v+a >= 85 and v >= 56 and min(m,l,e,r,f) >= 3 and min(n,s) >= 4:
        grade = "A"
    elif v+a >= 70 and v >= 50 and min(m,n,s,l,r) >= 3 and min(e,f) >= 2:
        grade = "B"
    elif v+a >= 55 and v >= 40:
        grade = "C"
    else:
        grade = "D"
    return v, a, v+a, grade


def initialize(folder):
    folder.mkdir(parents=True, exist_ok=True)
    for name, fields in INPUTS.items():
        path = folder / name
        if not path.exists():
            with path.open("x", encoding="utf-8") as stream:
                stream.write("\t".join(fields) + "\n")


def read_table(path, fields):
    rows = {}
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.reader(stream, delimiter="\t", strict=True)
        if tuple(next(reader, ())) != fields:
            raise ValueError(f"{path} 表头应为 {'、'.join(fields)}")
        for values in reader:
            if not values:
                continue
            if len(values) != len(fields):
                raise ValueError(f"{path} 第 {reader.line_num} 行应有 {len(fields)} 列")
            row = dict(zip(fields, (s.strip() for s in values)))
            key = row["编号"]
            for field, value in row.items():
                if field not in DIMENSIONS and field != "冻结理由" and value in {"", "—", "待填"}:
                    raise ValueError(f"{path} 第 {reader.line_num} 行缺少{field}")
            if key in rows:
                raise ValueError(f"{path} 编号重复 {key}")
            rows[key] = row
    return rows


def table_row(values):
    def escape(x):
        if x is None:
            return "—"
        return str(x).replace("|", "&#124;").replace("\r", "").replace("\n", "<br>")
    return "| " + " | ".join(map(escape, values)) + " |"


def render(folder):
    candidates, reviews = [read_table(folder / name, fields) for name, fields in INPUTS.items()]
    if not candidates:
        raise ValueError("候选登记为空")
    if candidates.keys() != reviews.keys():
        missing = sorted(candidates.keys() - reviews.keys())
        extra = sorted(reviews.keys() - candidates.keys())
        raise ValueError(f"登记与审核不一致，漏评 {missing}，未登记 {extra}")
    counts = Counter()
    groups = {name: [] for name in SECTIONS}
    details = []
    for key, candidate in candidates.items():
        row = reviews[key]
        points = []
        for field in DIMENSIONS:
            raw = row[field]
            if raw and (len(raw) != 1 or raw not in "012345"):
                raise ValueError(f"{key} 的{field}应为 0～5 的整数或空白")
            points.append(int(raw) if raw else None)
        if row["把握度"] not in ("高", "中", "低"):
            raise ValueError(f"{key} 缺少有效把握度")
        reason = row["冻结理由"]
        frozen = reason not in ("", "—")
        v, a, total, grade = rate(points, frozen)
        if grade == "X" and not frozen:
            raise ValueError(f"{key} 命中零分冻结条件，请填写冻结理由")
        decision = row["处置"]
        if decision == "未入选":
            section = {"D": "低分", "C": "仅预研"}.get(grade, "其他")
        elif (decision == "优先审议" and grade == "A") or (
                decision == "条件预研" and grade in ("A", "B")):
            section = decision
        else:
            raise ValueError(f"{key} 的处置 {decision} 与 {grade} 档不符")
        conservative = "—"
        if total is not None:
            lower = points.copy()
            lower[1] = max(0, lower[1]-1)
            _, _, score, band = rate(lower, frozen)
            conservative = f"{score} {band}"
        counts[grade] += 1
        why = (reason + "。 " if frozen else "") + row["取舍依据"]
        groups[section].append(table_row([key, candidate["题目"], total, grade, conservative,
                                         why, row["复评条件"]]))
        details.append(table_row([key, *points, v, a, row["把握度"], candidate["来源"], row["证据"]]))

    lines = [f"# {folder.name} · 开题审核 v1.0", "",
             "[全量登记](candidates.tsv) · [原始分与判断](reviews.tsv)", "",
             f"登记和审核各 {len(candidates)} 题。" + "、".join(f"{g} {counts[g]}" for g in GRADES) + "。",
             f"优先审议 {len(groups['优先审议'])}，条件预研 {len(groups['条件预研'])}，"
             f"未入选 {len(groups['低分'])+len(groups['仅预研'])+len(groups['其他'])}。保守复算将新增内容降低一级。", ""]
    for section, rows in groups.items():
        lines.extend([f"## {SECTIONS[section]}（{len(rows)}）", ""])
        if rows:
            lines.extend(["| 编号 | 题目 | 总分 /100 | 档位 | 保守分及档位 | 取舍依据 | 复评条件 |",
                          "|---|---|---:|---|---|---|---|", *rows, ""])
    lines.extend(["## 全量评分与证据", "", "各项 0～5 分，缺项不折算总分。", "",
                  table_row(["编号", *DIMENSIONS, "数学价值 /70", "研究证据 /30", "把握度", "来源", "证据"]),
                  "|" + "---|" * (len(DIMENSIONS)+6), *details, ""])
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--init", action="store_true", help="创建缺少的空白登记表与审核表")
    mode.add_argument("--check", action="store_true", help="只读核对全量登记与已生成报告")
    args = parser.parse_args()
    try:
        if args.init:
            initialize(args.folder)
            return
        report = render(args.folder)
        output = args.folder / REPORT
        if args.check:
            if not output.is_file() or output.read_text(encoding="utf-8") != report:
                raise ValueError(f"{output} 缺失或与候选、审核表不一致，请重新生成")
        else:
            output.write_text(report, encoding="utf-8")
        print(output)
    except (OSError, ValueError, csv.Error) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
