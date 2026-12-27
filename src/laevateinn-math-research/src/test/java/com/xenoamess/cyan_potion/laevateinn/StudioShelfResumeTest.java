package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Font;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioShelfResumeTest {
    @Test void resumingAnOlderEditionOnAnotherShelfPageKeepsTheRightBookmarksAndUpdateNotice(@TempDir Path home)
            throws IOException {
        Path profile = home.resolve("profile");
        Path shelf = home.resolve("researches");
        var store = new PaperStore(shelf);
        String title = "Counting paths";
        store.create("shared-0", title);
        store.create("shared-6", title);
        // Only catalog entries are needed to push the second paper onto the next shelf page.
        for (int i = 1; i < 6; i++) {
            Path entry = Files.createDirectory(shelf.resolve("paper-shared-" + i));
            Files.writeString(entry.resolve("paper.json"), """
                    {"schema":1,"paper_id":"shared-%d","title":"%s","versions":[]}
                    """.formatted(i, title));
        }
        byte[] pdf = PaperPdf.draft(title, "A path.\n".repeat(90));
        store.saveDraft("shared-0", "First paper", pdf);
        store.saveDraft("shared-6", "Early draft", pdf);
        store.saveDraft("shared-6", "Revised draft", pdf);

        try (var s = new ResearchSession(home, profile, false)) {
            press(s, "library", "next", "book_6", "older", "next", "reader");
            var mark = s.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("reader_mark")).findFirst().orElseThrow();
            assertTrue(mark.path("nativeOnly").asBoolean());
            assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", mark.path("x").asInt())
                    .put("y", mark.path("y").asInt())).path("ok").asBoolean());
            assertTrue(s.state().path("bookmarked").asBoolean());
        }
        try (var s = new ResearchSession(home, profile, false)) {
            press(s, "library");
            int[] empty = footer(s);
            press(s, "last_page", "reader");
            assertEquals("shared-6", s.paper.id());
            assertEquals(1, s.edition);
            assertEquals(2, s.state().path("page").asInt());
            assertTrue(s.state().path("bookmarked").asBoolean());
            press(s, "reader_close", "library");
            assertEquals(0, s.shelf);
            assertEquals("", StudioLibrary.position(s, s.papers.getFirst()));
            var g = s.render().createGraphics();
            try {
                var metrics = g.getFontMetrics(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
                String notice = StudioLibrary.offPagePosition(s, metrics);
                assertTrue(notice.contains("#shared·7（书架第 2 页）"), notice);
                assertTrue(notice.contains("第 1 版") && notice.contains("第 2 /") && notice.contains("已有第 2 版"), notice);
                assertTrue(metrics.stringWidth(notice) <= 740);
            } finally {
                g.dispose();
            }
            int[] notice = footer(s);
            assertFalse(Arrays.equals(empty, notice));
            s.hover(140, 220);
            assertFalse(Arrays.equals(notice, footer(s)));
            s.hover(0, 0);
            assertArrayEquals(notice, footer(s));
            press(s, "book_0", "reader");
            assertEquals(0, s.state().path("bookmarkCount").asInt(-1));
            press(s, "reader_close", "library", "next", "book_6", "reader");
            assertEquals(2, s.edition);
            assertEquals(0, s.state().path("bookmarkCount").asInt(-1));
        }
    }

    private static void press(ResearchSession s, String... ids) {
        for (String id : ids) {
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static int[] footer(ResearchSession s) {
        return s.render().getRGB(92, 698, 740, 28, null, 0, 740);
    }
}
