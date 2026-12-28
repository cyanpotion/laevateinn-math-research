package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk.Row;
import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static com.xenoamess.cyan_potion.laevateinn.claims.ClaimStore.digest;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ClaimCandidateScopeTest {
    private static final String BODY = "One equals one.\nTwo equals two.\nProof. By reflexivity.";
    private static final Row FIRST = new Row("C1", List.of(1), "One equals one.", "无", "正文第 3 行", "Example.one");
    private static final List<Row> ROWS = rows(List.of("C1"));
    private static final List<Row> NO_EDGE = rows(List.of());

    private static List<Row> rows(List<String> dependencies) {
        return List.of(FIRST, new Row("C2", List.of(2), "Two equals two.", "无", "正文第 3 行",
                "Example.two", dependencies));
    }

    @TempDir Path home;
    private Path profile;
    private Notebook source;
    private String id;

    @BeforeEach void open() throws IOException {
        profile = home.resolve("profile");
        source = new Notebook(home, profile);
        id = source.start(source.topics().add("Identities", "Check the identities.").id(), "stable").id();
    }

    private Notebook copy(String name) throws IOException {
        var target = home.resolve(name);
        var copy = CollectionMigration.preview(source.collection(), target, profile).copy();
        return new Notebook(home, profile, copy.verifyForSwitch());
    }

    private List<Row> pending(Notebook book) throws IOException {
        return ClaimDesk.pendingCandidates(book, id, 1, profile);
    }

    private void checkViews(Notebook book, List<Row> rows) throws IOException {
        var reopened = new Notebook(home, profile, book.collection());
        assertEquals(rows, pending(reopened));
        var entries = ClaimForm.parse(ClaimDesk.template(reopened, id, 1, home, profile), 3);
        assertEquals(rows.stream().map(Row::target).toList(), entries.stream().map(ClaimForm.Entry::lean).toList());
        assertTrue(ClaimDesk.report(reopened, id, 1, home, profile).contains("自动研究待审 " + rows.size() + " 项"));
        assertTrue(ClaimDesk.pendingLocations(reopened, id, 1, profile).contains("待审候选共 " + rows.size() + " 项"));
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
    }

    @Test void legacyRowsRemainReadOnlyWhenEachCollectionGetsItsOwnSuggestions() throws IOException {
        source.saveDraft(id, "Identities", BODY);
        var target = copy("target");
        String page = id + "\n1\n" + digest(source.store().readVersion(id, 1));
        String file = digest(page) + ".txt";
        byte[] legacy = "C1｜1｜One equals one.｜无｜｜正文第 3 行｜Example.one\n".getBytes(UTF_8);
        ProfileFiles.write(profile, "claim-candidates", file, legacy);
        checkViews(source, List.of(FIRST));
        ClaimDesk.propose(source, id, 1, profile, ROWS);
        checkViews(source, ROWS);
        checkViews(target, List.of(FIRST));

        ClaimDesk.copyPendingCandidates(source, target, id, 1, profile, ROWS);
        ClaimDesk.copyPendingCandidates(source, target, id, 1, profile, ROWS);
        checkViews(target, ROWS);
        ClaimDesk.propose(target, id, 1, profile, List.of(FIRST));
        checkViews(source, ROWS);
        checkViews(target, List.of(FIRST));
        assertArrayEquals(legacy, Files.readAllBytes(profile.resolve("claim-candidates").resolve(file)));
    }

    @Test void dependenciesArePartOfBothTheSourceCheckAndTheDestinationConflictCheck() throws IOException {
        source.saveDraft(id, "Identities", BODY);
        ClaimDesk.propose(source, id, 1, profile, ROWS);
        var target = copy("target");
        assertThrows(IOException.class, () -> ClaimDesk.copyPendingCandidates(source, target, id, 1, profile, NO_EDGE));
        assertTrue(pending(target).isEmpty());
        ClaimDesk.propose(target, id, 1, profile, NO_EDGE);
        assertThrows(IOException.class, () -> ClaimDesk.copyPendingCandidates(source, target, id, 1, profile, ROWS));
        assertEquals(NO_EDGE, pending(target));
        assertEquals(ROWS, pending(source));
    }

    @Test void copiedRowsRequireTheSameManuscriptAndAnUnsavedSource() throws IOException {
        var other = copy("different");
        source.saveDraft(id, "Identities", BODY);
        other.saveDraft(id, "Identities", BODY + "\nA different paragraph.");
        ClaimDesk.propose(source, id, 1, profile, ROWS);
        assertThrows(IOException.class, () -> ClaimDesk.copyPendingCandidates(source, other, id, 1, profile, ROWS));
        assertTrue(pending(other).isEmpty());
        var target = copy("target");
        ClaimDesk.save(source, id, 1, home, profile, ClaimDesk.template(source, id, 1, home, profile));
        assertThrows(IOException.class, () -> ClaimDesk.copyPendingCandidates(source, target, id, 1, profile, ROWS));
        assertTrue(pending(source).isEmpty());
    }

    @Test void neitherRenamingTheCollectionNorReplacingItAtTheSamePathReusesItsScope() throws IOException {
        source.saveDraft(id, "Identities", BODY);
        ClaimDesk.propose(source, id, 1, profile, ROWS);
        var duplicate = copy("duplicate");
        Path original = source.collection();
        Path moved = Files.move(original, home.resolve("moved"));
        assertTrue(pending(new Notebook(home, profile, moved)).isEmpty());
        Files.move(duplicate.collection(), original);
        assertTrue(pending(new Notebook(home, profile, original)).isEmpty());
    }

    @Test void concurrentCopiesCannotOverwriteEachOther() throws Exception {
        source.saveDraft(id, "Identities", BODY);
        var other = copy("other");
        var target = copy("target");
        ClaimDesk.propose(source, id, 1, profile, ROWS);
        ClaimDesk.propose(other, id, 1, profile, NO_EDGE);
        var start = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = threads.submit(() -> transfer(start, source, target, ROWS));
            var right = threads.submit(() -> transfer(start, other, target, NO_EDGE));
            start.countDown();
            assertNotEquals(left.get(), right.get());
            assertEquals(left.get() ? ROWS : NO_EDGE, pending(target));
        }
    }

    private boolean transfer(CountDownLatch start, Notebook from, Notebook target, List<Row> rows)
            throws InterruptedException {
        start.await();
        try {
            ClaimDesk.copyPendingCandidates(from, target, id, 1, profile, rows);
            return true;
        } catch (IOException conflict) {
            return false;
        }
    }
}
