package com.xenoamess.cyan_potion.laevateinn.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class PaperWorkflowReadTest {
    private static final String WORKFLOW = "research/workflow/state.json";
    private static final String FIRST = "{\"step\":1}";
    private static final String NEXT = "{\"step\":2}";
    private static final String TEXT = "An archived manuscript.";

    @TempDir Path shelf;
    private PaperStore store;
    private Path root;
    private String digest;

    @BeforeEach void prepare() throws Exception {
        digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(TEXT.getBytes(UTF_8)));
        store = new PaperStore(shelf);
        root = paper("paper-p", "p");
    }

    private Path paper(String directory, String id) throws IOException {
        var folder = Files.createDirectory(shelf.resolve(directory));
        Files.writeString(folder.resolve("paper.json"), """
                {"schema":1,"paper_id":"%s","title":"Original","versions":[
                  {"number":1,"created":"2026-01-01T00:00:00Z","sourceSha256":"%s"}]}
                """.formatted(id, digest));
        Files.writeString(Files.createDirectories(folder.resolve("editions/v001")).resolve("main.tex"), TEXT);
        Files.writeString(Files.createDirectory(folder.resolve("manuscript")).resolve("main.tex"), TEXT);
        Files.createDirectories(folder.resolve(WORKFLOW).getParent());
        Files.writeString(folder.resolve(WORKFLOW), FIRST);
        return folder;
    }

    private String checkpoint() throws IOException {
        return store.readWorkflow("p", (source, bytes) -> new String(bytes.orElseThrow(), UTF_8));
    }

    @Test void findsARenamedPaperByIdAndClosesTheViewBeforeReturningIt() throws Exception {
        var renamed = Files.move(root, shelf.resolve("另一个目录"));
        paper(".creating-next", "p");
        var view = store.readWorkflow("p", (source, bytes) -> {
            assertArrayEquals(FIRST.getBytes(UTF_8), bytes.orElseThrow());
            assertEquals(TEXT, source.archived());
            assertEquals(TEXT, source.draft());
            return source;
        });
        assertEquals("p", view.paper().id());
        assertEquals(renamed.toRealPath(), view.paper().directory());
        assertThrows(IOException.class, view::archived);
        assertThrows(IOException.class, view::draft);
    }

    @Test void missingWorkflowIsDistinctFromAMissingPaper() throws Exception {
        Files.delete(root.resolve(WORKFLOW));
        assertEquals("p", store.readWorkflow("p", (source, bytes) -> {
            assertTrue(bytes.isEmpty());
            return source.paper().id();
        }));
        assertThrows(IOException.class, () -> store.readWorkflow("missing", (source, bytes) -> fail("missing paper")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSecondRecognizedManifestBlocksTheReaderEvenIfItsEditionCannotBeOpened(boolean damaged) throws Exception {
        var copy = paper("second", "p");
        if (damaged) {
            var edition = copy.resolve("editions/v001");
            Files.move(edition, copy.resolve("aside"));
            Files.createFile(edition);
        }
        assertEquals(2, store.topicArchives().size());
        assertEquals(damaged ? 1 : 2, store.list().size());
        assertThrows(IOException.class, () -> store.readWorkflow("p", (source, bytes) -> fail("ambiguous ID")));
        Files.move(copy, shelf.resolve(".creating-aside"));
        assertEquals(FIRST, checkpoint());
    }

    @FunctionalInterface
    private interface Change {
        void apply() throws IOException;
    }

    private void rejectStale(Change change) {
        var finished = new ArrayList<PaperStore.WorkflowSource>();
        assertThrows(IOException.class, () -> store.readWorkflow("p", (source, bytes) -> {
            assertArrayEquals(FIRST.getBytes(UTF_8), bytes.orElseThrow());
            change.apply();
            finished.add(source);
            return source.paper();
        }));
        assertEquals(1, finished.size());
        assertThrows(IOException.class, finished.getFirst()::draft);
    }

    @Test void aCopyAppearingDuringProjectionInvalidatesTheResult() {
        rejectStale(() -> paper("new-copy", "p"));
    }

    @Test void replacingTheDirectoryInvalidatesEvenIdenticalContents() throws Exception {
        rejectStale(() -> {
            Files.move(root, shelf.resolve(".creating-old"));
            paper("paper-p", "p");
        });
        assertEquals(FIRST, checkpoint());
    }

    @Test void aChangedManifestInvalidatesTheOldPaperSnapshot() throws Exception {
        var file = root.resolve("paper.json");
        rejectStale(() -> Files.writeString(file, Files.readString(file).replace("Original", "Revised")));
        assertEquals("Revised", store.readWorkflow("p", (source, bytes) -> source.paper().title()));
    }

    @Test void changedWorkflowBytesInvalidateEvenAnEqualSizeAndTimestamp() throws Exception {
        var file = root.resolve(WORKFLOW);
        var stamp = Files.getLastModifiedTime(file);
        rejectStale(() -> {
            Files.writeString(file, NEXT);
            Files.setLastModifiedTime(file, stamp);
        });
        assertEquals(NEXT, checkpoint());
    }

    @Test void anotherIdCanChangeAndBecomeAmbiguousWithoutInvalidatingThisRead() throws Exception {
        var other = paper("another", "q");
        assertEquals("p", store.readWorkflow("p", (source, bytes) -> {
            Files.writeString(other.resolve(WORKFLOW), NEXT);
            paper("copy", "q");
            return source.paper().id();
        }));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellationBeforeOrDuringProjectionPreservesTheInterrupt(boolean before) throws Exception {
        try {
            if (before) Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> store.readWorkflow("p", (source, bytes) -> {
                assertFalse(before);
                Thread.currentThread().interrupt();
                return source.paper();
            }));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(FIRST, checkpoint());
    }
}
