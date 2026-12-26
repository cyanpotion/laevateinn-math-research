"""使用合成数据检查可移植的研究审核量表。"""
from copy import deepcopy
from decimal import Decimal, localcontext
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from render_review_zh import json_file, research_assessment, research_indices, same_scores, validate_policy


class ReviewMetrics(unittest.TestCase):
    def setUp(self):
        path = Path(__file__).resolve().parents[1] / "docs/research/RESEARCH_REVIEW_V2.json"
        self.policy = json_file(path)
        self.values = {item["key"]: 4 for item in self.policy["foundation"]}
        self.values.update(correctness=5, depth=3)
        self.verified = {"novelty": 3, "depth": 4}

    def assess(self, *, basis="sources-v1", applicable=None):
        return research_assessment(self.policy, self.values, self.verified,
                                   evidence_basis=basis, applicable=applicable)

    def test_missing_verified_contribution(self):
        result = research_indices(self.policy, self.values, {})
        self.assertEqual(result["quality"], Decimal("81.0"))
        self.assertIsNone(result["contribution"])

    def test_updated_weights(self):
        changed = deepcopy(self.policy)
        weights = next(x["weights"] for x in changed["composite"] if x["key"] == "quality")
        weights["correctness"] += 5
        weights["depth"] -= 5
        self.assertEqual(research_indices(changed, self.values, {})["quality"], Decimal("83.0"))

    def test_reject_invalid_weight_and_score(self):
        with self.assertRaises(ValueError):
            research_indices(self.policy, dict(self.values, correctness=4.7), {})
        self.policy["composite"][0]["weights"]["depth"] = 0
        with self.assertRaises(ValueError):
            research_indices(self.policy, self.values, {})

    def test_reject_missing_or_incorrect_source_before_scoring(self):
        for index, source in [(2, "verified_contributoin"), (2, "foundation"),
                              (2, None), (0, "verified_contribution"), (1, "unknown")]:
            with self.subTest(index=index, source=source):
                policy = deepcopy(self.policy)
                metric = policy["composite"][index]
                if source is None:
                    del metric["score_source"]
                else:
                    metric["score_source"] = source
                with self.assertRaisesRegex(ValueError, rf"composite\[{index}\]\.score_source"):
                    research_indices(policy, dict.fromkeys(self.values, 4), {})

    def test_reject_duplicate_missing_or_unknown_keys(self):
        for section in ("foundation", "composite"):
            for key in (self.policy[section][0]["key"], "other", None):
                with self.subTest(section=section, key=key):
                    policy = deepcopy(self.policy)
                    policy[section][1]["key"] = key
                    with self.assertRaisesRegex(ValueError, rf"{section}\[1\]\.key"):
                        research_indices(policy, {}, {})
            policy = deepcopy(self.policy)
            policy[section].pop()
            with self.assertRaisesRegex(ValueError, section):
                validate_policy(policy)

    def test_reject_incomplete_entries_and_wrong_references(self):
        for field in ("label_zh", "description_zh", "weights"):
            policy = deepcopy(self.policy)
            del policy["composite"][0][field]
            with self.assertRaisesRegex(ValueError, field):
                validate_policy(policy)
        for wrong in ("unknown", "correctness"):
            policy = deepcopy(self.policy)
            weights = policy["composite"][2]["weights"]
            weights[wrong] = weights.pop("depth")
            with self.assertRaisesRegex(ValueError, r"composite\[2\]\.weights"):
                validate_policy(policy)

    def test_reject_duplicate_json_fields(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "policy.json"
            path.write_text('{"weights":{"depth":25,"depth":30}}', encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "depth"):
                json_file(path)

    def test_reject_invalid_decimal_weights(self):
        for value in (True, "55", None, float("inf"), Decimal("NaN"), Decimal("55.00000000000000000000000000001")):
            with self.subTest(value=value):
                self.policy["composite"][2]["weights"]["novelty"] = value
                with self.assertRaisesRegex(ValueError, "weights"):
                    validate_policy(self.policy)

    def test_display_rounding_does_not_hide_changes(self):
        self.policy["composite"][2]["weights"] = {"novelty": Decimal("50.1"), "depth": Decimal("49.9")}
        with localcontext(prec=2):
            first = self.assess()
            self.verified.update(novelty=4, depth=3)
            second = self.assess()
        self.assertEqual(first.exact["contribution"], Decimal("69.98"))
        self.assertEqual(second.exact["contribution"], Decimal("70.02"))
        self.assertEqual(first.display["contribution"], Decimal("70.0"))
        self.assertEqual(first.display, second.display)
        self.assertEqual(second.display, research_indices(self.policy, self.values, self.verified))
        self.assertFalse(same_scores(first, second))

    def test_compare_both_raw_sources_even_when_all_aggregates_match(self):
        self.policy["composite"][2]["weights"] = {"novelty": 50, "depth": 50}
        first = self.assess()
        self.assertTrue(same_scores(first, self.assess()))
        self.values["efficiency"] = 3
        self.assertEqual(first.exact, self.assess().exact)
        self.assertFalse(same_scores(first, self.assess()))
        self.values["efficiency"] = 4
        self.verified.update(novelty=4, depth=3)
        self.assertEqual(first.exact, self.assess().exact)
        self.assertFalse(same_scores(first, self.assess()))
        self.assertEqual(first.verified_contribution["novelty"], 3)
        with self.assertRaises(TypeError):
            first.foundation["efficiency"] = 1

    def test_incomplete_scores_never_match(self):
        self.assertFalse(same_scores(None, self.assess()))
        self.assertFalse(same_scores(None, None))
        for source, name in ((self.values, "efficiency"), (self.values, "depth"), (self.verified, "novelty")):
            with self.subTest(name=name):
                old = source.pop(name)
                self.assertFalse(same_scores(self.assess(), self.assess()))
                source[name] = old

    def test_zero_is_a_score_and_half_up_rounding_is_for_display_only(self):
        self.values = dict.fromkeys(self.values, 0)
        self.verified.update(novelty=0.5, depth=0)
        self.policy["composite"][2]["weights"] = {"novelty": 50.5, "depth": 49.5}
        first = self.assess()
        self.assertEqual(first.exact["quality"], 0)
        self.assertEqual(first.exact["contribution"], Decimal("5.05"))
        self.assertEqual(first.display["contribution"], Decimal("5.1"))
        self.assertTrue(same_scores(first, self.assess()))

    def test_compare_only_complete_reviews_with_same_basis_scope_and_policy(self):
        first = self.assess()
        self.assertFalse(same_scores(self.assess(basis=None), self.assess(basis=None)))
        self.assertFalse(same_scores(first, self.assess(basis="sources-v2")))
        limited = self.values.keys() - {"direction"}
        self.assertFalse(same_scores(first, self.assess(applicable=limited)))
        self.assertTrue(same_scores(self.assess(applicable=limited), self.assess(applicable=limited)))
        with self.assertRaisesRegex(ValueError, "applicable"):
            self.assess(applicable=limited - {"correctness"})
        self.policy["composite"][0]["weights"].update(lean_quality=10, counterexamples=10)
        self.assertEqual(first.exact, self.assess().exact)
        self.assertFalse(same_scores(first, self.assess()))


if __name__ == "__main__":
    unittest.main()
