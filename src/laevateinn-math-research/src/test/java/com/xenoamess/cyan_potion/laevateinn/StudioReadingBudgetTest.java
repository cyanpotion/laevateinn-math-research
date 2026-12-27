package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioReadingBudgetTest {
    @TempDir Path home;

    @Test void withoutAnOpenPaperOnlyRoomLimitsCanBeChanged() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("player"), false)) {
            for (String id : List.of("more", "resources")) {
                room.execute("press", JSON.createObjectNode().put("id", id));
            }
            room.editor = (title, form, accept) -> {
                assertTrue(form.contains("从书架打开论文"));
                assertFalse(form.contains("本篇累计请求="));
                accept.accept(form.replace("全室累计请求=不限", "全室累计请求=5"));
            };
            click(room, "budget_settings");
            click(room, "budget_history");
            assertTrue(room.report.contains("累计 0/5 次"));
            assertTrue(room.report.contains("全室最近 20 次请求"));
            assertTrue(BudgetLog.load(room.profile).papers().isEmpty());
        }
    }

    @Test void importedPdfUsesItsOwnBudgetWithoutCreatingAnAutomaticResearchTask() throws Exception {
        Path player = home.resolve("player");
        try (var room = new ResearchSession(home, player, false)) {
            var pdf = PaperPdf.draft("Private draft", "Two paths cross.");
            String id = room.notebook.importPdf(Files.write(home.resolve("private.pdf"), pdf)).id();
            for (String button : List.of("library", "book_0", "reader", "reader_close", "more", "resources")) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean());
            }
            assertNull(room.run);
            room.editor = (title, form, accept) -> {
                assertTrue(form.contains("全室累计请求=不限"));
                assertTrue(form.contains("本篇累计请求=不限"));
                assertTrue(form.contains("中文伴读"));
                assertFalse(form.contains("private.pdf"));
                accept.accept(form.replace("本篇累计请求=不限", "本篇累计请求=1"));
            };
            click(room, "budget_settings");
            assertEquals(1, BudgetLog.load(player).papers().get(id).requests());
            assertTrue(BudgetLog.load(player).receipts().isEmpty());

            var registration = UUID.randomUUID();
            try (var one = room.budget.begin(registration, id, 0, false, "reader-model", UUID.randomUUID())) {
                one.finish(Outcome.COMPLETED);
            }
            var denied = assertThrows(IOException.class,
                    () -> room.budget.begin(registration, id, 0, false, "reader-model", UUID.randomUUID()));
            assertTrue(denied.getMessage().contains("本篇累计请求"));
            try (var other = room.budget.begin(registration, "other", 1, false, "other-model", UUID.randomUUID())) {
                other.finish(Outcome.COMPLETED);
            }
            click(room, "budget_history");
            assertEquals("用量记录", room.reportTitle);
            assertTrue(room.report.contains("累计 2/不限 次"));
            assertTrue(room.report.contains("累计 1/1 次"));
            assertTrue(room.report.contains("本篇最近 20 次请求"));
            assertTrue(room.report.contains("中文伴读 · reader-model · 收到回复"));
            assertFalse(room.report.contains("第 0 步"));
            assertFalse(room.report.contains("other-model"));
            assertTrue(room.notebook.run(id).isEmpty());
            assertTrue(room.notebook.harness(id).isEmpty());
            assertArrayEquals(pdf, room.notebook.store().readPdf(id, 1, 32 << 20));

            var restored = new StudioBudget(player);
            assertTrue(restored.template(id).contains("本篇累计请求=1"));
            assertTrue(restored.template("other").contains("本篇累计请求=不限"));
            assertFalse(restored.template(null).contains("本篇累计请求="));
            assertTrue(restored.report(null).contains("第 1 步 · 主会话 · other-model"));
        }
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals(id)).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }
}
