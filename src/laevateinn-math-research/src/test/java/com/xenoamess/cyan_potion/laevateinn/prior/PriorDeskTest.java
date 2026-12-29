package com.xenoamess.cyan_potion.laevateinn.prior;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.LocalTopic;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class PriorDeskTest {
    @TempDir Path home;

    private String start(Notebook notebook, String name, String question) throws IOException {
        var card = notebook.topics().add(name, question);
        return notebook.start(card.id(), "stable").id();
    }

    @Test void usesChosenEditionAndLatestOtherTitlesAndNeverMarksResearchComplete() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "颜色课题", "How many connected components?");
        String other = start(notebook, "手稿甲", "Inclusion lattices");
        String related = start(notebook, "手稿乙", "How many connected components in a graph?");
        notebook.saveDraft(id, "Planar graph colouring", "First study. Private body.");
        notebook.saveDraft(id, "Harmonic continuation", "Different direction.");
        notebook.saveDraft(other, "Irrelevant motion", "Previous.");
        notebook.saveDraft(other, "Coloring planar graphs", "Latest.");
        var previous = notebook.run(id);
        String report = PriorDesk.report(notebook, id, 1, home, profile);
        assertTrue(report.contains("手稿甲"), report);
        assertTrue(report.contains("手稿乙"), report);
        assertTrue(report.contains("排除本篇后比对 2 项"));
        assertTrue(report.contains("未联网检索"));
        assertFalse(report.contains("Private body"));
        assertFalse(report.contains("颜色课题"));
        assertFalse(report.contains(related));
        assertFalse(Files.exists(profile.resolve("prior")));
        var latest = PriorDesk.report(notebook, id, 2, home, profile);
        assertFalse(latest.contains("手稿甲"), latest);
        assertTrue(latest.contains("手稿乙"));
        assertEquals(previous, notebook.run(id));
        assertThrows(IOException.class, () -> PriorDesk.report(notebook, id, 3, home, profile));
    }

    @Test void formIsBoundToTheVersionAndReopensOnlyTheLatestSavedSheet() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "树", "How many tree paths?");
        notebook.saveDraft(id, "Simple paths", "Path in a tree.");
        var form = PriorDesk.template(notebook, id, 1, home, profile)
                .replace("检索日期=", "检索日期=2024-01-02")
                .replace("已查渠道=", "已查渠道=本地资料库")
                .replace("检索词与别名=", "检索词与别名=path")
                .replace("遗漏与风险=", "遗漏与风险=未核对预印本")
                .replace("题名=", "题名=Prior paths")
                .replace("来源=", "来源=https://example.org/article?key=hidden")
                .replace("范围=", "范围=有根树")
                .replace("定位=", "定位=Lemma 2")
                .replace("差异=", "差异=允许无根树")
                .replace("关系=", "关系=部分重合");
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, form.replace("2024", "3000")).contains("未保存"));
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, form.replace("\n", "\r\n")).contains("已保存在本机"));
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, form).contains("未保存"));
        String latest = PriorDesk.template(notebook, id, 1, home, profile);
        notebook.saveDraft(id, "Simple paths", "Path in a tree.");
        assertTrue(PriorDesk.save(notebook, id, 2, home, profile, latest).contains("未保存"));
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, latest).contains("未保存"));
        var reopened = new Notebook(home, profile);
        String report = PriorDesk.report(reopened, id, 1, home, profile);
        assertTrue(report.contains("Prior paths"));
        assertTrue(report.contains("允许无根树"));
        assertTrue(report.contains("未核对预印本"));
        assertFalse(report.contains("hidden"));
        assertTrue(PriorDesk.template(reopened, id, 1, home, profile).contains("key=hidden"));
        assertFalse(PriorDesk.template(reopened, id, 2, home, profile).contains("Prior paths"));
        assertEquals(2, reopened.store().open(id).versions().size());
    }

    @Test void reopensCompleteLongSearchAndEvidenceFieldsWithoutSharingTheirContents() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "Paths", "How many paths?");
        notebook.saveDraft(id, "Paths", "Count paths.");
        String text = "Private evidence ".repeat(128) + "末尾";
        String doi = "10.1234/" + "a".repeat(2048);
        String form = PriorDesk.template(notebook, id, 1, home, profile)
                .replace("来源=", "来源=" + doi).replace("关系=", "关系=待核");
        for (String label : java.util.List.of("已查渠道=", "检索词与别名=", "遗漏与风险=", "题名=", "定位=", "范围=", "差异=")) {
            form = form.replace(label, label + text);
        }
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, form).contains("已保存在本机"));
        var reopened = new Notebook(home, profile);
        String saved = PriorDesk.template(reopened, id, 1, home, profile);
        assertEquals(form.substring(0, form.lastIndexOf("绑定=")), saved.substring(0, saved.lastIndexOf("绑定=")));
        String excerpt = PriorDesk.excerpt(reopened, id, 1, home, profile);
        assertTrue(excerpt.contains("#1  待核"));
        assertFalse(excerpt.contains("Private") || excerpt.contains("末尾") || excerpt.contains(doi));
    }

    @Test void comparesSameNumberedTheoremsInDifferentRevisionsWithoutMergingTheirJudgments() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "Paths", "How many paths?");
        notebook.saveDraft(id, "Paths", "Count paths.");
        String form = PriorDesk.template(notebook, id, 1, home, profile)
                .replace("题名=", "题名=Counting paths")
                .replace("来源=", "来源=arXiv:2301.12345v1")
                .replace("定位=", "定位=Theorem 1")
                .replace("范围=", "范围=Trees")
                .replace("关系=", "关系=不同")
                .replace("绑定=", "---\n题名=Counting paths\n来源=https://arxiv.org/pdf/2301.12345v2.pdf"
                        + "\n定位=Theorem 1\n范围=Forests\n关系=部分重合\n绑定=");
        String duplicate = PriorDesk.save(notebook, id, 1, home, profile, form.replace("v2.pdf", "V1.pdf"));
        assertTrue(duplicate.contains("来源和定位重复"), duplicate);
        String saved = PriorDesk.save(notebook, id, 1, home, profile, form);
        assertTrue(saved.contains("2 条前作已保存在本机"), saved);
        var reopened = new Notebook(home, profile);
        String report = PriorDesk.report(reopened, id, 1, home, profile);
        assertTrue(report.contains("登记 2 条，合并为 1 个来源"), report);
        assertTrue(report.contains("不同  ·  arXiv v1"), report);
        assertTrue(report.contains("部分重合  ·  arXiv v2"), report);
        assertTrue(report.contains("优先核对覆盖风险  #2"), report);
        assertFalse(report.contains("标记冲突"), report);
        String excerpt = PriorDesk.excerpt(reopened, id, 1, home, profile);
        assertTrue(excerpt.contains("优先核对覆盖风险 1 条"));
        assertFalse(excerpt.contains("2301.12345"));
        assertFalse(excerpt.contains("arXiv"));
        assertTrue(excerpt.contains("第 1 步公共规范不可用"));
        assertTrue(PriorDesk.template(reopened, id, 1, home, profile).contains("2301.12345v2.pdf"));
    }

    @Test void freshRulesInvalidatePendingFormsWithoutDiscardingEarlierEvidence() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "树", "How many trees?");
        var paper = notebook.saveDraft(id, "Spanning trees", "Example.");
        Path rules = Files.createDirectories(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["topic.md"]}}
                """);
        Files.writeString(rules.resolve("topic.md"), "Read the strongest paper.");
        String rev = new RuleLoader(rules).snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        assertTrue(PriorDesk.report(notebook, id, 1, home, profile).contains(rev.substring(0, 12)));
        String form = PriorDesk.template(notebook, id, 1, home, profile).replace("已查渠道=", "已查渠道=馆藏");
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, form).contains("已保存在本机"));
        String pending = PriorDesk.template(notebook, id, 1, home, profile);
        assertFalse(PriorDesk.excerpt(notebook, id, 1, home, profile).contains("登记时的规范不同"));
        Files.writeString(rules.resolve("topic.md"), "Read the strongest paper and check errata.");
        String report = PriorDesk.report(notebook, id, 1, home, profile);
        assertTrue(report.contains("登记时的规范不同"));
        assertTrue(report.contains("馆藏"));
        String excerpt = PriorDesk.excerpt(notebook, id, 1, home, profile);
        assertTrue(excerpt.contains("登记时的规范不同"));
        assertFalse(excerpt.contains("馆藏"));
        assertFalse(excerpt.contains(rev.substring(0, 12)));
        assertFalse(excerpt.contains(new RuleLoader(rules).snapshot(1, RuleLoader.Role.COORDINATOR)
                .digest().substring(0, 12)));
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, pending).contains("未保存"));
        Files.writeString(paper.versions().getFirst().source(), "external edit");
        assertThrows(IOException.class, () -> PriorDesk.report(notebook, id, 1, home, profile));
    }

    @Test void signedLinksStayOutOfNewSavesAndOlderSheetsCanBeCleanedUp() throws Exception {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "Paths", "How many paths?");
        notebook.saveDraft(id, "Paths", "Count paths.");
        String source = "https://example.org/paper";
        String signed = source + "?access_token=mock-only";
        String old = PriorDesk.template(notebook, id, 1, home, profile)
                .replace("题名=", "题名=Counting paths").replace("来源=", "来源=" + signed);
        String body = old.substring(old.indexOf('\n') + 1, old.lastIndexOf("绑定="));
        String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(notebook.store().readVersion(id, 1).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        PriorLedger.write(profile, id, 1, digest, "", "-\n" + body);

        String edit = PriorDesk.template(notebook, id, 1, home, profile);
        assertTrue(edit.contains(signed));
        assertFalse(PriorDesk.report(notebook, id, 1, home, profile).contains("mock-only"));
        for (String suffix : java.util.List.of("?access_token=mock-only", "?page=3&api%5Fkey=mock-only",
                "#access_token=mock-only", "?X-Amz-Signature=mock-only")) {
            String rejected = PriorDesk.save(notebook, id, 1, home, profile, edit.replace(signed, source + suffix));
            assertTrue(rejected.startsWith("未保存"), rejected);
            assertFalse(rejected.contains("mock-only"));
            assertEquals(edit, PriorDesk.template(notebook, id, 1, home, profile));
        }
        String clean = edit.replace(signed, source + "?page=2#theorem");
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, clean).contains("已保存在本机"));
        assertFalse(PriorDesk.template(new Notebook(home, profile), id, 1, home, profile).contains("mock-only"));
    }

    @Test void explainsWhichFieldsMatchedWithoutQuotingPrivateQuestions() throws IOException {
        var current = new LocalTopic("current", "Main results and applications", "Invaraint", "矩阵特征值", false);
        var rows = java.util.List.of(
                new LocalTopic("A", "Main results and applications", "", "", false),
                new LocalTopic("B", "Candidate one", "Matrix eigenvalues", "", false),
                new LocalTopic("C", "Candidate two", "Invariant", "", false));
        String report = PriorShelf.compare(current, rows);
        assertTrue(report.contains("近似线索 2 项"), report);
        assertTrue(report.contains("本篇笔记标题 ↔ 对方题卡问题"), report);
        assertTrue(report.contains("共有 2 个"), report);
        assertTrue(report.contains("仅有拼写片段相似"), report);
        assertFalse(report.contains("Invariant"));
        assertFalse(report.contains("Matrix eigenvalues"));
    }

    @Test void reportsEveryMatchBeyondTheFormerScanAndDisplayLimitsWhileMaskingSensitiveTitles() throws IOException {
        var current = new LocalTopic("current", "Trees", "planar graph", "Trees", false);
        var rows = new ArrayList<LocalTopic>();
        rows.add(new LocalTopic("A", "F:\\private\\secret.txt", "planar graph", "", true));
        for (int i = 0; i < 500; i++) rows.add(new LocalTopic("paper" + i, "Orbit", "", "", false));
        for (int i = 0; i < 10; i++) rows.add(new LocalTopic("late" + i, "Study " + i, "planar graph", "", false));
        var report = PriorShelf.compare(current, rows);
        assertTrue(report.contains("排除本篇后比对 511 项"), report);
        assertEquals(11, report.lines().filter(line -> line.startsWith("问题接近度 100")).count());
        assertTrue(report.contains("Study 9"));
        assertFalse(report.contains("超出部分未检查") || report.contains("仅显示前"));
        assertTrue(report.contains("有 1 项材料损坏"));
        assertTrue(report.contains("仅用书架题名"));
        assertTrue(report.contains("问题接近度 100"));
        assertFalse(report.contains("private"));
    }

    @Test void reportsAMainTitleMatchWithoutClaimingThePapersAreEquivalent() throws IOException {
        var current = new LocalTopic("current", "二部图的独立集", "", "", false);
        var previous = new LocalTopic("earlier", "先前稿件", "",
                "Stable sets in bipartite graphs: polynomial approximation algorithms with structural constraints "
                        + "and experimental comparisons across different computational environments", false);
        String report = PriorShelf.compare(current, java.util.List.of(previous));
        assertTrue(report.contains("先前稿件"), report);
        assertTrue(report.contains("按主标题比较"), report);
        assertTrue(report.contains("分数只反映措辞"));
        assertFalse(report.contains("已覆盖") || report.contains("首创"));
    }

    @Test void comparesOnlyTheChosenAndLatestExplicitAbstractsWithoutQuotingThem() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "轨迹", "Heat kernel");
        String other = start(notebook, "旧稿甲", "Forest growth");
        String content = "We study stable sets and matchings in large bipartite graphs with bounded degree.";
        notebook.saveDraft(id, "Entropy inequalities", "Abstract: " + content + "\nIntroduction\nFirst.");
        notebook.saveDraft(id, "Entropy inequalities", "Abstract: Curves on elliptic surfaces.\nIntroduction\n" + content);
        notebook.saveDraft(other, "Combinatorial polynomials",
                "Abstract\nIndependent sets and matchings in bipartite graphs of bounded degree.\nIntroduction\nSecond.");
        var before = notebook.run(id);
        String report = PriorDesk.report(notebook, id, 1, home, profile);
        assertTrue(report.contains("旧稿甲"), report);
        assertTrue(report.contains("本篇笔记摘要 ↔ 对方笔记摘要"), report);
        assertFalse(report.contains("bipartite") || report.contains("matchings"));
        assertFalse(PriorDesk.report(notebook, id, 2, home, profile).contains("旧稿甲"));
        notebook.saveDraft(other, "Combinatorial polynomials", "Introduction\n" + content);
        assertFalse(PriorDesk.report(notebook, id, 1, home, profile).contains("旧稿甲"));
        assertEquals(before, notebook.run(id));
    }

    @Test void aSingleWordAbstractCannotCreateAShelfHit() throws IOException {
        var current = new LocalTopic("current", "轨迹", "", "", false, "Improved upper bounds for matrices.");
        var previous = new LocalTopic("previous", "旧稿", "", "", false, "Sharp lower bounds for matrices.");
        String report = PriorShelf.compare(current, java.util.List.of(previous));
        assertTrue(report.contains("近似线索 0 项"), report);
        assertFalse(report.contains("旧稿") || report.contains("matrices"));
    }
}
