package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_END;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

@Timeout(60)
final class StudioLegacyPaperDeskTest {
    @TempDir Path home;

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
        var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private static void assertLocalDesk(ResearchSession room) {
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        assertEquals(StudioExecution.Mode.DIRECT, room.activePaperMode);
        assertFalse(room.execution.debugEnabled());
        var controls = room.state().path("controls").valueStream().map(c -> c.path("id").asText()).toList();
        assertTrue(controls.containsAll(List.of("reader", "paper_tools", "research_record")));
        for (String id : List.of("auto_start", "target_rate", "discuss", "codex", "note", "transfer_open",
                "manual_review", "pause", "resume", "desk_resume", "desk_retry", "desk_input", "desk_send")) {
            assertFalse(controls.contains(id), id);
        }
        assertFalse(room.researchInProgress());
    }

    private static void manuscript(ResearchSession room) {
        assertLocalDesk(room);
        assertFalse(room.manuscriptTools);
        click(room, "paper_tools");
        click(room, "manuscript");
        assertTrue(room.manuscriptTools);
        assertLocalDesk(room);
    }

    @Test void previousBindingSurvivesLocalEditingReopeningAndExport() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var topic = book.topics().add("Trees", "How many edges does a tree have?");
        String id = book.startReviewed(topic, "stable", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Trees", "Fix a tree.");
        byte[] original = book.store().readPdf(id, 1);
        var initial = book.run(id).orElseThrow();
        try (var room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0))) {
            room.nativeEditor();
            click(room, "library");
            click(room, "book_0");
            manuscript(room);
            click(room, "edit");
            assertTrue(room.formOpen());
            room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
            room.chatText(" Let it have n vertices.");
            click(room, "form_confirm");
            while (room.researchInProgress()) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals(2, room.edition, room.message);
            manuscript(room);
            click(room, "older");
            manuscript(room);
            assertEquals(1, room.edition);
            assertFalse(room.state().path("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("edit")));
        }
        try (var room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0))) {
            room.nativeEditor();
            click(room, "library");
            click(room, "book_0");
            assertLocalDesk(room);
            assertEquals(2, room.edition);
            assertEquals("Fix a tree. Let it have n vertices.", room.notebook.draft(id, 2).orElseThrow().body());
            assertEquals(StudioExecution.LEGACY_CHANNEL_NOTICE,
                    assertThrows(StudioConsent.Unavailable.class, () -> room.paperMode(id)).getMessage());
            click(room, "paper_tools");
            var snapshot = home.resolve("local.zip");
            room.fileChooser = (kind, reply) -> {
                assertEquals(LocalFilePicker.Kind.SAVE_ZIP, kind);
                reply.complete(List.of(snapshot), "");
            };
            click(room, "export_zip");
            room.tick();
            click(room, "choice_0");
            click(room, "form_confirm");
            var manifest = ReproductionBundle.verify(snapshot).manifest();
            assertEquals(id, manifest.paperId());
            assertEquals(2, manifest.version());
            assertTrue(manifest.files().stream().anyMatch(f -> f.path().equals("paper/main.pdf")));
            assertEquals(Notebook.Harness.DIRECT, room.notebook.harness(id).orElseThrow());
            assertArrayEquals(original, room.notebook.store().readPdf(id, 1));
            assertEquals(initial, room.notebook.run(id).orElseThrow());
        }
    }

    @Test void pausedBlockedAndUnsettledPapersKeepLocalControlsWithoutDispatching() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var topic = book.topics().add("Cycles", "How long is a simple cycle?");
        String id = book.startReviewed(topic, "stable", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Cycles", "Take a simple cycle.");
        var paused = book.run(id).orElseThrow().pause();
        var sent = paused.resume().dispatch("v1", "rules");
        var blocked = sent.reject(sent.pending().id(), "No reply.");
        var retry = blocked.recover().dispatch("v1", "rules");
        var unsettled = retry.uncertain(retry.pending().id()).pause();
        for (var state : List.of(paused, blocked, unsettled)) {
            book.saveRun(id, state);
            try (var room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0))) {
                click(room, "library");
                click(room, "book_0");
                manuscript(room);
                var controls = room.state().path("controls").valueStream().map(c -> c.path("id").asText()).toList();
                assertEquals(state.pending() == null, controls.contains("edit"));
                assertEquals(state.pending() == null, controls.contains("compile_article"));
                assertTrue(controls.contains("timeline"));
                assertEquals(state, room.run);
            }
            assertEquals(state, book.run(id).orElseThrow());
        }
    }

    @Test void aStoppedDiscussionCannotOfferAnAccountTransferOrChangeTheOriginalBinding() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var topic = book.topics().add("Paths", "How many edges are there?");
        String id = book.startReviewed(topic, "stable", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Paths", "Consider one vertex.");
        var roster = SyntheticAccounts.open(profile);
        var first = roster.add("A");
        roster.login(first);
        roster.login(roster.add("B"));
        roster.select(first);
        var consent = new StudioConsent(profile);
        var dialogs = new ArrayDeque<ResearchSession.Edit>();
        consent.request(roster::profiles, (title, text, accept) -> dialogs.add(accept), reason -> fail(reason),
                id, "论文讨论", "Check the path.", ignored -> {});
        dialogs.remove().accept("Check the path.");
        roster.markUsageLimited(first);
        roster.disconnect();

        for (boolean debug : List.of(false, true)) {
            if (debug) new StudioExecution(profile).saveAll(StudioExecution.Mode.CODEX);
            try (var room = new ResearchSession(home, profile, false, SyntheticAdvisor.remembered(home, profile, 0))) {
                room.accounts.refresh.close();
                click(room, "library");
                click(room, "book_0");
                assertEquals(ResearchRun.Status.READY, room.run.status());
                var stopped = new StudioHandoff.Discussion(first, room.notebook, room.paper, room.run,
                        "Check the path.", "", "A partial reply.", true);
                room.accountUpdate(() -> room.handoff.stopped(stopped));
                room.tick();
                assertEquals(debug, room.handoff.available(room));
                if (!debug) assertLocalDesk(room);
                click(room, "research_record");
                assertEquals(debug, room.state().path("controls").valueStream()
                        .anyMatch(c -> c.path("id").asText().equals("transfer_open")));
                if (!debug) {
                    assertFalse(room.handoff.needsUsageCheck(room));
                    room.handoff.press(room, "transfer_open");
                    assertEquals(StudioExecution.LEGACY_CHANNEL_NOTICE, room.message);
                    assertFalse(room.handoff.showing());
                }
                assertEquals(first, consent.binding(id));
                assertEquals(Notebook.Harness.DIRECT, room.notebook.harness(id).orElseThrow());
                assertEquals(stopped.run(), book.run(id).orElseThrow());
                assertFalse(room.researchInProgress());
            }
        }
    }
}
