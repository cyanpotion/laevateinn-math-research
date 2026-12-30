package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.revisiondesk.RevisionDesk;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioArticleRevisionTest {
    @TempDir Path home;

    @Test @Timeout(120)
    void editingTheBodyKeepsAllTitleLinesOutOfTheRevisionLineNumbers() throws Exception {
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, true)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "How long?"));
            room.execute("press", JSON.createObjectNode().put("id", "start"));
            String title = "On\r\nfinite\rpaths";
            room.execute("save_draft", JSON.createObjectNode().put("title", title).put("body", "First.\nLast."));
            String id = room.paper.id();
            var prompts = new ArrayList<String>();
            room.editor = (caption, initial, confirm) -> {
                prompts.add(caption);
                assertEquals("On finite paths\nFirst.\nLast.", initial);
                if (prompts.size() == 2) confirm.accept(initial.replace("Last.", "Revised."));
            };
            click(room, "paper_tools");
            click(room, "manuscript");
            assertTrue(room.manuscriptTools);
            click(room, "compile_article");
            assertTrue(prompts.getFirst().contains("单行标题"));
            click(room, "edit");
            assertTrue(prompts.getLast().contains("保留原题分行"));
            while (room.researchInProgress()) {
                room.tick();
                Thread.sleep(10);
            }
            assertEquals(2, room.edition, () -> room.message);
            assertEquals(new Notebook.Draft(title, "First.\nRevised."), room.notebook.draft(id, 2).orElseThrow());
            String report = RevisionDesk.report(room.notebook, id, 2, home, profile);
            assertTrue(report.contains("标题未变"), report);
            assertTrue(report.contains("原稿 第 2–2 行  →  本稿 第 2–2 行"), report);
        }
    }

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", control.path("x").asInt())
                .put("y", control.path("y").asInt())).path("ok").asBoolean(), () -> room.message);
    }

    @Test void aFutureResubmissionDoesNotMoveTheComparisonOrHideTheCurrentReplies() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Paths", "How long?").id(), "stable").id();
        notebook.saveDraft(id, "Paths", "First.");
        notebook.saveDraft(id, "Finite paths", "First.");
        notebook.saveDraft(id, "Finite paths", "First.\nLast.");

        var ledger = new SubmissionLedger(profile);
        var journal = new Registration(UUID.randomUUID(), id, "Test journal", "Article");
        ledger.open(journal, delivery(Type.SUBMITTED, 1, null));
        ledger.record(journal.id(), Event.decision(UUID.randomUUID(), Type.MAJOR_REVISION, null, null));
        String form = RevisionDesk.template(notebook, id, 3, home, profile)
                .replace("意见=\n", "意见=Please qualify the title.\n");
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, form).contains("待处理 1 条"));
        String pending = RevisionDesk.template(notebook, id, 3, home, profile);

        var future = delivery(Type.RESUBMITTED, 2, ZonedDateTime.now().plusDays(3));
        ledger.record(journal.id(), future);
        ledger.record(journal.id(), Event.decision(UUID.randomUUID(), Type.MINOR_REVISION, null, null));
        String current = RevisionDesk.report(notebook, id, 3, home, profile);
        assertTrue(current.contains("第 1 轮大修") && current.contains("对照第 1 版与第 3 版"), current);
        assertTrue(current.contains("标题有改动"), current);
        assertEquals(pending, RevisionDesk.template(notebook, id, 3, home, profile));
        assertTrue(RevisionDesk.excerpt(notebook, id, 3, home, profile).contains("待处理 1 条"));

        ledger.correct(journal.id(), future.id(), delivery(Type.RESUBMITTED, 2, null), "Corrected date");
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, pending).startsWith("未保存"));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 3, home, profile));
        String next = RevisionDesk.template(notebook, id, 3, home, profile);
        assertTrue(next.contains("对照版=2") && !next.contains("Please qualify"));
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, next).contains("标题未变"));
    }

    @Test void aFutureFirstSubmissionHasNoDeliveredEditionYet() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Paths", "How long?").id(), "stable").id();
        notebook.saveDraft(id, "Paths", "First.");
        notebook.saveDraft(id, "Finite paths", "First.");

        var ledger = new SubmissionLedger(profile);
        var journal = new Registration(UUID.randomUUID(), id, "Test journal", "Article");
        var future = delivery(Type.SUBMITTED, 2, ZonedDateTime.now().plusDays(3));
        ledger.open(journal, future);
        String planned = RevisionDesk.template(notebook, id, 2, home, profile);
        assertTrue(planned.contains("对照版=1"), planned);
        assertTrue(RevisionDesk.report(notebook, id, 2, home, profile).contains("标题有改动  ·  正文各行相同"));
        ledger.correct(journal.id(), future.id(), delivery(Type.SUBMITTED, 2, null), "Corrected date");
        assertTrue(RevisionDesk.template(notebook, id, 2, home, profile).contains("对照版=2"));
        assertTrue(RevisionDesk.save(notebook, id, 2, home, profile, planned).startsWith("未保存"));
    }

    private static Event delivery(Type type, int edition, ZonedDateTime time) {
        return new Event(UUID.randomUUID(), type, time, new Delivery(edition, "", ""), null, null, null);
    }
}
