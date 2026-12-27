package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        assertEquals(500_001, metrics.calls);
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

    @Test void canvasCanTurnBeyondTwentyThousandRowsAndReplaceTheDraft(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            room.reportFromHere("A\n".repeat(20_000) + "Last row.");
            room.reportTitle = StudioOpeningDraft.TITLE;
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
}
