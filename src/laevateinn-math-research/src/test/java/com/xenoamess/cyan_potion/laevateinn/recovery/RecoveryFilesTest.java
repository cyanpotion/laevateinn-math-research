package com.xenoamess.cyan_potion.laevateinn.recovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RecoveryFilesTest {
    @Test void eachInspectionChecksTypeSizeAndCurrentIdentity(@TempDir Path root) throws IOException {
        var folder = RecoveryFiles.inspect(root);
        assertTrue(folder.attributes().isDirectory());
        assertEquals(RecoveryFiles.fileKey(root), folder.key());

        var file = Files.writeString(root.resolve("summary.txt"), "v1");
        var first = RecoveryFiles.inspect(file);
        assertTrue(first.attributes().isRegularFile());
        assertEquals(2, first.attributes().size());
        assertEquals(RecoveryFiles.fileKey(file), first.key());

        Files.move(file, root.resolve("previous.txt"));
        assertThrows(IOException.class, () -> RecoveryFiles.inspect(file));
        Files.writeString(file, "next");
        var replacement = RecoveryFiles.inspect(file);
        assertNotEquals(first.key(), replacement.key());
        assertEquals(4, replacement.attributes().size());
        assertEquals(2, first.attributes().size());
        assertThrows(IOException.class, () -> RecoveryFiles.inspect(root.resolve(".").resolve("summary.txt")));
    }

    @Test void secondHardLinkInvalidatesBothNames(@TempDir Path root) throws IOException {
        var original = Files.writeString(root.resolve("original"), "sample");
        var first = RecoveryFiles.inspect(original);
        var second = Files.createLink(root.resolve("other"), original);
        assertThrows(IOException.class, () -> RecoveryFiles.inspect(original));
        assertThrows(IOException.class, () -> RecoveryFiles.inspect(second));
        Files.delete(second);
        assertEquals(first.key(), RecoveryFiles.inspect(original).key());
    }
}
