package com.xenoamess.cyan_potion.laevateinn;

import java.util.Arrays;
import java.util.stream.Collectors;

/** One draw preference per pool. Character names stay in the local UI. */
enum StudioDrawPool {
    MIXED("mixed", "综合", "", "各数学分支及交叉方向"),
    ALGEBRA("algebra", "代数", "绫环", "群论、环论、表示论"),
    NUMBER("number", "数论", "星穗", "整数分拆、加性数论、解析数论"),
    ANALYSIS("analysis", "分析与微分方程", "澜音", "调和分析、泛函分析、偏微分方程"),
    GEOMETRY("geometry", "几何与拓扑", "弥环", "微分几何、代数几何、代数拓扑"),
    DISCRETE("discrete", "组合与图论", "枝绘", "枚举组合、极值图论、图着色"),
    PROBABILITY("probability", "概率与统计", "晴骰", "随机过程、极限定理、统计推断"),
    LOGIC("logic", "逻辑与基础", "言序", "模型论、证明论、集合论"),
    APPLIED("applied", "计算与应用数学", "织衡", "数值分析、最优化、数学建模");

    final String key, label, character, topics;

    StudioDrawPool(String key, String label, String character, String topics) {
        this.key = key;
        this.label = label;
        this.character = character;
        this.topics = topics;
    }

    String focus(String userInput) {
        if (this == MIXED) return userInput;
        String subjects = Arrays.stream(StudioDrawSubject.values())
                .filter(subject -> subject.group == this)
                .map(subject -> subject.code() + " " + subject.label)
                .collect(Collectors.joining("、"));
        String preference = "本次主题池为「" + label + "」，涵盖 " + subjects + "。"
                + "检索时请以较高概率选择本组方向，仍可按较低概率选择其他组方向，不设固定占比。"
                + "若有自定义领域配比，以配比为先，只在正权重领域内考虑主题偏好。";
        return userInput.isBlank() ? preference : preference + "\n玩家补充\n" + userInput;
    }
}
