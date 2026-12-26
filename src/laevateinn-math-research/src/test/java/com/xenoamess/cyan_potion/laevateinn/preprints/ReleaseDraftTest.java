package com.xenoamess.cyan_potion.laevateinn.preprints;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseDraftTest {
    private static final String SHA = "a".repeat(64);
    @TempDir Path root;

    @Test void profileAndEditionIsolationIncludesWhitespaceAndPrivatePermissions() throws IOException {
        Path profile = root.resolve("玩家甲");
        assertEquals("", ReleaseDraft.read(profile, "Article", 1, SHA));
        assertFalse(Files.exists(profile));
        String form = "标题=A sample on α\r\n摘要=  说明\n🌱  ";
        ReleaseDraft.save(profile, "Article", 1, SHA, "", form);
        assertEquals("", ReleaseDraft.read(profile, "Article", 2, SHA));
        assertEquals("", ReleaseDraft.read(profile, "article", 1, SHA));
        assertEquals("", ReleaseDraft.read(root.resolve("玩家乙"), "Article", 1, SHA));
        assertEquals(form, ReleaseDraft.read(profile, "Article", 1, SHA));
        var file = onlyDraft(profile);
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        } else {
            var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
            var owner = acl.getOwner();
            assertTrue(acl.getAcl().stream().filter(e -> e.type() == AclEntryType.ALLOW)
                    .allMatch(e -> owner.equals(e.principal())));
        }
        ReleaseDraft.save(profile, "Article", 1, SHA, form, "changed");
        assertEquals("changed", ReleaseDraft.read(profile, "Article", 1, SHA));
    }

    @Test void wrongPdfCorruptionOrTruncationBlocksOverwrite() throws IOException {
        ReleaseDraft.save(root, "paper", 1, SHA, "", "demo");
        Path file = onlyDraft(root);
        String other = "b".repeat(64);
        assertThrows(IOException.class, () -> ReleaseDraft.read(root, "paper", 1, other));
        assertThrows(IOException.class, () -> ReleaseDraft.save(root, "paper", 1, other, "demo", "changed"));
        String raw = Files.readString(file);
        for (String damaged : List.of("", raw.substring(0, raw.length() - 1), raw + "!", "a".repeat(530000))) {
            Files.writeString(file, damaged);
            assertThrows(IOException.class, () -> ReleaseDraft.read(root, "paper", 1, SHA));
            assertThrows(IOException.class, () -> ReleaseDraft.save(root, "paper", 1, SHA, "", "changed"));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test void concurrentEditorsMustReloadBeforeReplacingAnotherDraft() throws Exception {
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of("first", "second").stream().map(text -> workers.submit(() -> {
                start.await();
                try {
                    ReleaseDraft.save(root, "paper", 1, SHA, "", text);
                    return text;
                } catch (IOException stale) {
                    assertTrue(stale.getMessage().contains("已变更"));
                    return "";
                }
            })).toList();
            start.countDown();
            var a = futures.getFirst().get();
            var b = futures.getLast().get();
            assertNotEquals(a.isEmpty(), b.isEmpty());
            assertEquals(a + b, ReleaseDraft.read(root, "paper", 1, SHA));
        }
    }

    @Test void refusesMalformedBindingsInvalidTextAndPaperDirectories() throws IOException {
        for (String key : List.of("../outside", "other\\file", " ", "c:out", "x".repeat(97))) {
            assertThrows(IOException.class, () -> ReleaseDraft.save(root, key, 1, SHA, "", "demo"));
        }
        for (String invalid : List.of("", " ", "broken\ud800", "字".repeat(200000))) {
            assertThrows(IOException.class, () -> ReleaseDraft.save(root, "paper", 1, SHA, "", invalid));
        }
        assertThrows(IOException.class, () -> ReleaseDraft.save(root, "paper", 0, SHA, "", "demo"));
        assertThrows(IOException.class, () -> ReleaseDraft.read(root, "paper", 1, "bad"));
        Files.writeString(root.resolve("paper.json"), "{}");
        Path inside = root.resolve("private/player");
        assertThrows(IOException.class, () -> ReleaseDraft.save(inside, "paper", 1, SHA, "", "demo"));
        assertFalse(Files.exists(inside));
    }

    @Test void copyingAnIntactDraftToAnotherEditionCannotAssociateItWithThatEdition() throws IOException {
        ReleaseDraft.save(root, "paper", 1, SHA, "", "original");
        Path first = onlyDraft(root);
        ReleaseDraft.save(root, "paper", 2, SHA, "", "revision");
        try (var entries = Files.list(first.getParent())) {
            Path second = entries.filter(p -> p.toString().endsWith(".draft") && !p.equals(first))
                    .findFirst().orElseThrow();
            Files.write(second, Files.readAllBytes(first));
            assertThrows(IOException.class, () -> ReleaseDraft.read(root, "paper", 2, SHA));
            assertEquals("original", ReleaseDraft.read(root, "paper", 1, SHA));
        }
    }

    private static Path onlyDraft(Path profile) throws IOException {
        try (var entries = Files.list(profile.resolve("preprint-drafts"))) {
            return entries.filter(path -> path.toString().endsWith(".draft")).findFirst().orElseThrow();
        }
    }
}
