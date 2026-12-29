package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioLegacyAvailabilityTest {
    @TempDir Path root;
    private record Dialog(String title, String body, Consumer<String> confirm) {}
    private final ArrayDeque<Dialog> dialogs = new ArrayDeque<>();

    private void scan(ResearchSession room, Path workspace) throws Exception {
        room.editor = (title, text, accept) -> dialogs.add(new Dialog(title, text, accept));
        StudioLegacy.request(room, () -> fail("A scan must not copy anything"));
        dialogs.remove().confirm().accept(workspace.toString());
        long start = System.nanoTime();
        while (room.researchInProgress() && System.nanoTime() - start < Duration.ofSeconds(30).toNanos()) {
            Thread.sleep(10);
            room.tick();
        }
        assertFalse(room.researchInProgress());
    }

    @Test
    void emptyAndBlockedScansShowReadOnlyReasonsInsteadOfAnImpossibleSelection() throws Exception {
        Path workspace = Files.createDirectory(root.resolve("旧库"));
        try (var room = new ResearchSession(root.resolve("game"), root.resolve("profile"), true)) {
            room.execute("press", JSON.createObjectNode().put("id", "library"));
            scan(room, workspace);
            assertTrue(dialogs.isEmpty());
            assertEquals(ResearchSession.Screen.REPORT, room.screen);
            assertTrue(room.report.contains("papers"));
            assertTrue(room.report.contains("旧稿检查结果") && room.report.contains("未找到候选论文"));
            assertTrue(room.message.contains("只读") && room.message.contains("未导入"));
            room.execute("press", JSON.createObjectNode().put("id", "report_close"));
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);

            Files.createDirectories(workspace.resolve("papers/missing-manuscript"));
            Files.writeString(workspace.resolve(".gitmodules"), "path = papers/hidden-reference\n");
            Files.writeString(workspace.resolve("papers/INDEX.md"), "[private-title](./absent/)\n");
            for (String name : List.of("privateA", "privateB")) {
                Files.writeString(Files.createDirectory(workspace.resolve("papers").resolve(name)).resolve("main.tex"),
                        "Do not display this repeated source.");
            }
            scan(room, workspace);
            assertTrue(dialogs.isEmpty());
            assertEquals(ResearchSession.Screen.REPORT, room.screen);
            assertTrue(room.report.contains("#1") && room.report.contains("待补"));
            assertTrue(room.report.contains("资料不全  ·  3 项") && room.report.contains("待核对冲突  ·  2 项"));
            assertTrue(room.report.contains("仅有索引") && room.report.contains("本机已检出的副本"));
            assertTrue(room.report.contains("旧库主稿或 PDF 内容相同"));
            assertFalse(room.report.contains("private") || room.report.contains("hidden-reference")
                    || room.report.contains("repeated source"));
            assertFalse(room.report.contains("missing-manuscript") || room.report.contains("选择="));
            assertTrue(room.notebook.store().list().isEmpty());
        }
    }

    @Test
    void aManuscriptWithoutWorkflowStillOffersReadOnlyConfirmationInAMixedList() throws Exception {
        Path workspace = Files.createDirectory(root.resolve("old"));
        Files.createDirectories(workspace.resolve("papers/absent"));
        Files.writeString(Files.createDirectories(workspace.resolve("papers/trees")).resolve("main.tex"), "A tree.");
        try (var room = new ResearchSession(root.resolve("game"), root.resolve("profile"), true)) {
            room.execute("press", JSON.createObjectNode().put("id", "library"));
            scan(room, workspace);
            var form = dialogs.remove();
            assertTrue(form.body().contains("可新收录 1 项"));
            assertTrue(form.body().startsWith("选择=\n"));
            assertTrue(form.body().contains("旧稿检查结果") && form.body().contains("资料不全  ·  1 项"));
            assertTrue(form.body().contains("请定位含原稿的本机副本") && form.body().contains("可预选主稿  ·  1 项"));
            assertFalse(form.body().contains("A tree.") || form.body().contains(workspace.toString()));
            form.confirm().accept(form.body().replaceFirst("选择=", "选择=2"));
            var confirmation = dialogs.remove();
            assertTrue(confirmation.title().contains("只读"));
            assertTrue(confirmation.body().contains("不会覆盖") && confirmation.body().contains("启动研究"));
            assertFalse(confirmation.body().contains("A tree."));
            assertTrue(room.notebook.store().list().isEmpty());
        }
    }
}
