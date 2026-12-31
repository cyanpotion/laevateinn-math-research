package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.InstructionFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class InstructionProjectTest {
    @Test void privateHandoffIncludesCheckedPortableAttachmentsFromThisPaperOnly(@TempDir Path tmp) throws Exception {
        Path game = Files.createDirectory(tmp.resolve("游戏"));
        Path profile = game.resolve("player");
        StudioReproductionTest.installReproductionRules(game);
        var book = new Notebook(game, profile);
        var first = book.start(book.topics().add("Paths", "Which paths?").id(), "stable");
        book.saveDraft(first.id(), "The path", "There are four edges.");
        var paper = book.store().open(first.id());
        var second = book.start(book.topics().add("Disks", "Which disks?").id(), "stable");
        var group = UUID.randomUUID();
        var other = UUID.randomUUID();
        InstructionFiles.save(paper.directory(), group, List.of(ChatDocument.text("C:\\elsewhere\\题目.md", "附件内容")));
        InstructionFiles.save(second.directory(), other, List.of(ChatDocument.text("other.md", "other paper")));
        var zip = tmp.resolve("工程.zip");
        PaperProject.preview(book, game, profile, paper).export(zip);
        var copy = Files.createDirectory(tmp.resolve("copy"));
        String root = "paper-" + first.id() + "/";
        try (var archive = new ZipFile(zip.toFile())) {
            assertFalse(archive.stream().anyMatch(e -> e.getName().contains(other.toString())));
            var sums = archive.getEntry(root + "private/handoff/SHA256SUMS");
            String checks;
            try (var input = archive.getInputStream(sums)) {
                checks = new String(input.readAllBytes(), UTF_8);
            }
            for (String file : List.of("1.txt", "index.json", "index.sha256")) {
                String name = "private/attachments/" + group + "/" + file;
                var target = copy.resolve(name);
                Files.createDirectories(target.getParent());
                try (var input = archive.getInputStream(archive.getEntry(root + name))) {
                    Files.copy(input, target);
                }
                assertTrue(checks.contains(StudioReadTools.hash(Files.readAllBytes(target)) + "  " + name));
            }
        }
        var doc = InstructionFiles.read(copy, group).getFirst();
        assertEquals("题目.md", doc.title());
        assertEquals("附件内容", doc.text(1));
    }
}
