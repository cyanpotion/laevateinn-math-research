"""Offline integrity checks for the public journal list and its evidence table."""

from collections import Counter
from itertools import groupby
from pathlib import Path
import re
import unittest
from urllib.parse import parse_qsl, unquote, urlsplit


POOL = Path(__file__).resolve().parents[1] / "math_research_public/docs/research/JOURNAL_POOL.md"
JIF_MARKER = " · 2025 年 JIF "
HOST = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}", re.ASCII | re.I)
PRIVATE_PARAM = re.compile(r"token|password|secret|signature|^(?:api[-_]?key|key|sig|auth)$", re.I)
LINK = re.compile(r"\[([^\[\]]+)\]\(([^()\s]+)\)")


def public_https(url):
    # Only public DNS names in the source text. Never resolve a host or follow a link.
    try:
        parts = urlsplit(url)
        decoded = unquote(url, errors="strict")
    except ValueError:
        return False
    if not url.startswith("https://") or not HOST.fullmatch(parts.netloc):
        return False
    if parts.hostname.endswith((".localhost", ".local", ".internal", ".lan", ".home", ".test", ".invalid")):
        return False
    if not decoded.isprintable() or re.search(r'[\\<>"]', decoded) or any(c.isspace() for c in url):
        return False
    return not any(PRIVATE_PARAM.search(key) for params in (parts.query, parts.fragment)
                   for key, _ in parse_qsl(params, keep_blank_values=True))


class JournalPoolTest(unittest.TestCase):
    def check_evidence(self, label, cell):
        link, _, note = cell.partition(" ")
        match = LINK.fullmatch(link)
        self.assertIsNotNone(match)
        self.assertEqual(label, match[1])
        self.assertTrue(public_https(match[2]), "Unsafe evidence reference")

        # Some findings compare a journal rule with a publisher policy or an archive.
        # Validate each supplemental source. Link labels cannot supply the finding.
        for source in LINK.finditer(note):
            self.assertTrue(public_https(source[2]), "Unsafe supplemental reference")
            self.assertTrue(source[1].strip())
            self.assertNotRegex(source[1], r"://|[<>]")
        self.assertNotIn("![", note)
        plain = LINK.sub("", note)
        self.assertNotRegex(plain, r"[\[\]<>]|://")
        self.assertGreaterEqual(len({c for c in plain if c.isalpha()}), 10)

    def table(self, lines, headings):
        rows = []
        for number, line in lines:
            self.assertTrue(line.endswith("|"), f"JOURNAL_POOL.md line {number}")
            cells = [cell.strip() for cell in line[1:-1].split("|")]
            self.assertEqual(len(headings), len(cells), f"JOURNAL_POOL.md line {number}")
            self.assertTrue(all(cells), f"Empty cell on line {number}")
            rows.append(cells)
        self.assertGreater(len(rows), 2, "Expected a header, separator and data rows")
        self.assertEqual(headings, rows[0])
        self.assertEqual(["---"] * len(headings), rows[1])
        return rows[2:]

    def test_public_journals_and_evidence(self):
        lines = enumerate(POOL.read_text(encoding="utf-8").splitlines(), 1)
        tables = [list(group) for is_table, group in groupby(lines, lambda row: row[1].startswith("|"))
                  if is_table]
        self.assertEqual(2, len(tables))
        journals = self.table(tables[0], ["检索方向", "期刊", "历史分区", "ISSN"])
        evidence = self.table(tables[1], ["ISSN", "刊名", "作者指南及投稿提醒", "费用与路线", "AI 政策与证据"])
        self.assertEqual(len(journals), len(evidence))
        self.assertEqual({"1 区", "2 区", "3 区", "4 区"}, {row[2] for row in journals})

        seen = set()
        for (_, title, _, issn), (ref, name, *notes) in zip(journals, evidence):
            with self.subTest(issn=issn):
                self.assertRegex(issn, r"^[0-9]{4}-[0-9]{3}[0-9X]$")
                digits = [10 if c == "X" else int(c) for c in issn if c != "-"]
                self.assertEqual(0, sum(w * d for w, d in zip(range(8, 0, -1), digits)) % 11)
                self.assertNotIn(issn, seen)
                seen.add(issn)
                self.assertEqual(issn, ref)
                if link := LINK.fullmatch(name):
                    self.assertTrue(public_https(link[2]), "Unsafe journal reference")
                    name = link[1]
                self.assertEqual(title, name)
                for label, cell in zip(("指南", "费用", "AI"), notes):
                    with self.subTest(column=label):
                        # A citation ranking cannot supply the author guidance itself.
                        self.check_evidence(label, cell.partition(JIF_MARKER)[0] if label == "指南" else cell)

    def test_jif_quartiles_keep_all_subjects_and_distinguish_historical_gaps(self):
        text = POOL.read_text(encoding="utf-8")
        self.assertIn("JIF Quartile", text)
        self.assertIn("https://uefiscdi.gov.ro/resource-832709-JCR-2025.iunie-2026.site.pdf", text)
        self.assertIn("https://uefiscdi.gov.ro/resource-865584-JCR_2024.iunie2025.pdf", text)
        legend = next(line for line in text.splitlines() if "**JIF 学科对照**" in line)
        subjects = set(re.findall(r"([一-鿿]+)（[A-Z ,&]+）", legend))
        self.assertEqual(12, len(subjects))
        current, historical = {}, {}
        for line in text.splitlines():
            if not re.match(r"^\| [0-9]{4}-[0-9]{3}[0-9X] \|", line):
                continue
            issn, _, guide, _, _ = (cell.strip() for cell in line[1:-1].split("|"))
            with self.subTest(issn=issn):
                self.assertEqual(1, guide.count(JIF_MARKER))
                value = guide.partition(JIF_MARKER)[2]
                if value.startswith("未匹配，仅列 2024 年 JIF "):
                    historical[issn] = value.removeprefix("未匹配，仅列 2024 年 JIF ")
                    continue
                current[issn] = {}
                for entry in value.split("、"):
                    match = re.fullmatch(r"([^ ]+) (Q[1-4])（([1-9][0-9]*) 页）", entry)
                    self.assertIsNotNone(match, entry)
                    subject, quartile, page = match.groups()
                    self.assertIn(subject, subjects)
                    self.assertNotIn(subject, current[issn])
                    self.assertLessEqual(int(page), 980)
                    current[issn][subject] = (quartile, int(page))
        self.assertEqual({"2168-0930": "数学 Q1（462 页）", "1530-7638": "数学 Q4（466 页）"}, historical)
        self.assertEqual(Counter({1: 92, 2: 36, 3: 6}), Counter(map(len, current.values())))
        self.assertEqual(subjects, {s for journal in current.values() for s in journal})
        # The adjacent AIS column on p. 583 gives Q2 for mathematics.
        self.assertEqual({"数学": ("Q1", 583), "应用数学": ("Q2", 596)}, current["1071-5797"])
        self.assertEqual({"统计与概率": ("Q3", 926)}, current["2351-6046"])
        self.assertEqual({"软件工程": ("Q4", 189), "数学": ("Q2", 590), "应用数学": ("Q3", 601)},
                         current["1042-9832"])

    def test_supplemental_references_do_not_bypass_validation(self):
        source = "[费用](https://publisher.org/fees) "
        note = "普通研究论文的超页费尚未核实。"
        archive = "[存档](https://publisher.org/fees.pdf#page=3)"
        self.check_evidence("费用", source + note + archive)
        for extra in ("[价格](https://127.0.0.1/)", "[费用](https://publisher.org/?token=value)",
                      "[补充](file:///path)", "[未闭合](https://publisher.org",
                      "https://publisher.org", "!" + archive):
            with self.subTest(extra=extra), self.assertRaises(AssertionError):
                self.check_evidence("费用", source + note + archive + extra)
        with self.assertRaises(AssertionError):
            self.check_evidence("费用", source + "[仅在链接中提供说明文字](https://publisher.org)")

    def test_rejects_unsafe_references(self):
        for url in ("http://publisher.org", "file:///policy", "https://user:pass@publisher.org",
                    "https://localhost", "https://docs.local", "https://127.0.0.1", "https://[::1]",
                    "https://publisher.org:8443", "https://publisher.org/\\policy",
                    "https://publisher.org/%0d%0a", "https://publisher.org/?access_%74oken=private",
                    "https://publisher.org/#api_key=private"):
            with self.subTest(url=url):
                self.assertFalse(public_https(url))


if __name__ == "__main__":
    unittest.main()
