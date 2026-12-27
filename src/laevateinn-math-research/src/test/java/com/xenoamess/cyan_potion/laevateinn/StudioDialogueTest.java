package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class StudioDialogueTest {
    private static final String MODELS = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Default","visibility":"list",
                        "supported_reasoning_levels":["xhigh","high"]},
                       {"slug":"other","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
            """;
    private static final String RESPONSE = """
            data: {"type":"response.output_text.delta","delta":"UNFINISHED"}

            data: {"type":"response.completed","response":{"status":"completed","output":[
            data: {"type":"message","role":"assistant","status":"completed","content":[
            data: {"type":"output_text","text":"A singleton has no edges."}]}]}}

            """;

    private record Prompt(String title, String text, Consumer<String> accept) {
        void confirm() { accept.accept(text); }
    }

    @TempDir Path home;
    private final StudioDialogue dialogue = new StudioDialogue();
    private final ArrayDeque<Prompt> dialogs = new ArrayDeque<>();
    private final List<String> sent = new ArrayList<>();
    private final ConcurrentLinkedQueue<JsonNode> calls = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                boolean catalog = "/v1/models".equals(exchange.getRequestURI().getPath());
                if (!catalog) calls.add(JSON.readTree(exchange.getRequestBody()));
                byte[] bytes = (catalog ? MODELS : RESPONSE).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, true, advisor);
        room.editor = (title, initial, accept) -> dialogs.add(new Prompt(title, initial, accept));
        owner = advisor.addAccount("local alias");
        advisor.login(owner);
        advisor.selectAccount(owner);
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private Prompt compose() {
        assertTrue(dialogs.isEmpty());
        dialogue.request(room, sent::add);
        assertEquals(1, dialogs.size());
        return dialogs.remove();
    }

    private Prompt preview(int count, String question) {
        int before = sent.size();
        compose().accept.accept("带上=" + count + "\n" + question);
        assertEquals(before, sent.size());
        assertEquals(1, dialogs.size(), () -> room.message);
        return dialogs.remove();
    }

    private void turn(String question, String answer) {
        int before = sent.size();
        compose().accept.accept(question);
        assertEquals(before + 1, sent.size());
        assertEquals(question, sent.getLast());
        dialogue.completed(room, sent.getLast(), answer);
    }

    private void assertEmpty() {
        int before = sent.size();
        compose().accept.accept("带上=1\n不能默认发送");
        assertTrue(dialogs.isEmpty());
        assertEquals(before, sent.size());
    }

    private Prompt openDesktopChat() {
        var button = room.state().path("controls").valueStream()
                .filter(c -> "chat".equals(c.path("id").textValue())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(dialogs.isEmpty());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        return dialogs.remove();
    }

    private void awaitReply() throws InterruptedException {
        long until = System.nanoTime() + 10_000_000_000L;
        while (!room.progress.isEmpty() && System.nanoTime() < until) {
            room.tick();
            Thread.sleep(10);
        }
        assertTrue(room.progress.isEmpty());
        assertEquals("A singleton has no edges.", room.reply);
    }

    @Test void desktopChatNeedsExplicitPreviewAndClearIsLocalOnly() throws Exception {
        openDesktopChat().accept.accept("one vertex");
        awaitReply();
        assertEquals("one vertex", calls.remove().at("/input/0/content").textValue());
        openDesktopChat().accept.accept("带上=1\nand two?");
        assertTrue(calls.isEmpty());
        var view = dialogs.remove();
        assertTrue(view.text.contains("one vertex"));
        assertTrue(view.text.contains(room.reply));
        assertFalse(view.text.contains("UNFINISHED"));
        view.confirm();
        awaitReply();
        assertEquals(view.text, calls.remove().at("/input/0/content").textValue());
        assertFalse(room.state().toString().contains("one vertex"));
        openDesktopChat().accept.accept("清空对话");
        assertTrue(room.reply.isEmpty());
        openDesktopChat().accept.accept("带上=1\nnext");
        assertTrue(room.progress.isEmpty());
        assertTrue(calls.isEmpty());
        assertTrue(dialogs.isEmpty());
    }

    @Test void defaultInputStaysUnchangedAndOnlyTheExactPreviewIsSentOnce() throws Exception {
        String question = "  How many edges?\nPlease give an example.  ";
        compose().accept.accept(question);
        String first = sent.getFirst();
        assertEquals(question, first);
        String answer = room.advisor.chat(owner, first, ignored -> { });
        dialogue.completed(room, first, answer);
        turn("第二问", "第二答");
        var cancelled = preview(2, "取消");
        var changed = preview(1, "改动");
        assertFalse(changed.text.contains("How many edges?"));
        changed.accept.accept(changed.text + "\n额外内容");
        cancelled.confirm();
        assertEquals(2, sent.size());

        var next = preview(2, "第三问");
        assertTrue(next.text.indexOf("How many edges?") < next.text.indexOf("第二问"));
        assertTrue(next.text.contains(answer));
        assertTrue(next.text.endsWith("第三问"));
        for (String hidden : List.of("UNFINISHED", "local alias", "example.test", owner.toString(), "额外内容")) {
            assertFalse(next.text.contains(hidden));
        }
        next.confirm();
        next.confirm();
        assertEquals(3, sent.size());
        assertEquals(next.text, sent.getLast());
        String reply = room.advisor.chat(owner, sent.getLast(), ignored -> { });
        dialogue.completed(room, sent.getLast(), reply);
        assertEquals(2, calls.size());
        assertEquals(first, calls.remove().at("/input/0/content").textValue());
        var followUp = calls.remove();
        assertEquals(next.text, followUp.at("/input/0/content").textValue());
        assertFalse(followUp.has("previous_response_id") || followUp.has("tools"));
        assertEquals(1, followUp.path("input").size());
        var latest = preview(1, "第四问");
        assertTrue(latest.text.contains("第三问"));
        assertFalse(latest.text.contains("第二问") || latest.text.contains("How many edges?"));
    }

    @Test void theBoundedHistoryNeverSendsItsOwnCommandsOrRemembersSensitiveMaterial() {
        for (String secret : List.of("Bearer synthetic-value", "access_token=sample", "ｔｏｋｅｎ＝example",
                "F:\\Private\\draft.tex", "same@example.test", "<<<DRAFT>>>\nTree\nProof\n<<<END_DRAFT>>>",
                "{\"论文编号\":\"another-paper\"}", "\\author{Private}")) {
            compose().accept.accept(secret);
            assertTrue(sent.isEmpty());
            assertFalse(room.message.contains(secret));
        }
        turn("first", "令牌=example");
        turn("second", "x".repeat(4097));
        turn("third", "<<<DRAFT>>>\nOther draft\n<<<END_DRAFT>>>");
        assertEmpty();
        for (int n = 1; n <= 4; n++) turn("q" + n, "a" + n);
        var recent = preview(3, "最新");
        assertFalse(recent.text.contains("q1") || recent.text.contains("a1"));
        for (int n = 2; n <= 4; n++) {
            assertTrue(recent.text.contains("q" + n));
            assertTrue(recent.text.contains("a" + n));
        }
        for (String invalid : List.of("带上=4\n多了", "带上=-1\n错误", "带上=1\n", "带上=2\npassword=synthetic")) {
            compose().accept.accept(invalid);
            assertTrue(dialogs.isEmpty());
        }
        room.reply = "unrelated paper advice";
        compose().accept.accept("清空对话");
        recent.confirm();
        assertEquals("unrelated paper advice", room.reply);
        assertEquals(7, sent.size());
        assertEmpty();
        assertTrue(calls.isEmpty());
    }

    @Test void changingTheAccountGrantModelOrEffortInvalidatesPendingAndOldConversations() throws Exception {
        turn("a", "private-a");
        var pending = preview(1, "later");
        room.advisor.select("other", "high");
        pending.confirm();
        assertEquals(1, sent.size());
        assertEmpty();
        room.advisor.select("gpt-6-astra", "xhigh");
        turn("b", "private-b");
        room.advisor.select("gpt-6-astra", "high");
        dialogue.sync(room);
        room.advisor.select("gpt-6-astra", "xhigh");
        assertEmpty();

        turn("c", "private-c");
        UUID other = room.advisor.addAccount("other");
        room.advisor.login(other);
        room.advisor.selectAccount(other);
        dialogue.sync(room);
        room.advisor.selectAccount(owner);
        assertEmpty();
        turn("d", "private-d");
        var beforeLogin = preview(1, "same display name");
        room.advisor.logout(owner);
        room.advisor.login(owner);
        room.advisor.selectAccount(owner);
        beforeLogin.confirm();
        assertEquals(4, sent.size());
        assertEmpty();
        room.advisor.logout(owner);
        dialogue.request(room, sent::add);
        assertTrue(dialogs.isEmpty());
    }

    @Test void paperChangesAndLateOrDuplicateCompletionsCannotRestoreForgottenMaterial() {
        room.paper = new Paper("a", "Hidden title", home, List.of());
        room.question = "Hidden question";
        room.reply = "PRIVATE PAPER REPLY";
        turn("chat only", "short reply");
        var preview = preview(1, "continue");
        assertFalse(preview.text.contains("Hidden") || preview.text.contains("PRIVATE PAPER REPLY"));
        var first = room.paper;
        room.paper = new Paper("b", "Other", home, List.of());
        dialogue.sync(room);
        room.paper = first;
        preview.confirm();
        assertEquals(1, sent.size());
        assertEmpty();
        turn("old edition", "old answer");
        room.edition++;
        assertEmpty();

        compose().accept.accept("same question");
        String old = sent.getLast();
        compose().accept.accept("same question");
        String current = sent.getLast();
        dialogue.completed(room, old, "late");
        dialogue.completed(room, current, "current");
        dialogue.completed(room, current, "duplicate");
        var view = preview(1, "continue");
        assertTrue(view.text.contains("current"));
        assertFalse(view.text.contains("late") || view.text.contains("duplicate"));
        dialogue.clear();
        view.confirm();
        dialogue.completed(room, current, "forgotten");
        assertEmpty();
    }
}
