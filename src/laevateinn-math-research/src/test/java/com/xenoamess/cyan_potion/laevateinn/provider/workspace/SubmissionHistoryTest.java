package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionPackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void migrationBindsBothChannelsBeforeTheCollectionMoves(boolean external) throws IOException {
        Path collection = external ? Files.createDirectory(temp.resolve("旧外部集合")) : shelf;
        String id = external ? PAPER : UUID.randomUUID().toString();
        byte[] pdf = "%PDF-1.7\nprivate submission\n".getBytes(UTF_8);
        // No paper.json yet. Write both histories through the installation-relative v1 interface.
        var first = selectCopy(home, collection, id, null, 1, PRIVATE, pdf);
        var draft = appendPreprint(home, collection, id, null, 1, "DRAFT", PRIVATE);
        Path legacy = PaperDirectory.legacyPath(home, collection, id).resolve(PaperDirectory.STATE);
        assertEquals(legacy.resolve("submissions"), first.directory());
        assertEquals(legacy.resolve("preprints"), draft.directory());
        Path oldJournal = first.directory().resolve("history.json");
        Path oldPreprint = draft.directory().resolve("history.json");
        byte[] journalBytes = Files.readAllBytes(oldJournal);
        byte[] preprintBytes = Files.readAllBytes(oldPreprint);

        Path paper = new PaperStore(collection).create(id, "移库前的论文").directory();
        var restored = read(home, collection, id);
        assertEquals(paper.resolve("private/workspace/.workspace-state/submissions"), restored.directory());
        assertEquals(first.entries(), restored.entries());
        assertArrayEquals(pdf, Files.readAllBytes(selectedFile(restored, restored.entries().getFirst())));
        // The preprint channel has not been opened, and neither log has been appended since migration.
        Path moved = Files.createDirectory(temp.resolve("迁入的新集合"));
        Path otherGame = Files.createDirectory(temp.resolve("换机"));
        Path renamed = Files.move(paper, moved.resolve("重命名的论文"));
        var preprint = readPreprints(otherGame, moved, id);
        assertEquals(renamed.resolve("private/workspace/.workspace-state/preprints"), preprint.directory());
        assertEquals(draft.entries(), preprint.entries());
        var journal = read(otherGame, moved, id);
        assertEquals(first.entries(), journal.entries());
        assertArrayEquals(pdf, Files.readAllBytes(selectedFile(journal, journal.entries().getFirst())));
        var next = append(otherGame, moved, id, first.head(), 2, "PLAYER", "下一轮");
        var approved = appendPreprint(otherGame, moved, id, draft.head(), 1, "APPROVED", "确认");
        assertThrows(IOException.class, () -> append(otherGame, moved, id, first.head(), 2, "PLAYER", "过期"));
        assertEquals(next, read(otherGame, moved, id));
        assertEquals(approved, readPreprints(otherGame, moved, id));
        assertArrayEquals(journalBytes, Files.readAllBytes(oldJournal));
        assertArrayEquals(preprintBytes, Files.readAllBytes(oldPreprint));
        assertArrayEquals(pdf, Files.readAllBytes(selectedFile(first, first.entries().getFirst())));
    }

    @Test void theCommonWorkspaceLeafCannotSubstituteForPaperOrChannelIdentity() throws IOException {
        var store = new PaperStore(shelf);
        store.create(PAPER, "第一篇");
        store.create("other", "第二篇");
        var source = append(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE);
        Path file = source.directory().resolve("history.json");
        var other = read(home, shelf, "other");
        var preprints = readPreprints(home, shelf, PAPER);
        for (var target : List.of(other, preprints)) {
            Files.copy(file, target.directory().resolve("history.json"));
        }
        assertThrows(IOException.class, () -> read(home, shelf, "other"));
        assertThrows(IOException.class, () -> readPreprints(home, shelf, PAPER));
        assertThrows(IOException.class, () -> append(home, shelf, "other", source.head(), 1, "PLAYER", PRIVATE));
        assertThrows(IOException.class, () -> appendPreprint(home, shelf, PAPER, source.head(), 1, "DRAFT", PRIVATE));
        assertEquals(source, read(home, shelf, PAPER));
        assertEquals(-1, Files.mismatch(file, other.directory().resolve("history.json")));
        assertEquals(-1, Files.mismatch(file, preprints.directory().resolve("history.json")));
    }

    @Test void bothLegacyBindingsAndChecksumsAreCheckedBeforeAnyReplacement() throws IOException {
        var journal = append(home, shelf, PAPER, null, 1, "PLAYER", PRIVATE);
        var preprints = appendPreprint(home, shelf, PAPER, null, 1, "DRAFT", PRIVATE);
        var foreign = appendPreprint(home, shelf, "other", null, 1, "DRAFT", PRIVATE);
        String name = journal.directory().getParent().getParent().getFileName().toString();
        Path state = Files.createDirectory(temp.resolve("staging"));
        Path copy = Files.copy(journal.directory().resolve("history.json"),
                Files.createDirectory(state.resolve("submissions")).resolve("history.json"));
        Path second = Files.createDirectory(state.resolve("preprints")).resolve("history.json");
        String correct = Files.readString(preprints.directory().resolve("history.json"));
        for (String invalid : List.of(Files.readString(foreign.directory().resolve("history.json")),
                correct.replace("private note", "altered"), Files.readString(copy))) {
            Files.writeString(second, invalid);
            var error = assertThrows(IOException.class, () -> rebind(state, name, PAPER));
            assertFalse(error.toString().contains("private"));
            assertNull(error.getCause());
            assertEquals(-1, Files.mismatch(copy, journal.directory().resolve("history.json")));
            assertEquals(invalid, Files.readString(second));
        }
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
