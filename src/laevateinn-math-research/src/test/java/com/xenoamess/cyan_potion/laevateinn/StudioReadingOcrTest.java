package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.sources.LocalPageOcrTest;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

final class StudioReadingOcrTest {
    @Test void unavailableRecognitionAndEmptyPagesHaveDifferentNotices() throws Exception {
        var pdf = LocalPageOcrTest.book(null, "Scanned image");
        var scan = LocalPageOcrTest.withoutRecognizer(pdf);
        assertTrue(StudioReading.missingText(scan, 1, true).contains("本机文字识别不可用"));
        var blank = ReadingPassages.companion(LocalPageOcrTest.book((String) null));
        assertTrue(StudioReading.missingText(blank, 1, true).contains("本版没有可辨认的文字"));
        try (var document = Loader.loadPDF(pdf)) {
            var sheet = new PDPage();
            document.addPage(sheet);
            try (var text = new PDPageContentStream(document, sheet)) {
                text.beginText();
                text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                text.newLineAtOffset(72, 720);
                text.showText("Visible text");
                text.endText();
            }
            var bytes = new ByteArrayOutputStream();
            document.save(bytes);
            var mixed = LocalPageOcrTest.withoutRecognizer(bytes.toByteArray());
            assertEquals(List.of(2), mixed.ocrUnavailablePages());
            assertEquals("Visible text", mixed.page(3).getFirst().text());
            assertFalse(StudioReading.missingText(mixed, 1, true).contains("不可用"));
            assertTrue(StudioReading.missingText(mixed, 2, true).contains("已跳过当前页"));
            assertTrue(StudioReading.missingText(mixed, 2, false).contains("本机文字识别不可用"));
        }
    }

    // Both the fixture check and the real reader start Windows OCR on a cold runner.
    @Test @Timeout(240)
    void translationKeepsPagePixelsLocalAndReturnsToTheRecognizedRows(@TempDir Path home) throws Exception {
        var bytes = LocalPageOcrTest.book(null, "There are two paths. x + y = 23.");
        var passages = ReadingPassages.companion(bytes).passages();
        assumeFalse(passages.isEmpty(), "System OCR unavailable");
        var passage = passages.getFirst();
        var message = StudioReadingChannel.message(StudioReading.translationPrompt(passage));
        assertTrue(message.instructions().contains("第 2 页") && message.instructions().contains("本机识别")
                && message.instructions().contains("未经核对"));
        assertEquals(JSON.createObjectNode().put("original", passage.text()), JSON.readTree(message.input()));
        assertTrue(message.input().contains("paths"));
        assertFalse(message.instructions().contains(passage.scan().position()));
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.nativeEditor();
            room.accounts.refresh.close();
            room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
            room.notebook.importPdf(Files.write(home.resolve("scan.pdf"), bytes));
            for (String id : List.of("library", "book_0", "reader"))
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
            StudioReading.open(room, StudioReadTools.hash(bytes));
            settle(room);
            assertNotNull(room.reading);
            assertFalse(room.state().toString().contains("paths"));
            advisor.login(advisor.addAccount("Local"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            room.reading.press(room, "reading_translate");
            settle(room);
            assertTrue(room.approval.showing(), room.message);
            assertFalse(room.state().toString().contains("paths"));
            room.approval.press(room, "approval_cancel");
            assertFalse(StudioUsageNotice.known(profile));
            room.reading.press(room, "reading_pdf");
            assertNull(room.reading);
            assertEquals(1, room.page);
            assertNull(room.readTools.passage(room));
            assertArrayEquals(bytes, room.notebook.readingPdf(room.paper.id(), room.edition).bytes());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        }
    }

    private static void settle(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
    }
}
