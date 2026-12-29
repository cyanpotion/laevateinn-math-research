package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.Font;
import java.awt.FontMetrics;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioOpeningPagesTest {
    private static final class CountingMetrics extends FontMetrics {
        int calls;

        CountingMetrics() { super(new Font(Font.DIALOG, Font.PLAIN, 19)); }

        @Override public int charWidth(int cp) {
            calls++;
            return cp == 0x200B ? 0 : 1;
        }
    }

    @Test void millionCharactersAreIndexedOnceAndOnlyTheVisiblePageIsMeasuredAgain() {
        var metrics = new CountingMetrics();
        var text = "A\n".repeat(499_999) + "ZZ";
        var pages = new StudioOpeningPages(text, 80, metrics);
        assertEquals(31_250, pages.count());
        assertEquals(2, metrics.calls);
        metrics.calls = 0;
        var last = pages.rows(text, pages.count() - 1, metrics);
        assertEquals(16, last.size());
        assertEquals("ZZ", last.getLast());
        assertEquals(17, metrics.calls);
        assertEquals(last, pages.rows(text, pages.count() - 1, metrics));
        assertEquals(17, metrics.calls);
        assertEquals(Collections.nCopies(16, "A"), pages.rows(text, 0, metrics));
        assertEquals(33, metrics.calls);
        assertFalse(pages.matches(new String(text)));
    }

    @Test void collidingCodePointsKeepTheirOwnWidthsAndPageBoundaries() {
        var metrics = new FontMetrics(new Font(Font.DIALOG, Font.PLAIN, 19)) {
            @Override public int charWidth(int cp) {
                return switch (cp) {
                    case 'B' -> 1;
                    case 'ł' -> 2;
                    default -> 3;
                };
            }
        };
        String supplementary = Character.toString(0x10042);
        String text = ("\0Bł" + supplementary).repeat(160);
        var pages = new StudioOpeningPages(text, 3, metrics);
        assertEquals(30, pages.count());
        var rows = new java.util.ArrayList<String>();
        for (int i = 0; i < pages.count(); i++) rows.addAll(pages.rows(text, i, metrics));
        assertEquals(480, rows.size());
        for (int i = 0; i < rows.size(); i += 3)
            assertEquals(List.of("\0", "Bł", supplementary), rows.subList(i, i + 3));
    }

    @Test void softBreaksKeepSupplementaryCharactersAndHardBreaksKeepEmptyRows() {
        var metrics = new CountingMetrics();
        var text = "a🧪".repeat(16) + "𝕽\r\n\nZ\n";
        var pages = new StudioOpeningPages(text, 2, metrics);
        assertEquals(2, pages.count());
        assertEquals(Collections.nCopies(16, "a🧪"), pages.rows(text, 0, metrics));
        assertEquals(List.of("𝕽", "", "Z", ""), pages.rows(text, 1, metrics));
        assertEquals(Collections.nCopies(16, "a🧪"), pages.rows(text, 0, metrics));
    }

    @Test void zeroWidthRunsAreSplitIntoBoundedLinesWithoutDroppingText() {
        var metrics = new CountingMetrics();
        var text = "\u200B".repeat(999_999) + "Z";
        var pages = new StudioOpeningPages(text, 80, metrics);
        assertTrue(pages.count() > 1);
        var recovered = new StringBuilder();
        for (int i = 0; i < pages.count(); i++) {
            for (String row : pages.rows(text, i, metrics)) {
                assertTrue(row.length() <= 512);
                recovered.append(row);
            }
        }
        assertEquals(text, recovered.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {StudioOpeningDraft.TITLE, "研究历程"})
    void canvasCanTurnBeyondTwentyThousandRowsAndReplaceTheReport(String title, @TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            room.reportFromHere("A\n".repeat(20_000) + "Last row.");
            room.reportTitle = title;
            room.reportPage = 1249;
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", "report_next")).path("ok").asBoolean());
            assertFalse(room.state().path("controls").valueStream()
                    .anyMatch(c -> c.path("id").asText().equals("report_next")));
            assertEquals(1250, room.reportPage);
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", "report_prev")).path("ok").asBoolean());
            assertEquals(1249, room.reportPage);
            room.report = "New draft.";
            room.render();
            assertEquals(0, room.reportPage);
            assertFalse(room.state().path("controls").valueStream()
                    .anyMatch(c -> c.path("id").asText().equals("report_next")));
        }
    }

    @Test void switchingFromAReportToALongReplyReindexesTheText(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            String text = "A\n".repeat(20_000) + "Last row.";
            room.reportFromHere(text);
            room.reply = text;
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", "reply")).path("ok").asBoolean());
            room.replyPage = 1249;
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", "next")).path("ok").asBoolean());
            assertEquals(1250, room.replyPage);
            assertEquals(1251, room.replyPages);
            room.reply = "Short reply.";
            room.render();
            assertEquals(0, room.replyPage);
            assertEquals(1, room.replyPages);
        }
    }
}
