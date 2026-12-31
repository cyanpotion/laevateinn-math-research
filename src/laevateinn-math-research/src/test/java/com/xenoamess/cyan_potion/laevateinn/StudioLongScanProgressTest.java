package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.LoopbackAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.runLocal;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.stream;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Keep an approved image-only PDF attached to one native turn across a gateway timeout and a tab switch. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(180)
final class StudioLongScanProgressTest {
    private static final int PAGES = 187;
    private static final String QUESTION = "先按页索引这份扫描件，再看末页。";
    private final ConcurrentLinkedQueue<HttpExchange> incoming = new ConcurrentLinkedQueue<>();
    private ResearchSession room;

    @Test void aBackgroundScanSurvivesGatewayTimeoutAndStopsWithoutAnAnswer(@TempDir Path home) throws Exception {
        var file = scan(home.resolve("notes.pdf"));
        var installed = SinglePaperSteeringJourneyTest.install(home);
        var profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var accounts = SyntheticAccounts.open(profile);
        var owner = accounts.add("合成账号");
        accounts.login(owner);
        accounts.select(owner);
        runLocal(home.resolve("app"), accounts.accessToken(owner), incoming::add, server -> {
            var route = new LoopbackAdvisor();
            var advisor = route.open(accounts, owner, installed, new RuleLoader(home.resolve("math_research_public")), server);
            try (var session = new ResearchSession(home, profile, false, advisor)) {
                room = session;
                room.accounts.refresh.close();
                exercise(server, file);
            }
        });
        assertTrue(incoming.isEmpty());
    }

    private void exercise(CodexAppServer server, Path file) throws Exception {
        click("chat");
        var chat = room.chat;
        int reader = chat.dialogue.current();
        if (chat.dialogue.autoSearch()) click("chat_search");
        var files = chat.attachments();
        files.chooser = reply -> reply.complete(List.of(file), "");
        click("chat_attachments", "chat_files");
        await(() -> !files.busy());
        click("chat_attach_done");
        assertEquals(1, files.count(), files.notice());
        var pdf = files.documents().getFirst();
        assertEquals(PAGES, pdf.pages());
        assertTrue(pdf.text(PAGES).isBlank());
        room.chatText(QUESTION);
        click("chat_send");
        assertFalse(room.approval.showing());
        try (var first = post(reader)) {
            var body = JSON.readTree(first.getRequestBody());
            assertTrue(body.path("tools").toString().contains("read_attachment"));
            assertTrue(body.path("input").toString().contains("input_image"));
            click("chat_new");
            assertNotEquals(reader, chat.dialogue.current());
            stream(first, tool("index", "overview", IntStream.rangeClosed(1, PAGES).boxed().toList()));
        }

        JsonNode index;
        var turn = server.pendingTurn().orElseThrow();
        try (var follow = post(reader)) {
            var input = JSON.readTree(follow.getRequestBody()).path("input");
            assertTrue(chat.dialogue.running(reader));
            assertNull(chat.readingProgress());
            assertNull(chat.dialogue.activity(0));
            click("chat_history", "chat_pick_" + reader);
            room.tick();
            assertNotNull(chat.readingProgress(), chat.hint);
            assertTrue(chat.readingProgress().page().contains("第 187 页 / 共 187 页"));
            assertTrue(chat.readingProgress().detail().contains("累计按需提供 187 页"));
            index = output(input, "index");
            checkSheets(index);
            follow.sendResponseHeaders(504, -1);
        }

        // Codex resends the settled tool result, using the existing turn and the same page images.
        try (var retry = post(reader)) {
            var replay = JSON.readTree(retry.getRequestBody()).path("input");
            assertEquals(turn.turnId(), server.pendingTurn().orElseThrow().turnId());
            assertTrue(index.equals(output(replay, "index")), "Retry must preserve the original page index");
            stream(retry, tool("last", "auto", List.of(PAGES)));
        }

        // Never return a terminal message. Stopping must release the chat even without another chunk.
        try (var waiting = post(reader)) {
            var body = JSON.readTree(waiting.getRequestBody()).path("input");
            var images = output(body, "last");
            assertEquals(PAGES, JSON.readTree(images.at("/0/text").asText()).at("/0/page").asInt());
            assertEquals("input_image", images.at("/1/type").asText());
            click("chat_stop");
            await(() -> !chat.anyBusy());
            assertTrue(chat.hint.contains("已停止"), chat.hint);
            assertFalse(server.connected());
            assertNull(chat.readingProgress());
            assertTrue(chat.dialogue.turns().isEmpty() && chat.dialogue.context().isEmpty());
            assertEquals(QUESTION, chat.input.text());
        }
    }

    private static void checkSheets(JsonNode returned) throws IOException {
        var sheets = JSON.readTree(returned.at("/0/text").asText());
        assertEquals(Math.ceilDiv(PAGES, 9), sheets.size());
        assertEquals(sheets.size() + 1, returned.size());
        int page = 0;
        for (int i = 0; i < sheets.size(); i++) {
            assertEquals(i + 1, sheets.get(i).path("overview").asInt());
            assertEquals("input_image", returned.get(i + 1).path("type").asText());
            for (var number : sheets.get(i).path("pages")) assertEquals(++page, number.asInt());
        }
        assertEquals(PAGES, page);
    }

    private static JsonNode output(JsonNode input, String id) {
        var results = input.valueStream().filter(i -> "function_call_output".equals(i.path("type").asText())
                && id.equals(i.path("call_id").asText())).toList();
        assertEquals(1, results.size());
        return results.getFirst().path("output");
    }

    private static String tool(String id, String format, List<Integer> pages) throws IOException {
        var args = JSON.createObjectNode().put("document", 1).put("format", format);
        pages.forEach(args.putArray("pages")::add);
        return """
                data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"function_call",
                data: "namespace":"research_tools","name":"read_attachment","id":"fc_%1$s","call_id":"%1$s",
                data: "arguments":"","status":"in_progress"}}

                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call",
                data: "namespace":"research_tools","name":"read_attachment","id":"fc_%1$s","call_id":"%1$s",
                data: "arguments":%2$s,"status":"completed"}}

                data: {"type":"response.completed","response":{"id":"resp_%1$s","status":"completed","output":[]}}

                """.formatted(id, JSON.writeValueAsString(args.toString()));
    }

    private HttpExchange post(int thread) throws InterruptedException {
        await(() -> !incoming.isEmpty() || !room.chat.dialogue.running(thread));
        if (incoming.isEmpty() && room.chat.dialogue.current() != thread) click("chat_history", "chat_pick_" + thread);
        assertFalse(incoming.isEmpty(), room.chat.hint);
        return incoming.remove();
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        while (!ready.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void click(String... buttons) {
        for (String id : buttons) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.chat.hint));
            int x = button.required("x").asInt(), y = button.required("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
            room.nativeRelease(x, y);
        }
    }

    private static Path scan(Path file) throws IOException {
        try (var pdf = new PDDocument()) {
            var image = new BufferedImage(450, 630, BufferedImage.TYPE_BYTE_GRAY);
            for (int number = 1; number <= PAGES; number++) {
                var g = image.createGraphics();
                try {
                    g.setColor(Color.WHITE);
                    g.fillRect(0, 0, 450, 630);
                    g.setColor(Color.DARK_GRAY);
                    g.setFont(new Font(Font.SERIF, Font.PLAIN, 15));
                    g.drawString("Elementary geometry     " + number, 70, 65);
                    g.drawPolygon(new int[]{80, 300, 150}, new int[]{400, 400, 130 + number}, 3);
                } finally {
                    g.dispose();
                }
                var page = new PDPage(new PDRectangle(450, 630));
                pdf.addPage(page);
                try (var content = new PDPageContentStream(pdf, page)) {
                    content.drawImage(JPEGFactory.createFromImage(pdf, image, 0.65f), 0, 0, 450, 630);
                }
            }
            pdf.save(file.toFile());
        }
        return file;
    }
}
