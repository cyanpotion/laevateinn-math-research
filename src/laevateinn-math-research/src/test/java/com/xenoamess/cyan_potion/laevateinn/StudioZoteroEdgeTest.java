package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioZoteroEdgeTest {
    private static final String QUERY = "库=个人\n分类键=ABCD2345\n检索=Counting\n页码=1";
    private static final String ENTRY = "@book{zotero-synthetic,\n  title = {Private title}\n}";

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void finish(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    @Test @Timeout(90)
    void aDeniedRetryKeepsTheLastReceiptSeparateFromTheCurrentOutcome(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            var forms = new ArrayDeque<Consumer<String>>();
            room.editor = (title, initial, confirm) -> forms.add(confirm);
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Count edges"));
            press(room, "start");
            room.execute("save_draft", JSON.createObjectNode().put("title", "Trees").put("body", "Consider a tree."));
            press(room, "research_record");
            press(room, "assistants");
            for (int i = 1; i < StudioAssistants.PAGES; i++) press(room, "help_next");
            press(room, "helper_bibdesk");
            finish(room);

            StudioZotero.open(room, home, profile, query -> ENTRY);
            forms.remove().accept(QUERY);
            finish(room);
            forms.remove().accept(ENTRY);
            finish(room);
            assertTrue(room.report.contains("新增 1 条"), room.report);
            var file = profile.resolve("bibdesk/library.bib");
            byte[] saved = Files.readAllBytes(file);

            StudioZotero.open(room, home, profile, query -> { throw new AccessDeniedException("Private path"); });
            forms.remove().accept(QUERY);
            finish(room);
            assertTrue(forms.isEmpty());
            assertArrayEquals(saved, Files.readAllBytes(file));
            assertFalse((room.report + room.message).contains("Private"));
            assertTrue(room.message.contains("未取得本机书目"), room.message);
            assertTrue(room.report.contains("上次导入") && room.report.contains("新增 1 条"), room.report);
            assertTrue(room.message.contains("未导入"), room.message);
        }
    }
}
