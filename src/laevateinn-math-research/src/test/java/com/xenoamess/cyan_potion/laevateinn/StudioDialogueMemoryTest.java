package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class StudioDialogueMemoryTest {
    @TempDir Path home;
    private final StudioDialogue dialogue = new StudioDialogue();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open() throws Exception {
        // Only serve a synthetic catalog. No response endpoint, model calls or real accounts.
        byte[] catalog = """
                {"models":[{"slug":"gpt-6-astra","display_name":"Default","visibility":"list",
                            "supported_reasoning_levels":["xhigh","high"]},
                           {"slug":"other","display_name":"Other","visibility":"list",
                            "supported_reasoning_levels":["high"]}]}
                """.getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, catalog.length);
                exchange.getResponseBody().write(catalog);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        owner = advisor.addAccount("local alias");
        advisor.login(owner);
        advisor.selectAccount(owner);
        dialogue.sync(room);
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void turn(String question, String answer) {
        Object ticket = dialogue.begin(room, question);
        assertTrue(dialogue.completed(room, ticket, answer));
    }

    @Test void threadsKeepDistinctDraftsAndNeverSilentlyEvictAnotherConversation() {
        int first = dialogue.current();
        turn("  为什么\n   有 12 格？ ", "三行，每行四格。");
        dialogue.draft("第一份草稿");
        var snapshot = dialogue.turns();
        int second = dialogue.create();
        assertTrue(dialogue.turns().isEmpty());
        assertTrue(dialogue.context().isEmpty());
        assertEquals("", dialogue.draft());
        dialogue.draft("第二份草稿");
        var info = dialogue.threads();
        assertEquals(List.of(second, first), info.stream().map(StudioDialogue.ThreadInfo::id).toList());
        assertEquals("新对话", info.getFirst().title());
        assertEquals("为什么 有 12 格？", info.getLast().title());
        assertFalse(info.toString().contains("12 格"));
        assertFalse(dialogue.select(-1));
        assertEquals("第二份草稿", dialogue.draft());
        assertTrue(dialogue.select(first));
        assertEquals("第一份草稿", dialogue.draft());
        assertEquals(snapshot, dialogue.context());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        turn("追问", "再加两行就有二十格。");
        assertEquals(1, snapshot.size());

        assertEquals(8, dialogue.limit());
        while (dialogue.threads().size() < dialogue.limit()) dialogue.create();
        int last = dialogue.current();
        assertThrows(IllegalStateException.class, dialogue::create);
        assertEquals(last, dialogue.current());
        assertTrue(dialogue.select(second));
        dialogue.remove();
        assertFalse(dialogue.select(second));
        assertEquals(first, dialogue.current());
        assertEquals("第一份草稿", dialogue.draft());
        assertNotEquals(second, dialogue.create());
        dialogue.clear();
        dialogue.remove();
        assertFresh(first);
    }

    @Test void localScrollbackAndReplayHaveIndependentLimitsAndOnlyUseWholeRecentPairs() {
        for (int i = 1; i <= 34; i++) turn("q" + i, "a" + i);
        assertEquals(32, dialogue.turns().size());
        assertEquals(new Turn("q3", "a3"), dialogue.turns().getFirst());
        assertEquals("q1", dialogue.threads().getFirst().title());
        assertEquals(8, dialogue.context().size());
        assertEquals(dialogue.turns().subList(24, 32), dialogue.context());
        assertEquals(new Turn("q34", "a34"), dialogue.context().getLast());

        // Count Unicode code points, including the supplementary mathematical character.
        String part = "𝑛".repeat(3000);
        turn(part, part);
        turn(part, part);
        assertEquals(2, dialogue.context().size());
        turn("q", "a");
        assertEquals(List.of(new Turn(part, part), new Turn("q", "a")), dialogue.context());
        turn("long", "x".repeat(4097));
        assertEquals(4097, dialogue.turns().getLast().answer().length());
        assertTrue(dialogue.context().isEmpty());
        turn("next", "continue");
        assertEquals(List.of(new Turn("next", "continue")), dialogue.context());
    }

    @Test void privateInputsAreRejectedAndPrivateRepliesCannotBeReplayed() {
        turn("before", "ordinary answer");
        for (var secret : List.of("Bearer synthetic-value", "access_token=sample", "ｔｏｋｅｎ＝example",
                "F:\\Private\\draft.tex", "same@example.test", "<<<DRAFT>>>\nProof\n<<<END_DRAFT>>>",
                "{\"论文编号\":\"another-paper\"}", "\\author{Private}", "client_secret=sample",
                "凭据：example", "\\begin{document}", "### Abstract", "https://name@local.test/")) {
            assertFalse(StudioDialogue.safe(secret));
            var error = assertThrows(IllegalStateException.class, () -> dialogue.begin(room, secret));
            assertFalse(error.getMessage().contains(secret));
            turn("private reply", secret);
            assertTrue(dialogue.context().isEmpty());
            turn("fresh", "reply");
            assertEquals(List.of(new Turn("fresh", "reply")), dialogue.context());
        }
        assertFalse(StudioDialogue.safe(null));
        assertFalse(StudioDialogue.safe("  \n"));
        assertFalse(StudioDialogue.safe("𝑛".repeat(4097)));
        assertTrue(StudioDialogue.safe("f:\\mathbb{R}\\to\\mathbb{R}"));
    }

    @Test void cancelledLateDuplicateAndSwitchedRepliesCannotReviveAConversation() {
        var old = dialogue.begin(room, "repeat");
        assertThrows(IllegalStateException.class, () -> dialogue.begin(room, "overlap"));
        dialogue.cancel();
        var fresh = dialogue.begin(room, "repeat");
        assertFalse(dialogue.completed(room, old, "late"));
        assertFalse(dialogue.completed(room, null, "none"));
        assertTrue(dialogue.completed(room, fresh, "correct"));
        assertFalse(dialogue.completed(room, fresh, "duplicate"));
        var blank = dialogue.begin(room, "empty");
        assertFalse(dialogue.completed(room, blank, "  "));
        assertFalse(dialogue.completed(room, blank, "later"));
        var switching = dialogue.begin(room, "switch");
        int first = dialogue.current();
        int next = dialogue.create();
        assertTrue(dialogue.select(first));
        assertFalse(dialogue.completed(room, switching, "after switch"));
        assertEquals(List.of(new Turn("repeat", "correct")), dialogue.context());
        var deleting = dialogue.begin(room, "remove");
        dialogue.remove();
        assertEquals(next, dialogue.current());
        assertFalse(dialogue.completed(room, deleting, "after delete"));
        assertTrue(dialogue.context().isEmpty());
    }

    @Test void accountGrantAndModelChangesResetEveryThreadAndOfflineDrafts() throws Exception {
        assertTrue(dialogue.available(room));
        int first = dialogue.current();
        turn("first", "answer");
        room.advisor.renameAccount(owner, "renamed");
        dialogue.sync(room);
        assertEquals(first, dialogue.current());
        assertEquals(1, dialogue.turns().size());

        assertClearedBy(() -> room.advisor.select("gpt-6-astra", "high"));
        assertClearedBy(() -> room.advisor.select("other", "high"));
        assertClearedBy(() -> {
            room.advisor.logout(owner);
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
        });
        UUID other = room.advisor.addAccount("another");
        room.advisor.login(other);
        assertClearedBy(() -> room.advisor.selectAccount(other));
        assertClearedBy(() -> room.advisor.logout(other));

        assertFalse(dialogue.available(room));
        dialogue.draft("本机预览");
        int offline = dialogue.current();
        assertThrows(IllegalStateException.class, () -> dialogue.begin(room, dialogue.draft()));
        assertEquals("本机预览", dialogue.draft());
        room.advisor.selectAccount(owner);
        assertTrue(dialogue.available(room));
        assertFresh(offline);
    }

    @Test void changesOfPaperEditionAndNotebookInvalidateOldTicketsAndDrafts() throws Exception {
        room.question = "Private paper question";
        room.reply = "Private paper answer";
        assertClearedBy(() -> room.paper = new Paper("a", "First", home, List.of()));
        assertClearedBy(() -> room.paper = new Paper("b", "Second", home, List.of()));
        assertClearedBy(() -> room.edition++);
        assertClearedBy(() -> room.notebook = new Notebook(home, home.resolve("profile")));
        assertEquals("Private paper question", room.question);
        assertEquals("Private paper answer", room.reply);
    }

    @FunctionalInterface
    private interface Change { void apply() throws Exception; }

    private void assertClearedBy(Change change) throws Exception {
        turn("a", "answer");
        int previous = dialogue.current();
        int id = dialogue.create();
        dialogue.draft("pending text");
        var ticket = dialogue.begin(room, "pending");
        change.apply();
        assertFalse(dialogue.completed(room, ticket, "stale"));
        assertFresh(id);
        assertFalse(dialogue.select(previous));
    }

    private void assertFresh(int old) {
        assertNotEquals(old, dialogue.current());
        assertEquals(1, dialogue.threads().size());
        assertFalse(dialogue.select(old));
        assertTrue(dialogue.turns().isEmpty());
        assertTrue(dialogue.context().isEmpty());
        assertEquals("", dialogue.draft());
    }
}
