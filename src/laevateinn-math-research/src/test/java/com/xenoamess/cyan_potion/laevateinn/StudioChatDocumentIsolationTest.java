package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Native input and an in-memory Codex process. No installed executable, login service or HTTP server. */
final class StudioChatDocumentIsolationTest {
    private static final String NOTE = "只给第一段对话的笔记";

    private static Path book(Path folder, String first, String second) throws IOException {
        var file = Files.createDirectory(folder).resolve("图论.pdf");
        try (var pdf = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String line : List.of(first, second)) {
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
            int x = button.required("x").asInt(), y = button.required("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
            room.nativeRelease(x, y);
            if (!id.equals("chat_send")) awaitIdle(room);
        }
    }

    private static void awaitIdle(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty() || room.chat.busy() || room.chat.attachments().busy()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private static void verifyReads(ResearchSession room, String question, Path expected, int page, String text,
                                    boolean withNote) throws Exception {
        assertFalse(room.codex.installed());
        assertTrue(room.execution.codex(CHAT));
        assertEquals(question, room.chat.input.text());
        click(room, "chat_send");
        assertFalse(room.approval.showing());
        // The isolated desktop has no native runner. Exercise its actual approval before the next
        // game tick processes the unavailable-runner notice and restores the draft.
        var approval = room.chat.approved;
        assertNotNull(approval, room.chat.hint);
        assertEquals(room.chat.dialogue.current(), approval.thread());
        assertEquals(withNote ? 2 : 1, approval.documents().size());
        var codex = new SyntheticCodexCheck();
        codex.events = """
                {"method":"item/tool/call","id":7,"params":{"threadId":"T","turnId":"A","namespace":"research_tools","callId":"paper","tool":"read_attachment","arguments":{"document":1,"pages":[%d],"format":"text"}}}
                {"method":"item/tool/call","id":8,"params":{"threadId":"T","turnId":"A","namespace":"research_tools","callId":"note","tool":"read_attachment","arguments":{"document":2,"pages":[1],"format":"text"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"已核对。"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(page);
        var answer = StudioChatTransport.send(room, approval.account().id(), room.chat.dialogue.context(),
                room.chat.question, room.chat.dialogue.choice(), _ -> {}, (id, state, request, model, search) -> {
                    var accounts = SyntheticAccounts.restore(room.profile, _ -> SyntheticAccounts.Refresh.OK);
                    accounts.select(id);
                    return codex.bindRequest(accounts, id, room.profile.resolve("unused"), state.resolve(id.toString()),
                            request, new RuleLoader(room.profile.resolve("unused")), model.slug(), model.effort(),
                            search, _ -> {});
                });
        assertEquals("已核对。", answer.text());
        var input = codex.pipe.sent(1).at("/params/input");
        assertEquals(2, input.size());
        String prompt = input.at("/0/text").asText();
        assertTrue(prompt.endsWith(question));
        assertEquals(withNote, prompt.contains(NOTE));
        assertFalse(prompt.contains("private-folder") || prompt.contains("#"));
        assertTrue(ChatDocument.file(expected).image(page).equals(input.at("/1/url").asText()));
        var paper = JSON.readTree(codex.pipe.sent(2).at("/result/contentItems/0/text").asText());
        assertEquals(page, paper.at("/0/page").asInt());
        assertEquals(text, paper.at("/0/text").asText().strip());
        String note = codex.pipe.sent(3).at("/result/contentItems/0/text").asText();
        if (withNote) assertEquals(NOTE, JSON.readTree(note).at("/0/text").asText());
        else assertTrue(note.contains("本轮清单"), note);
        assertFalse(codex.pipe.isAlive());
        awaitIdle(room);
        assertNull(room.chat.approved);
    }

    @Test @Timeout(60)
    void historyKeepsTheRightSameNamedBookAndOnlyRefreshesTheActivePage(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("合成账号"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
            advisor.select("chosen", "high");
            var first = book(home.resolve("private-folder-1"), "Paths", "A path has n - 1 edges.");
            var second = book(home.resolve("private-folder-2"), "A cycle has n edges.", "Cycles");
            var firstId = room.notebook.importPdf(first).id();
            room.notebook.importPdf(second);
            var note = Files.writeString(home.resolve("note.md"), NOTE);
            click(room, "library");
            int a = room.papers.getFirst().id().equals(firstId) ? 0 : 1;
            int b = 1 - a;
            var firstCode = StudioLibrary.shortId(room.papers, a);
            var secondCode = StudioLibrary.shortId(room.papers, b);
            click(room, "book_" + a, "reader", "chat", "chat_search");
            int pathChat = room.chat.dialogue.current();
            room.chat.attachments().chooser = reply -> reply.complete(List.of(note), "");
            click(room, "chat_attachments", "chat_files", "chat_attach_done");
            room.chatText("请对照笔记解释路径。");
            assertEquals(2, room.chat.attachments().count());
            assertTrue(room.chat.attachments().labels().getFirst().startsWith(firstCode + " "));

            click(room, "chat_new", "chat_search");
            int cycleChat = room.chat.dialogue.current();
            assertEquals(0, room.chat.attachments().count());
            click(room, "chat_attachments", "chat_shelf");
            assertTrue(room.chat.attachments().rows().get(b).startsWith(secondCode + " "));
            click(room, "chat_attach_" + b, "chat_attach_done");
            room.chatText("请讲解环。");
            click(room, "chat_history", "chat_pick_" + pathChat);
            assertEquals(1, room.chat.attachments().automatic().page());
            click(room, "chat_close", "next", "chat");
            assertEquals(2, room.chat.attachments().automatic().page());
            verifyReads(room, "请对照笔记解释路径。", first, 2, "A path has n - 1 edges.", true);

            click(room, "chat_history", "chat_pick_" + cycleChat);
            assertNull(room.chat.attachments().automatic());
            assertTrue(room.chat.attachments().labels().getFirst().startsWith(secondCode + " "));
            verifyReads(room, "请讲解环。", second, 1, "A cycle has n edges.", false);
        }
    }
}
