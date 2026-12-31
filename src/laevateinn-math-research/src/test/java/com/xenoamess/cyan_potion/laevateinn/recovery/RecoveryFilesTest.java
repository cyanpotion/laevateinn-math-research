package com.xenoamess.cyan_potion.laevateinn.recovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RecoveryFilesTest {
    @Test void oneWalkRechecksEachRecordedComponentIncludingTheRoot(@TempDir Path root) throws IOException {
        Path project = Files.createDirectory(root.resolve("project"));
        Path edition = Files.createDirectory(project.resolve("edition"));
        Path file = Files.writeString(edition.resolve("main.tex"), "draft");
        var first = RecoveryFiles.inspect(project);
        var middle = RecoveryFiles.inspect(edition);
        var last = RecoveryFiles.inspect(file);
        var chain = List.of(first, middle, last);
        RecoveryFiles.verifyPath(file, chain);
        RecoveryFiles.verifyPath(edition, List.of(first, middle));
        assertThrows(IOException.class, () -> RecoveryFiles.verifyPath(file, List.of()));
        assertThrows(IOException.class, () -> RecoveryFiles.verifyPath(file, List.of(first, last)));
        assertThrows(IOException.class, () -> RecoveryFiles.verifyPath(file, List.of(middle, first, last)));
        assertThrows(IOException.class, () -> RecoveryFiles.verifyPath(edition.resolve("../edition/main.tex"), chain));
        for (Path part : List.of(project, edition, file)) {
            FileTime before = Files.getLastModifiedTime(part);
            Files.setLastModifiedTime(part, FileTime.fromMillis(before.toMillis() - 60_000));
            assertThrows(IOException.class, () -> RecoveryFiles.verifyPath(file, chain));
            Files.setLastModifiedTime(part, before);
            RecoveryFiles.verifyPath(file, chain);
        }
        Files.writeString(file, "longer");
        Files.setLastModifiedTime(file, last.attributes().lastModifiedTime());
        assertThrows(IOException.class, () -> RecoveryFiles.verifyPath(file, chain));
    }

    @Test void digestStreamsPastTheFormerArchiveLimitAndStillRejectsAliases(@TempDir Path root) throws Exception {
        Path file = root.resolve("main.pdf");
        var expected = MessageDigest.getInstance("SHA-256");
        try (var out = Files.newOutputStream(file)) {
            byte[] block = new byte[1024 * 1024];
            for (int i = 0; i < 128; i++) {
                out.write(block);
                expected.update(block);
            }
            out.write(1);
            expected.update((byte) 1);
        }
        assertEquals(HexFormat.of().formatHex(expected.digest()), RecoveryFiles.digest(file));
        Files.createLink(root.resolve("alias"), file);
        assertThrows(IOException.class, () -> RecoveryFiles.digest(file));
    }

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
        assertThrows(IOException.class, () -> RecoveryFiles.verifyPath(original, List.of(first)));
        assertThrows(IOException.class, () -> RecoveryFiles.inspect(original));
        assertThrows(IOException.class, () -> RecoveryFiles.inspect(second));
        Files.delete(second);
        assertEquals(first.key(), RecoveryFiles.inspect(original).key());
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void aMissingDescendantCannotHideAnAliasInTheExistingPrefix(@TempDir Path root) throws IOException {
        Path folder = Files.createDirectory(root.resolve("研究稿件"));
        Path file = Files.writeString(Files.createDirectories(folder.resolve("paper/notes")).resolve("body"), "draft");
        assertEquals("draft", new String(RecoveryFiles.read(file), java.nio.charset.StandardCharsets.UTF_8));
        Path absent = folder.resolve("missing/notes/body");
        assertThrows(NoSuchFileException.class, () -> RecoveryFiles.attributes(absent));
        assertFalse(RecoveryFiles.present(absent));

        // Windows normally accepts this alternative spelling, but toRealPath strips the trailing dot.
        Path alias = root.resolve("研究稿件.");
        if (Files.isDirectory(alias)) {
            assertNotEquals(alias, alias.toRealPath());
            var entry = RecoveryFiles.inspect(file);
            assertThrows(IOException.class, () ->
                    RecoveryFiles.verifyPath(alias.resolve("paper/notes/body"), List.of(entry)));
            assertThrows(RecoveryFiles.UnsafePath.class, () -> RecoveryFiles.present(alias.resolve("missing")));
            assertThrows(RecoveryFiles.UnsafePath.class, () -> RecoveryFiles.present(alias.resolve("paper/notes/missing")));
            assertThrows(RecoveryFiles.UnsafePath.class, () -> RecoveryFiles.present(alias.resolve("missing/notes/body")));
            assertThrows(RecoveryFiles.UnsafePath.class, () -> RecoveryFiles.inspect(alias.resolve("paper/notes/body")));
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void aKnownLeafStillRequiresDirectoryListingPermissionOnItsAncestors(@TempDir Path root) throws IOException {
        Path ancestor = Files.createDirectory(root.resolve("private"));
        Path directory = Files.createDirectories(ancestor.resolve("paper/notes"));
        Path file = Files.writeString(directory.resolve("正文-🧮.tex"), "draft");
        var batch = new RecoveryFiles.SourceDirectory(directory);
        var original = batch.inspectFile(file);
        var view = Files.getFileAttributeView(ancestor, AclFileAttributeView.class);
        assumeTrue(view != null);
        var saved = view.getAcl();
        var denied = new ArrayList<>(saved);
        denied.addFirst(AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(view.getOwner())
                .setPermissions(AclEntryPermission.LIST_DIRECTORY).build());
        try {
            view.setAcl(denied);
            assertThrows(AccessDeniedException.class, file::toRealPath);
            assertThrows(AccessDeniedException.class, () -> RecoveryFiles.read(file));
            assertThrows(AccessDeniedException.class, () -> RecoveryFiles.present(file.resolveSibling("absent")));
            assertThrows(AccessDeniedException.class, () -> batch.inspectFile(file));
        } finally {
            view.setAcl(saved);
        }
        assertEquals(original.key(), batch.inspectFile(file).key());
        assertFalse(RecoveryFiles.present(file.resolveSibling("absent")));
    }

    @Test void aBatchChecksEachLeafAgainIncludingIdentityAndLinkCount(@TempDir Path root) throws IOException {
        var directory = Files.createDirectory(root.resolve("modules"));
        var file = Files.writeString(directory.resolve("test"), "old");
        var nested = Files.writeString(Files.createDirectory(directory.resolve("sub")).resolve("test"), "nested");
        var stamp = Files.getLastModifiedTime(directory);
        var batch = new RecoveryFiles.SourceDirectory(directory);
        var first = batch.inspectFile(file);
        assertEquals(RecoveryFiles.fileKey(file), first.key());
        assertThrows(IOException.class, () -> batch.inspectFile(nested));
        assertThrows(IOException.class, () -> batch.inspectFile(nested.getParent()));
        assertThrows(IOException.class, () -> batch.inspectFile(directory.resolve("sub/../test")));
        assertThrows(IOException.class, () -> batch.inspectFile(directory.resolve("..")));

        var alias = Files.createLink(root.resolve("alias"), file);
        assertThrows(IOException.class, () -> batch.inspectFile(alias));
        assertThrows(IOException.class, () -> batch.inspectFile(file));
        Files.delete(alias);
        Files.move(file, root.resolve("old"));
        Files.writeString(file, "new");
        Files.setLastModifiedTime(file, first.attributes().lastModifiedTime());
        Files.setLastModifiedTime(directory, stamp);
        var replacement = batch.inspectFile(file);
        assertEquals(first.attributes().size(), replacement.attributes().size());
        assertNotEquals(first.key(), replacement.key());
    }

    @Test void aReplacedDirectoryCannotPassWithTheSameLeafAndTimestamp(@TempDir Path root) throws IOException {
        var original = Files.createDirectory(root.resolve("directory"));
        var file = Files.writeString(original.resolve("input"), "unchanged");
        var stamp = Files.getLastModifiedTime(original);
        var batch = new RecoveryFiles.SourceDirectory(original);
        var before = batch.inspectFile(file);
        var moved = Files.move(original, root.resolve("previous"));
        Files.createDirectory(original);
        Files.move(moved.resolve("input"), file);
        Files.setLastModifiedTime(original, stamp);
        assertEquals(before.key(), RecoveryFiles.fileKey(file));
        assertThrows(IOException.class, () -> batch.inspectFile(file));
        assertThrows(IOException.class, batch::verifyUnchanged);
    }

    @Test void redirectingAnAncestorOfTheOriginalDirectoryStopsTheBatch(@TempDir Path root) throws Exception {
        var source = root.resolve("source");
        var directory = Files.createDirectories(source.resolve("modules"));
        var file = Files.writeString(directory.resolve("test"), "test");
        var batch = new RecoveryFiles.SourceDirectory(directory);
        var entry = batch.inspectFile(file);
        var target = Files.move(source, root.resolve("elsewhere"));
        if (java.io.File.separatorChar == '\\') {
            var link = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    source.toString(), target.toString()).start();
            assertEquals(0, link.waitFor());
        } else {
            Files.createSymbolicLink(source, target);
        }
        try {
            assertThrows(RecoveryFiles.UnsafePath.class, () -> RecoveryFiles.verifyPath(file, List.of(entry)));
            assertThrows(RecoveryFiles.UnsafePath.class, () -> RecoveryFiles.inspect(file));
            assertThrows(RecoveryFiles.UnsafePath.class,
                    () -> RecoveryFiles.present(source.resolve("missing/notes/body")));
            assertThrows(IOException.class, () -> batch.inspectFile(file));
            assertThrows(IOException.class, batch::verifyUnchanged);
        } finally {
            Files.delete(source);
        }
    }
}
