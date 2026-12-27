package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioAssistantAccessEdgeTest {
    @Test void returningToTheLatestReportCannotOfferAnExcerptAfterAnotherWindowShelvesIt(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = new Card("topic", "Trees", "Count the leaves.", "", "", "X", true, false, "", "", "", "", "");
        String id = Notebook.paperId(card);
        var paper = book.collection().resolve("paper-" + id);
        var json = new JsonMapper();
        var versions = new ArrayList<Map<String, Object>>();
        for (int edition = 1; edition <= 3; edition++) {
            byte[] source = ("Local manuscript " + edition).getBytes(UTF_8);
            var directory = Files.createDirectories(paper.resolve("editions/v00" + edition));
            Files.write(directory.resolve("main.tex"), source);
            versions.add(Map.of("number", edition, "created", "2026-12-01T00:00:00Z", "sourceSha256",
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source))));
        }
        json.writeValue(paper.resolve("paper.json").toFile(),
                Map.of("schema", 1, "paper_id", id, "title", card.title(), "versions", versions));
        var state = Files.createDirectories(paper.resolve("research/workflow")).resolve("state.json").toFile();
        var run = ResearchRun.start(id, 7, 1);
        json.writeValue(state, Map.of("id", id, "imported", false, "origin", card, "run", run));
        String form = StudioAssistantActions.template("letters", book, id, 3, home, profile);
        StudioAssistantActions.save("letters", book, id, 3, home, profile, form + " Local note.");
        for (int old : new int[]{2, 1}) {
            String report = StudioAssistantActions.report("letters", book, id, old, home, profile);
            assertTrue(report.contains("第 " + old + " 版") && report.contains("未保存"), report);
            assertThrows(IOException.class, () ->
                    StudioAssistantActions.excerpt("letters", book, id, old, home, profile));
        }
        assertFalse(StudioAssistantActions.excerpt("letters", book, id, 3, home, profile).isBlank());

        var attempt = run.dispatch("v3", "rules");
        var shelved = attempt.finish(attempt.pending().id(), StepReport.unverified("v3", "Open")).skip();
        json.writeValue(state, Map.of("id", id, "imported", false, "origin", card, "run", shelved));
        assertEquals(Notebook.Kind.COMPLETED, book.kind(id));
        assertTrue(StudioAssistantUsage.report(book, id, 3, home, profile).contains("可预览 0 / 16"));
        assertThrows(IOException.class, () -> StudioAssistantActions.excerpt("letters", book, id, 3, home, profile));
        assertTrue(StudioAssistantActions.report("letters", book, id, 3, home, profile).contains("已保存本地草稿"));
    }
}
