package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class CodexChatMaterialsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final String PAGE = "https://example.org/article";
    private static final String CITATION = "https://example.org/reference";
    private static final String ANSWER = "See the second page.";
    private static final String READ = """
            data: {"type":"response.created","response":{"id":"resp_read","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"function_call",
            data: "namespace":"research_tools","id":"fc_1","call_id":"call_1","name":"read_attachment",
            data: "arguments":"","status":"in_progress"}}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call",
            data: "namespace":"research_tools","id":"fc_1","call_id":"call_1","name":"read_attachment",
            data: "arguments":"{\\"document\\":2,\\"pages\\":[2],\\"format\\":\\"image\\"}","status":"completed"}}

            data: {"type":"response.completed","response":{"id":"resp_read","status":"completed","output":[]}}

            """;

    @TempDir Path root;

    @Test void aNameAloneCannotGrantChatAccessAndAttachmentsCannotBecomeResearchTools() throws Exception {
        var materials = new ChatMaterials(List.of(ChatDocument.text("note", "Approved text")), () -> {});
        var impostor = new ResearchTools(materials.tools().definitions(), (_, _) -> fail());
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, "", true)) {
            server.enableResearchTools(impostor);
            assertThrows(IllegalStateException.class, server::enableChatCitations);
            assertThrows(IllegalStateException.class, () -> server.startChatThread("chosen", "rules", 0, 0));
        }
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, "", true)) {
            server.enableResearchTools(materials.tools());
            server.enableChatCitations();
            assertThrows(IllegalStateException.class, () -> server.startRoundThread("chosen", "rules"));
            assertThrows(IllegalStateException.class, () -> server.startCoordinatorThread("chosen", 0, 0));
            server.startChatThread("chosen", "rules", 0, 0);
            var other = new ChatMaterials(List.of(ChatDocument.text("note", "Other snapshot")), () -> {});
            assertThrows(IllegalStateException.class, () -> server.startChatTurn("question", "high", other));
            assertThrows(IOException.class, () -> CodexResearchTools.inlineImage(PAGE));
            assertThrows(IllegalStateException.class, () -> server.startTurn("unbound", "high"));
            String prompt = materials.prompt("question");
            server.startChatTurn(prompt, "high", materials);
            var input = wire.sent(1).at("/params/input");
            assertEquals(1, input.size());
            assertEquals("text", input.at("/0/type").textValue());
            assertEquals(prompt, input.at("/0/text").textValue());
        }
    }

    private static ChatDocument book() throws IOException {
        try (var pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            var first = new PDPage(new PDRectangle(160, 200));
            pdf.addPage(first);
            try (var drawing = new PDPageContentStream(pdf, first)) {
                drawing.addRect(40, 50, 80, 100);
                drawing.fill();
            }
            pdf.addPage(new PDPage(new PDRectangle(200, 160)));
            pdf.save(bytes);
            return ChatDocument.pdf("paper.pdf", bytes.toByteArray(), 1);
        }
    }

    // Native high detail may resample a large page. Check its aspect ratio and actual marks.
    private static void assertFirstPage(String url) throws IOException {
        String prefix = "data:image/png;base64,";
        assertTrue(url.startsWith(prefix));
        var pixels = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(url.substring(prefix.length()))));
        assertNotNull(pixels);
        assertEquals(0.8, (double) pixels.getWidth() / pixels.getHeight(), 0.001);
        assertEquals(Color.WHITE.getRGB(), pixels.getRGB(0, 0));
        assertEquals(Color.BLACK.getRGB(), pixels.getRGB(pixels.getWidth() / 2, pixels.getHeight() / 2));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void revokedAttachmentApprovalStopsTheNativeToolLoopBeforeAnotherRequest() throws Exception {
        var requests = new AtomicInteger();
        var materials = new ChatMaterials(List.of(ChatDocument.text("note", "Text"), book()), () -> {
            if (requests.get() > 0) throw new CancellationException("private diagnostic");
        });
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                CodexRoundProbeTest.stream(exchange, requests.incrementAndGet() == 1 ? READ
                        : CodexWebSearchProbeTest.chatResponse(ANSWER, null, null));
            }
        }, server -> {
            server.enableResearchTools(materials.tools());
            server.startChatThread("gpt-5.4", "Check the figure.", 0, 0);
            server.startChatTurn(materials.prompt("Read page two."), "high", materials);
            var failure = assertThrows(IOException.class, () -> server.awaitCompletion(WAIT, _ -> {}));
            assertFalse(failure.getMessage().contains("private diagnostic"));
            assertFalse(server.connected());
        });
        assertEquals(1, requests.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeChatSendsPixelsAndReturnsTheRequestedPageOnlyOnce(boolean search) throws Exception {
        Path path = Files.createDirectory(root.resolve("private-folder")).resolve("diagram.png");
        assertTrue(ImageIO.write(new BufferedImage(30, 20, BufferedImage.TYPE_INT_RGB), "png", path.toFile()));
        var book = book();
        var materials = new ChatMaterials(List.of(ChatDocument.file(path), book), () -> {});
        Files.delete(path); // The approved snapshot is the only source for this turn.
        var message = new Message("Check the figure.", materials.prompt("What is on page two?"));
        var accounts = SyntheticAccounts.open(root.resolve("profile"));
        var owner = accounts.add("合成聊天");
        accounts.login(owner);
        accounts.select(owner);
        var requests = new CopyOnWriteArrayList<JsonNode>();
        CodexRoundProbeTest.runLocal(root.resolve("server"), accounts.accessToken(owner), search, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, requests.size() == 1 ? READ
                        : CodexWebSearchProbeTest.chatResponse(ANSWER, search ? PAGE : null, search ? CITATION : null));
            }
        }, server -> {
            try (var agent = SyntheticDiscussion.bind(accounts, owner, root.resolve("chat"), UUID.randomUUID(),
                    new RuleLoader(root.resolve("unused")), server, search)) {
                if (search) agent.enableChatCitations();
                var reply = agent.executeChatTurn(message, WAIT, _ -> {}, () -> {},
                        List.of(new Turn("earlier question", "earlier answer")), materials);
                assertEquals(ANSWER, reply.text());
                assertEquals(search ? List.of(PAGE, CITATION) : List.of(), reply.searchSources());
                assertFalse(agent.canContinueChat());
                assertThrows(ResearchAgent.RoundFailure.class, () ->
                        agent.executeChatTurn(message, WAIT, _ -> {}, () -> fail()));
            }
        });
        assertEquals(2, requests.size());
        for (var request : requests) {
            assertFalse(request.toString().contains("private-folder"));
            assertFalse(request.toString().contains(root.getFileName().toString()));
            assertFalse(request.toString().contains("application/pdf"));
            assertEquals(search, request.path("tools").valueStream()
                    .anyMatch(t -> "web_search".equals(t.path("type").asText())));
            var tools = request.path("tools").valueStream()
                    .filter(t -> "research_tools".equals(t.path("name").asText())).findFirst().orElseThrow();
            assertEquals(1, tools.path("tools").size());
            assertEquals("read_attachment", tools.at("/tools/0/name").textValue());
            var messages = request.path("input").valueStream()
                    .filter(i -> "user".equals(i.path("role").asText())).toList();
            assertEquals(2, messages.size());
            assertEquals("earlier question", messages.getFirst().at("/content/0/text").textValue());
            var parts = messages.getLast().path("content");
            assertEquals(3, parts.size());
            assertEquals(message.input(), parts.at("/0/text").textValue());
            for (var part : List.of(parts.get(1), parts.get(2))) {
                assertEquals("input_image", part.path("type").textValue());
                assertEquals("high", part.path("detail").textValue());
            }
            assertTrue(materials.images().getFirst().equals(parts.at("/1/image_url").textValue()));
            assertFirstPage(parts.at("/2/image_url").textValue());
        }
        var returned = requests.getLast().path("input").valueStream()
                .filter(i -> "function_call_output".equals(i.path("type").asText())).toList();
        assertEquals(1, returned.size());
        assertEquals("call_1", returned.getFirst().path("call_id").textValue());
        var output = returned.getFirst().path("output");
        assertEquals(2, output.size());
        assertEquals("input_text", output.at("/0/type").textValue());
        assertEquals(2, JSON.readTree(output.at("/0/text").textValue()).at("/0/page").intValue());
        assertEquals("input_image", output.at("/1/type").textValue());
        assertTrue(book.image(2).equals(output.at("/1/image_url").textValue()));
    }
}
