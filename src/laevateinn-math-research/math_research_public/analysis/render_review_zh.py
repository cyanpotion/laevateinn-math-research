"""计算中文研究审核量表的综合指标，调用方提供配置和本轮评分。"""

from collections.abc import Mapping
from dataclasses import dataclass
from decimal import Context, Decimal, Inexact, InvalidOperation, ROUND_HALF_UP, localcontext
import json
from types import MappingProxyType


# v2 fixes the meaning of each metric. Labels and weight values come from the selected policy.
_COMPONENTS = {
    "quality": {"correctness", "depth", "proof_completeness", "lean_quality", "counterexamples"},
    "credibility": {"correctness", "proof_completeness", "lean_quality", "counterexamples",
                    "literature", "reproducibility"},
    "contribution": {"novelty", "depth"},
}
_REQUIRED = _COMPONENTS["quality"] | _COMPONENTS["credibility"]
_FOUNDATION = _REQUIRED | {"novelty", "efficiency", "direction"}
_HALF_POINTS = frozenset(Decimal(i) / 2 for i in range(11))


def _unique_fields(pairs):
    fields = {}
    for key, value in pairs:
        if key in fields:
            raise ValueError(f"JSON 字段重复：{key}")
        fields[key] = value
    return fields


def json_file(path):
    with path.open(encoding="utf-8") as source:
        data = json.load(source, parse_float=Decimal, object_pairs_hook=_unique_fields)
    if not isinstance(data, dict):
        raise ValueError(f"应为 JSON 对象：{path}")
    return data


def number(value):
    if isinstance(value, bool):
        raise ValueError("评分、差值和覆盖计数应为数值")
    try:
        result = Decimal(str(value))
    except InvalidOperation as error:
        raise ValueError(f"评分、差值和覆盖计数应为数值，记录为 {value!r}") from error
    if not result.is_finite():
        raise ValueError(f"不是有限数值：{value!r}")
    return result


def _check_entries(policy, section, expected):
    entries = policy.get(section)
    if not isinstance(entries, list):
        raise ValueError(f"{section} 应为列表")
    seen = set()
    for index, item in enumerate(entries):
        path = f"{section}[{index}]"
        if not isinstance(item, dict):
            raise ValueError(f"{path} 应为对象")
        for field in ("key", "label_zh", "description_zh"):
            if not isinstance(item.get(field), str) or not item[field].strip():
                raise ValueError(f"{path}.{field} 应为非空字符串")
        key = item["key"]
        if key in seen or key not in expected:
            raise ValueError(f"{path}.key 重复或未知：{key}")
        seen.add(key)
    if seen != expected:
        raise ValueError(f"{section} 缺少指标：{sorted(expected - seen)}")


def _calculation(weights):
    # Leave room for a three-digit percentage, half points and division by five.
    precision = sum(len(w.as_tuple().digits) for w in weights.values()) + 5
    return localcontext(Context(prec=precision))


def validate_policy(policy):
    """Validate the complete v2 policy before scoring and return its decimal weights."""
    if not isinstance(policy, dict) or policy.get("schema_version") != 2:
        raise ValueError("schema_version 应为 2")
    if not isinstance(policy.get("rubric_version"), str) or not policy["rubric_version"].strip():
        raise ValueError("rubric_version 应为非空字符串")
    _check_entries(policy, "foundation", _FOUNDATION)
    _check_entries(policy, "composite", _COMPONENTS.keys())
    metrics = {}
    for index, metric in enumerate(policy["composite"]):
        path = f"composite[{index}]"
        key = metric["key"]
        expected = "verified_contribution" if key == "contribution" else "foundation"
        if metric.get("score_source", "foundation") != expected:
            raise ValueError(f"{path}.score_source 应为 {expected}")
        raw = metric.get("weights")
        if not isinstance(raw, dict) or raw.keys() != _COMPONENTS[key]:
            raise ValueError(f"{path}.weights 应只含以下全部维度：{sorted(_COMPONENTS[key])}")
        weights = {}
        for name, value in raw.items():
            if isinstance(value, bool) or not isinstance(value, (int, float, Decimal)):
                raise ValueError(f"{path}.weights.{name} 应为数值")
            weight = Decimal(str(value))
            if not weight.is_finite() or not 0 < weight <= 100:
                raise ValueError(f"{path}.weights.{name} 应为正数且不超过 100")
            weights[name] = weight
        with _calculation(weights) as context:
            if sum(weights.values()) != 100 or context.flags[Inexact]:
                raise ValueError(f"{path}.weights 之和应为 100")
        metrics[key] = weights
    return metrics


def _raw_scores(source, names):
    if source is None:
        source = {}
    if not isinstance(source, Mapping):
        raise ValueError("评分应按维度提供")
    scores = {}
    for name in names:
        raw = source.get(name)
        value = None if raw is None else number(raw)
        if value is not None and value not in _HALF_POINTS:
            raise ValueError(f"{name} 评分须为 0 至 5 分，步长 0.5")
        scores[name] = value
    return MappingProxyType(scores)


@dataclass(frozen=True, eq=False)
class Assessment:
    """One frozen review. Use same_scores to compare two reviews for step 5."""

    policy_snapshot: str
    evidence_basis: str | None
    applicable: frozenset[str]
    foundation: Mapping[str, Decimal | None]
    verified_contribution: Mapping[str, Decimal | None]
    exact: Mapping[str, Decimal | None]
    display: Mapping[str, Decimal | None]


def research_assessment(policy, foundation, verified_contribution, *, evidence_basis=None, applicable=None):
    """Freeze raw and composite scores. Applicable foundation keys default to all ten.

    The caller supplies a common evidence baseline identifier for comparable reviews.
    All inputs used by a composite remain mandatory.
    """
    metrics = validate_policy(policy)
    applicable = frozenset(_FOUNDATION if applicable is None else applicable)
    if not _REQUIRED <= applicable <= _FOUNDATION:
        raise ValueError("applicable 含未知维度或缺少综合指标必需的基础维度")
    keys = (item["key"] for item in policy["foundation"] if item["key"] in applicable)
    primary = _raw_scores(foundation, keys)
    verified = _raw_scores(verified_contribution, metrics["contribution"])
    exact, display = {}, {}
    for key, weights in metrics.items():
        source = verified if key == "contribution" else primary
        if any(source[name] is None for name in weights):
            exact[key] = display[key] = None
            continue
        with _calculation(weights):
            exact[key] = sum(source[name] * weight for name, weight in weights.items()) / 5
            display[key] = exact[key].quantize(Decimal("0.1"), rounding=ROUND_HALF_UP)
    snapshot = json.dumps(policy, sort_keys=True, default=str)
    return Assessment(snapshot, evidence_basis, applicable, primary, verified,
                      MappingProxyType(exact), MappingProxyType(display))


def same_scores(previous, current):
    """Compare only the scoring condition, not review independence or unresolved comments."""
    if previous is None or current is None:
        return False
    if not isinstance(previous.evidence_basis, str) or not previous.evidence_basis.strip():
        return False
    if (previous.evidence_basis != current.evidence_basis
            or previous.policy_snapshot != current.policy_snapshot
            or previous.applicable != current.applicable):
        return False
    return all(None not in scores.values() and scores == other for scores, other in (
        (previous.foundation, current.foundation),
        (previous.verified_contribution, current.verified_contribution),
        (previous.exact, current.exact),
    ))


def research_indices(policy, foundation, verified_contribution):
    """Return v2 aggregates rounded for display. Missing required scores leave an index unscored."""
    return dict(research_assessment(policy, foundation, verified_contribution).display)
