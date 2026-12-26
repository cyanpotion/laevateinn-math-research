package com.xenoamess.cyan_potion.laevateinn.prior;

import com.xenoamess.cyan_potion.laevateinn.prior.PriorEvidence.Entry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PriorComparisonTest {
    @Test void missingEvidenceNeverCertifiesNovelty() {
        String empty = PriorComparison.report(List.of());
        assertTrue(empty.contains("尚未登记"));
        assertFalse(empty.contains("通过"));
        String gaps = PriorComparison.report(List.of(new Entry("A", "10.1234/abc", "", "", "", "待核")));
        assertTrue(gaps.contains("定位  待补"));
        assertTrue(gaps.contains("范围  待补"));
        assertTrue(gaps.contains("差异  待补"));
        assertTrue(gaps.contains("未核对原文"));
        assertFalse(gaps.contains("优先核对"));
    }

    @Test void sourceGroupsKeepOriginalRowNumbersAndSeparateConflictingClaimsFromOtherResults() {
        var entries = List.of(
                new Entry("A", "10.1234/ABC", "Theorem 2", "连通图", "允许重边", "部分重合"),
                new Entry("B", "arXiv:2301.12345v2", "Lemma 3", "树", "原命题更强", "已覆盖"),
                new Entry("A", "https://doi.org/10.1234/abc", "Theorem 5", "简单图", "要求正则", "已覆盖"),
                new Entry("A*", "doi:10.1234/abc", "theorem 2", "连通图", "要求有向", "不同"));
        String report = PriorComparison.report(PriorEvidence.parse(PriorEvidence.template(entries)));
        assertTrue(report.contains("玩家登记 4 条，合并为 2 个来源"));
        assertTrue(report.contains("优先核对覆盖风险  #1、#2、#3"));
        assertTrue(report.contains("同源登记 3 条"));
        assertTrue(report.contains("题名不一致"));
        assertTrue(report.contains("DOI 10.1234/abc"));
        assertTrue(report.contains("arXiv 2301.12345"));
        assertTrue(report.contains("#4  A*  ·  不同  ·  与 #1 同处的标记冲突"));
        assertEquals(1, report.lines().filter(s -> s.contains("冲突")).count());
        assertTrue(report.contains("范围  简单图"));
        assertTrue(report.contains("差异  要求正则"));
        assertTrue(report.contains("定位  Theorem 5"));
    }

    @Test void privateMaterialStaysInTheLocalFormAndWebSourcesShowOnlyTheHost() {
        String report = PriorComparison.report(List.of(
                new Entry("F:\\work\\PRIVATE1", "https://journal.example/p/PRIVATE2?item=PRIVATE3#PRIVATE4",
                        "/home/PRIVATE5", "https://example.org/?query=PRIVATE6", "Bearer PRIVATE7", "待核"),
                new Entry("token=PRIVATE8", "10.1234/abc", "sk-PRIVATE9", "API KEY PRIVATE10",
                        "player@PRIVATE11.org", "不同")));
        assertTrue(report.contains("journal.example"));
        assertFalse(report.contains("PRIVATE"));
        assertTrue(report.contains("本机表单"));
    }

    @Test void shortensLongExcerptsWithoutBreakingSupplementaryCharacters() {
        String summary = "集合".repeat(23) + "中𝑥" + "还有一些内容".repeat(10);
        String report = PriorComparison.report(List.of(
                new Entry("A", "10.1234/a", "p. 3", summary, "未涉及", "不同")));
        assertTrue(report.contains("中𝑥…"));
        assertFalse(report.contains("还有一些内容"));
    }

    @Test void localSubjectsCanUsePunctuationWhileAddressesAndControlCharactersStayPrivate() {
        String title = "Trees: can we remove the root?";
        assertEquals(title, PriorComparison.summary(title));
        assertFalse(PriorComparison.summary("query?key=PRIVATE1").contains("PRIVATE1"));
        assertFalse(PriorComparison.summary("misleading\u202ePRIVATE2").contains("PRIVATE2"));
        String report = PriorComparison.report(List.of(
                new Entry("A", "https://127.0.0.1/article", "", "", "", "待核"),
                new Entry("B", "https://archive.internal/article", "", "", "", "待核"),
                new Entry("C", "math/0301001", "", "", "", "待核")));
        assertFalse(report.contains("127.0.0.1"));
        assertFalse(report.contains("archive.internal"));
        assertTrue(report.contains("arXiv math/0301001"));
    }
}
