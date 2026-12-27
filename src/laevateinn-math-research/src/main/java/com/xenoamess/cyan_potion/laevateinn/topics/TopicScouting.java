package com.xenoamess.cyan_potion.laevateinn.topics;

final class TopicScouting {
    private TopicScouting() {}

    static String workflow() {
        return """
                沿用 count 检索目标，整批在一次请求内完成初评，不补抽、不凑数、不截断。
                从近期论文提炼可检验的命题，先与旧题和已有稿件比对。逐题登记，初筛淘汰项连同原因全部保留在 candidates。
                对照直接前作，查别名、等价表述、后续和更强定理。核读原文的假设、量词与结论，试换元或取特例。
                优先对有希望的题做先导试算，检查样例和边界，找最小反例。对比试算结果与前作预测。
                发现误读就在本次修正并重新核对。未做的试算只列为计划，不得虚构独立复核。
                判定 overlap 时，在实查范围内能排除直接覆盖且说清差异才填 clear，无须穷尽全部文献。
                关键原文未核或具体同题疑点未排除填 uncertain，证实已覆盖填 duplicate。
                evidence 记录实读原文 URL、定理号或页码、差异与试算结果，condition 写明待查范围和复评条件。
                """;
    }
}
