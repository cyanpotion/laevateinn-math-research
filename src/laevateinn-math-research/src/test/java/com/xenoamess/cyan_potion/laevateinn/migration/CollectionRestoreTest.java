package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class CollectionRestoreTest {
    @TempDir Path root;

    @Test void rechecksChineseNotesAcrossReadBoundariesBeforeCopying() throws IOException {
        Path profile = root.resolve("玩家");
        Path target = root.resolve("私人 副本");
        var book = new Notebook(root, profile, root.resolve("原始 论文"));
        var paper = book.start(book.topics().add("Trees", "How many edges?").id(), "stable");
        Path note = paper.directory().resolve("笔记.txt");
        // The first UTF-8 byte of 密 is the last byte in a 64 KiB read.
        Files.writeString(note, "x".repeat(65535) + "密码=synthetic");
        var blocked = assertThrows(IOException.class,
                () -> CollectionMigration.preview(book.collection(), target, profile));
        assertEquals(CollectionMigration.PRIVATE, blocked.getMessage());
        assertFalse(Files.exists(target));
    }

    @Test void repeatedCopyAfterRepairKeepsBothEditionsAndNeverReusesAnOccupiedTarget() throws IOException {
        Path profile = root.resolve("玩家");
        Path source = root.resolve("原始 论文");
        Path target = root.resolve("第一次 恢复");
        Path next = root.resolve("第二次 恢复");
        var book = new Notebook(root, profile, source);
        var paper = book.start(book.topics().add("Trees", "How many edges?").id(), "stable");
        book.saveDraft(paper.id(), "Trees", "Trees have no cycles.");
        book.saveDraft(paper.id(), "Trees", "Trees are connected.");
        Path edition = paper.directory().resolve("editions/v001/main.tex");
        Path backup = Files.move(edition, root.resolve("第一版.tex"));
        var missing = assertThrows(IOException.class, () -> CollectionMigration.preview(source, target, profile));
        assertTrue(missing.getMessage().contains("存档文件缺失"), missing.getMessage());
        assertFalse(Files.exists(target));
        Files.move(backup, edition);
        Files.writeString(paper.directory().resolve("研究笔记.md"), "复查引理");

        assertEquals(target, CollectionMigration.preview(source, target, profile).copy().verifyForSwitch());
        assertThrows(IOException.class, () -> CollectionMigration.preview(source, target, profile));
        assertEquals(next, CollectionMigration.preview(target, next, profile).copy().verifyForSwitch());
        var restored = new Notebook(root, profile, next);
        assertEquals(1, restored.store().list().size());
        for (int version : new int[]{1, 2}) {
            assertEquals(book.draft(paper.id(), version).orElseThrow(), restored.draft(paper.id(), version).orElseThrow());
        }
        assertEquals("复查引理", Files.readString(restored.store().open(paper.id()).directory().resolve("研究笔记.md")));
    }
}
