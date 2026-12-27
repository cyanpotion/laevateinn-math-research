package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(180)
class StudioPreviousReviewTest {
    private static final String BUTTON = "edit_auditprevious";
    private record Form(String title, String text, Consumer<String> confirm) {}

    @Test void onlyTheDesktopCanReassessAndItsResultCannotBecomeAnExcerpt(@TempDir Path home) throws Exception {
        Path rules = Path.of("math_research_public");
        for (var file : new RuleLoader(rules).snapshot(5, RuleLoader.Role.INDEPENDENT).paths()) {
            Path copy = home.resolve("math_research_public").resolve(file);
            Files.createDirectories(copy.getParent());
            Files.copy(rules.resolve(file), copy);
        }
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var forms = new ArrayDeque<Form>();
            room.editor = (title, text, confirm) -> forms.add(new Form(title, text, confirm));
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "Count edges"));
            press(room, "start");
            String id = room.paper.id();
            room.execute("save_draft", JSON.createObjectNode().put("title", "Paths")
                    .put("body", "A path on two vertices has a single edge."));
            var first = StudioAssistantActions.template("auditdesk", room.notebook, id, 1, home, room.profile);
            StudioAssistantActions.save("auditdesk", room.notebook, id, 1, home, room.profile,
                    fill(first, "R1", "第 1 版首段逐项核对两点路径的边", 2));
            room.execute("save_draft", JSON.createObjectNode().put("title", "Paths")
                    .put("body", "A path on n vertices has n-1 edges, one between each consecutive pair."));
            press(room, "research_record");
            press(room, "assistants");

            var side = point(room, BUTTON);
            assertFalse(room.supportsCommand(BUTTON));
            assertThrows(IllegalArgumentException.class, () -> press(room, BUTTON));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", side));
            assertThrows(IOException.class, () -> StudioAssistantActions.excerpt("auditprevious", room.notebook,
                    id, 2, home, room.profile));
            assertThrows(IOException.class, () -> StudioAssistantActions.template("auditprevious", room.notebook,
                    id, 1, home, room.profile));
            assertRowLayout(room);

            click(room, side);
            assertTrue(forms.isEmpty());
            assertTrue(room.report.contains("未核"), room.report);
            assertFalse(room.hasHelper());
            press(room, "report_close");
            click(room, point(room, "edit_auditdesk"));
            var main = forms.remove();
            main.confirm().accept(fill(main.text(), "R2", "第 2 版首段按相邻顶点逐条核对", 4));
            settle(room);
            assertTrue(room.report.contains("已登记第 2 轮审稿"), room.report);
            press(room, "report_close");

            var before = room.notebook.run(id);
            click(room, side);
            var previous = forms.remove();
            assertTrue(previous.title().contains("第 2 版审稿"));
            assertTrue(previous.title().contains("重评第 1 版"));
            assertFalse(previous.text().contains("【审稿意见与复核】"));
            previous.confirm().accept(fill(previous.text(), "R3", "第 1 版首段从两点之间的唯一路径复核边数", 3));
            settle(room);
            assertEquals(ResearchSession.Screen.REPORT, room.screen);
            assertEquals("前版重评", room.reportTitle);
            assertTrue(room.report.contains("已登记前版重评"), room.report);
            assertFalse(room.hasHelper());
            assertEquals(before, room.notebook.run(id));
            press(room, "report_close");
            click(room, side);
            assertTrue(forms.isEmpty());
            assertTrue(room.report.contains("已登记前版重评"), room.report);
            assertFalse(room.report.contains("未核"), room.report);
            press(room, "report_close");
            press(room, "helper_auditdesk");
            settle(room);
            assertTrue(room.report.contains("已登记 2 轮"), room.report);
            assertTrue(room.report.contains("重评差"), room.report);
        }
    }

    private static String fill(String form, String id, String observation, int score) {
        return form.replaceFirst("(?m)^审稿编号=$", "审稿编号=" + id)
                .replaceFirst("(?m)^证据基准=$", "证据基准=paths")
                .replaceFirst("(?m)^本轮复核=$", "本轮复核=" + observation)
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=" + score)
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=" + observation + " · 逐项核实 $1")
                .replace("无建设性意见=", "无建设性意见=是")
                .replace("无实质改进空间=", "无实质改进空间=是");
    }

    private static void assertRowLayout(ResearchSession room) throws IOException {
        var canvas = new StudioCanvas();
        canvas.paint(room);
        var left = canvas.find("helper_auditdesk");
        var middle = canvas.find(BUTTON);
        var right = canvas.find("edit_auditdesk");
        assertEquals(left.y(), middle.y());
        assertEquals(right.y(), middle.y());
        assertTrue(left.x() + left.w() < middle.x());
        assertTrue(middle.x() + middle.w() < right.x());
        assertTrue(middle.nativeOnly());
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals(id)).findFirst().orElseThrow();
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void click(ResearchSession room, ObjectNode point) throws InterruptedException {
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        settle(room);
    }

    private static void settle(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }
}
