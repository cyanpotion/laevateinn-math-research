package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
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
import java.time.Instant;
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
        assertEquals("未发送的草稿", info.getFirst().title());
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
        for (int i = info.size(); i < dialogue.limit(); i++) {
            dialogue.create();
            dialogue.draft("保留的草稿 " + i);
        }
        assertEquals(dialogue.limit(), dialogue.threads().size());
        int last = dialogue.current();
        assertThrows(IllegalStateException.class, dialogue::create);
        assertEquals(last, dialogue.current());
        dialogue.draft("　 ");
        assertEquals(dialogue.limit() - 1, dialogue.threads().size());
        int replacement = dialogue.create();
        assertFalse(dialogue.select(last));
        dialogue.draft("替换后的草稿");
        assertEquals(dialogue.limit(), dialogue.threads().size());
        assertTrue(dialogue.select(second));
        dialogue.remove();
        assertFalse(dialogue.select(second));
        assertEquals(first, dialogue.current());
        assertEquals("第一份草稿", dialogue.draft());
        assertTrue(dialogue.select(replacement));
        assertEquals("替换后的草稿", dialogue.draft());
        assertNotEquals(second, dialogue.create());
        dialogue.clear();
        dialogue.remove();
        assertFresh(first);
        assertTrue(dialogue.threads().isEmpty());
    }

    @Test void repeatedNewConversationsForgetBlankInputsAndRestoreDefaultPreferences() {
        assertTrue(dialogue.threads().isEmpty());
        int draft = dialogue.current();
        dialogue.draft("private draft");
        var saved = dialogue.threads();
        int empty = dialogue.create();
        for (int i = 0; i < dialogue.limit() * 2; i++) {
            dialogue.choice(new Choice("other", "high"));
            dialogue.toggleHistory();
            dialogue.draft(" \n\t　");
            assertEquals(saved, dialogue.threads());
            int previous = empty;
            empty = dialogue.create();
            assertFresh(previous);
            assertNull(dialogue.choice());
            assertTrue(dialogue.includeHistory());
        }
        assertTrue(dialogue.select(draft));
        assertFalse(dialogue.select(empty));
        assertEquals("private draft", dialogue.draft());
        assertEquals(saved, dialogue.threads());
    }

    @Test void privateContentCoversInactiveDraftsAndRepliesExcludedFromReplay() {
        assertFalse(dialogue.hasPrivateContent());
        int draft = dialogue.current();
        dialogue.draft("private draft");
        int empty = dialogue.create();
        assertTrue(dialogue.hasPrivateContent());
        assertTrue(dialogue.select(draft));
        assertFalse(dialogue.select(empty));
        dialogue.draft("");
        assertFalse(dialogue.hasPrivateContent());
        int reply = dialogue.create();
        assertFalse(dialogue.select(draft));
        turn("local only", "Bearer synthetic-value");
        assertTrue(dialogue.context().isEmpty());
        dialogue.create();
        assertTrue(dialogue.hasPrivateContent());
        assertTrue(dialogue.select(reply));
        dialogue.remove();
        assertFalse(dialogue.hasPrivateContent());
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
        assertTrue(dialogue.threads().isEmpty());
        assertThrows(IllegalStateException.class, () -> dialogue.begin(room, "overlap"));
        dialogue.cancel();
        var fresh = dialogue.begin(room, "repeat");
        assertFalse(dialogue.completed(room, old, "late"));
        assertFalse(dialogue.completed(room, null, "none"));
        assertTrue(dialogue.threads().isEmpty());
        assertTrue(dialogue.completed(room, fresh, "correct"));
        assertEquals("repeat", dialogue.threads().getFirst().title());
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
        assertFresh(next);
        assertTrue(dialogue.threads().isEmpty());
        assertFalse(dialogue.completed(room, deleting, "after delete"));
        assertTrue(dialogue.context().isEmpty());
    }

    @Test void modelPaperEditionAndNotebookChangesKeepTheConversationAndAcceptThePendingReply() throws Exception {
        int first = dialogue.current();
        turn("first", "answer");
        dialogue.draft("next question");
        var pending = dialogue.begin(room, "follow up");
        room.advisor.renameAccount(owner, "renamed");
        room.advisor.select("gpt-6-astra", "high");
        assertFalse(dialogue.sync(room));
        room.advisor.select("other", "high");
        dialogue.choice(new Choice("other", "high"));
        room.question = "Private paper question";
        room.reply = "Private paper answer";
        room.paper = new Paper("a", "First", home, List.of());
        assertFalse(dialogue.sync(room));
        room.paper = new Paper("b", "Second", home, List.of());
        room.edition++;
        room.notebook = new Notebook(home, home.resolve("profile"));
        assertFalse(dialogue.sync(room));
        assertTrue(dialogue.pending(pending));
        assertTrue(dialogue.completed(room, pending, "second answer"));
        assertFalse(dialogue.pending(pending));
        assertEquals(first, dialogue.current());
        assertEquals("next question", dialogue.draft());
        assertEquals(List.of(new Turn("first", "answer"), new Turn("follow up", "second answer")), dialogue.context());
        assertFalse(dialogue.needsConsent(room));
        assertEquals("Private paper question", room.question);
        assertEquals("Private paper answer", room.reply);
    }

    @Test void eachConversationHasItsOwnChoiceAndActivityTimesEvenWhenRevisited() {
        assertNull(dialogue.choice());
        var before = Instant.now();
        dialogue.draft("first draft");
        var edited = dialogue.threads().getFirst();
        assertFalse(edited.startedAt().isAfter(before));
        assertFalse(edited.updatedAt().isBefore(before));
        var firstChoice = new Choice("gpt-6-astra", "xhigh");
        dialogue.choice(firstChoice);
        assertEquals(edited, dialogue.threads().getFirst());
        int next = dialogue.create();
        assertNull(dialogue.choice());
        var secondChoice = new Choice("other", "high");
        dialogue.choice(secondChoice);
        before = Instant.now();
        turn("second question", "answer");
        var replied = dialogue.threads().getFirst();
        assertFalse(replied.updatedAt().isBefore(before));
        assertTrue(dialogue.select(edited.id()));
        assertEquals(firstChoice, dialogue.choice());
        dialogue.draft("first draft");
        assertEquals(edited, dialogue.threads().getLast());
        dialogue.choice(null);
        assertNull(dialogue.choice());
        assertTrue(dialogue.select(next));
        assertEquals(secondChoice, dialogue.choice());
        assertEquals(replied, dialogue.threads().getFirst());
    }

    private UUID switchLogin() throws Exception {
        UUID other = room.advisor.addAccount("another");
        room.advisor.login(other);
        room.advisor.selectAccount(other);
        assertTrue(dialogue.sync(room));
        return other;
    }

    @Test void aDifferentLoginVoidsPendingTicketsButKeepsAllDraftsReadingPositionsAndChoices() throws Exception {
        int first = dialogue.current();
        turn("first", "answer");
        var model = new Choice("gpt-6-astra", "high");
        dialogue.choice(model);
        dialogue.draft("first draft");
        int second = dialogue.create();
        assertEquals(-1, dialogue.switchReading(first, 8.5));
        dialogue.draft("second draft");
        var pending = dialogue.begin(room, "queued");
        var before = dialogue.threads();
        UUID other = switchLogin();
        assertEquals(before, dialogue.threads());
        assertEquals(second, dialogue.current());
        assertFalse(dialogue.needsConsent(room));
        assertFalse(dialogue.pending(pending));
        assertFalse(dialogue.completed(room, pending, "stale"));
        assertEquals("second draft", dialogue.draft());
        assertTrue(dialogue.select(first));
        assertEquals(8.5, dialogue.switchReading(second, 13));
        assertEquals("first draft", dialogue.draft());
        assertEquals(model, dialogue.choice());
        assertEquals(List.of(new Turn("first", "answer")), dialogue.turns());
        assertTrue(dialogue.needsConsent(room));

        room.advisor.logout(other);
        assertFalse(dialogue.available(room));
        dialogue.draft("本机预览");
        assertThrows(IllegalStateException.class, () -> dialogue.begin(room, dialogue.draft()));
        room.advisor.selectAccount(owner);
        assertTrue(dialogue.available(room));
        assertFalse(dialogue.needsConsent(room));
        assertFalse(dialogue.completed(room, pending, "late after return"));
        assertEquals("本机预览", dialogue.draft());
        assertTrue(dialogue.select(second));
        assertEquals(13, dialogue.switchReading(first, -1));
        assertEquals("second draft", dialogue.draft());
    }

    @Test void sameAccountFreshLoginRequiresConsentUntilACompleteReply() throws Exception {
        turn("first", "answer");
        var old = dialogue.begin(room, "pending");
        room.advisor.logout(owner);
        room.advisor.login(owner);
        room.advisor.selectAccount(owner);
        assertFalse(dialogue.completed(room, old, "stale"));
        assertTrue(dialogue.needsConsent(room));
        var aborted = dialogue.begin(room, "retry");
        assertFalse(dialogue.completed(room, aborted, " "));
        assertTrue(dialogue.needsConsent(room));
        dialogue.begin(room, "retry");
        dialogue.cancel();
        assertTrue(dialogue.needsConsent(room));
        turn("retry", "complete");
        assertFalse(dialogue.needsConsent(room));
        assertEquals(2, dialogue.context().size());
    }

    @Test void aTurnWithoutHistoryCannotGrantAccessToEarlierTurnsEvenIfTheToggleChangesMidRequest() throws Exception {
        turn("original", "private to first");
        switchLogin();
        assertTrue(dialogue.needsConsent(room));
        dialogue.toggleHistory();
        assertFalse(dialogue.needsConsent(room));
        var standalone = dialogue.begin(room, "only this");
        dialogue.toggleHistory();
        assertTrue(dialogue.completed(room, standalone, "complete"));
        assertTrue(dialogue.needsConsent(room));
        dialogue.toggleHistory();
        turn("another", "standalone");
        dialogue.toggleHistory();
        assertTrue(dialogue.needsConsent(room));
        var approved = dialogue.begin(room, "include history");
        dialogue.toggleHistory();
        assertTrue(dialogue.completed(room, approved, "complete"));
        dialogue.toggleHistory();
        assertFalse(dialogue.needsConsent(room));
        assertEquals(4, dialogue.context().size());
    }

    @Test void onlyTheReplayableSuffixCanRequireConsent() throws Exception {
        turn("original", "private to first");
        switchLogin();
        dialogue.toggleHistory();
        for (int i = 0; i < 7; i++) turn("standalone " + i, "answer");
        dialogue.toggleHistory();
        assertTrue(dialogue.needsConsent(room));
        dialogue.toggleHistory();
        turn("no original left", "answer");
        dialogue.toggleHistory();
        assertFalse(dialogue.needsConsent(room));
        assertEquals(9, dialogue.turns().size());
        assertEquals(8, dialogue.context().size());
        room.advisor.selectAccount(owner);
        assertTrue(dialogue.needsConsent(room));
        dialogue.toggleHistory();
        turn("private", "Bearer synthetic-value");
        dialogue.toggleHistory();
        assertTrue(dialogue.context().isEmpty());
        assertFalse(dialogue.needsConsent(room));
    }

    private void assertFresh(int old) {
        assertNotEquals(old, dialogue.current());
        assertFalse(dialogue.select(old));
        assertTrue(dialogue.turns().isEmpty());
        assertTrue(dialogue.context().isEmpty());
        assertEquals("", dialogue.draft());
    }
}
