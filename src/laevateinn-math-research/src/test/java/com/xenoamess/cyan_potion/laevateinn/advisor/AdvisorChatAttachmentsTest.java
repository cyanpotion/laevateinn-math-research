package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.MeteredRound;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AdvisorChatAttachmentsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ANSWER = """
            {"type":"message","status":"completed","role":"assistant","content":[{"type":"output_text",
             "text":"已核对第 1 页","annotations":[{"type":"url_citation","url":"https://example.test/cited"}]}]}""";
    private static final String OPEN = """
            {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://example.test/open"}}""";
    private static final String INTERRUPTED = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"草稿\"}\n\n";
    private final ConcurrentLinkedQueue<JsonNode> requests = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> replies = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private Advisor advisor;
    private UUID owner;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                String reply;
                if (exchange.getRequestURI().getPath().endsWith("/models")) {
                    reply = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Astra","visibility":"list",
                                "context_window":64000,"auto_compact_token_limit":1800}]}
                            """;
                } else {
                    requests.add(JSON.readTree(exchange.getRequestBody()));
                    reply = replies.poll();
                    if (reply == null) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                }
                byte[] body = reply.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        advisor.login();
        owner = advisor.selectedAccount().orElseThrow();
    }

    @AfterEach void close() {
        if (advisor != null) advisor.close();
        if (server != null) server.stop(0);
    }

    private static String completed(String... items) {
        return "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\","
                + "\"usage\":{\"input_tokens\":13,\"output_tokens\":5},\"output\":["
                + String.join(",", items).replace("\n", "") + "]}}\n\n";
    }

    private static String read(int document, String format) {
        return """
                {"type":"function_call","namespace":"research_tools","name":"read_attachment","status":"completed",
                "call_id":"read_%d","arguments":"{\\"document\\":%d,\\"pages\\":[1],\\"format\\":\\"%s\\"}"}"""
                .formatted(document, document, format);
    }

    private static void assertImage(JsonNode item, String url) {
        assertEquals("input_image", item.path("type").textValue());
        assertEquals("high", item.path("detail").textValue());
        assertEquals(url, item.path("image_url").textValue());
        assertTrue(url.startsWith("data:image/png;base64,"));
    }

    @Test void reusesCompletedReadsOnReconnectAndRetainsSearchEvidence(@TempDir Path dir) throws Exception {
        var file = Files.createDirectory(dir.resolve("private-directory")).resolve("图.png");
        ImageIO.write(new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB), "png", file.toFile());
        var picture = ChatDocument.file(file);
        Files.delete(file);
        var documents = List.of(picture, ChatDocument.text("notes.txt", "第一个定义"));
        var approvals = new AtomicInteger();
        var materials = new ChatMaterials(documents, () -> {});
        String question = materials.prompt("请核对");
        replies.add(completed(OPEN, read(1, "image")));
        replies.add(INTERRUPTED);
        replies.add(completed(read(2, "text")));
        replies.add(completed(ANSWER));
        var opened = new ArrayList<List<String>>();
        var listener = new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { }
            @Override public void chatOpenedPages(List<String> pages) { opened.add(pages); }
        };
        var answer = advisor.chat(owner, List.of(new Turn("旧问题", "旧回答")), question, null, true,
                listener, text -> true, approvals::incrementAndGet, materials);
        assertEquals(new MeteredRound("已核对第 1 页", 39, 15,
                List.of("https://example.test/open", "https://example.test/cited")), answer);
        assertEquals(List.of(List.of("https://example.test/open")), opened);
        assertEquals(4, requests.size());
        assertEquals(6, approvals.get(), "Four dispatches, two local reads");
        for (var body : requests) {
            assertFalse(body.toString().contains("private-directory"));
            assertEquals(Advisor.chatInstructions(true, true), body.path("instructions").textValue());
            assertEquals("web_search", body.at("/tools/0/type").textValue());
            assertEquals("research_tools", body.at("/tools/1/name").textValue());
            assertEquals(1, body.at("/tools/1/tools").size());
            assertEquals("read_attachment", body.at("/tools/1/tools/0/name").textValue());
            assertFalse(body.has("tool_choice"));
            assertEquals("旧问题", body.at("/input/0/content").textValue());
            assertEquals("旧回答", body.at("/input/1/content").textValue());
            assertEquals("user", body.at("/input/2/role").textValue());
            assertEquals("input_text", body.at("/input/2/content/0/type").textValue());
            assertEquals(question, body.at("/input/2/content/0/text").textValue());
            assertImage(body.at("/input/2/content/1"), picture.image(1));
        }
        assertEquals(3, requests.remove().path("input").size());
        var output = requests.remove().at("/input/5");
        assertEquals("function_call_output", output.path("type").textValue());
        assertEquals("read_1", output.path("call_id").textValue());
        assertEquals("input_text", output.at("/output/0/type").textValue());
        assertImage(output.at("/output/1"), picture.image(1));
        var retry = requests.remove().path("input");
        assertEquals(output, retry.get(5));
        assertEquals("草稿", retry.at("/6/content").textValue());
        var last = requests.remove().path("input");
        assertEquals(output, last.get(5));
        assertEquals("read_2", last.at("/7/call_id").textValue());
        assertEquals(1, last.at("/7/output").size());
        assertTrue(last.at("/7/output/0/text").textValue().contains("第一个定义"));
    }

    @Test void sendsTheSelectedPdfPageThenTheRequestedPageOnly() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var book = new PDDocument()) {
            book.addPage(new PDPage(new PDRectangle(60, 100)));
            book.addPage(new PDPage(new PDRectangle(100, 60)));
            book.save(bytes);
        }
        var pdf = ChatDocument.pdf("book.pdf", bytes.toByteArray(), 2);
        var materials = new ChatMaterials(List.of(pdf), () -> {});
        replies.add(completed(read(1, "auto")));
        replies.add(completed(ANSWER));
        advisor.chat(owner, List.of(), materials.prompt("请看第 1 页"), null, false,
                ignored -> {}, text -> true, () -> {}, materials);
        var initial = requests.remove().at("/input/0/content");
        assertEquals(2, initial.size());
        assertImage(initial.get(1), pdf.image(2));
        var read = requests.remove().at("/input/2/output");
        assertEquals(2, read.size());
        var expected = com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf.previewBook(
                bytes.toByteArray(), 0, 1024).image();
        var encoded = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(expected, "png", encoded);
        assertImage(read.get(1), "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(encoded.toByteArray()));
        assertNotEquals(initial.get(1), read.get(1));
    }

    @Test void summaryAndLaterPlainTurnNeverInheritTheAttachmentGrant() throws Exception {
        var materials = new ChatMaterials(List.of(ChatDocument.text("note.txt", "仅此轮可见")), () -> {});
        replies.add(completed(ANSWER.replace("已核对第 1 页", "历史摘要")));
        replies.add(completed(ANSWER));
        replies.add(completed(ANSWER));
        var result = advisor.chat(owner, List.of(new Turn("旧问题", "x".repeat(9000))), materials.prompt("请读"),
                null, false, ignored -> {}, "历史摘要"::equals, () -> {}, materials);
        assertTrue(result.searchSources().isEmpty());
        var summary = requests.remove();
        assertFalse(summary.has("tools"));
        assertFalse(summary.toString().contains("仅此轮可见"));
        var turn = requests.remove();
        assertEquals("历史摘要", turn.at("/input/1/content").textValue());
        assertEquals(1, turn.path("tools").size());
        assertEquals("research_tools", turn.at("/tools/0/name").textValue());
        assertTrue(turn.at("/input/2/content").textValue().contains("仅此轮可见"));
        String rules = turn.path("instructions").textValue();
        assertEquals(Advisor.chatInstructions(false, true), rules);
        assertTrue(rules.contains("不能联网"));
        assertTrue(rules.contains("research_tools.read_attachment"));
        advisor.chat(owner, List.of(), "再见", null, false, ignored -> {}, text -> true, () -> {});
        var plain = requests.remove();
        assertFalse(plain.has("tools"));
        assertFalse(plain.toString().contains("仅此轮可见"));
        assertEquals(Advisor.CHAT, plain.path("instructions").textValue());
        assertEquals(Advisor.CHAT_SEARCH, Advisor.chatInstructions(true, false));
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4})
    void withdrawalStopsBeforeReadFollowupOrReconnect(int withdraw) throws Exception {
        var checks = new AtomicInteger();
        var materials = new ChatMaterials(List.of(ChatDocument.text("note.txt", "本轮内容")), () -> {});
        replies.add(completed(read(1, "text")));
        replies.add(INTERRUPTED);
        replies.add(completed(ANSWER));
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, List.of(), materials.prompt("请读"),
                null, false, ignored -> {}, text -> true, () -> {
                    if (checks.incrementAndGet() == withdraw) throw new CancellationException();
                }, materials));
        assertEquals(withdraw, checks.get());
        assertEquals(withdraw == 4 ? 2 : 1, requests.size());
    }

    @Test void otherToolsCannotBeInvokedWithTheAttachmentGrant() throws Exception {
        var materials = new ChatMaterials(List.of(ChatDocument.text("note.txt", "本轮内容")), () -> {});
        replies.add(completed(read(1, "text").replace("read_attachment", "read_document")));
        replies.add(completed(ANSWER));
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, List.of(), materials.prompt("请读"),
                null, false, ignored -> {}, text -> true, () -> {}, materials));
        assertEquals(1, requests.size());
    }

    @Test void aContextRejectionAfterReadingCannotRestartTheQuestion() throws Exception {
        var materials = new ChatMaterials(List.of(ChatDocument.text("note.txt", "本轮内容")), () -> {});
        replies.add(completed(read(1, "text")));
        replies.add("data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"context_length_exceeded\"}}}\n\n");
        replies.add(completed(ANSWER));
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, List.of(new Turn("旧问题", "x".repeat(1000))),
                materials.prompt("请读"), null, false, ignored -> {}, text -> true, () -> {}, materials));
        assertEquals(2, requests.size());
        assertEquals(1, replies.size());
    }
}
