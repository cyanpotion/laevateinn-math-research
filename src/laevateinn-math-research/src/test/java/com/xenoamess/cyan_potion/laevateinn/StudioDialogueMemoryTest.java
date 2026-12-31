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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
        dialogue.clear();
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

        for (int i = info.size(); i < 40; i++) {
            dialogue.create();
            dialogue.draft("保留的草稿 " + i);
        }
        assertEquals(2, info.size());
        assertEquals(40, dialogue.threadCount());
        assertEquals(40, dialogue.threads().size());
        int last = dialogue.current();
        dialogue.draft("　 ");
        assertEquals(39, dialogue.threadCount());
        assertEquals(39, dialogue.threads().size());
        int replacement = dialogue.create();
        assertFalse(dialogue.select(last));
        dialogue.draft("替换后的草稿");
        assertEquals(40, dialogue.threads().size());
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
        for (int i = 0; i < 20; i++) {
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

    @Test void longProofsAndAllEarlierTurnsRemainAvailableWithoutChangingPublishedSnapshots() {
        String question = "𝑛 → ∞\n".repeat(1000);
        String proof = """
                ### Abstract
                \\documentclass{article}
                \\begin{document}
                \\begin{proof}
                """ + "For 𝑛 ∈ ℕ, \\(\\sum_{i=1}^{n} i = \\frac{n(n+1)}{2}\\).\n".repeat(300)
                + "\\end{proof}\n\\end{document}";
        turn(question, proof);
        var snapshots = new ArrayList<List<Turn>>();
        for (int i = 1; i <= 40; i++) {
            snapshots.add(dialogue.context());
            turn("q" + i, "a" + i);
        }
        assertEquals(41, dialogue.turns().size());
        assertEquals(new Turn(question, proof), dialogue.context().getFirst());
        assertEquals(dialogue.turns(), dialogue.context());
        assertEquals(new Turn("q40", "a40"), dialogue.context().getLast());
        for (int i = 0; i < snapshots.size(); i++) {
            var snapshot = snapshots.get(i);
            int size = i + 1;
            assertEquals(dialogue.turns().subList(0, size), snapshot);
            assertThrows(IndexOutOfBoundsException.class, () -> snapshot.get(size));
            assertThrows(UnsupportedOperationException.class, snapshot::clear);
        }
    }

    @Test void readingAndSelectingAMiddleReplySurvivesAppendsAndScrollingToEitherEnd() throws Exception {
        for (int i = 0; i < 80; i++) turn("问题 " + i, "答复 " + i);
        var transcript = new StudioChatTranscript();
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            Runnable paint = () -> {
                canvas.controls.clear();
                transcript.paint(canvas, dialogue.turns(), "", "", false, "");
            };
            transcript.restore(0);
            paint.run();
            int spacing = canvas.find("chat_copy_1").y() - canvas.find("chat_copy_0").y();
            transcript.restore(40L * spacing);
            paint.run();
            var middle = canvas.find("chat_copy_40");
            assertNotNull(middle);
            assertTrue(transcript.beginSelection(112, 275));
            transcript.drag(772, 275);
            assertEquals("答复 40", transcript.selectedText());
            turn("问题 80", "答复 80");
            paint.run();
            assertEquals(middle, canvas.find("chat_copy_40"));
            assertEquals("答复 40", transcript.selectedText());
            transcript.bottom();
            paint.run();
            assertNotNull(canvas.find("chat_copy_80"));
            assertNull(canvas.find("chat_copy_40"));
            transcript.scroll(10_000);
            paint.run();
            assertNotNull(canvas.find("chat_copy_0"));
            assertNull(canvas.find("chat_copy_80"));
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void privateInputsAreRejectedAndPrivateRepliesCannotBeReplayed() {
        turn("before", "ordinary answer");
        for (var secret : List.of("Bearer synthetic-value", "access_token=sample", "ｔｏｋｅｎ＝example",
                "F:\\Private\\draft.tex", "same@example.test", "<<<DRAFT>>>\nProof\n<<<END_DRAFT>>>",
                "{\"论文编号\":\"another-paper\"}", "\\author{Private}", "client_secret=sample",
                "凭据：example", "https://name@local.test/", "-----BEGIN PRIVATE KEY-----",
                "### Abstract\n" + "𝑛".repeat(13_000) + "\napi_key=synthetic")) {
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
        assertTrue(StudioDialogue.safe("𝑛".repeat(4097)));
        assertTrue(StudioDialogue.safe("f:\\mathbb{R}\\to\\mathbb{R}"));
    }

    @Test void mathematicalNotationCannotHideCredentialsOrPrivatePaths() {
        String matrix = "\\begin{pmatrix}a&b\\\\c&d\\end{pmatrix}";
        String formula = "f:\\mathbb{R}^{n}\\to\\mathbb{R}^{n}, f\u2061(x) = A\u2062x";
        turn(matrix, formula);
        assertEquals(List.of(new Turn(matrix, formula)), dialogue.context());
        assertTrue(StudioDialogue.safe("\\begin{gathered}f(x)=x^2+1\\\\f'(x)=2x\\end{gathered}"));
        assertTrue(StudioDialogue.safe("\\begin{bmatrix}1/2\\\\-1/2\\end{bmatrix}"));
        assertTrue(StudioDialogue.safe("\\begin{bmatrix}1/2&4\\\\1/2&2\\end{bmatrix}"));
        for (String privateText : List.of("a\u2062pi_key=synthetic", "x\u2061sk-proj-synthetic",
                "client_se\u2063cret=synthetic", "Bearer\u2064synthetic", "D:\\Private\\draft.tex",
                "\\\\server\\share", "\\author{Private}", "\\begin{matrix}1&2\\\\server\\share&4\\end{matrix}",
                "\\begin{bmatrix}1\\\\server/share\\end{bmatrix}", "\\begin{pmatrix}a\\\\b\\end{matrix}",
                "\\begin{bmatrix}1\\\\server/share&2\\end{bmatrix}",
                "\\begin{bmatrix}1&2\\\\server/share & 3\\end{bmatrix}",
                "\\begin{bmatrix}1&2\\\\1/2/private&3\\end{bmatrix}",
                "\\begin{gathered}x\\\\server\\share\\draft.tex\\end{gathered}",
                "\\begin{pmatrix}1\\\\token=synthetic\\end{pmatrix}",
                "\\begin{matrix}1&2\\\\token=synthetic&4\\end{matrix}")) {
            assertFalse(StudioDialogue.safe(matrix + "\n" + formula + "\n" + privateText));
        }
    }

    @Test void ordinaryNumbersAndCompleteMappingsRemainVerbatimInChatOnly() {
        String digits = "1234567890123456";
        String decimal = "π ≈ 3.1415926535897932";
        String mapping = "f:\\mathbb{R}\\mapsto\\mathbb{R}";
        String product = "$g:\\mathbb{R}^{m+n}\\times\\mathcal{V}_n\\hookrightarrow\\mathbb{C}^{m\\times n}$";
        turn(digits, decimal);
        turn(mapping, product);
        assertEquals(List.of(new Turn(digits, decimal), new Turn(mapping, product)), dialogue.context());
        assertTrue(StudioDialogue.safe("h:\\mathbb R\\longmapsto\\mathbb C。"));
        assertTrue(StudioDialogue.safe("h:\\mathcal{F}\\twoheadrightarrow X."));
        assertTrue(StudioDialogue.safe("１２００００００００００００００"));
        for (var value : List.of(digits, decimal, mapping)) {
            assertThrows(IOException.class, () -> StudioAssistantActions.checkedExcerpt(value));
        }
    }

    @Test void idLabelsGroupedIdentifiersAndRealFilesAreStillPrivateInMathematicalMessages() {
        String mapping = "f:\\mathbb{R}\\mapsto\\mathbb{R}";
        for (String secret : List.of("ORCID iD 1234567890123456", "ORCID：１２３４５６７８９０１２３４５６",
                "https://orcid.org/1234567890123456", "0000-0000-0000-000X", "000000000000000X",
                "1234 5678 9012 3456", "card number: 1234567890123456", "银行卡号 1234567890123456",
                "D:\\mathbb{R}", "D:\\mathbb{R}\\mapsto", mapping + ".tex", mapping + "\\notes",
                "C:\\mathbb{R}\\mapsto\\mathbb{R}/notes.tex", "/work/private/file", "..\\notes",
                "sk-1234567890123456", "token=1234567890123456", "论文编号：1234567890123456",
                "access_token=private", "https://localhost:8443/private", "private@example.test")) {
            String mixed = "π ≈ 3.1415926535897932\n" + mapping + "\n" + secret;
            assertFalse(StudioDialogue.safe(mixed), secret);
            assertThrows(IllegalStateException.class, () -> dialogue.begin(room, mixed));
            turn("Local reply", mixed);
            assertTrue(dialogue.context().isEmpty());
        }
    }

    @Test void switchingKeepsTheRequestButCancellationDeletionAndDuplicateRepliesAreFinal() {
        var old = dialogue.begin(room, "repeat");
        assertEquals("repeat", dialogue.threads().getFirst().title());
        assertFalse(dialogue.threads().getFirst().draftOnly());
        assertTrue(dialogue.hasPrivateContent());
        assertThrows(IllegalStateException.class, () -> dialogue.begin(room, "overlap"));
        dialogue.cancel();
        assertTrue(dialogue.threads().isEmpty());
        var fresh = dialogue.begin(room, "repeat");
        dialogue.cancel(old);
        dialogue.restoreDraft(old, "cancelled");
        assertTrue(dialogue.draft().isEmpty());
        assertFalse(dialogue.completed(room, old, "late"));
        assertFalse(dialogue.completed(room, null, "none"));
        assertTrue(dialogue.pending(fresh));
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
        assertTrue(dialogue.completed(room, switching, "after switch"));
        assertEquals(List.of(new Turn("repeat", "correct"), new Turn("switch", "after switch")), dialogue.context());
        var deleting = dialogue.begin(room, "remove");
        dialogue.remove();
        assertEquals(first, dialogue.current());
        assertTrue(dialogue.pending(deleting));
        dialogue.cancel();
        dialogue.remove();
        assertFresh(next);
        assertTrue(dialogue.threads().isEmpty());
        assertFalse(dialogue.completed(room, deleting, "after delete"));
        assertTrue(dialogue.context().isEmpty());
    }

    @Test void twoFirstQuestionsCanFinishInReverseOrderWithoutMovingTheReader() {
        int first = dialogue.current();
        var a = dialogue.begin(room, "  第一问\n 怎么做  ");
        var sent = dialogue.times(0);
        assertEquals("第一问 怎么做", dialogue.threads().getFirst().title());
        int second = dialogue.create();
        var b = dialogue.begin(room, "第二问");
        assertEquals(2, dialogue.threadCount());
        assertTrue(dialogue.running(first));
        assertTrue(dialogue.running(second));
        dialogue.firstReply(a);
        dialogue.activity(a, "检索", "第一份");
        dialogue.activity(b, "整理", "第二份");
        dialogue.searchCompleted(a, true);
        String page = "https://example.test/a";
        dialogue.openedPages(a, List.of(page, "https://example.test/unused"));
        assertNull(dialogue.times(0).answeredAt());
        assertSame(dialogue.activityFor(b), dialogue.activity(0));
        assertEquals("整理 · 第二份", dialogue.activity(0).summary());
        assertEquals("检索 · 第一份", dialogue.activityFor(a).summary());
        assertTrue(dialogue.select(first));
        var started = dialogue.times(0);
        assertEquals(sent.askedAt(), started.askedAt());
        assertNotNull(started.answeredAt());
        assertTrue(dialogue.completed(room, b, "第二答"));
        assertEquals(first, dialogue.current());
        assertFalse(dialogue.running(second));
        assertTrue(dialogue.pending(a));
        assertTrue(dialogue.turns().isEmpty());
        assertTrue(dialogue.select(second));
        dialogue.draft("正在写的下一问");
        assertTrue(dialogue.completed(room, a, "第一答", List.of(page)));
        assertFalse(dialogue.anyRunning());
        assertEquals(second, dialogue.current());
        assertEquals("正在写的下一问", dialogue.draft());
        assertEquals(List.of(new Turn("第二问", "第二答")), dialogue.context());
        assertFalse(dialogue.searched(0));
        assertTrue(dialogue.openedPages(0).isEmpty());
        assertTrue(dialogue.select(first));
        assertEquals(List.of(new Turn("  第一问\n 怎么做  ", "第一答")), dialogue.context());
        assertEquals(started, dialogue.times(0));
        assertTrue(dialogue.searched(0));
        assertEquals(Set.of(page), dialogue.openedPages(0));
        assertEquals("检索 · 第一份", dialogue.activity(0).summary());
    }

    @Test void cancellationAndDraftRecoveryAreScopedToOneLiveTicket() {
        int first = dialogue.current();
        var a = dialogue.begin(room, "未完成");
        int second = dialogue.create();
        var b = dialogue.begin(room, "也未完成");
        dialogue.draft("新的输入");
        dialogue.restoreDraft(a, "未完成");
        dialogue.cancel(a);
        dialogue.restoreDraft(b, "也未完成");
        assertEquals(second, dialogue.current());
        assertEquals("新的输入", dialogue.draft());
        assertTrue(dialogue.pending(b));
        assertTrue(dialogue.select(first));
        assertEquals("未完成", dialogue.draft());
        var retry = dialogue.begin(room, "未完成");
        dialogue.draft("");
        dialogue.activity(a, "迟到", "不应显示");
        dialogue.restoreDraft(a, "迟到的错误");
        assertNull(dialogue.activityFor(retry));
        assertTrue(dialogue.draft().isEmpty());
        dialogue.cancel();
        assertFalse(dialogue.pending(retry));
        assertTrue(dialogue.pending(b));
        assertTrue(dialogue.completed(room, b, "成功"));
        assertEquals(first, dialogue.current());
        assertEquals(1, dialogue.threadCount());
        assertEquals(second, dialogue.threads().getFirst().id());
    }

    @Test void changingLoginRevokesAllTicketsAndRestoresOnlyEmptyInputs() throws Exception {
        int first = dialogue.current();
        var a = dialogue.begin(room, "第一问");
        int second = dialogue.create();
        var b = dialogue.begin(room, "第二问");
        dialogue.draft("第二份新草稿");
        switchLogin();
        assertEquals(second, dialogue.current());
        assertFalse(dialogue.anyRunning());
        assertFalse(dialogue.completed(room, a, "第一答"));
        assertFalse(dialogue.completed(room, b, "第二答"));
        assertEquals("第二份新草稿", dialogue.draft());
        assertTrue(dialogue.select(first));
        assertEquals("第一问", dialogue.draft());
        assertTrue(dialogue.turns().isEmpty());
        assertTrue(dialogue.threads().stream().allMatch(StudioDialogue.ThreadInfo::draftOnly));
    }

    @Test void onlyCompletePublicTurnsOfPersistentThreadsReopen() {
        var archive = home.resolve("chat-profile");
        dialogue.attach(archive);
        int first = dialogue.current();
        var saved = dialogue.begin(room, "保存的问题");
        dialogue.activity(saved, "本机", "仅这次");
        dialogue.create();
        dialogue.toggleTemporary();
        var temporary = dialogue.begin(room, "临时问题");
        dialogue.toggleTemporary();
        assertTrue(dialogue.temporary());
        assertTrue(dialogue.completed(room, saved, "保存的回答"));
        assertTrue(dialogue.select(first));
        var unfinished = dialogue.begin(room, "尚未答复");
        dialogue.create();
        var sensitive = dialogue.begin(room, "本地问题");
        assertTrue(dialogue.completed(room, temporary, "临时回答"));
        assertTrue(dialogue.completed(room, sensitive, "Bearer synthetic-value"));
        dialogue.create();
        turn("另一个问题", "另一个回答");
        dialogue.clear();
        dialogue.attach(archive);
        assertFalse(dialogue.pending(unfinished));
        assertEquals(List.of("另一个问题", "保存的问题"),
                dialogue.threads().stream().map(StudioDialogue.ThreadInfo::title).toList());
        assertTrue(dialogue.select(dialogue.threads().getLast().id()));
        assertEquals(List.of(new Turn("保存的问题", "保存的回答")), dialogue.turns());
        assertNull(dialogue.activity(0));
        assertTrue(dialogue.draft().isEmpty());
        assertFalse(dialogue.needsConsent(room));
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
        assertEquals(before.getLast(), dialogue.threads().getLast());
        assertEquals("queued", before.getFirst().title());
        assertTrue(dialogue.threads().getFirst().draftOnly());
        assertEquals("未发送的草稿", dialogue.threads().getFirst().title());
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

    @Test void standaloneTurnsNeverAgeOutConsentForOlderMessages() throws Exception {
        turn("original", "private to first");
        switchLogin();
        dialogue.toggleHistory();
        for (int i = 0; i < 40; i++) turn("standalone " + i, "answer");
        dialogue.toggleHistory();
        assertTrue(dialogue.needsConsent(room));
        assertEquals(41, dialogue.turns().size());
        assertEquals(41, dialogue.context().size());
        assertEquals("private to first", dialogue.context().getFirst().answer());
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
