package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionPackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SubmissionHistoryTest {
    private static final String PAPER = "paper-Old_Id";
    private static final String PRIVATE = "  私人回信🚀\r\n\t\"private note\"  \n";
    @TempDir Path temp;
    private Path home;
    private Path shelf;

    @BeforeEach void setup() throws IOException {
        home = Files.createDirectory(temp.resolve("安装 目录"));
        shelf = Files.createDirectory(home.resolve("researches"));
    }

    @Test void aFreshJvmReadsAndExtendsTheSameHistoryAcrossEditions() throws Exception {
        Log empty = read(home, shelf, PAPER);
        assertNull(empty.head());
        assertEquals(0, empty.size());
        assertTrue(empty.directory().endsWith(".workspace-state/submissions"));
        var first = append(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE);
        assertNotNull(first.head());
        assertEquals(first.entries().getFirst().id(), first.head());
        assertNotNull(first.entries().getFirst().time());
        assertFalse(first.toString().contains("private"));
        assertFalse(first.toString().contains(home.toString()));
        assertFalse(first.entries().getFirst().toString().contains("private"));
        assertThrows(UnsupportedOperationException.class, () -> first.entries().clear());
        var second = append(home, shelf, PAPER, first.head(), 1, "CODEX", "Proposal");
        assertEquals(1, first.size());
        assertNotEquals(first.head(), second.head());
        var preprint = appendPreprint(home, shelf, PAPER, null, 1, "DRAFT", PRIVATE);
        assertTrue(preprint.directory().endsWith(".workspace-state/preprints"));

        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        var builder = new ProcessBuilder(java.toString(), "--enable-native-access=ALL-UNNAMED",
                "-Djava.io.tmpdir=" + temp, "-Duser.home=" + temp, "-Djava.awt.headless=true",
                Writer.class.getName(), home.toUri().toASCIIString(),
                second.head().toString(), preprint.head().toString());
        builder.environment().put("CLASSPATH", cp);
        for (var variable : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR"))
            builder.environment().put(variable, temp.toString());
        var process = builder.start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }

        var ready = read(home, shelf, PAPER);
        assertEquals(second.entries(), ready.entries().subList(0, 2));
        assertEquals(2, ready.entries().getLast().edition());
        var result = append(home, shelf, PAPER, ready.head(), 2, "RECEIPT", "Result\n");
        assertEquals(List.of("PLAYER", "CODEX", "ACTION_READY", "RECEIPT"),
                result.entries().stream().map(Entry::kind).toList());
        assertEquals(PRIVATE, result.entries().getFirst().text());
        assertEquals(result, read(home, shelf, PAPER));
        assertTrue(Files.readString(result.directory().resolve("history.json")).contains("私人回信"));
        var resumed = readPreprints(home, shelf, PAPER);
        assertEquals(2, resumed.size());
        assertEquals(preprint.entries().getFirst(), resumed.entries().getFirst());
        assertEquals("APPROVED", resumed.entries().getLast().kind());
        assertEquals(2, resumed.entries().getLast().edition());
    }

    public static class Writer {
        public static void main(String[] args) throws IOException {
            var game = Path.of(URI.create(args[0]));
            var shelf = game.resolve("researches");
            var old = read(game, shelf, PAPER);
            if (!PRIVATE.equals(old.entries().getFirst().text())) throw new IOException();
            append(game, shelf, PAPER, UUID.fromString(args[1]), 2, "ACTION_READY", "Ready");
            appendPreprint(game, shelf, PAPER, UUID.fromString(args[2]), 2, "APPROVED", "Approved");
        }
    }

    @Test void steeringAndPublicationEventsKeepIndependentHeadsAndVerbatimText() throws IOException {
        var journal = read(home, shelf, PAPER);
        var preprint = readPreprints(home, shelf, PAPER);
        var steering = List.of("PLAYER", "STEERING", "STEERED", "STEERING", "STEER_FAILED", "INTERRUPTED", "CODEX");
        for (String kind : steering) {
            journal = append(home, shelf, PAPER, journal.head(), 1, kind, "journal " + PRIVATE);
            preprint = appendPreprint(home, shelf, PAPER, preprint.head(), 1, kind, PRIVATE);
        }
        var stale = preprint.head();
        var publication = List.of("DRAFT", "APPROVED", "PUBLISH", "RESULT");
        for (String kind : publication)
            preprint = appendPreprint(home, shelf, PAPER, preprint.head(), 2, kind, PRIVATE);
        var journalHead = journal.head();
        for (var head : List.of(stale, journalHead))
            assertThrows(IOException.class, () -> appendPreprint(home, shelf, PAPER, head, 2, "PUBLISH", "late"));
        assertEquals(steering, journal.entries().stream().map(Entry::kind).toList());
        var kinds = preprint.entries().stream().map(Entry::kind).toList();
        assertEquals(steering, kinds.subList(0, steering.size()));
        assertEquals(publication, kinds.subList(steering.size(), kinds.size()));
        assertTrue(preprint.entries().stream().allMatch(entry -> PRIVATE.equals(entry.text())));
        assertEquals(journal, read(home, shelf, PAPER));
        assertEquals(preprint, readPreprints(home, shelf, PAPER));
    }

    @Test void archivesCannotMoveBetweenPreprintsAndJournalsOrBetweenPapers() throws IOException {
        var preprint = appendPreprint(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE);
        var preprintFile = preprint.directory().resolve("history.json");
        var journal = read(home, shelf, PAPER);
        var other = readPreprints(home, shelf, "other");
        assertNull(journal.head());
        assertNull(other.head());
        var journalFile = Files.copy(preprintFile, journal.directory().resolve("history.json"));
        Files.copy(preprintFile, other.directory().resolve("history.json"));
        assertThrows(IOException.class, () -> read(home, shelf, PAPER));
        assertThrows(IOException.class, () -> readPreprints(home, shelf, "other"));
        assertThrows(IOException.class, () -> append(home, shelf, PAPER, preprint.head(), 1, "PLAYER", "late"));
        assertEquals(-1, Files.mismatch(preprintFile, journalFile));
        Files.delete(journalFile);

        var submitted = append(home, shelf, PAPER, null, 1, "PLAYER", "Journal");
        Files.copy(journalFile, preprintFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertThrows(IOException.class, () -> readPreprints(home, shelf, PAPER));
        assertThrows(IOException.class, () -> appendPreprint(home, shelf, PAPER, submitted.head(), 1, "PUBLISH", PRIVATE));
        assertEquals(-1, Files.mismatch(preprintFile, journalFile));
        assertEquals(submitted, read(home, shelf, PAPER));
    }

    @Test void aLargeMessageAndAnUnknownActionKindRemainIntact() throws IOException {
        String longText = "A".repeat(20_000_001) + "\r\n最后一条";
        var first = append(home, shelf, PAPER, null, 2, "CUSTOM_EVENT", longText);
        var next = append(home, shelf, PAPER, first.head(), 2, "ACTION_DONE", "");
        assertEquals(next, read(home, shelf, PAPER));
        assertEquals(longText, next.entries().getFirst().text());
    }

    @Test void competingAppendsAndStaleWindowsCannotOverwriteTheWinner() throws Exception {
        var old = append(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE);
        try (var lock = PaperDirectory.acquire(home, shelf, PAPER)) {
            assertThrows(IOException.class, () -> read(home, shelf, PAPER));
            assertThrows(IOException.class, () -> append(home, shelf, PAPER, old.head(), 1, "CODEX", "late"));
            assertThrows(IOException.class, () -> readPreprints(home, shelf, PAPER));
            assertThrows(IOException.class, () -> appendPreprint(home, shelf, PAPER, null, 1, "CODEX", "late"));
            assertEquals(lock.state().resolve("submissions"), old.directory());
        }
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = List.of("first", "second").stream().map(text -> pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    return append(home, shelf, PAPER, old.head(), 1, "CODEX", text);
                } catch (IOException conflict) {
                    return null;
                }
            })).toList();
            var a = attempts.getFirst().get(15, TimeUnit.SECONDS);
            var b = attempts.getLast().get(15, TimeUnit.SECONDS);
            assertNotEquals(a == null, b == null);
            var winner = a == null ? b : a;
            assertEquals(2, winner.size());
            assertThrows(IOException.class, () -> append(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE));
            assertThrows(IOException.class, () -> append(home, shelf, PAPER, old.head(), 1, "PLAYER", PRIVATE));
            assertEquals(winner, read(home, shelf, PAPER));
        }
    }

    @Test void copiedOrDamagedHistoryAndInvalidInputAreNeverAdoptedOrOverwritten() throws IOException {
        var history = append(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE);
        var file = history.directory().resolve("history.json");
        var external = Files.createDirectory(temp.resolve("another shelf"));
        var other = read(home, external, PAPER);
        assertNull(other.head());
        assertNull(read(home, shelf, PAPER.toLowerCase(java.util.Locale.ROOT)).head());
        Files.copy(file, other.directory().resolve("history.json"));
        assertThrows(IOException.class, () -> read(home, external, PAPER));
        for (String bad : List.of("", "player", "../PRIVATE", "BAD\nKIND")) {
            assertThrows(IOException.class, () -> append(home, shelf, PAPER, history.head(), 1, bad, PRIVATE));
        }
        assertThrows(IOException.class, () -> append(home, shelf, PAPER, history.head(), 1, "CODEX", "\ud800"));
        assertEquals(history, read(home, shelf, PAPER));
        String valid = Files.readString(file);
        for (String bad : List.of(valid.replace("private note", "private edit"), valid + "{}", "{private", "")) {
            Files.writeString(file, bad);
            var failure = assertThrows(IOException.class, () -> read(home, shelf, PAPER));
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("private"));
            assertFalse(failure.toString().contains(home.toString()));
            assertThrows(IOException.class, () -> append(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE));
            assertEquals(bad, Files.readString(file));
        }
    }

    @Test void aLinkedFileOrDirectoryCannotRedirectHistory() throws Exception {
        var directory = read(home, shelf, PAPER).directory();
        var target = Files.writeString(temp.resolve("outside.txt"), PRIVATE);
        var file = Files.createLink(directory.resolve("history.json"), target);
        assertThrows(IOException.class, () -> read(home, shelf, PAPER));
        assertThrows(IOException.class, () -> append(home, shelf, PAPER, null, 1, "CODEX", "test"));
        assertTrue(Files.isSameFile(file, target));
        assertEquals(PRIVATE, Files.readString(target));
        Files.delete(file);
        Files.delete(directory);
        var outside = Files.createDirectory(temp.resolve("outside"));
        try {
            Files.createSymbolicLink(directory, outside);
        } catch (java.nio.file.FileSystemException unavailable) {
            if (File.separatorChar != '\\') throw unavailable;
            assertEquals(0, new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    directory.toString(), outside.toString()).start().waitFor());
        }
        try {
            assertThrows(IOException.class, () -> read(home, shelf, PAPER));
            assertThrows(IOException.class, () -> append(home, shelf, PAPER, null, 1, "CODEX", "test"));
            try (var files = Files.list(outside)) { assertEquals(0, files.count()); }
        } finally {
            Files.delete(directory);
        }
    }

    @Test void submissionExportAndTheAuthorManuscriptExcludeAllPrivateHistory() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.store().create("trees", "Trees").id();
        String source = "Every tree is connected.";
        book.store().saveDraft(id, source, null);
        var target = home.resolve("drafts");
        var form = SubmissionPackage.template(false, false, "Dear Editor, please consider this paper.")
                .replace("新目录=\n", "新目录=" + target + "\n")
                .replace("必交=投稿附信、英文亮点、作者声明", "必交=投稿附信");
        var before = SubmissionPackage.preview(book, profile, id, 1, "Example", "Note", form);
        Path manuscript;
        try (var lock = PaperDirectory.acquire(home, book.collection(), id)) {
            manuscript = Files.createDirectory(lock.root().resolve("manuscript")).resolve("main.tex");
            Files.writeString(manuscript, "Unfinished draft");
        }
        append(home, book.collection(), id, null, 1, "PLAYER", PRIVATE);
        appendPreprint(home, book.collection(), id, null, 1, "DRAFT", PRIVATE);
        assertEquals("Unfinished draft", Files.readString(manuscript));
        var after = SubmissionPackage.preview(book, profile, id, 1, "Example", "Note", form);
        assertEquals(before.confirmation(), after.confirmation());
        before.export(after, before.confirmation());
        try (var editor = new ZipFile(target.resolve("editor.zip").toFile())) {
            assertEquals(Set.of("main.tex", "cover-letter.txt"),
                    editor.stream().map(ZipEntry::getName).collect(Collectors.toSet()));
            assertEquals(source, new String(editor.getInputStream(editor.getEntry("main.tex")).readAllBytes(), UTF_8));
            assertFalse(new String(editor.getInputStream(editor.getEntry("cover-letter.txt")).readAllBytes(), UTF_8)
                    .contains("private"));
        }
    }
}
