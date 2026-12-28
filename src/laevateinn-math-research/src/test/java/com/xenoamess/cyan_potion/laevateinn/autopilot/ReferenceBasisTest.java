package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ReferenceBasisTest {
    @ParameterizedTest
    @ValueSource(strings = {
            "版本尚未核实，暂按通过处理。", "勘误渠道还待复核。", "正文已核对，但 DOI 核验未完成。",
            "暂缺原文，按二手记录判断。", "没有读过原文。", "一手来源无法访问。", "仅查到摘要，暂按一致处理。",
            "未查原文，先按通过处理。", "本轮只有二手来源。", "仅据摘要判断。",
            "原文不支持该项主张。", "支持这项结论的证据不足。", "正文仍有两处漏引。", "这里缺少引用。",
            "三类错误为零，但该条仍未 **核** 验。", "无漏引，但书目待核。", "待核项：0，勘误未\u200b查明。",
            "参考文献已完全无误，但仍有关键引用未核。", "此前未核的引文已核实，另有一项未核。",
            "书目已核实，但正文引文待修复。", "该条引用仍未修正。", "并非所有引用都已核实。", "引文并非完全无误。",
            "关键引用仍需修复。", "核查已完成，仍有未核的实质性引用。", "关键引用未核，书目已核实。",
            "本版书目仍有误。", "关键引用还需更正。", "引用仍然需要核实。", "参考文献必须修正。",
            "原文待复查。", "已修复书目错误，但另有引用错误。", "勘误未彻底修正。", "该条引文存在错误。",
            "已经更正书目错误，实质性引文依然不正确。", "引用错误未全部修复。", "并非已修复引用错误。",
            "此前未核实的关键引用现已查阅。", "不能确认所有引用均已经核实。", "仍有引文未全部核验。",
            "声明与原文不符。", "待核项为 0 之后才能确认。", "The full text was not available.",
            "Not yet verified against the source.", "The original source is unavailable.", "Only the abstract was read.",
            "No pending issues, but the primary source was never checked.", "A citation is missing in Section 3.",
            "The source does not support this claim.", "ＭＩＳＳＩＮＧ  citations in the introduction.",
            "Not all references have been verified.", "A key citation still needs correction.",
            "The citation is incorrect.", "The reference is not correct.",
            "The reference still needs revision.", "The citation must be corrected.", "These citations need to be verified.",
            "The previously unchecked citation is now verified, but another reference needs verification."
    })
    void forwardPossibleContradictionsForIndependentJudgment(String basis) throws IOException {
        forward(basis);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "按出版方页面核对，未见撤稿或勘误。", "未查到更正通知，原文与引述一致。",
            "原文的定义要求图连通，本稿符合该假设。", "核验无误，无待核项。", "已对照全文，没有发现漏引。",
            "本次已逐句排查漏引，未发现任何漏引。", "原稿漏引已补齐。", "逐项核实，未核验项为零。",
            "未发现证据不足的情形。", "未见不支持该断言的勘误。",
            "未发现原文缺失的条目。", "上版待核项现已核实。",
            "无未核的引用，也没有待修复的引文。", "此前未核实的关键引用现已核实。", "原稿待修复的引用已全部修复。",
            "之前未核的关键引用，本轮已逐项核对无误。", "未查到勘误，已核实本次引文。", "未发现引文仍需修复。",
            "未发现与原文不一致的引述。", "待核项为 0。", "没有缺少引用的主张。", "本文不仅查到摘要，还读过全文。",
            "没有发现引用错误。", "未发现参考文献有误。", "本稿书目错误已经全部更正。", "已修复所有引文错误。",
            "按原文逐项对照，引用错误为零。", "已完成核验，未发现关键引用需要修正。",
            "待复查项已清零。", "没有待复查的引文。", "旧稿待复查项本轮已逐项复查无误。",
            "No retractions or errata were found.", "The original source has not been retracted.",
            "No evidence of missing citations.", "No pending verification.", "The abstract only mentions finite trees.",
            "No missing citations and no pending checks.", "No evidence of a correction was found.",
            "No citation needs correction.", "No references remain unverified.", "No evidence that any citation is incorrect.",
            "No reference needs revision.", "No citation needs to be fixed.",
            "The previously unverified citation has now been checked.", "Previously unchecked citations are now verified."
    })
    void doNotTreatResolvedIssuesAsOpenByWordingAlone(String basis) throws IOException {
        forward(basis);
    }

    // Keep both categories of the original regression corpus. Only a reviewer seeing the
    // complete paper can assess the rationale, including which edition an issue refers to.
    private static void forward(String basis) throws IOException {
        var mapper = new JsonMapper();
        var table = mapper.createObjectNode().put("mode", "audit");
        table.putArray("rows").addObject().put("id", "C1").putObject("checks").putObject("ORIGINAL_TEXT")
                .put("result", "PASS").put("basis", basis);
        var packet = mapper.createObjectNode();
        packet.putArray("issues");
        ReferenceStageIssues.collect(packet, 1, Set.of("C1"), table);
        assertFalse(ReferenceStageIssues.stored(packet.path("issues")).contains("I1-C1-ORIGINAL_TEXT"));
        var material = mapper.createObjectNode();
        material.set("initial", table);
        String prompt = ReferenceVerdict.prompt("匿名正文", "协调答复", "独立答复", material.toString());
        var input = mapper.readTree(prompt.substring(prompt.lastIndexOf('\n') + 1));
        assertEquals(basis, mapper.readTree(input.path("evidence").asText())
                .at("/initial/rows/0/checks/ORIGINAL_TEXT/basis").textValue());
    }
}
