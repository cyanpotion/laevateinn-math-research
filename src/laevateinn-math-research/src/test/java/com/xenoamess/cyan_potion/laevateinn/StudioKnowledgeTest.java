package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.crosspaper.SearchDesk;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@Timeout(90)
final class StudioKnowledgeTest {
    @TempDir Path home;

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(item -> item.path("id").asText().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing control " + id));
        var position = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", position).path("ok").asBoolean(), id);
    }

    private static void submit(ResearchSession room, String phrase, String... filters) throws InterruptedException {
        click(room, "shelf_knowledge");
        assertTrue(room.formOpen());
        room.chatText(phrase);
        for (String filter : filters) click(room, filter);
        click(room, "form_confirm");
        await(room);
        assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
        assertEquals("数学知识库", room.reportTitle);
        assertFalse(room.hasHelper());
    }

    private static void await(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    @Test void privateDropdownsSupportKeyboardResetAndLiteralPastedPhrases() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            var store = room.notebook.store();
            store.create("a", "Paths");
            store.saveDraft("a", "A maximal trail.", null);
            store.saveDraft("a", "A maximal trail.", null);
            click(room, "library");
            click(room, "shelf_knowledge");
            room.chatText("maximal trail");
            room.nativeCapture(() -> fail("Search text must not reach the capture device"));
            assertTrue(room.screenshot().length > 0);
            assertFalse(room.state().toString().contains("maximal trail"));
            assertTrue(room.state().path("controls").valueStream().allMatch(c -> c.path("nativeOnly").asBoolean()));
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "form_confirm")));
            int scope = room.textScope();
            int y = room.state().path("controls").valueStream().filter(c -> c.path("id").asText().equals("knowledge_version"))
                    .findFirst().orElseThrow().path("y").intValue();
            click(room, "knowledge_version");
            assertNotEquals(scope, room.textScope());
            assertTrue(room.state().path("controls").valueStream().allMatch(c -> c.path("y").intValue() > y));
            assertFalse(visible(room, "form_confirm"));
            room.chatText("ignored while choosing");
            room.chatKey(GLFW_KEY_DOWN, 0);
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertTrue(room.formOpen());
            click(room, "knowledge_type");
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            assertFalse(room.picker.showing());
            click(room, "knowledge_reset");
            room.chatKey(GLFW_KEY_ENTER, 0);
            await(room);
            assertTrue(room.report.contains("已查 1 版，命中 1 处") && room.report.contains("第 2 版"), room.report);
            click(room, "report_close");
            submit(room, "maximal trail\n版本=全部");
            assertTrue(room.report.contains("已查 1 版，命中 0 处"), room.report);
            click(room, "report_close");
            click(room, "shelf_knowledge");
            click(room, "form_confirm");
            assertTrue(room.formOpen());
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            assertFalse(room.formOpen());
        }
    }

    @Test void explicitPapersAndEditionRangeCannotFallBackToAllAndSurviveTypeChanges() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            var store = room.notebook.store();
            for (String id : List.of("a", "b", "c")) {
                store.create(id, "Paths " + id);
                store.saveDraft(id, "# Trees\nmaximal trail\n# Cycles\nmaximal trail", null);
                store.saveDraft(id, "maximal trail", null);
            }
            click(room, "library");
            click(room, "shelf_knowledge");
            room.chatText("maximal trail");
            click(room, "knowledge_scope");
            click(room, "choice_1");
            room.chatText("书架");
            click(room, "form_confirm");
            assertTrue(room.formOpen());
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("a，b");
            click(room, "knowledge_version");
            click(room, "choice_3");
            room.chatText("2-1");
            click(room, "form_confirm");
            assertTrue(room.formOpen());
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("1-1");
            click(room, "knowledge_section");
            room.chatText("Trees");
            click(room, "knowledge_type");
            click(room, "choice_3");
            assertFalse(visible(room, "knowledge_range") || visible(room, "knowledge_version")
                    || visible(room, "knowledge_section"));
            click(room, "knowledge_premise");
            room.chatText("hidden filter");
            click(room, "knowledge_type");
            click(room, "choice_0");
            assertFalse(visible(room, "knowledge_premise"));
            assertTrue(visible(room, "knowledge_range"));
            click(room, "form_confirm");
            await(room);
            assertTrue(room.report.contains("已查 2 版，命中 2 处"), room.report);
            assertFalse(room.report.contains("Paths c") || room.report.contains("第 2 版"));
        }
    }

    @Test void claimFiltersAcceptMultipleStatusesWithoutAQueryAndDoNotSendHiddenSectionOrEdition() throws Exception {
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of("") : Path.of("src/laevateinn-math-research");
        Path profile = Files.createDirectories(home.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), home.resolve("papers").toString());
        try (var room = new ResearchSession(game, profile, false)) {
            room.nativeEditor();
            var store = room.notebook.store();
            store.create("a", "Trees");
            var paper = store.saveDraft("a", "Theorem.", null);
            byte[] source = Files.readAllBytes(paper.versions().getFirst().source());
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
            var claim = new KnowledgeIndex.Claim("L1", "", "graph", "A theorem.", List.of("finite tree"),
                    KnowledgeIndex.Status.CONJECTURE, "", List.of(), List.of("p.4"),
                    new KnowledgeIndex.Evidence("notes", "author", digest), List.of());
            store.saveEvidence("a", "research/claims.json",
                    JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript("a", 1, digest, List.of(claim))));
            click(room, "library");
            click(room, "shelf_knowledge");
            click(room, "knowledge_section");
            room.chatText("irrelevant");
            click(room, "knowledge_version");
            click(room, "choice_1");
            click(room, "knowledge_type");
            click(room, "choice_3");
            click(room, "knowledge_domain");
            room.chatText("graph");
            room.chatKey(GLFW_KEY_TAB, 0);
            room.chatText("finite");
            click(room, "knowledge_status");
            click(room, "choice_2");
            click(room, "knowledge_status");
            click(room, "choice_6");
            click(room, "form_confirm");
            await(room);
            assertTrue(room.report.contains("结论 L1 · p.4 · 符合筛选条件 · 登记为猜想"), room.report);
            assertFalse(room.report.contains("finite"));
            click(room, "report_close");
            submit(room, "", "knowledge_type", "choice_3", "knowledge_status", "choice_2",
                    "knowledge_status", "choice_1", "knowledge_status", "choice_2");
            assertTrue(room.report.contains("命中 0 处"), room.report);
        }
    }

    @Test void queryFromSecondShelfPageKeepsBothAnEmptyDeskAndAnOpenOldEditionIntact() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            var store = room.notebook.store();
            store.create("paths", "Paths");
            store.saveDraft("paths", "Old maximal trail.", null);
            store.saveDraft("paths", "A maximal trail.", null);
            store.create("trees", "Trees");
            store.saveDraft("trees", "Another maximal trail.", null);
            for (int n = 0; n < 5; n++) store.create("extra" + n, "Unwritten " + n);
            click(room, "library");
            click(room, "next");
            assertEquals(1, room.shelf);
            assertNull(room.paper);
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "shelf_knowledge")));
            click(room, "shelf_knowledge");
            click(room, "form_cancel");
            assertFalse(room.formOpen());
            assertFalse(room.researchInProgress());

            var query = "maximal trail";
            submit(room, query);
            assertTrue(room.report.contains("已查 2 版，命中 2 处"), room.report);
            assertTrue(room.report.contains("Paths · 第 2 版 · 源码第"), room.report);
            assertTrue(room.report.contains("Trees · 第 1 版 · 源码第"), room.report);
            assertFalse(room.report.contains("maximal trail"));
            click(room, "report_close");
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertEquals(1, room.shelf);
            assertNull(room.paper);

            click(room, "previous");
            int paths = room.papers.indexOf(store.open("paths"));
            if (paths >= 6) click(room, "next");
            click(room, "book_" + paths);
            click(room, "older");
            var original = room.paper;
            assertEquals(1, room.edition);
            click(room, "library");
            submit(room, query, "knowledge_version", "choice_2");
            assertTrue(room.report.contains("已查 3 版，命中 3 处"), room.report);
            click(room, "knowledge_source");
            click(room, room.report.indexOf("Trees") < room.report.indexOf("Paths") ? "choice_2" : "choice_1");
            await(room);
            assertTrue(room.report.contains("Old maximal trail."), room.report);
            assertTrue(room.privateDraftReport());
            click(room, "report_close");
            assertFalse(room.report.contains("Old maximal trail."));
            assertSame(original, room.paper);
            assertEquals(1, room.edition);
            assertEquals(original, store.open("paths"));
        }
    }

    @Test void numberedLocalSourceIsPrivateAndReturnsToTheSameResultPage() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            var store = room.notebook.store();
            store.create("tree", "Long paths");
            var lines = new StringBuilder();
            for (int i = 1; i <= 25; i++) lines.append("A private trail numbered ").append(i).append(".\n");
            store.saveDraft("tree", lines.toString(), null);
            click(room, "library");
            submit(room, "trail");
            String results = room.report;
            assertFalse(results.contains("private trail"));
            click(room, "report_next");
            assertEquals(1, room.reportPage);
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "knowledge_source")));
            click(room, "knowledge_source");
            click(room, "choice_next");
            click(room, "choice_9");
            await(room);
            assertTrue(room.report.contains("A private trail numbered 10."), room.report);
            assertFalse(room.report.contains("A private trail numbered 11."));
            assertFalse(room.state().toString().contains("private trail"));
            room.nativeCapture(() -> fail("A local source must not reach the capture device"));
            assertTrue(room.screenshot().length > 0);
            assertNull(room.paper);
            click(room, "knowledge_source");
            assertSame(results, room.report);
            assertEquals(1, room.reportPage);
            assertFalse(room.privateDraftReport());
            store.saveDraft("tree", "A later revision.", null);
            click(room, "knowledge_source");
            click(room, "choice_9");
            await(room);
            assertSame(results, room.report);
            assertTrue(room.message.contains("重新检索"), room.message);
        }
    }

    @Test void visibleScopeIsExplicitAndCannotSilentlyExpandOrFallBackToAnotherVersion() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        var store = book.store();
        store.create("a", "First");
        var visible = store.saveDraft("a", "An edge.", null);
        var shelf = List.of(visible);
        store.create("b", "Second");
        store.saveDraft("b", "A hidden edge.", null);
        for (String scope : List.of("", "范围=本篇", "范围=其他论文", "范围=书架\n版本=所选")) {
            assertTrue(SearchDesk.searchShelf(book, shelf, "词句=edge\n" + scope).contains("未开始检索"), scope);
        }
        String form = "词句=edge\n范围=书架";
        var results = SearchDesk.searchShelf(book, shelf, form);
        assertTrue(results.contains("已查 1 版，命中 1 处"), results);
        assertTrue(results.contains("书架 1 · First"), results);
        assertFalse(results.contains("Second"));
        assertTrue(SearchDesk.searchShelf(book, shelf, "词句=edge\n范围=b").contains("命中 0 处"));
        store.saveDraft("a", "A changed edge.", null);
        assertTrue(SearchDesk.searchShelf(book, shelf, form).contains("书架记录已变化"));
    }

    private static boolean visible(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().anyMatch(item -> id.equals(item.path("id").asText()));
    }

    @Test void compareOnlyDifferentPapersAndRestoreTheOriginalPageWhenAnOldHitGoesStale() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            var store = room.notebook.store();
            for (String id : List.of("a", "b")) {
                store.create(id, "Same title");
                store.saveDraft(id, ("Path " + id + " old.\n").repeat(10), null);
                store.saveDraft(id, "Path " + id + " new.", null);
            }
            click(room, "library");
            submit(room, "Path", "knowledge_scope", "choice_" + (2 + room.papers.indexOf(store.open("a"))),
                    "knowledge_version", "choice_2");
            assertTrue(room.report.contains("命中 11 处"), room.report);
            assertFalse(visible(room, "knowledge_compare"));
            click(room, "report_close");
            submit(room, "Path", "knowledge_version", "choice_2");
            String results = room.report;
            click(room, "report_next");
            click(room, "knowledge_compare");
            click(room, "choice_next");
            click(room, "choice_9");
            click(room, "choice_0");
            await(room);
            var pair = room.knowledge.comparison();
            assertNotNull(pair, room.message);
            assertTrue(pair.left.text.contains("〔10〕书架 1") && pair.left.text.contains("第 1 版")
                    && pair.left.text.contains("源码第 9 行") && pair.left.text.contains("old."));
            assertTrue(pair.right.text.contains("〔12〕书架 2") && pair.right.text.contains("第 2 版")
                    && pair.right.text.contains("new."));
            click(room, "knowledge_source");
            assertNull(room.knowledge.comparison());
            assertSame(results, room.report);
            assertEquals(1, room.reportPage);
            click(room, "knowledge_compare");
            click(room, "choice_9");
            var other = room.papers.get(1);
            store.saveDraft(other.id(), "Newer draft.", null);
            click(room, "choice_0");
            await(room);
            assertTrue(room.message.contains("来源现不可访问"), room.message);
            assertSame(results, room.report);
            assertEquals(1, room.reportPage);
            assertNull(room.knowledge.comparison());
            assertNull(room.paper);
        }
    }

    @Test void bothClaimCardsCanTurnPagesPrivatelyAndKeepTheOriginalDesk() throws Exception {
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of("") : Path.of("src/laevateinn-math-research");
        Path profile = Files.createDirectories(home.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), home.resolve("papers").toString());
        try (var room = new ResearchSession(game, profile, false)) {
            room.nativeEditor();
            var book = room.notebook;
            assertEquals(home.resolve("papers"), book.collection());
            var store = book.store();
            for (String id : List.of("a", "b")) {
                store.create(id, "Two paths");
                store.saveDraft(id, "First edition.", null);
                store.saveDraft(id, "Second edition.", null);
                register(book, id, ("Private " + id + " statement.\n").repeat(20), List.of());
            }
            click(room, "library");
            click(room, "book_" + room.papers.indexOf(store.open("a")));
            click(room, "older");
            var original = room.paper;
            click(room, "library");
            submit(room, "statement", "knowledge_type", "choice_3");
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "knowledge_compare")));
            click(room, "knowledge_compare");
            click(room, "choice_1");
            assertFalse(visible(room, "choice_1"));
            click(room, "choice_0");
            await(room);
            var pair = room.knowledge.comparison();
            assertNotNull(pair, room.message);
            assertTrue(pair.left.text.contains("Private b statement."));
            assertTrue(pair.right.text.contains("Private a statement."));
            for (var column : List.of(pair.left, pair.right)) {
                assertTrue(column.text.contains("第 2 版") && column.text.contains("适用前提")
                        && column.text.contains("原稿定位\np.4"));
            }
            assertTrue(room.privateDraftReport());
            assertFalse(room.state().toString().contains("statement."));
            room.nativeCapture(() -> fail("A comparison must stay private"));
            assertTrue(room.screenshot().length > 0);
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "knowledge_left_next")));
            click(room, "knowledge_left_next");
            assertEquals(1, pair.left.page());
            assertEquals(0, pair.right.page());
            click(room, "knowledge_right_next");
            click(room, "knowledge_left_prev");
            assertEquals(0, pair.left.page());
            assertEquals(1, pair.right.page());
            click(room, "report_close");
            assertNull(room.knowledge.comparison());
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertSame(original, room.paper);
            assertEquals(1, room.edition);
        }
    }

    private static KnowledgeIndex.Pin register(Notebook book, String id, String statement, List<KnowledgeIndex.Use> uses)
            throws Exception {
        var paper = book.store().open(id);
        var source = Files.readAllBytes(paper.versions().getLast().source());
        var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
        var claim = new KnowledgeIndex.Claim("L1", "", "graph", statement, List.of(), KnowledgeIndex.Status.PROVED,
                "", List.of(), List.of("p.4"), new KnowledgeIndex.Evidence("notes", "author", digest), uses);
        var manifest = new KnowledgeIndex.Manuscript(id, paper.versions().size(), digest, List.of(claim));
        book.store().saveEvidence(id, "research/claims.json", JSON.writeValueAsBytes(manifest));
        return claim.pin(id, manifest.edition());
    }

    @Test void privateProofNavigationRestoresEachSourcePageAndPreservesTheOpenEdition() throws Exception {
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of("") : Path.of("src/laevateinn-math-research");
        Path profile = Files.createDirectories(home.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), home.resolve("papers").toString());
        try (var room = new ResearchSession(game, profile, false)) {
            room.nativeEditor();
            var book = room.notebook;
            assertEquals(home.resolve("papers"), book.collection());
            var store = book.store();
            store.create("a", "Paths");
            store.saveDraft("a", "Previous edition.", null);
            store.saveDraft("a", "A lemma.", null);
            register(book, "a", "Private lemma.", List.of());
            var pin = KnowledgeIndex.rebuild(store, book.rules(), Set.of("a"))
                    .find(new KnowledgeIndex.Key("a", "L1")).orElseThrow().pin();
            store.create("b", "Paths");
            store.saveDraft("b", "A theorem.", null);
            var use = new KnowledgeIndex.Use(pin, KnowledgeIndex.Purpose.RESULT, "p.8", Map.of(), "private");
            register(book, "b", "Private theorem.\n".repeat(20), List.of(use));
            click(room, "library");
            click(room, "book_" + room.papers.indexOf(store.open("a")));
            click(room, "older");
            var desk = room.paper;
            click(room, "library");
            submit(room, "theorem", "knowledge_type", "choice_3");
            var report = room.report;
            click(room, "knowledge_source");
            click(room, "choice_0");
            await(room);
            var theorem = room.report;
            assertTrue(theorem.contains("Private theorem."), theorem);
            click(room, "report_next");
            assertEquals(1, room.reportPage);
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "knowledge_links")));
            click(room, "knowledge_links");
            click(room, "choice_0");
            await(room);
            assertTrue(room.privateDraftReport());
            assertTrue(room.report.contains("Private lemma."), room.report);
            assertFalse(room.state().toString().contains("Private lemma."));
            room.nativeCapture(() -> fail("A dependency source must stay private"));
            assertTrue(room.screenshot().length > 0);
            assertEquals(0, room.reportPage);
            click(room, "knowledge_links");
            click(room, "choice_0");
            await(room);
            assertEquals(theorem, room.report);
            click(room, "knowledge_source");
            await(room);
            assertTrue(room.report.contains("Private lemma."));
            click(room, "knowledge_source");
            await(room);
            assertEquals(theorem, room.report);
            assertEquals(1, room.reportPage);
            click(room, "knowledge_source");
            assertSame(report, room.report);
            assertFalse(room.privateDraftReport());
            click(room, "knowledge_source");
            click(room, "choice_0");
            await(room);
            click(room, "knowledge_links");
            click(room, "choice_0");
            await(room);
            register(book, "b", "New statement.", List.of());
            click(room, "knowledge_source");
            await(room);
            assertSame(report, room.report);
            assertTrue(room.message.contains("来源现不可访问"), room.message);
            click(room, "report_close");
            assertSame(desk, room.paper);
            assertEquals(1, room.edition);
        }
    }

    @Test void returningToAClaimRestoresItsDependencySelectionAcrossMenuPages() throws Exception {
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of("") : Path.of("src/laevateinn-math-research");
        Path profile = Files.createDirectories(home.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), home.resolve("papers").toString());
        try (var room = new ResearchSession(game, profile, false)) {
            room.nativeEditor();
            var book = room.notebook;
            var store = book.store();
            var uses = new java.util.ArrayList<KnowledgeIndex.Use>();
            for (int i = 0; i < 8; i++) {
                String id = "lemma" + i;
                store.create(id, "Lemma " + i);
                store.saveDraft(id, "A lemma.", null);
                var pin = register(book, id, "Private lemma " + i, List.of());
                uses.add(new KnowledgeIndex.Use(pin, KnowledgeIndex.Purpose.RESULT, "p.8", Map.of(), "checked"));
            }
            store.create("main", "Theorem");
            store.saveDraft("main", "A theorem.", null);
            register(book, "main", "Private theorem.\n".repeat(20), uses);
            click(room, "library");
            submit(room, "theorem", "knowledge_type", "choice_3");
            String results = room.report;
            click(room, "knowledge_source");
            click(room, "choice_0");
            await(room);
            click(room, "report_next");
            click(room, "knowledge_links");
            click(room, "choice_next");
            click(room, "choice_7");
            await(room);
            assertTrue(room.report.contains("Private lemma 7"), room.report);
            click(room, "knowledge_source");
            await(room);
            assertEquals(1, room.reportPage);
            click(room, "knowledge_links");
            assertTrue(visible(room, "choice_7"));
            assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ENTER")).path("ok").asBoolean());
            await(room);
            assertTrue(room.report.contains("Private lemma 7"), room.report);
            click(room, "knowledge_source");
            await(room);
            click(room, "knowledge_source");
            assertSame(results, room.report);
            assertNull(room.paper);
        }
    }

    @Test void shelfFiltersRegisteredClaimsWithoutDisclosingPremisesOrEditingEvidence() throws Exception {
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of("") : Path.of("src/laevateinn-math-research");
        var book = new Notebook(game, home.resolve("profile"), home.resolve("papers"));
        var store = book.store();
        store.create("a", "Trees");
        var paper = store.saveDraft("a", "Two long paths.", null);
        var source = Files.readAllBytes(paper.versions().getFirst().source());
        var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
        var claim = new KnowledgeIndex.Claim("L1", "", "graph", "Check the endpoints.", List.of("finite tree"),
                KnowledgeIndex.Status.CONJECTURE, "", List.of(), List.of("p.4"),
                new KnowledgeIndex.Evidence("notes", "author", digest), List.of());
        var original = JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript("a", 1, digest, List.of(claim)));
        store.saveEvidence("a", "research/claims.json", original);
        var form = "范围=书架\n类型=结论卡\n领域=graph\n前提=finite\n状态=猜想，待核";
        var links = SearchDesk.shelfResults(book, List.of(paper), form);
        String results = links.report();
        assertTrue(results.contains("结论 L1 · p.4 · 符合筛选条件 · 登记为猜想"), results);
        assertFalse(results.contains("finite tree"));
        assertTrue(links.read(0).contains("finite tree"));
        assertTrue(links.read(0).contains("Check the endpoints."));
        assertTrue(SearchDesk.searchShelf(book, List.of(paper), form.replace("猜想，待核", "已证")).contains("命中 0 处"));
        assertArrayEquals(original, store.readEvidence("a", "research/claims.json").orElseThrow());
        var moved = new KnowledgeIndex.Claim("L1", "", "graph", claim.statement(), claim.premises(),
                claim.status(), "", List.of(), List.of("p.5"), claim.evidence(), List.of());
        store.saveEvidence("a", "research/claims.json",
                JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript("a", 1, digest, List.of(moved))));
        assertThrows(IOException.class, () -> links.read(0));
    }
}
