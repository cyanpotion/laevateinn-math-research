from collections import Counter
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_codex_acceptance as acceptance


MATRIX = """
## B01
| request | `ask` | 完整支持 | 条件支持 | 对照回包 | 回环 `StudioChatTransportTest`<br>原版 `CodexQuestionsTest` |
| 操作 | 选择 | 完整支持 | 完整支持 | 提交 | 离线 `StudioQuestionsTest` |
## R01
| 操作 | 打开 | 完整支持 | 打开书架 | 离线 `StudioBookshelfTest` |
"""


@patch.object(acceptance, "BATCHES", {"B01", "R01"})
@patch.object(acceptance, "assignments", lambda: Counter({("B01", "request", "ask"): 1}))
class CodexAcceptanceTests(unittest.TestCase):
    def test_protocol_rows_are_unique_and_owned_by_their_assigned_batch(self):
        protocol = next(line for line in MATRIX.splitlines() if line.startswith("| request"))
        for replacement in ("", protocol + "\n" + protocol, protocol.replace("request", "item"),
                            protocol.replace("`ask`", "`other`"), "## B02\n" + protocol + "\n## B01"):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                acceptance.check(MATRIX.replace(protocol, replacement), None)

    def test_required_operations_scopes_states_and_evidence(self):
        action = next(line for line in MATRIX.splitlines() if line.startswith("| 操作"))
        for replacement in ("", action + "\n" + action, action.replace("完整支持 | ", "", 1),
                            action.replace("完整支持", "未知"), action.replace("提交", ""),
                            action.replace("StudioQuestionsTest", "MissingTest")):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                acceptance.check(MATRIX.replace(action, replacement), None)

    def test_native_suite_can_include_extra_tests_and_omit_offline_and_loopback_checks(self):
        names, _ = acceptance.check(MATRIX, "B01", "StudioQuestionsTest,codex.CodexQuestionsTest")
        self.assertEqual({"StudioChatTransportTest", "codex.CodexQuestionsTest", "StudioQuestionsTest"}, names)

    def test_filtering_output_does_not_hide_a_missing_native_test(self):
        names, _ = acceptance.check(MATRIX, "R01")
        self.assertEqual({"StudioBookshelfTest"}, names)
        for suite in ("", "CodexQuestionsTest", "codex.CodexQuestionsTestExtra"):
            with self.subTest(suite=suite), self.assertRaisesRegex(ValueError, r"codex\.CodexQuestionsTest"):
                acceptance.check(MATRIX, "R01", suite)

    def test_no_native_evidence_cannot_pass_ci(self):
        with self.assertRaisesRegex(ValueError, "No native"):
            acceptance.check(MATRIX.replace("原版", "离线"), None, "codex.CodexQuestionsTest")


if __name__ == "__main__":
    unittest.main()
