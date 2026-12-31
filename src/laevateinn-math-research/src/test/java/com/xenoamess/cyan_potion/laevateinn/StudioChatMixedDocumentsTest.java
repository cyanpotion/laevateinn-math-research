package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Drive the desktop controls with a synthetic file picker, registration and loopback model. */
final class StudioChatMixedDocumentsTest {
    private static Path paper(Path file) throws IOException {
        try (var pdf = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String line : List.of("A path on n vertices.", "The path has n - 1 edges.")) {
                var page = new PDPage();
                pdf.addPage(page);
                try (var stream = new PDPageContentStream(pdf, page)) {
                    stream.beginText();
                    stream.setFont(font, 12);
                    stream.newLineAtOffset(40, 700);
                    stream.showText(line);
                    stream.endText();
                }
            }
            pdf.save(file.toFile());
        }
        return file;
    }

    private static void click(ResearchSession room, String... ids) throws InterruptedException {
        for (String id : ids) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.chat.hint));
            var point = JSON.createObjectNode().put("x", button.required("x").asInt()).put("y", button.required("y").asInt());
            assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
            while (room.chat.attachments().busy() || room.chat.busy()) {
                room.tick();
                Thread.sleep(5);
            }
        }
    }

    @Test @Timeout(60)
    void reopenedChatSendsOnlyTheRemainingNoteAndRenumberedShelfPaper(@TempDir Path home) throws Exception {
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                String output = requests.size() == 1 ? """
                        {"type":"function_call","namespace":"research_tools","name":"read_attachment","status":"completed",\
                        "call_id":"read_pdf","arguments":"{\\"document\\":2,\\"pages\\":[2],\\"format\\":\\"text\\"}"}"""
                        : """
                        {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"第 2 页与笔记一致。"}]}""";
                byte[] reply = """
                        data: {"type":"response.completed","response":{"status":"completed","output":[%s]}}

                        """.formatted(output).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.accounts.refresh.close();
            room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            var advisor = room.advisor;
            advisor.login(advisor.addAccount("合成账号"));
            advisor.followPriority();
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            var folder = Files.createDirectory(home.resolve("local-only"));
            var note = Files.writeString(folder.resolve("路径.md"), "路径的边数比顶点数少一。");
            var removed = Files.writeString(folder.resolve("撤下.txt"), "此行不能交给模型");
            room.notebook.importPdf(paper(folder.resolve("图论.pdf")));
            click(room, "chat");
            var files = room.chat.attachments();
            files.chooser = reply -> reply.complete(List.of(note, removed), "");
            click(room, "chat_attachments", "chat_files", "chat_shelf", "chat_attach_0", "chat_selected");
            assertEquals(3, files.count(), files.notice());
            var pdf = files.documents().get(2);
            assertEquals(2, pdf.pages());
            assertEquals("撤下.txt", files.rows().get(1));
            click(room, "chat_attach_1", "chat_attach_done", "chat_close", "chat", "chat_attachments");
            assertEquals(List.of("路径.md", StudioChatAttachments.label(pdf)), room.chat.attachments().rows());
            click(room, "chat_shelf");
            assertTrue(room.chat.attachments().checked(0));
            click(room, "chat_attach_done", "chat_search");
            assertFalse(room.chat.dialogue.autoSearch());

            String question = "请用论文第 2 页核对笔记。";
            room.chatText(question);
            click(room, "chat_send");
            assertTrue(room.approval.showing(), room.chat.hint);
            assertFalse(StudioUsageNotice.known(profile));
            assertTrue(requests.isEmpty());
            click(room, "approval_confirm");
            assertTrue(StudioUsageNotice.known(profile));
            assertFalse(room.approval.showing());
            assertEquals(2, requests.size(), room.chat.hint);
            for (var request : requests) {
                assertEquals(1, request.path("tools").size());
                assertEquals("read_attachment", request.at("/tools/0/tools/0/name").asText());
                String body = request.toString();
                for (String omitted : List.of("local-only", "撤下.txt", "此行不能交给模型"))
                    assertFalse(body.contains(omitted), omitted);
            }
            var input = requests.getFirst().at("/input/0/content");
            assertEquals(2, input.size());
            String prompt = input.at("/0/text").asText();
            var manifest = JSON.readTree(prompt.lines().filter(line -> line.startsWith("[{")).findFirst().orElseThrow());
            assertEquals(2, manifest.size());
            assertEquals("路径的边数比顶点数少一。", manifest.at("/0/text").asText());
            assertEquals(2, manifest.at("/1/document").asInt());
            assertEquals(pdf.title(), manifest.at("/1/title").asText());
            assertEquals(2, manifest.at("/1/pages").asInt());
            assertFalse(prompt.contains("The path has n - 1 edges."));
            assertEquals(pdf.image(1), input.at("/1/image_url").asText());
            var read = requests.getLast().at("/input/2");
            assertEquals("read_pdf", read.path("call_id").asText());
            var pages = JSON.readTree(read.at("/output/0/text").asText());
            assertEquals(1, pages.size());
            assertEquals(2, pages.at("/0/document").asInt());
            assertEquals(2, pages.at("/0/page").asInt());
            assertEquals("The path has n - 1 edges.", pages.at("/0/text").asText().strip());
            assertEquals(List.of(new Turn(question, "第 2 页与笔记一致。")), room.chat.dialogue.context());
        } finally {
            server.stop(0);
        }
    }
}
