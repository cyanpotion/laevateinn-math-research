package com.xenoamess.cyan_potion.laevateinn.recovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProfileFilesTest {
    @TempDir Path temp;

    private Path profile() { return temp.resolve("个人档案 æ"); }

    @Test void checksAbsoluteCanonicalPathsAndEnforcesByteLimits() throws Exception {
        Path file = Files.writeString(temp.resolve("one"), "字");
        assertTrue(RecoveryFiles.attributes(file).isRegularFile());
        assertArrayEquals("字".getBytes(UTF_8), RecoveryFiles.read(file, 3));
        assertArrayEquals("字".getBytes(UTF_8), RecoveryFiles.read(file, Integer.MAX_VALUE));
        assertThrows(IOException.class, () -> RecoveryFiles.read(file, 2));
        assertThrows(IOException.class, () -> RecoveryFiles.read(file, -1));
        assertThrows(IOException.class, () -> RecoveryFiles.read(temp, 4096));
        assertThrows(IOException.class, () -> RecoveryFiles.attributes(null));
        assertThrows(IOException.class, () -> RecoveryFiles.attributes(Path.of("one")));
        assertThrows(IOException.class, () -> RecoveryFiles.attributes(temp.resolve("child/../one")));
        assertThrows(IOException.class, () -> RecoveryFiles.read(temp.resolve("./one"), 3));
        assertThrows(NoSuchFileException.class, () -> RecoveryFiles.read(temp.resolve("missing"), 1));
    }

    @Test void fileAndDirectoryKeysSurviveRenamesButNotReplacement() throws Exception {
        Path folder = Files.createDirectory(profile());
        Path file = Files.writeString(folder.resolve("notes"), "first");
        Object directoryKey = RecoveryFiles.fileKey(folder);
        Object fileKey = RecoveryFiles.fileKey(file);
        assertNotNull(directoryKey);
        assertNotNull(fileKey);
        assertNotEquals(directoryKey, fileKey);
        assertThrows(IOException.class, () -> RecoveryFiles.directoryKey(file));
        Files.writeString(file, "second");
        assertEquals(fileKey, RecoveryFiles.fileKey(file));
        Path saved = Files.move(folder, temp.resolve("original"));
        assertEquals(directoryKey, RecoveryFiles.fileKey(saved));
        assertEquals(fileKey, RecoveryFiles.fileKey(saved.resolve("notes")));
        assertThrows(NoSuchFileException.class, () -> RecoveryFiles.fileKey(file));
        Files.createDirectory(folder);
        Files.copy(saved.resolve("notes"), file);
        assertNotEquals(directoryKey, RecoveryFiles.fileKey(folder));
        assertNotEquals(fileKey, RecoveryFiles.fileKey(file));
        assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(saved.resolve("notes")));
    }

    @Test void rejectsTraversalDevicesAlternateStreamsAndOtherAmbiguousNamesBeforeCreatingDirectories() {
        for (String part : List.of("", ".", "..", "aux", "CON.txt", "com1", "LPT9.bin", "nul",
                "foo/", "x:y", "a\\b", "a/b", "/tmp", "a.", ".profile.lock", "a..b", "a ", "A".repeat(129))) {
            assertThrows(IOException.class, () -> ProfileFiles.write(profile(), part, "p", new byte[1]), part);
            assertThrows(IOException.class, () -> ProfileFiles.write(profile(), "d", part, new byte[1]), part);
            assertThrows(IOException.class, () -> ProfileFiles.read(profile(), "d", part, 1), part);
        }
        assertThrows(IOException.class, () -> ProfileFiles.write(temp.resolve("child/../test"), "ok", "p", new byte[1]));
        assertThrows(IOException.class, () -> ProfileFiles.write(Path.of("test"), "ok", "p", new byte[1]));
        assertThrows(IOException.class, () -> ProfileFiles.write(profile(), "ok", "p", new byte[16 * 1024 * 1024 + 1]));
        assertTrue(Files.notExists(profile()));
    }

    @Test void replacesCompleteRecordsAndLeavesPriorContentsOnFailure() throws Exception {
        assertTrue(ProfileFiles.read(profile(), "journal", "p.json", 4).isEmpty());
        assertTrue(Files.notExists(profile()));
        ProfileFiles.write(profile(), "journal", "p.json", new byte[0]);
        Path file = profile().resolve("journal/p.json");
        assertEquals(0, RecoveryFiles.read(file, 0).length);
        ProfileFiles.write(profile(), "journal", "p.json", "v1".getBytes(UTF_8));
        assertThrows(IOException.class, () -> ProfileFiles.read(profile(), "journal", "p.json", 1));
        assertThrows(IOException.class, () -> ProfileFiles.update(profile(), "journal", "p.json", old -> {
            old.orElseThrow()[0] = 'x';
            throw new IOException("abort");
        }));
        assertEquals("v1", Files.readString(file));
        assertThrows(IOException.class, () -> ProfileFiles.update(profile(), "journal", "p.json", old -> {
            Files.writeString(file, "external");
            return new byte[]{0};
        }));
        assertEquals("external", Files.readString(file));
        try (var entries = Files.list(file.getParent())) {
            assertFalse(entries.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test void completeLessonDraftsKeepTheExistingNamesAndOrdinaryProfileLimit() throws IOException {
        String digest = "ab".repeat(32);
        String file = digest + ".txt";
        assertTrue(ProfileFiles.readLessonDraft(profile(), file).isEmpty());
        for (String bad : List.of("", digest, digest + ".json", "A".repeat(64) + ".txt", "../" + file)) {
            assertThrows(IOException.class, () -> ProfileFiles.readLessonDraft(profile(), bad));
            assertThrows(IOException.class, () -> ProfileFiles.updateLessonDraft(profile(), bad, old -> fail()));
        }
        assertTrue(Files.notExists(profile()));
        ProfileFiles.write(profile(), "lesson-drafts", file, new byte[]{1});
        int ordinary = 16 * 1024 * 1024;
        byte[] draft = new byte[ordinary + 1];
        draft[ordinary] = 7;
        ProfileFiles.updateLessonDraft(profile(), file, old -> {
            assertArrayEquals(new byte[]{1}, old.orElseThrow());
            return draft;
        });
        assertArrayEquals(draft, ProfileFiles.readLessonDraft(profile(), file).orElseThrow());
        assertThrows(IOException.class, () -> ProfileFiles.read(profile(), "lesson-drafts", file, ordinary));
        assertThrows(IOException.class, () -> ProfileFiles.readFormalization(profile(), "lesson-drafts", file));
        Files.createLink(temp.resolve("alias"), profile().resolve("lesson-drafts").resolve(file));
        assertThrows(IOException.class, () -> ProfileFiles.readLessonDraft(profile(), file));
        assertThrows(IOException.class, () -> ProfileFiles.updateLessonDraft(profile(), file, old -> fail()));
    }

    @Test void largeRevisionCandidatesStayBoundToCanonicalFilesInTheirOwnCategory() throws IOException {
        String digest = "ab".repeat(32);
        String file = digest + ".bin";
        assertTrue(ProfileFiles.readRevisionCandidate(profile(), file).isEmpty());
        for (String bad : List.of("", digest, digest + ".txt", "A".repeat(64) + ".bin", "../" + file)) {
            assertThrows(IOException.class, () -> ProfileFiles.readRevisionCandidate(profile(), bad));
            assertThrows(IOException.class, () -> ProfileFiles.updateRevisionCandidate(profile(), bad, old -> fail()));
        }
        assertTrue(Files.notExists(profile()));
        ProfileFiles.write(profile(), "revision-recovery", file, new byte[]{1});
        int ordinary = 16 * 1024 * 1024;
        byte[] draft = new byte[ordinary + 1];
        draft[ordinary] = 7;
        ProfileFiles.updateRevisionCandidate(profile(), file, old -> {
            assertArrayEquals(new byte[]{1}, old.orElseThrow());
            return draft;
        });
        assertArrayEquals(draft, ProfileFiles.readRevisionCandidate(profile(), file).orElseThrow());
        assertThrows(IOException.class, () -> ProfileFiles.read(profile(), "revision-recovery", file, ordinary));
        assertThrows(IOException.class, () -> ProfileFiles.readFormalization(profile(), "revision-recovery", file));
        Files.createLink(temp.resolve("alias"), profile().resolve("revision-recovery").resolve(file));
        assertThrows(IOException.class, () -> ProfileFiles.readRevisionCandidate(profile(), file));
        assertThrows(IOException.class, () -> ProfileFiles.updateRevisionCandidate(profile(), file, old -> fail()));
    }

    @Test void coverLettersRequireCanonicalEditionAndDigestAndProtectTheSavedText() throws IOException {
        String suffix = "-" + "ab".repeat(32) + ".txt";
        String file = "v1" + suffix;
        assertTrue(ProfileFiles.readCoverLetter(profile(), file).isEmpty());
        for (String bad : List.of("v0" + suffix, "v01" + suffix, "v2147483648" + suffix,
                "v1-abc.txt", file.toUpperCase(java.util.Locale.ROOT), "../" + file)) {
            assertThrows(IOException.class, () -> ProfileFiles.readCoverLetter(profile(), bad));
            assertThrows(IOException.class, () -> ProfileFiles.updateCoverLetter(profile(), bad, old -> fail()));
        }
        assertTrue(Files.notExists(profile()));
        ProfileFiles.write(profile(), "letters", file, new byte[]{1});
        byte[] body = new byte[16 * 1024 * 1024 + 1];
        body[body.length - 1] = 'Z';
        ProfileFiles.updateCoverLetter(profile(), file, old -> {
            assertArrayEquals(new byte[]{1}, old.orElseThrow());
            return body;
        });
        assertArrayEquals(body, ProfileFiles.readCoverLetter(profile(), file).orElseThrow());
        assertThrows(IOException.class, () -> ProfileFiles.write(profile(), "letters", file, new byte[]{2}));
        Files.createLink(temp.resolve("alias"), profile().resolve("letters").resolve(file));
        assertThrows(IOException.class, () -> ProfileFiles.readCoverLetter(profile(), file));
        assertThrows(IOException.class, () -> ProfileFiles.updateCoverLetter(profile(), file, old -> fail()));
    }

    @Test void completeTopicHistoryUsesOnlyTheOriginalRecordAndRejectsLinks() throws IOException {
        assertTrue(ProfileFiles.readPastShelves(profile()).isEmpty());
        assertTrue(Files.notExists(profile()));
        ProfileFiles.write(profile(), "topic-history", "known-v1.sha256", new byte[]{1});
        ProfileFiles.updatePastShelves(profile(), old -> {
            assertArrayEquals(new byte[]{1}, old.orElseThrow());
            return new byte[]{1, 2};
        });
        assertArrayEquals(new byte[]{1, 2}, ProfileFiles.readPastShelves(profile()).orElseThrow());
        Path file = profile().resolve("topic-history/known-v1.sha256");
        Files.createLink(temp.resolve("alias"), file);
        assertThrows(IOException.class, () -> ProfileFiles.readPastShelves(profile()));
        assertThrows(IOException.class, () -> ProfileFiles.updatePastShelves(profile(), old -> fail()));
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(file));
    }

    @Test void completeCitationTablesUseOnlyTheExistingReferenceDeskNames() throws IOException {
        String digest = "ab".repeat(32);
        String file = digest + ".txt";
        for (String invalid : List.of("", digest, digest + ".json", "A".repeat(64) + ".txt", "../" + file, "." + file)) {
            assertThrows(IOException.class, () -> ProfileFiles.readReferenceDesk(profile(), invalid));
            assertThrows(IOException.class, () -> ProfileFiles.updateReferenceDesk(profile(), invalid, old -> fail()));
        }
        assertTrue(ProfileFiles.readReferenceDesk(profile(), file).isEmpty());
        assertTrue(Files.notExists(profile()));
        ProfileFiles.write(profile(), "reference-desk", file, new byte[]{1});
        ProfileFiles.updateReferenceDesk(profile(), file, old -> new byte[]{old.orElseThrow()[0], 2});
        assertArrayEquals(new byte[]{1, 2}, ProfileFiles.read(profile(), "reference-desk", file, 2).orElseThrow());
    }

    @Test void deskRecordsKeepDistinctCategoriesAndUseOnlyCanonicalKeys() throws IOException {
        String scope = "1a".repeat(32);
        for (String invalid : List.of("", "../" + scope, scope + ".tsv", "A".repeat(64))) {
            assertThrows(IOException.class, () -> ProfileFiles.readDeskResume(profile(), invalid));
            assertThrows(IOException.class, () -> ProfileFiles.updateDeskTimes(profile(), invalid, old -> fail()));
            assertThrows(IOException.class, () -> ProfileFiles.readDeskActivity(profile(), invalid));
        }
        assertTrue(Files.notExists(profile()));
        byte[] large = new byte[16 * 1024 * 1024 + 1];
        large[large.length - 1] = 1;
        ProfileFiles.updateDeskResume(profile(), scope, old -> large);
        ProfileFiles.updateDeskTimes(profile(), scope, old -> new byte[]{2});
        ProfileFiles.updateDeskActivity(profile(), scope, old -> new byte[]{3});
        assertArrayEquals(large, ProfileFiles.readDeskResume(profile(), scope).orElseThrow());
        assertArrayEquals(new byte[]{2}, ProfileFiles.readDeskTimes(profile(), scope).orElseThrow());
        assertArrayEquals(new byte[]{3}, ProfileFiles.readDeskActivity(profile(), scope).orElseThrow());
    }

    @Test void queueAccessUsesOnlyTheExactLegacyFilenameAndTheSameSafeRecordChecks() throws IOException {
        String scope = "1a".repeat(32);
        for (String invalid : List.of("", "a", "A".repeat(64), "a".repeat(65), "../" + scope, scope + ".txt")) {
            assertThrows(IOException.class, () -> ProfileFiles.readTopicQueue(profile(), invalid));
            assertThrows(IOException.class, () -> ProfileFiles.updateTopicQueue(profile(), invalid, old -> fail()));
        }
        assertTrue(ProfileFiles.readTopicQueue(profile(), scope).isEmpty());
        assertTrue(Files.notExists(profile()));
        String name = "queue-" + scope + ".txt";
        ProfileFiles.write(profile(), "topic-queues", name, new byte[]{1});
        assertArrayEquals(new byte[]{1}, ProfileFiles.readTopicQueue(profile(), scope).orElseThrow());
        ProfileFiles.updateTopicQueue(profile(), scope, old -> new byte[]{old.orElseThrow()[0], 2});
        assertArrayEquals(new byte[]{1, 2}, ProfileFiles.read(profile(), "topic-queues", name, 2).orElseThrow());
        assertThrows(IOException.class, () -> ProfileFiles.readFormalization(profile(), "topic-queues", name));
        var file = profile().resolve("topic-queues").resolve(name);
        Files.createLink(temp.resolve("alias"), file);
        assertThrows(IOException.class, () -> ProfileFiles.readTopicQueue(profile(), scope));
        assertThrows(IOException.class, () -> ProfileFiles.updateTopicQueue(profile(), scope, old -> fail()));
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(file));
    }

    @Test void refusingHardLinksIncludesLockFileAndNewLinksDuringAnEdit() throws Exception {
        Path other = Files.writeString(temp.resolve("elsewhere"), "do not overwrite");
        Path directory = Files.createDirectories(profile().resolve("journal"));
        Path file = directory.resolve("paper.json");
        Files.createLink(file, other);
        assertThrows(IOException.class, () -> RecoveryFiles.fileKey(file));
        assertThrows(IOException.class, () -> RecoveryFiles.read(file, 100));
        assertThrows(IOException.class, () -> ProfileFiles.read(profile(), "journal", "paper.json", 100));
        assertThrows(IOException.class, () -> ProfileFiles.write(profile(), "journal", "paper.json", new byte[0]));
        Files.delete(file);
        assertThrows(IOException.class, () -> ProfileFiles.update(profile(), "journal", "paper.json", old -> {
            Files.createLink(file, other);
            return new byte[0];
        }));
        assertTrue(Files.isSameFile(other, file));
        Path otherLock = Files.createFile(temp.resolve("lock"));
        Path lock = directory.resolve(".profile.lock");
        Files.delete(lock);
        Files.createLink(lock, otherLock);
        assertThrows(IOException.class, () -> ProfileFiles.write(profile(), "journal", "new.json", new byte[0]));
        assertEquals("do not overwrite", Files.readString(other));
        assertTrue(Files.notExists(directory.resolve("new.json")));
    }

    @Test void redirectedCategoryIsRefusedEvenIfTheRecordDoesNotExist() throws Exception {
        Path outside = Files.createDirectory(temp.resolve("external"));
        Path alias = Files.createDirectory(profile()).resolve("journal");
        if (java.io.File.separatorChar == '\\') {
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), outside.toString()).start();
            assertEquals(0, child.waitFor());
        } else {
            Files.createSymbolicLink(alias, outside);
        }
        try {
            assertThrows(IOException.class, () -> RecoveryFiles.fileKey(alias));
            assertThrows(IOException.class, () -> RecoveryFiles.attributes(alias.resolve("no-file")));
            assertThrows(IOException.class, () -> ProfileFiles.read(profile(), "journal", "one", 42));
            assertThrows(IOException.class, () -> ProfileFiles.write(profile(), "journal", "one", new byte[0]));
            try (var files = Files.list(outside)) {
                assertTrue(files.findAny().isEmpty());
            }
        } finally {
            Files.delete(alias);
        }
    }

    @Test void overlappingUpdatesNeverLoseAnIncrementOrExposeAPartialRecord() throws Exception {
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(6)) {
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < 6; i++) {
                String category = i < 4 ? "goals" : "archive";
                futures.add(workers.submit(() -> {
                    start.await();
                    for (int j = 0; j < 4; j++) {
                        ProfileFiles.update(profile(), category, "count", prior -> {
                            int count = prior.map(bytes -> Integer.parseInt(new String(bytes, UTF_8))).orElse(0);
                            return Integer.toString(count + 1).getBytes(UTF_8);
                        });
                        var bytes = ProfileFiles.read(profile(), category, "count", 8).orElseThrow();
                        assertTrue(Integer.parseInt(new String(bytes, UTF_8)) > 0);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var task : futures) task.get(45, TimeUnit.SECONDS);
        }
        assertEquals("16", Files.readString(profile().resolve("goals/count")));
        assertEquals("8", Files.readString(profile().resolve("archive/count")));
    }
}
