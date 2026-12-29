package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

final class StudioKnowledgeLongSourceTest {
    private static void register(Notebook book, String id) throws Exception {
        var store = book.store();
        store.create(id, "Trees");
        var paper = store.saveDraft(id, "A tree.", null);
        var bytes = Files.readAllBytes(paper.versions().getFirst().source());
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var claim = new KnowledgeIndex.Claim("L1", "", "graph", "Tree " + "i".repeat(24_500) + "𝑥",
                List.of("Private premise " + id), KnowledgeIndex.Status.PROVED, "Induction", List.of(),
                List.of("p.4", "Private locator " + id), new KnowledgeIndex.Evidence("notes", "author", hash), List.of());
        store.saveEvidence(id, "research/claims.json",
                JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript(id, 1, hash, List.of(claim))));
    }

    private static void click(ResearchSession room, String id) throws InterruptedException {
        var button = room.state().path("controls").valueStream()
                .filter(control -> id.equals(control.path("id").asText())).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private static int lastPage(ResearchSession room, String text, String paper, String next, int width)
            throws Exception {
        String locator = "Private locator " + paper;
        assertTrue(text.endsWith("𝑥\n\n适用前提\nPrivate premise " + paper
                + "\n\n证明方法\nInduction\n\n原稿定位\np.4\n" + locator));
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            var metrics = canvas.metrics(19);
            var pages = new StudioOpeningPages(text, width, metrics);
            int last = pages.count() - 1;
            assertTrue(last > 0);
            assertEquals(locator, pages.rows(text, last, metrics).getLast());
            for (int i = 0; i < last; i++) click(room, next);
            var state = room.state();
            assertFalse(state.path("controls").valueStream().anyMatch(c -> next.equals(c.path("id").asText())));
            assertTrue(room.privateDraftReport());
            assertFalse(state.toString().contains("Private locator"));
            return last;
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void singleSourceAndBothComparisonColumnsReachTheLastClaimLocation(@TempDir Path root) throws Exception {
        var profile = Files.createDirectory(root.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), root.resolve("papers").toString());
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of("") : Path.of("src/laevateinn-math-research");
        try (var room = new ResearchSession(game, profile, false)) {
            room.nativeEditor();
            register(room.notebook, "a");
            register(room.notebook, "b");
            click(room, "library");
            click(room, "shelf_knowledge");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("范围=书架\n类型=结论卡\n词句=Tree");
            click(room, "form_confirm");
            String results = room.report;
            assertTrue(results.contains("命中 2 处") && results.contains("结论 L1 · p.4"), results);
            assertFalse(results.contains("Private") || results.contains("𝑥"));
            String first = room.papers.getFirst().id(), second = room.papers.getLast().id();
            click(room, "knowledge_source");
            click(room, "choice_0");
            assertEquals(lastPage(room, room.report, first, "report_next", 746), room.reportPage);
            click(room, "knowledge_source");
            assertSame(results, room.report);
            click(room, "knowledge_compare");
            click(room, "choice_0");
            click(room, "choice_0");
            var pair = room.knowledge.comparison();
            assertNotNull(pair, room.message);
            int left = lastPage(room, pair.left.text, first, "knowledge_left_next", 592);
            assertEquals(left, pair.left.page());
            assertEquals(0, pair.right.page());
            assertEquals(lastPage(room, pair.right.text, second, "knowledge_right_next", 592), pair.right.page());
            assertEquals(left, pair.left.page());
            click(room, "knowledge_source");
            assertSame(results, room.report);
            assertNull(room.knowledge.comparison());
        }
    }
}
