package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StudioMigrationLocationTest {
    @TempDir Path home;

    @Test void movedShelfReportsTheSameOccupiedNameAsBatchImport() throws IOException {
        Path old = home.resolve("旧库");
        Path project = Files.createDirectories(old.resolve("papers/Entry"));
        Files.writeString(project.resolve("main.tex"), "Sample manuscript");
        Files.writeString(Files.createDirectory(project.resolve("research")).resolve("state.json"),
                "{\"paper_id\":\"Cafe\u0301\"}");
        Path first = Files.createDirectory(home.resolve("原书架"));
        Files.createDirectory(first.resolve("paper-CAFÉ"));
        Path shelf = Files.move(first, home.resolve("迁移 后"));
        var desk = new Notebook(home, home.resolve("player"), shelf);
        assertEquals(LegacyImport.Status.CONFLICT, LegacyImport.plan(old, desk).rows().getFirst().status());
        String summary = StudioMigration.report(old, shelf);
        assertTrue(summary.contains("目标目录名已占用"), summary);
        assertFalse(summary.contains("可预选主稿") || summary.contains("CAFÉ") || summary.contains(shelf.toString()));
        assertTrue(StudioMigration.report(old, first).contains("可预选主稿"));
        assertFalse(Files.exists(first));
    }

    @Test void missingTitleUsesTheSameDirectoryLabelAsTheImportPlan() throws IOException {
        Path old = home.resolve("旧库");
        Path project = Files.createDirectories(old.resolve("papers/Café"));
        Files.writeString(project.resolve("main.tex"), "Sample manuscript");
        Path shelf = home.resolve("新书架");
        Path manifest = Files.createDirectories(shelf.resolve("paper-existing")).resolve("paper.json");
        Files.writeString(manifest, "{\"schema\":1,\"paper_id\":\"existing\",\"title\":\"CAFE\u0301\",\"versions\":[]}");
        var desk = new Notebook(home, home.resolve("player"), shelf);
        assertTrue(LegacyImport.plan(old, desk).rows().getFirst().detail().contains("同名"));
        String summary = StudioMigration.report(old, shelf);
        assertTrue(summary.contains("当前书架有同名论文"), summary);
        assertTrue(summary.contains("请先核对原稿编号和来源"));
    }
}
