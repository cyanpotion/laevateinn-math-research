"""计算中文研究审核量表的综合指标，调用方提供配置和本轮评分。"""

from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import json


def json_file(path):
    with path.open(encoding="utf-8") as source:
        data = json.load(source, parse_float=Decimal)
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


def research_indices(policy, foundation, verified_contribution):
    """Calculate v2 aggregates. Missing required scores leave the index unscored."""
    result = {}
    for metric in policy["composite"]:
        weights = metric["weights"]
        if sum(weights.values()) != 100 or any(weight <= 0 for weight in weights.values()):
            raise ValueError(f"无效的综合权重：{metric['label_zh']}")
        source = verified_contribution if metric.get("score_source") == "verified_contribution" else foundation
        scores = [source.get(key) for key in weights]
        if any(value is None for value in scores):
            result[metric["key"]] = None
            continue
        components = list(map(number, scores))
        if any(not 0 <= value <= 5 or value * 2 % 1 for value in components):
            raise ValueError(f"基础评分须为 0 至 5 分，步长 0.5：{metric['label_zh']}")
        total = sum(value * weight for value, weight in zip(components, weights.values(), strict=True))
        result[metric["key"]] = (total / 5).quantize(Decimal("0.1"), rounding=ROUND_HALF_UP)
    return result
