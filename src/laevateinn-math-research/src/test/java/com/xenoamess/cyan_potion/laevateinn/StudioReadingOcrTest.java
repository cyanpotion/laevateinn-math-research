package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.sources.LocalPageOcrTest;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

final class StudioReadingOcrTest {
    @Test @Timeout(60)
    void previewKeepsPagePixelsLocalAndReturnsToTheRecognizedRows(@TempDir Path home) throws Exception {
        var bytes = LocalPageOcrTest.book(null, "There are two paths. x + y = 23.");
        assumeFalse(ReadingPassages.companion(bytes).passages().isEmpty(), "System OCR unavailable");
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
            var panel = StudioApproval.class.getDeclaredField("panel");
            panel.setAccessible(true);
            var payload = StudioApprovalPanel.class.getDeclaredField("payload");
            payload.setAccessible(true);
            var review = (String) payload.get(panel.get(room.approval));
            assertTrue(review.contains("第 2 页") && review.contains("本机识别") && review.contains("未经核对"));
            assertTrue(review.contains("paths") && review.contains("纵向") && !review.contains("base64"));
            room.approval.press(room, "approval_cancel");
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
