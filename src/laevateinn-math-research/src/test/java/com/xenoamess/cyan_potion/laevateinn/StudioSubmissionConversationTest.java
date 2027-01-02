package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.LoopbackPortal;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.Charset;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Two independent JVMs and native Codex processes. Both the model and journal endpoints are loopback only. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class StudioSubmissionConversationTest {
    private static final String TITLE = "Leaves of a star";
    private static final String NOTE = "已核对期刊只接收英文稿。";
    private static final String QUESTION = "请记住通讯作者是李明，邮箱 author@example.test。\n这次只讨论。";
    private static final String ANSWER = "{\"reply\":\"已记下。提交前还要核对英文附信。\"}";

    private static ResearchSession open(Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        var owner = advisor.profiles().isEmpty() ? advisor.addAccount("omitted-alias") : advisor.profiles().getFirst().id();
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-5.4", "Test", List.of("high"))));
        advisor.select("gpt-5.4", "high");
        return room;
    }

    private static JsonNode exchange(ResearchSession room, StudioSubmissionThread thread,
                                     StudioSubmissionThread.Prompt prompt, String reply) throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        var owner = room.advisor.selectedAccount().orElseThrow();
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        String token = accounts.accessToken(owner);
        Path root = Files.createTempDirectory(room.installation(), "codex-");
        var posts = new CopyOnWriteArrayList<JsonNode>();
        var preview = new StringBuilder();
        CodexRoundProbeTest.runLocal(root, token, exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse(reply, null, null));
            }
        }, server -> {
            StudioChatTransport.Codex launch = (id, state, request, choice, search) -> {
                assertEquals(owner, id);
                assertFalse(search);
                return SyntheticDiscussion.bind(accounts, id, state.resolve(id.toString()), request,
                        new RuleLoader(root.resolve("unused")), server);
            };
            thread.answer(prompt, prompt.body(), (rules, body, progress) ->
                    model.send(rules, body, progress, launch), preview::append);
            assertFalse(server.connected());
        });
        assertEquals(reply, preview.toString());
        assertEquals(1, posts.size());
        var request = posts.getFirst();
        CodexRoundProbeTest.checkRequest(root, request,
                room.language.researchInstructions(StudioSubmissionThread.INSTRUCTIONS), prompt.body());
        assertFalse(request.hasNonNull("previous_response_id") || request.hasNonNull("conversation"));
        String payload = request.toString();
        for (String local : List.of("omitted-", token, owner.toString(), thread.id, "same@example.test",
                room.installation().getFileName().toString())) assertFalse(payload.contains(local));
        if (prompt.page() != null) assertFalse(payload.contains(prompt.page().stamp()));
        return request;
    }

    public static class FirstTurn {
        public static void main(String[] args) throws Exception {
            Path home = Path.of(URI.create(args[0]));
            try (var room = open(home)) {
                var book = room.notebook;
                var other = book.start(book.topics().add("Other", "Another question?").id(), "stable").id();
                book.saveDraft(other, "Other", "An unrelated draft.");
                new StudioSubmissionThread(home, room.profile, book, other, 1).note("PLAYER", "omitted-other-paper");
                var id = book.start(book.topics().add(TITLE, "Which leaves share a neighbour?").id(), "stable").id();
                book.saveDraft(id, TITLE, "omitted-manuscript-one");
                var thread = new StudioSubmissionThread(home, room.profile, book, id, 1);
                thread.note("CHECKED", NOTE);
                exchange(room, thread, thread.preview(QUESTION, null), ANSWER);
                assertNull(thread.plan());
                assertEquals(List.of(NOTE, QUESTION, ANSWER), thread.history().entries().stream().map(Entry::text).toList());
            }
        }
    }

    private static void firstTurnAndExit(Path home) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        var output = home.resolve("first-turn.log");
        var builder = new ProcessBuilder(java.toString(), "--enable-native-access=ALL-UNNAMED",
                "-Djava.io.tmpdir=" + home, "-Duser.home=" + home, "-Djava.awt.headless=true",
                "-Dlaevateinn.codex.executable=" + System.getProperty("laevateinn.codex.executable"),
                FirstTurn.class.getName(), home.toUri().toASCIIString())
                .redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().put("CLASSPATH", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
        for (var key : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR"))
            builder.environment().put(key, home.toString());
        var child = builder.start();
        try {
            assertTrue(child.waitFor(60, TimeUnit.SECONDS));
            // On Windows the launcher may emit diagnostics in the system code page before Java starts.
            if (child.exitValue() != 0) {
                var charset = Charset.forName(System.getProperty("native.encoding", "UTF-8"));
                fail("First turn exited " + child.exitValue() + "\n" + new String(Files.readAllBytes(output), charset));
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
    }

    @Test void aNewEditionReplaysOnlyThisPapersHistoryAndNeverClicksOnAdvice(@TempDir Path home) throws Exception {
        firstTurnAndExit(home);
        var submissions = new AtomicInteger();
        var journal = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        journal.createContext("/", exchange -> {
            try (exchange) {
                if (exchange.getRequestMethod().equals("POST")) submissions.incrementAndGet();
                byte[] page = """
                        <!doctype html><title>Review submission</title>
                        <input type="password" value="omitted-password">
                        <form action="/omitted-target" method="post">
                          <input type="hidden" value="omitted-hidden">
                          <label>Title<input name="title" value="omitted-existing-value"></label>
                          <button onclick="document.body.dataset.clicked='yes'">Submit manuscript</button>
                        </form>
                        """.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, page.length);
                exchange.getResponseBody().write(page);
            }
        });
        journal.start();
        URI site = URI.create("http://127.0.0.1:" + journal.getAddress().getPort() + "/form?sid=omitted-query");
        try (var room = open(home); var browser = LoopbackPortal.open(home, site)) {
            var book = room.notebook;
            var id = book.store().list().stream().filter(p -> TITLE.equals(p.title())).findFirst().orElseThrow().id();
            book.saveDraft(id, TITLE, "omitted-manuscript-two");
            var thread = new StudioSubmissionThread(home, room.profile, book, id, 2);
            assertNull(thread.plan());
            var prior = thread.history().entries();
            assertEquals(List.of("CHECKED", "PLAYER", "CODEX"), prior.stream().map(Entry::kind).toList());
            assertEquals(List.of(NOTE, QUESTION, ANSWER), prior.stream().map(Entry::text).toList());
            browser.evaluate("document.readyState === 'complete' || new Promise(r => "
                    + "addEventListener('load', () => r(true), {once:true}))");
            var page = PortalForm.inspect(browser);
            assertEquals(List.of("text", "click"), page.fields().stream().map(PortalForm.Field::kind).toList());
            var click = page.fields().getLast();
            String question = "已换第二版，请接着上次讨论，告诉我下一步。";
            var prompt = thread.preview(question, page);
            String reply = JSON.writeValueAsString(Map.of("reply", "建议点击提交，请先核对。",
                    "action", Map.of("field", click.id(), "value", "")));
            var request = exchange(room, thread, prompt, reply);
            String input = request.at("/input/1/content/0/text").textValue();
            assertTrue(input.contains(TITLE) && input.contains("归档版次  2") && input.endsWith(question));
            String history = input.split("本篇投稿历史\n", 2)[1].split("\n当前网页  ", 2)[0];
            assertEquals(JSON.valueToTree(prior.stream().map(e -> Map.of("role", e.kind(), "text", e.text(),
                    "version", 1, "time", e.time().toString())).toList()), JSON.readTree(history));
            assertEquals(click, thread.plan().field());
            assertEquals(List.of("CHECKED", "PLAYER", "CODEX", "PLAYER", "PAGE", "CODEX", "PROPOSED"),
                    thread.history().entries().stream().map(Entry::kind).toList());
            assertEquals(page, PortalForm.inspect(browser));
            assertFalse(browser.evaluate("document.body.dataset.clicked === 'yes'").asBoolean(true));
            assertEquals(0, submissions.get());
            assertTrue(new SubmissionLedger(room.profile).timelines().isEmpty());
        } finally {
            journal.stop(0);
        }
    }
}
