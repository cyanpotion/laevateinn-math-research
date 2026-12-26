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
        Files.writeString(rules.resolve("topic.md"), "Read the strongest paper and check errata.");
        String report = PriorDesk.report(notebook, id, 1, home, profile);
        assertTrue(report.contains("登记时的规范不同"));
        assertTrue(report.contains("馆藏"));
        assertTrue(PriorDesk.save(notebook, id, 1, home, profile, pending).contains("未保存"));
        Files.writeString(paper.versions().getFirst().source(), "external edit");
        assertThrows(IOException.class, () -> PriorDesk.report(notebook, id, 1, home, profile));
    }

    @Test void reportsScanLimitsAndIncompleteRecordsAndMasksSensitiveTitles() throws IOException {
        var current = new LocalTopic("current", "Trees", "planar graph", "Trees", false);
        var rows = new ArrayList<LocalTopic>();
        rows.add(new LocalTopic("A", "F:\\private\\secret.txt", "planar graph", "", true));
        for (int i = 0; i < 500; i++) rows.add(new LocalTopic("paper" + i, "Orbit", "", "", false));
        var report = PriorShelf.compare(current, rows);
        assertTrue(report.contains("超出部分未检查"));
        assertTrue(report.contains("有 1 项材料损坏"));
        assertTrue(report.contains("仅用书架题名"));
        assertTrue(report.contains("问题接近度 100"));
        assertFalse(report.contains("private"));
    }
}
