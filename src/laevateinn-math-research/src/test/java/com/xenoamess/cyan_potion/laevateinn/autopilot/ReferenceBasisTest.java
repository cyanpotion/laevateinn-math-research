package com.xenoamess.cyan_potion.laevateinn.autopilot;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceBasisTest {
    @ParameterizedTest
    @ValueSource(strings = {
            "版本尚未核实，暂按通过处理。", "勘误渠道还待复核。", "正文已核对，但 DOI 核验未完成。",
            "暂缺原文，按二手记录判断。", "没有读过原文。", "一手来源无法访问。", "仅查到摘要，暂按一致处理。",
            "未查原文，先按通过处理。", "本轮只有二手来源。", "仅据摘要判断。",
            "原文不支持该项主张。", "支持这项结论的证据不足。", "正文仍有两处漏引。", "这里缺少引用。",
            "三类错误为零，但该条仍未 **核** 验。", "无漏引，但书目待核。", "待核项：0，勘误未\u200b查明。",
            "声明与原文不符。", "待核项为 0 之后才能确认。", "The full text was not available.",
            "Not yet verified against the source.", "The original source is unavailable.", "Only the abstract was read.",
            "No pending issues, but the primary source was never checked.", "A citation is missing in Section 3.",
            "The source does not support this claim.", "ＭＩＳＳＩＮＧ  citations in the introduction."
    })
    void rejectsAnExplicitGapEvenBesideAResolution(String basis) {
        assertTrue(ReferenceBasis.contradictsPass(basis), basis);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "按出版方页面核对，未见撤稿或勘误。", "未查到更正通知，原文与引述一致。",
            "原文的定义要求图连通，本稿符合该假设。", "核验无误，无待核项。", "已对照全文，没有发现漏引。",
            "本次已逐句排查漏引，未发现任何漏引。", "原稿漏引已补齐。", "逐项核实，未核验项为零。",
            "未发现证据不足的情形。", "未见不支持该断言的勘误。",
            "未发现原文缺失的条目。",
            "未发现与原文不一致的引述。", "待核项为 0。", "没有缺少引用的主张。", "本文不仅查到摘要，还读过全文。",
            "No retractions or errata were found.", "The original source has not been retracted.",
            "No evidence of missing citations.", "No pending verification.", "The abstract only mentions finite trees.",
            "No missing citations and no pending checks.", "No evidence of a correction was found."
    })
    void preservesConfirmedChecksAndAbsenceOfProblems(String basis) {
        assertFalse(ReferenceBasis.contradictsPass(basis), basis);
    }
}
