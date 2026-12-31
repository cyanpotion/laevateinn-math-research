package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class ProjectDeskRecordsTest {
    private static final String ID = "Paper-1";
    private static final Instant FIRST = Instant.parse("2026-11-04T12:34:56.123456789Z");
    @TempDir Path home;
    private Path profile, collection;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("玩家");
        collection = Files.createDirectory(home.resolve("论文集"));
    }

    private static Path paper(Path directory, String id) throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("paper.json"),
                "{\"schema\":1,\"paper_id\":\"" + id + "\",\"title\":\"Same title\",\"versions\":[]}");
        return directory;
    }

    private Path project() throws IOException {
        return paper(collection.resolve("paper-" + ID), ID);
    }

    private static Path record(Path root, String category) throws IOException {
        try (var files = Files.list(root.resolve(category))) {
            var records = files.filter(path -> path.toString().endsWith(".tsv")).toList();
            assertEquals(1, records.size());
            return records.getFirst();
        }
    }

    private StudioDeskActivity open() { return new StudioDeskActivity(profile, collection, ID); }

    private static List<String> texts(StudioDeskActivity log) {
        return log.merge(List.of()).stream().map(StudioDeskEntries.Entry::text).toList();
    }

    private void initialRecords() throws IOException {
        StudioDeskTimes.record(profile, collection, ID, "one", FIRST);
        var log = open();
        try (log) { log.add(0, 1, "核对定义"); }
        assertFalse(log.failed());
    }

    @Test void firstRealEditsInheritExactlyOnceAndLeaveTheLegacyProfileIntact() throws IOException {
        initialRecords();
        var oldTimes = record(profile, "desk-times");
        var oldActivity = record(profile, "desk-activity");
        byte[] times = Files.readAllBytes(oldTimes), activity = Files.readAllBytes(oldActivity);
        Path root = project().resolve("private/desk");
        var other = home.resolve("另一账号");
        assertEquals(Map.of("one", FIRST), StudioDeskTimes.read(profile, collection, ID));
        assertTrue(StudioDeskTimes.read(other, collection, ID).isEmpty());
        try (var unrelated = new StudioDeskActivity(other, collection, ID)) {
            assertFalse(unrelated.failed());
            assertTrue(unrelated.times().isEmpty());
        }

        var first = open();
        var second = open();
        var original = first.times();
        try (first; second) {
            assertEquals(List.of("核对定义"), texts(first));
            assertEquals(original, second.times());
            assertEquals(1, original.size());
            assertThrows(UnsupportedOperationException.class, original::clear);
            assertFalse(Files.exists(root));
            StudioDeskTimes.record(profile, collection, ID, "one", FIRST.plusSeconds(1));
            assertEquals(Map.of("one", FIRST), StudioDeskTimes.read(other, collection, ID));
            first.add(1, 1, "核对条件");
            second.add(2, 1, "核对结论");
        }
        assertFalse(first.failed());
        assertFalse(second.failed());
        assertEquals(1, original.size());
        try (var reopened = new StudioDeskActivity(other, collection, ID)) {
            assertFalse(reopened.failed());
            assertEquals(List.of("核对定义", "核对条件", "核对结论"), texts(reopened));
            assertEquals(3, reopened.times().size());
            assertTrue(reopened.times().entrySet().containsAll(original.entrySet()));
        }
        assertTrue(Files.readString(record(root, "desk-times")).startsWith("v2\t"));
        assertTrue(Files.readString(record(root, "desk-activity")).startsWith("v2\t"));
        assertArrayEquals(times, Files.readAllBytes(oldTimes));
        assertArrayEquals(activity, Files.readAllBytes(oldActivity));
        assertFalse(Files.exists(other));
    }

    @Test void copyingThePaperUnderAnotherNameKeepsTheHistoryAndFutureWritesIndependent() throws IOException {
        Path source = project();
        initialRecords();
        assertFalse(Files.exists(profile));
        Path shelf = Files.createDirectory(home.resolve("复制后的论文集"));
        Path copy = Files.createDirectory(shelf.resolve("重命名的论文"));
        Files.copy(source.resolve("paper.json"), copy.resolve("paper.json"));
        for (String category : List.of("desk-times", "desk-activity")) {
            var file = record(source.resolve("private/desk"), category);
            Files.copy(file, Files.createDirectories(copy.resolve("private/desk").resolve(category))
                    .resolve(file.getFileName()));
        }
        Path other = home.resolve("新玩家");
        StudioDeskTimes.record(other, shelf, ID, "two", FIRST.plusNanos(1));
        assertEquals(Map.of("one", FIRST, "two", FIRST.plusNanos(1)), StudioDeskTimes.read(other, shelf, ID));
        assertEquals(Map.of("one", FIRST), StudioDeskTimes.read(profile, collection, ID));
        try (var copied = new StudioDeskActivity(other, shelf, ID); var sourceLog = open()) {
            assertEquals(sourceLog.times(), copied.times());
            assertEquals(List.of("核对定义"), texts(copied));
            copied.add(1, 1, "仅新副本");
        }
        try (var copied = new StudioDeskActivity(other, shelf, ID); var sourceLog = open()) {
            assertEquals(List.of("核对定义", "仅新副本"), texts(copied));
            assertEquals(List.of("核对定义"), texts(sourceLog));
        }
        assertFalse(Files.exists(other));
        assertFalse(Files.exists(profile));
    }

    @Test void adoptionDoesNotCreateAnEmptyArchiveAndOnlyTransfersMissingKinds() throws IOException {
        ProjectDeskRecords.adopt(profile, collection, ID);
        assertFalse(Files.exists(profile));
        Path paper = project();
        var store = new PaperStore(collection);
        assertFalse(ProjectDeskRecords.pendingAdoption(profile, collection, store.open(ID)));
        ProjectDeskRecords.adopt(profile, collection, ID);
        assertFalse(Files.exists(paper.resolve("private")));
        assertFalse(Files.exists(profile));

        // Seed just the old timestamps for another real project.
        String other = "Other";
        StudioDeskTimes.record(profile, collection, other, "one", FIRST);
        ProjectDeskRecords.adopt(profile, collection, other);
        Path folder = paper(collection.resolve("paper-" + other), other);
        var snapshot = store.open(other);
        assertTrue(ProjectDeskRecords.pendingAdoption(profile, collection, snapshot));
        assertFalse(ProjectDeskRecords.pendingAdoption(home.resolve("另一账号"), collection, snapshot));
        assertThrows(IOException.class, () -> ProjectDeskRecords.pendingAdoption(profile, home, snapshot));
        assertFalse(Files.exists(folder.resolve("private")));
        ProjectDeskRecords.adopt(profile, collection, other);
        assertFalse(ProjectDeskRecords.pendingAdoption(profile, collection, snapshot));
        assertEquals(Map.of("one", FIRST), StudioDeskTimes.read(home.resolve("新账号"), collection, other));
        assertFalse(Files.exists(folder.resolve("private/desk/desk-activity")));
        assertFalse(Files.exists(profile.resolve("desk-activity")));
    }

    @Test void adoptionVerifiesBothOriginalsBeforeWritingAndNeverReplacesANewerProjectRecord() throws IOException {
        initialRecords();
        var times = record(profile, "desk-times");
        var activity = record(profile, "desk-activity");
        byte[] timestamps = Files.readAllBytes(times), log = Files.readAllBytes(activity);
        var root = project().resolve("private/desk");
        Files.writeString(activity, "broken");
        assertThrows(IOException.class, () -> ProjectDeskRecords.adopt(profile, collection, ID));
        assertFalse(Files.exists(root));
        assertEquals("broken", Files.readString(activity));
        Files.write(activity, log);
        ProjectDeskRecords.adopt(profile, collection, ID);
        assertArrayEquals(timestamps, Files.readAllBytes(times));
        assertArrayEquals(log, Files.readAllBytes(activity));

        Path other = home.resolve("新账号");
        StudioDeskTimes.record(other, collection, ID, "two", FIRST.plusSeconds(1));
        try (var logbook = new StudioDeskActivity(other, collection, ID)) {
            assertEquals(List.of("核对定义"), texts(logbook));
            logbook.add(1, 1, "新增进度");
        }
        var projectTimes = record(root, "desk-times");
        var projectActivity = record(root, "desk-activity");
        byte[] savedTimes = Files.readAllBytes(projectTimes), savedActivity = Files.readAllBytes(projectActivity);
        Files.writeString(times, "obsolete");
        Files.writeString(activity, "obsolete");
        ProjectDeskRecords.adopt(profile, collection, ID);
        assertArrayEquals(savedTimes, Files.readAllBytes(projectTimes));
        assertArrayEquals(savedActivity, Files.readAllBytes(projectActivity));
        assertEquals(Map.of("one", FIRST, "two", FIRST.plusSeconds(1)), StudioDeskTimes.read(profile, collection, ID));
        try (var logbook = open()) { assertEquals(List.of("核对定义", "新增进度"), texts(logbook)); }
        assertFalse(Files.exists(other));
    }

    @Test void aCorruptOrForeignLegacyRecordCannotSeedTheProject() throws IOException {
        initialRecords();
        Path root = project().resolve("private/desk");
        var other = home.resolve("另一账号");
        for (String category : List.of("desk-times", "desk-activity")) {
            String key = StudioDeskTimes.scope(other, collection, ID, category);
            Files.copy(record(profile, category), Files.createDirectories(other.resolve(category)).resolve(key + ".tsv"));
        }
        assertThrows(IOException.class, () -> StudioDeskTimes.read(other, collection, ID));
        assertThrows(IOException.class, () -> StudioDeskTimes.record(other, collection, ID, "next", FIRST));
        try (var log = new StudioDeskActivity(other, collection, ID)) {
            assertTrue(log.failed());
            assertTrue(log.times().isEmpty());
        }
        if (Files.exists(root)) {
            try (var files = Files.walk(root)) {
                assertFalse(files.anyMatch(path -> path.toString().endsWith(".tsv")));
            }
        }
        assertEquals(Map.of("one", FIRST), StudioDeskTimes.read(profile, collection, ID));
    }

    @Test void aProjectRecordCannotBeSubstitutedForOneWithAnotherPaperId() throws IOException {
        Path first = project().resolve("private/desk");
        initialRecords();
        String otherId = "Paper-2";
        Path second = paper(collection.resolve("paper-" + otherId), otherId).resolve("private/desk");
        StudioDeskTimes.record(profile, collection, otherId, "two", FIRST);
        try (var log = new StudioDeskActivity(profile, collection, otherId)) {
            log.add(0, 1, "另一篇");
        }
        for (String category : List.of("desk-times", "desk-activity")) {
            Files.write(record(first, category), Files.readAllBytes(record(second, category)));
        }
        assertThrows(IOException.class, () -> StudioDeskTimes.read(profile, collection, ID));
        assertThrows(IOException.class, () -> StudioDeskTimes.record(profile, collection, ID, "next", FIRST));
        try (var log = open()) {
            assertTrue(log.failed());
            assertTrue(log.times().isEmpty());
        }
        assertFalse(Files.exists(profile));
    }

    @Test void anOpenWriterCannotFollowAReplacementAndAmbiguousProjectsNeverFallBack() throws IOException {
        Path first = project();
        var log = open();
        try (log) {
            Files.move(first, home.resolve("移出"));
            project();
            log.add(0, 1, "原工作副本的进度");
        }
        assertTrue(log.failed());
        assertFalse(Files.exists(first.resolve("private/desk")));
        paper(collection.resolve("同编号副本"), ID);
        assertThrows(IOException.class, () -> StudioDeskTimes.record(profile, collection, ID, "next", FIRST));
        try (var duplicate = open()) { assertTrue(duplicate.failed()); }
        assertFalse(Files.exists(profile));
    }

    @Test void anIncompleteOrMismatchedProjectDoesNotBecomeAProfileOnlyPaper() throws IOException {
        Path folder = Files.createDirectory(collection.resolve("paper-" + ID));
        assertThrows(IOException.class, () -> StudioDeskTimes.record(profile, collection, ID, "next", FIRST));
        paper(folder, "Wrong-ID");
        assertThrows(IOException.class, () -> StudioDeskTimes.record(profile, collection, ID, "next", FIRST));
        try (var log = open()) { assertTrue(log.failed()); }
        assertFalse(Files.exists(profile));
        assertFalse(Files.exists(folder.resolve("private")));
    }

    @Test void hardLinksCannotRedirectTheProjectManifestOrItsDeskRecords() throws IOException {
        Path paper = project();
        initialRecords();
        for (String category : List.of("desk-times", "desk-activity")) {
            Files.createLink(home.resolve(category), record(paper.resolve("private/desk"), category));
        }
        assertThrows(IOException.class, () -> StudioDeskTimes.record(profile, collection, ID, "next", FIRST));
        try (var log = open()) { assertTrue(log.failed()); }
        Path other = paper(collection.resolve("paper-Other"), "Other");
        Files.createLink(home.resolve("alias.json"), other.resolve("paper.json"));
        assertThrows(IOException.class, () -> StudioDeskTimes.record(profile, collection, "Other", "next", FIRST));
        assertFalse(Files.exists(other.resolve("private")));
        assertFalse(Files.exists(profile));
    }
}
