"""Regression tests for the project-wide topic register and score report."""
import csv
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import review_topics as review


class TopicReview(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        review.initialize(self.folder)

    def add(self, file, row):
        with (self.folder / file).open("a", encoding="utf-8", newline="") as f:
            csv.writer(f, delimiter="\t").writerow(row)

    def record(self, key, points, decision="未入选", reason="", why="文献已接近"):
        self.add("candidates.tsv", [key, "题目 " + key, "原文定理 3"])
        self.add("reviews.tsv", [key, *points, "中", reason, decision, why,
                                 "需得到统一界", "前作第 3 页"])

    def test_all_rejected_and_unscored(self):
        self.record("T1", "22222222")
        self.record("T2", [""] * 8, why="待查全文")
        self.record("T3", [""] * 8, reason="与在研论文重复")
        self.record("T4", "55555555", reason="与旧稿重复")
        review.initialize(self.folder)
        report = review.render(self.folder)
        self.assertIn("优先审议 0，条件预研 0，未入选 4", report)
        self.assertIn("题目 T1 | 40 | D", report)
        self.assertIn("题目 T2 | — | 待补 | —", report)
        self.assertIn("题目 T3 | — | X | —", report)
        self.assertIn("题目 T4 | 100 | X", report)

    def test_thresholds_and_floors(self):
        for points, expected in [("44444555", (84,"B")), ("44445554", (85,"A")),
                                 ("34443433", (73,"B")), ("33443433", (69,"C")),
                                 ("54443132", (72,"C")), ("55555550", (95,"X")),
                                 ("50555555", (80,"X"))]:
            self.assertEqual(review.rate(list(map(int,points)))[2:], expected)

    def test_missing_and_duplicate(self):
        self.record("T1", "44444444")
        self.add("candidates.tsv", ["T2", "低分题", "论文"])
        with self.assertRaisesRegex(ValueError, "漏评.*T2"):
            review.render(self.folder)
        self.add("candidates.tsv", ["T1", "另一题", "论文"])
        with self.assertRaisesRegex(ValueError, "编号重复"):
            review.render(self.folder)

    def test_no_promotion_or_missing_reason(self):
        self.record("T1", "22222222", decision="优先审议")
        with self.assertRaisesRegex(ValueError, "处置"):
            review.render(self.folder)
        self.record("T2", "22222222", why="")
        with self.assertRaisesRegex(ValueError, "取舍依据"):
            review.render(self.folder)

    def test_report_cannot_silently_drop_a_row(self):
        self.record("T1", "55555555", "优先审议")
        self.record("T2", "22222222")
        cmd = [sys.executable, "-B", "-X", "utf8", review.__file__, str(self.folder)]
        subprocess.run(cmd, check=True, capture_output=True)
        subprocess.run([*cmd, "--check"], check=True, capture_output=True)
        output = self.folder / review.REPORT
        text = output.read_text(encoding="utf-8")
        output.write_text(text.replace("题目 T2", ""), encoding="utf-8")
        result = subprocess.run([*cmd, "--check"], encoding="utf-8", capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("不一致", result.stderr)


if __name__ == "__main__":
    unittest.main()
