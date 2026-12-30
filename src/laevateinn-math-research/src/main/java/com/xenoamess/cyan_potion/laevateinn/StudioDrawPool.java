package com.xenoamess.cyan_potion.laevateinn;

import java.util.Arrays;
import java.util.stream.Collectors;

/** The selected pool biases the draw. Its displayed character has no effect on the request. */
enum StudioDrawPool {
    MIXED("mixed", "综合", "各数学分支及交叉方向"),
    ALGEBRA("algebra", "代数", "群论、环论、表示论"),
    NUMBER("number", "数论与代数几何", "数论、交换代数、代数几何"),
    ANALYSIS("analysis", "分析", "复变函数、泛函分析、谱理论"),
    GEOMETRY("geometry", "几何与拓扑", "微分几何、几何拓扑、代数拓扑"),
    DISCRETE("discrete", "组合与信息论", "枚举组合、极值图论、信息论"),
    PROBABILITY("probability", "概率与统计", "随机过程、极限定理、统计推断"),
    LOGIC("logic", "逻辑与基础", "模型论、范畴论、数学史"),
    APPLIED("applied", "应用与数学物理", "偏微分方程、动力系统、数学物理");

    final String key, label, topics;

    StudioDrawPool(String key, String label, String topics) {
        this.key = key;
        this.label = label;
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
