"""使用合成数据检查可移植的研究审核量表。"""
from copy import deepcopy
from decimal import Decimal
from pathlib import Path
import unittest

from render_review_zh import json_file, research_indices


class ReviewMetrics(unittest.TestCase):
    def setUp(self):
        path = Path(__file__).resolve().parents[1] / "docs/research/RESEARCH_REVIEW_V2.json"
        self.policy = json_file(path)
        self.values = {item["key"]: 4 for item in self.policy["foundation"]}
        self.values.update(correctness=5, depth=3)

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


if __name__ == "__main__":
    unittest.main()
