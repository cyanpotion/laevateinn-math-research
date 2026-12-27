package com.xenoamess.cyan_potion.laevateinn.staging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StagingIsolationTest {
    @TempDir Path temp;

    @Test
    void cannotStageInsideAnotherPaperDuringAnInterruptedSave() throws IOException {
        Path source = Files.createDirectory(temp.resolve("论文甲"));
        String main = "manuscript/main.tex";
        Files.createDirectory(source.resolve("manuscript"));
        Files.writeString(source.resolve(main), "approved draft");
        Files.writeString(source.resolve("paper.json"), "{\"paper_id\":\"a\"}");
        var approved = Map.of(main, "approved draft");

        Path other = Files.createDirectory(temp.resolve("论文乙"));
        Files.writeString(other.resolve("paper.json"), "{\"paper_id\":\"b\"}");
        Path local = Files.createDirectory(other.resolve(".local"));
        Path marker = Files.writeString(local.resolve("save-pending.json"), "previous edition");
        Path nested = Files.createDirectory(local.resolve("temp"));
        for (Path parent : List.of(nested, local, other)) {
            assertThrows(IOException.class, () -> PaperStaging.prepare(source, parent, approved));
            try (var entries = Files.list(parent)) {
                assertTrue(entries.noneMatch(path -> path.getFileName().toString().startsWith("review-")));
            }
        }
        assertEquals("previous edition", Files.readString(marker));

        Path privateTemp = Files.createDirectories(temp.resolve("独立工作区/temp"));
        try (var stage = PaperStaging.prepare(source, privateTemp, approved)) {
            assertTrue(stage.review().conflicts().isEmpty());
            assertEquals("approved draft", Files.readString(stage.directory().resolve(main)));
        }
    }
}
