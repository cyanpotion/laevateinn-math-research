package com.xenoamess.cyan_potion.laevateinn.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SignedFilesTest {
    private static final String ID = "paper_7-test";
    private static final String SOURCE = "\\author{Sample Æ}\r\nSynthetic test only.\r\n";
    private static final byte[] PDF = "%PDF-synthetic fixture".getBytes(UTF_8);
    private static final byte[] OTHER = "%PDF-different fixture".getBytes(UTF_8);
    @TempDir Path root;

    private Path profile() {
        return root.resolve("private profile");
    }

    private Path save() throws IOException {
        return SignedFiles.save(profile(), ID, 2, SOURCE, PDF);
    }

    private Path locate() throws IOException {
        return SignedFiles.locate(profile(), ID, 2, SOURCE);
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static Set<String> names(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.map(p -> p.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    private static void privateAccess(Path entry) throws IOException {
        if (Files.getFileAttributeView(entry, PosixFileAttributeView.class) != null) {
            assertEquals(PosixFilePermissions.fromString(Files.isDirectory(entry) ? "rwx------" : "rw-------"),
                    Files.getPosixFilePermissions(entry));
        } else {
            var acl = Files.getFileAttributeView(entry, AclFileAttributeView.class);
            var owner = acl.getOwner();
            var allowed = acl.getAcl().stream().filter(e -> e.type() == AclEntryType.ALLOW).toList();
            assertFalse(allowed.isEmpty());
            assertTrue(allowed.stream().allMatch(e -> e.principal().equals(owner)));
        }
    }

    @Test void readOnlyLookupAndExactVersionedCopiesKeepTheOriginalBytesAndPrivateAccess() throws Exception {
        assertThrows(NoSuchFileException.class, this::locate);
        assertTrue(Files.notExists(profile()));
        var folder = save();
        String digest = sha(SOURCE.getBytes(UTF_8));
        assertEquals(profile().resolve("signed-copies/" + ID + "/v2-" + digest), folder);
        assertEquals(Set.of("signed-copies"), names(profile()));
        assertEquals(Set.of("main.tex", "main.pdf", "SHA256SUMS"), names(folder));
        for (var path : List.of(folder.getParent().getParent(), folder.getParent(), folder,
                folder.resolve("main.tex"), folder.resolve("main.pdf"), folder.resolve("SHA256SUMS"))) {
            privateAccess(path);
        }
        assertEquals(SOURCE, Files.readString(folder.resolve("main.tex")));
        assertArrayEquals(PDF, Files.readAllBytes(folder.resolve("main.pdf")));
        assertEquals(digest + "  main.tex\n" + sha(PDF) + "  main.pdf\n", Files.readString(folder.resolve("SHA256SUMS")));
        assertEquals(folder, locate());
        assertEquals(folder, save());
        assertThrows(IOException.class, () -> SignedFiles.save(profile(), ID, 2, SOURCE, OTHER));
        assertArrayEquals(PDF, Files.readAllBytes(folder.resolve("main.pdf")));
        assertThrows(NoSuchFileException.class, () -> SignedFiles.locate(profile(), ID, 3, SOURCE));
        assertNotEquals(folder, SignedFiles.save(profile(), ID, 3, SOURCE, OTHER));
        assertNotEquals(folder, SignedFiles.save(profile(), ID, 2, SOURCE + "new", OTHER));
        assertEquals(folder, locate());
    }

    private void rejectStoredCopy() {
        var missing = assertThrows(IOException.class, this::locate);
        assertFalse(missing instanceof NoSuchFileException);
        var ignored = assertThrows(IOException.class, this::save);
        for (var error : List.of(missing, ignored)) {
            assertNull(error.getCause());
            assertEquals(0, error.getSuppressed().length);
            assertFalse(error.getMessage().contains("private profile"));
            assertFalse(error.getMessage().contains(ID));
            assertFalse(error.getMessage().contains("Sample"));
        }
    }

    @Test void readsAndVerifiesBothFilesPastTheFormerSizeLimits() throws Exception {
        String source = "x".repeat(4 * 1024 * 1024) + "\r\n𝒜 " + SOURCE;
        byte[] pdf = Arrays.copyOf(PDF, 32 * 1024 * 1024 + 1);
        pdf[pdf.length - 1] = 1;
        Path folder = SignedFiles.save(profile(), ID, 2, source, pdf);
        Path file = folder.resolve("main.pdf");
        assertEquals(folder, SignedFiles.locate(profile(), ID, 2, source));
        assertEquals(folder, SignedFiles.save(profile(), ID, 2, source, pdf));
        assertEquals(sha(source.getBytes(UTF_8)) + "  main.tex\n" + sha(pdf) + "  main.pdf\n",
                Files.readString(folder.resolve("SHA256SUMS")));
        privateAccess(folder.resolve("main.tex"));
        privateAccess(file);

        pdf[pdf.length - 1] = 2;
        assertThrows(IOException.class, () -> SignedFiles.save(profile(), ID, 2, source, pdf));
        assertEquals(folder, SignedFiles.locate(profile(), ID, 2, source));
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            assertEquals(1, channel.write(ByteBuffer.wrap(new byte[]{2}), pdf.length - 1L));
        }
        assertThrows(IOException.class, () -> SignedFiles.locate(profile(), ID, 2, source));
        assertThrows(IOException.class, () -> SignedFiles.save(profile(), ID, 2, source, pdf));
    }

    @Test void evenAConsistentManifestCannotMakeAnEmptyPdfValid() throws Exception {
        var folder = save();
        Files.write(folder.resolve("main.pdf"), new byte[0]);
        Files.writeString(folder.resolve("SHA256SUMS"), sha(SOURCE.getBytes(UTF_8)) + "  main.tex\n"
                + sha(new byte[0]) + "  main.pdf\n");
        rejectStoredCopy();
    }

    @Test void partialChangedAndForeignContentsArePreservedWithoutRepairOrDisclosure() throws Exception {
        var folder = save();
        for (var name : names(folder)) {
            var file = folder.resolve(name);
            byte[] content = Files.readAllBytes(file);
            byte[] changed = content.clone();
            changed[0] ^= 1;
            Files.write(file, changed);
            rejectStoredCopy();
            assertArrayEquals(changed, Files.readAllBytes(file));
            Files.write(file, content);
        }
        Path marker = Files.writeString(folder.resolve("user-notes.txt"), "keep");
        rejectStoredCopy();
        assertEquals("keep", Files.readString(marker));
        Files.delete(marker);
        Files.delete(folder.resolve("SHA256SUMS"));
        rejectStoredCopy();
        assertTrue(Files.notExists(folder.resolve("SHA256SUMS")));
    }

    @Test void malformedIdsPathsAndEncodingNeverCreateAProfile() {
        for (var id : List.of("", "..", "../escape", "a/b", "a\\b", "C:foo", "COM1", "lpt0",
                "aux", "PRN", "con", "nul", "A.".repeat(3), "a".repeat(97), "a\0b")) {
            assertThrows(IOException.class, () -> SignedFiles.save(profile(), id, 2, SOURCE, PDF));
            assertThrows(IOException.class, () -> SignedFiles.locate(profile(), id, 2, SOURCE));
        }
        assertThrows(IOException.class, () -> SignedFiles.save(profile().resolve(".."), ID, 2, SOURCE, PDF));
        assertThrows(IOException.class, () -> SignedFiles.save(profile(), ID, 0, SOURCE, PDF));
        assertThrows(IOException.class, () -> SignedFiles.save(profile(), ID, 2, "\ud800", PDF));
        assertThrows(IOException.class, () -> SignedFiles.save(profile(), ID, 2, SOURCE, new byte[0]));
        assertTrue(Files.notExists(profile()));
    }

    @Test void everyExportedFileMustHaveExactlyOneLink() throws Exception {
        var folder = save();
        for (var name : names(folder)) {
            var file = folder.resolve(name);
            var alias = Files.createLink(root.resolve("alias"), file);
            rejectStoredCopy();
            assertTrue(Files.isSameFile(alias, file));
            Files.delete(alias);
            assertEquals(folder, locate());
        }
    }

    @Test void rejectsAnAliasedCategoryBeforeCreatingAnyPaperOutsideTheProfile() throws Exception {
        var outside = Files.createDirectory(root.resolve("external"));
        var alias = Files.createDirectory(profile()).resolve("signed-copies");
        if (java.io.File.separatorChar == '\\') {
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), outside.toString()).start();
            assertEquals(0, child.waitFor());
        } else {
            Files.createSymbolicLink(alias, outside);
        }
        try {
            rejectStoredCopy();
            assertTrue(names(outside).isEmpty());
        } finally {
            Files.delete(alias);
        }
    }

    @Test void anInterruptedWriteLeavesNoPartialCopyAndDoesNotConsumeTheInterrupt() throws Exception {
        var parent = Files.createDirectories(profile().resolve("signed-copies").resolve(ID));
        try {
            Thread.currentThread().interrupt();
            assertThrows(IOException.class, this::save);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertTrue(names(parent).isEmpty());
        assertThrows(NoSuchFileException.class, this::locate);
        assertEquals(save(), locate());
    }

    @Test void concurrentSavesAgreeOnOneCompleteWinnerAndRemoveOnlyTheirOwnTemporaryFiles() throws Exception {
        var parent = Files.createDirectories(profile().resolve("signed-copies").resolve(ID));
        var unrelated = Files.createDirectory(parent.resolve(".signed-foreign"));
        Files.writeString(unrelated.resolve("main.tex"), "keep");
        var start = new CyclicBarrier(6);
        var results = new ArrayList<Future<Boolean>>();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < start.getParties(); i++) {
                byte[] payload = i % 2 == 0 ? PDF : OTHER;
                results.add(threads.submit(() -> {
                    start.await(20, TimeUnit.SECONDS);
                    try {
                        SignedFiles.save(profile(), ID, 2, SOURCE, payload);
                        return true;
                    } catch (IOException conflict) {
                        return false;
                    }
                }));
            }
            results.getFirst().get(30, TimeUnit.SECONDS);
            var folder = locate();
            var winner = Files.readAllBytes(folder.resolve("main.pdf"));
            for (int i = 0; i < results.size(); i++) {
                assertEquals(Arrays.equals(i % 2 == 0 ? PDF : OTHER, winner), results.get(i).get(30, TimeUnit.SECONDS));
            }
            assertEquals(Set.of(".signed-foreign", folder.getFileName().toString()), names(parent));
            assertEquals("keep", Files.readString(unrelated.resolve("main.tex")));
        }
    }
}
