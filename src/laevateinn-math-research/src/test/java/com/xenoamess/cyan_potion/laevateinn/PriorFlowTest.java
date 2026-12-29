package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PriorFlowTest {
    @Test void evidenceStaysWithTheSelectedPaperEvenForIdenticalDrafts(@TempDir Path home) throws IOException {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["prior.md"]}}
                """);
        Files.writeString(rules.resolve("prior.md"), "Check scope and identify the exact theorem.");
        String revision = new RuleLoader(rules).snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        Path profile = Files.createDirectory(home.resolve("profile"));
        var notebook = new Notebook(home, profile);
        String first = start(notebook, "Paths", "Count the edges of a path.");
        String second = start(notebook, "Cycles", "Count the edges of a cycle.");
        assertEquals(notebook.store().readVersion(first, 1), notebook.store().readVersion(second, 1));
        var before = notebook.run(first).orElseThrow();

        String form = StudioAssistantActions.template("prior", notebook, first, 1, home, profile)
                .replace("检索日期=", "检索日期=2024-04-01")
                .replace("已查渠道=", "已查渠道=本地目录")
                .replace("检索词与别名=", "检索词与别名=path graph")
                .replace("遗漏与风险=", "遗漏与风险=尚未核对勘误")
                .replace("题名=", "题名=An earlier path count")
                .replace("来源=", "来源=https://example.org/article?view=localnotes")
                .replace("定位=", "定位=Lemma 3")
                .replace("范围=", "范围=非空路径")
                .replace("差异=", "差异=另计空路径")
                .replace("关系=", "关系=部分重合");

        // A second window could have switched the selected paper before confirmation.
        assertTrue(StudioAssistantActions.save("prior", notebook, second, 1, home, profile, form).contains("未保存"));
        var saved = StudioAssistantActions.save("prior", notebook, first, 1, home, profile, form);
        assertTrue(saved.contains("1 条前作已保存在本机"), saved);
        assertTrue(saved.contains("未改变研究进度"));
        assertFalse(saved.contains("localnotes"));

        var reopened = new Notebook(home, profile);
        String report = StudioAssistantActions.report("prior", reopened, first, 1, home, profile);
        assertTrue(report.contains(revision.substring(0, 12)), report);
        assertTrue(report.contains("尚未核对勘误"));
        assertTrue(report.contains("An earlier path count"));
        assertTrue(report.contains("另计空路径"));
        assertTrue(report.contains("优先核对覆盖风险"));
        assertFalse(report.contains("localnotes"));
        assertTrue(StudioAssistantActions.template("prior", reopened, first, 1, home, profile)
                .contains("https://example.org/article?view=localnotes"));
        assertTrue(StudioAssistantActions.report("prior", reopened, second, 1, home, profile).contains("尚未登记前作"));
        assertFalse(StudioAssistantActions.template("prior", reopened, second, 1, home, profile).contains("localnotes"));
        assertEquals(before, reopened.run(first).orElseThrow());
        assertEquals(1, reopened.store().open(first).versions().size());
    }

    @Test void longJournalUrlSurvivesReopeningButLateCredentialsStayOut(@TempDir Path home) throws IOException {
        Path profile = Files.createDirectory(home.resolve("profile"));
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "Paths", "Count edges.");
        String source = "https://journal.example.org/" + "volume/".repeat(400)
                + "article?sections=" + "A%2F".repeat(16_384) + "&view=appendix#lemma-3";
        String form = StudioAssistantActions.template("prior", notebook, id, 1, home, profile)
                .replace("题名=", "题名=Earlier counts").replace("来源=", "来源=" + source);
        String saved = StudioAssistantActions.save("prior", notebook, id, 1, home, profile, form);
        assertTrue(saved.contains("1 条前作已保存在本机"), saved);
        assertFalse(saved.contains("appendix"));

        var reopened = new Notebook(home, profile);
        String edit = StudioAssistantActions.template("prior", reopened, id, 1, home, profile);
        assertTrue(edit.contains("来源=" + source + "\n"));
        String report = StudioAssistantActions.report("prior", reopened, id, 1, home, profile);
        assertTrue(report.contains("journal.example.org"));
        assertFalse(report.contains("appendix"));
        String signed = edit.replace("#lemma-3", "&access%5Ftoken=mock-only#lemma-3");
        String rejected = StudioAssistantActions.save("prior", reopened, id, 1, home, profile, signed);
        assertTrue(rejected.contains("未保存。来源链接含访问凭据"), rejected);
        assertFalse(rejected.contains("mock-only"));
        assertEquals(edit, StudioAssistantActions.template("prior", reopened, id, 1, home, profile));
    }

    @Test void largePriorSheetKeepsEverySourceAndRejectsASignedLastRow(@TempDir Path home) throws IOException {
        Path profile = Files.createDirectory(home.resolve("profile"));
        var notebook = new Notebook(home, profile);
        String id = start(notebook, "Paths", "Count edges.");
        String path = "https://journal.example.org/" + "proceedings/".repeat(1800);
        var rows = new StringBuilder();
        for (int i = 1; i <= 101; i++) {
            rows.append("---\n题名=Paths ").append(i).append("\n来源=").append(path).append("?article=").append(i).append('\n');
        }
        String form = StudioAssistantActions.template("prior", notebook, id, 1, home, profile)
                .replace("绑定=", rows + "绑定=");
        assertTrue(form.length() > 2 * 1024 * 1024);
        String saved = StudioAssistantActions.save("prior", notebook, id, 1, home, profile, form);
        assertTrue(saved.contains("101 条前作已保存在本机"), saved);
        var reopened = new Notebook(home, profile);
        String edit = StudioAssistantActions.template("prior", reopened, id, 1, home, profile);
        assertEquals(101, edit.lines().filter(line -> line.startsWith("来源=" + path)).count());
        String report = StudioAssistantActions.report("prior", reopened, id, 1, home, profile);
        assertTrue(report.contains("登记 101 条，合并为 101 个来源"));
        assertTrue(report.contains("#101  Paths 101"));
        String signed = edit.replace("?article=101", "?article=101#signature=mock-only");
        String rejected = StudioAssistantActions.save("prior", reopened, id, 1, home, profile, signed);
        assertTrue(rejected.contains("未保存。来源链接含访问凭据"), rejected);
        assertFalse(rejected.contains("mock-only"));
        assertEquals(edit, StudioAssistantActions.template("prior", reopened, id, 1, home, profile));
    }

    private static String start(Notebook notebook, String title, String question) throws IOException {
        var card = notebook.topics().add(title, question);
        var paper = notebook.start(card.id(), "stable");
        notebook.saveDraft(paper.id(), 0, "Edge counts", "Let G be a finite simple graph.");
        return paper.id();
    }
}
