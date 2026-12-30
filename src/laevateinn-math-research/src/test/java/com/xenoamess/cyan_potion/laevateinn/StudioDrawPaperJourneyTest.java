package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Offscreen paper controls and real local review, with only the search response held by the test. */
@Timeout(90)
final class StudioDrawPaperJourneyTest {
    private static final String TITLE = "Finite trees";
    private static final String ORIGINAL = "A tree is a connected acyclic graph.";
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch reviewed = new CountDownLatch(1);
    private ResearchSession room;
    private String paper;

    @BeforeEach void openExistingPaperWhileSearching(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        var scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Review synthetic cycle questions.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        var notebook = new Notebook(home, profile);
        paper = notebook.start(notebook.topics().add(TITLE, "How many edges does a tree have?").id(), "stable").id();
        notebook.saveDraft(paper, TITLE, ORIGINAL);

        room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
        room.accounts.refresh.close();
        room.nativeEditor();
        click("pool");
        var started = new CountDownLatch(1);
        var draw = new TopicDraw(room.notebook.topics(), UUID.randomUUID(), room.collection, 10, "Cycles",
                Map.of(), room.notebook.topicShelf(), () -> true, request -> {
                    started.countDown();
                    release.await();
                    return candidates();
                }, 1);
        room.startDraw(10, new StudioDraw.Output(), progress -> {
            try {
                return draw.run(draw.preview(), progress);
            } finally {
                reviewed.countDown();
            }
        });
        while (!started.await(5, TimeUnit.MILLISECONDS)) {
            room.tick();
            assertTrue(room.drawing(), () -> room.message);
        }
        assertTrue(room.state().required("busy").asBoolean());
        click("draw_background");
        assertFalse(room.state().required("busy").asBoolean());
        click("library");
        click("book_0");
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        assertEquals(paper, room.paper.id());
        assertEquals(1, room.edition);
        assertTrue(room.state().path("drawBackground").asBoolean());
    }

    @AfterEach void close() {
        if (room != null) room.close();
        release.countDown();
    }

    private static String candidates() {
        var reply = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var rows = reply.putArray("candidates");
        for (int n = 3; n < 13; n++) {
            var row = rows.addObject().put("title", "Cycle " + n).put("question", "Count walks on cycle " + n)
                    .put("field", "Graphs").put("source", "https://example.invalid/cycles")
                    .put("overlap", "clear").put("confidence", "中").put("decision", "未入选")
                    .put("reason", "需复核").put("condition", "检查推广").put("evidence", "第 2 节");
            for (int j = 0; j < 8; j++) row.withArray("points").add(4);
        }
        return reply.toString();
    }

    private void click(String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " " + room.message));
        var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
        room.tick();
    }

    private void edit(String body) {
        click("paper_tools");
        click("manuscript");
        assertTrue(room.manuscriptTools);
        click("edit");
        assertTrue(room.formOpen());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(TITLE + "\n" + body);
    }

    private void save(String expected) throws Exception {
        click("form_confirm");
        while (!room.progress.isEmpty()) {
            Thread.sleep(5);
            room.tick();
        }
        assertEquals(2, room.edition, () -> room.message);
        assertEquals(new Notebook.Draft(TITLE, ORIGINAL), room.notebook.draft(paper, 1).orElseThrow());
        assertEquals(new Notebook.Draft(TITLE, expected), room.notebook.draft(paper, 2).orElseThrow());
    }

    private void collectInBackground() throws Exception {
        assertTrue(room.drawing());
        release.countDown();
        reviewed.await();
        // The batch is already durable. An overlapping lock fails immediately in the same JVM
        // instead of stalling the game thread as a second process would.
        try (var file = FileChannel.open(room.profile.resolve("topics/pool.lock"), StandardOpenOption.WRITE);
             var lock = file.lock()) {
            assertTrue(lock.isValid());
            while (room.drawing()) {
                Thread.sleep(5);
                room.tick();
            }
        }
        assertTrue(room.state().path("drawResultReady").asBoolean());
        assertFalse(room.state().path("revealing").asBoolean());
        assertEquals(paper, room.paper.id());
        assertEquals(10, room.notebook.topics().latestReveal().orElseThrow().cards().size());
    }

    @ParameterizedTest
    @CsvSource({"POOL,chat,chat_close", "POOL,chat,ESCAPE", "POOL,card_skins,skin_cancel", "DESK,chat,chat_close"})
    void closingAnOverlayRestoresThePageAndRefreshesOnlyTheVisiblePool(
            ResearchSession.Screen origin, String overlay, String close) throws Exception {
        if (overlay.equals("chat")) {
            room.advisor.login(room.advisor.addAccount("合成账号"));
            assertTrue(room.advisor.followPriority());
        }
        if (origin == ResearchSession.Screen.POOL) click("pool");
        int before = room.state().required("cards").asInt();
        click(overlay);
        collectInBackground();
        if (close.equals("ESCAPE")) room.chatKey(GLFW_KEY_ESCAPE, 0);
        else click(close);
        assertEquals(origin, room.screen);
        if (origin != ResearchSession.Screen.POOL) {
            assertEquals(before, room.state().required("cards").asInt());
            click("pool");
        }
        assertEquals(before + 10, room.state().required("cards").asInt());
        assertTrue(room.hasDrawResult());
    }

    @Test void drawCompletionLeavesTheActiveEditorAndItsUnsavedTextIntact() throws Exception {
        edit("A leaf has");
        int scope = room.textScope();
        collectInBackground();
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        assertTrue(room.formOpen());
        assertEquals(scope, room.textScope());
        assertEquals(1, room.edition);
        room.chatText(" degree one.");
        save("A leaf has degree one.");
        click("pool");
        click("draw_view");
        assertTrue(room.state().path("revealing").asBoolean());
        assertFalse(room.hasDrawResult());
    }

    @Test void savingAndReadingANewPdfDuringTheDrawPreservesPageAndScrollOnCompletion() throws Exception {
        String body = IntStream.rangeClosed(1, 115).mapToObj(i -> "Tree case " + i + ".")
                .collect(Collectors.joining("\n"));
        edit(body);
        save(body);
        assertTrue(room.drawing());
        assertTrue(room.pages > 1);
        click("reader");
        click("next");
        click("scroll_down");
        int offset = room.readOffset;
        assertTrue(offset > 0);
        assertEquals(2, room.state().path("page").asInt());
        var visible = room.render().getRGB(180, 109, 1080, 620, null, 0, 1080);
        collectInBackground();
        assertEquals(ResearchSession.Screen.READER, room.screen);
        assertEquals(2, room.edition);
        assertEquals(2, room.state().path("page").asInt());
        assertEquals(offset, room.readOffset);
        assertArrayEquals(visible, room.render().getRGB(180, 109, 1080, 620, null, 0, 1080));
        assertEquals(new StudioLibraryMark.Mark(paper, 2, 1),
                StudioLibraryMark.load(room.profile, room.collection).orElseThrow());
        click("previous");
        assertEquals(1, room.state().path("page").asInt());
    }
}
