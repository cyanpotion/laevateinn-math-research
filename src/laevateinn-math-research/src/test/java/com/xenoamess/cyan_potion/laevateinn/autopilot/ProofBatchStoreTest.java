package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk.Row;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofBatchStore.*;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static org.junit.jupiter.api.Assertions.*;

class ProofBatchStoreTest {
    private static final String RULES = "rules-v1";
    private static final Row FIRST = new Row("C1", List.of(1), "Private claim", "none", "Proof", "Example.first");
    private static final Row SECOND = new Row("C2", List.of(2), "Second", "none", "Proof", "Example.second");
    private static final Row LAST = new Row("C3", List.of(3), "Third", "none", "Proof", "Example.third", List.of("C1"));
    private static final List<Row> ROWS = List.of(FIRST, SECOND, LAST);

    @TempDir Path root;
    private Stage.Context c;

    @BeforeEach void open() throws IOException {
        var book = new Notebook(root, root.resolve("player"), Files.createDirectories(root.resolve("collection")));
        c = new Stage.Context(book, root, root.resolve("player"), ResearchRun.start("A", 4), 1, 70, "revision");
    }

    private static ArrayNode prefix(int count) {
        var result = JSON.createArrayNode();
        for (Row row : ROWS.subList(0, count)) {
            result.addObject().put("target", row.target()).put("statement", "(n : Nat) : n = n")
                    .put("proof", row == SECOND ? "exact Example.first n" : "rfl");
        }
        return result;
    }

    private Path file(String rules) throws IOException {
        return c.profile().resolve("proof-batches").resolve(load(c, rules, ROWS).key() + ".json");
    }

    private static Map<Path, String> snapshot(Path collection) throws IOException {
        var hashes = new TreeMap<Path, String>();
        try (var files = Files.walk(collection)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                hashes.put(file, hash(Files.readAllBytes(file)));
            }
        }
        return hashes;
    }

    @Test void restartsWithoutWritingThePaperItsGitHistoryOrApprovalRecords() throws Exception {
        var store = c.notebook().store();
        store.create("A", "Example");
        store.saveDraft("A", ArticleSource.write("Example", "Private claim\nSecond\nThird"), null);
        var before = snapshot(c.notebook().collection());
        var initial = load(c, RULES, ROWS);
        assertTrue(initial.prefix().isEmpty());
        assertFalse(Files.exists(file(RULES).getParent()));
        save(c, RULES, ROWS, prefix(1));
        open();
        var recovered = load(c, RULES, ROWS);
        assertEquals(initial.key(), recovered.key());
        assertEquals(prefix(1), recovered.prefix());
        assertFalse(recovered.toString().contains(recovered.key()));
        assertFalse(recovered.toString().contains(FIRST.target()));
        save(c, RULES, ROWS, prefix(1));
        save(c, RULES, ROWS, prefix(2));
        load(c, RULES, ROWS).prefix().removeAll();
        assertEquals(prefix(2), load(c, RULES, ROWS).prefix());
        assertEquals(before, snapshot(c.notebook().collection()));
        assertFalse(Files.readString(file(RULES)).contains(FIRST.statement()));
        assertFalse(Files.exists(c.profile().resolve("claims")));
        assertFalse(Files.exists(c.profile().resolve("proof-checks")));
    }

    @Test void bindsTheWholeOrderedListIncludingEveryFieldOfUnfinishedRows() throws IOException {
        save(c, RULES, ROWS, prefix(1));
        var original = load(c, RULES, ROWS).key();
        assertTrue(original.matches("[a-f0-9]{64}"));
        for (Row changed : List.of(
                new Row("X", List.of(3), "Third", "none", "Proof", "Example.third", List.of("C1")),
                new Row("C3", List.of(3, 4), "Third", "none", "Proof", "Example.third", List.of("C1")),
                new Row("C3", List.of(3), "Other", "none", "Proof", "Example.third", List.of("C1")),
                new Row("C3", List.of(3), "Third", "if", "Proof", "Example.third", List.of("C1")),
                new Row("C3", List.of(3), "Third", "none", "Else", "Example.third", List.of("C1")),
                new Row("C3", List.of(3), "Third", "none", "Proof", "Example.other", List.of("C1")),
                new Row("C3", List.of(3), "Third", "none", "Proof", "Example.third", List.of("C2")))) {
            var rows = List.of(FIRST, SECOND, changed);
            var snapshot = load(c, RULES, rows);
            assertNotEquals(original, snapshot.key());
            assertTrue(snapshot.prefix().isEmpty());
        }
        assertTrue(load(c, RULES, List.of(FIRST, LAST, SECOND)).prefix().isEmpty());
        assertTrue(load(c, RULES, List.of(FIRST, SECOND)).prefix().isEmpty());
    }

    @Test void differentReservedNamesCannotShareAnIdenticalRepairedPrefix() throws IOException {
        var original = new Row("C1", List.of(1), "Claim", "none", "Proof", "Enum.example");
        var renamed = new Row("C1", List.of(1), "Claim", "none", "Proof", "Enum.theorem");
        var rows = List.of(original, SECOND, LAST);
        var snapshot = load(c, RULES, rows);
        assertEquals(List.of("DraftClaim.c1", SECOND.target(), LAST.target()),
                snapshot.draft().stream().map(Row::target).toList());
        var batch = prefix(1);
        ((ObjectNode) batch.get(0)).put("target", "DraftClaim.c1");
        save(c, RULES, rows, batch);
        assertEquals(batch, load(c, RULES, rows).prefix());
        for (var alternate : List.of(List.of(renamed, SECOND, LAST), snapshot.draft())) {
            var changed = load(c, RULES, alternate);
            assertEquals(snapshot.draft(), changed.draft());
            assertNotEquals(snapshot.key(), changed.key());
            assertTrue(changed.prefix().isEmpty());
        }
        for (String invalid : List.of("", "not a name", "bad..name", "A".repeat(241) + "..bad", SECOND.target())) {
            var bad = new Row("C1", List.of(1), "Claim", "none", "Proof", invalid);
            assertThrows(IOException.class, () -> load(c, RULES, List.of(bad, SECOND, LAST)));
        }
    }

    @Test void rejectsAnotherPaperEditionRevisionRuleSetOrReplacementAtTheSamePath() throws Exception {
        save(c, RULES, ROWS, prefix(1));
        for (var changed : List.of(
                new Stage.Context(c.notebook(), root, c.profile(), ResearchRun.start("B", 4), 1, 70, "revision"),
                new Stage.Context(c.notebook(), root, c.profile(), c.run(), 2, 70, "revision"),
                new Stage.Context(c.notebook(), root, c.profile(), c.run(), 1, 70, "other"),
                new Stage.Context(c.notebook(), root, root.resolve("player2"), c.run(), 1, 70, "revision"))) {
            assertTrue(load(changed, RULES, ROWS).prefix().isEmpty());
        }
        assertTrue(load(c, "other", ROWS).prefix().isEmpty());
        Files.copy(file(RULES), file("other"));
        assertTrue(load(c, "other", ROWS).prefix().isEmpty());
        assertThrows(IOException.class, () -> save(c, "other", ROWS, prefix(2)));
        String old = load(c, RULES, ROWS).key();
        Files.move(c.notebook().collection(), root.resolve("original"));
        open();
        var replaced = load(c, RULES, ROWS);
        assertNotEquals(old, replaced.key());
        assertTrue(replaced.prefix().isEmpty());
    }

    @Test void rejectsOverlapAndInvalidOrFinishedCandidatesBeforeCreatingAnyRecord() throws IOException {
        var unsafe = new Stage.Context(c.notebook(), root, c.notebook().collection().resolve("A"), c.run(),
                1, 70, "revision");
        assertThrows(IOException.class, () -> save(unsafe, RULES, ROWS, prefix(1)));
        assertFalse(Files.exists(unsafe.profile()));
        var skipped = prefix(2);
        skipped.remove(0);
        for (var invalid : List.of(prefix(0), skipped, prefix(3))) {
            assertThrows(IOException.class, () -> save(c, RULES, ROWS, invalid));
        }
        assertFalse(Files.exists(file(RULES).getParent()));
    }

    @Test void concurrentIncompatibleDraftsCannotOverwriteOneAnotherOrRollBack() throws Exception {
        var a = prefix(2);
        var b = prefix(2);
        ((ObjectNode) b.get(1)).put("proof", "rfl");
        save(c, RULES, ROWS, prefix(1));
        var start = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = threads.submit(() -> attempt(start, a));
            var right = threads.submit(() -> attempt(start, b));
            start.countDown();
            assertNotEquals(left.get(), right.get());
            assertThrows(IOException.class, () -> save(c, RULES, ROWS, prefix(1)));
            assertEquals(left.get() ? a : b, load(c, RULES, ROWS).prefix());
        }
    }

    private boolean attempt(CountDownLatch start, ArrayNode proposed) throws InterruptedException {
        start.await();
        try {
            save(c, RULES, ROWS, proposed);
            return true;
        } catch (IOException rejected) {
            return false;
        }
    }

    private void prepareRepair(int count) throws IOException {
        var book = c.notebook();
        String id = book.start(book.topics().add("Identities", "Check identities.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Identities", "Private claim\nSecond\nThird");
        var run = book.saveRun(id, ResearchRun.start(id, 4).instruct("all", "Review all claims."));
        c = new Stage.Context(book, root, c.profile(), run, 1, 70, Stage.revisionOf(book, id));
        save(c, RULES, ROWS, prefix(count));
    }

    private static ArrayNode edit(int count, int index, String field, String value) {
        var edited = prefix(count);
        ((ObjectNode) edited.get(index)).put(field, value);
        return edited;
    }

    @Test void repairOnlyChangesProofsAndPreservesTheContinuationPoint() throws IOException {
        prepareRepair(2);
        var before = load(c, RULES, ROWS);
        var archive = snapshot(c.notebook().collection());
        var edited = edit(2, 0, "proof", "exact Eq.refl n");
        repair(c, RULES, ROWS, before, edited);
        var saved = load(c, RULES, ROWS);
        assertEquals(before.key(), saved.key());
        assertEquals(before.draft(), saved.draft());
        assertEquals(prefix(2), before.prefix());
        assertEquals(edited, saved.prefix());
        assertEquals("exact Example.first n", saved.prefix().get(1).get("proof").textValue());
        edited.removeAll();
        assertEquals(saved, load(c, RULES, ROWS));
        assertThrows(IOException.class, () -> save(c, RULES, ROWS, before.prefix()));
        assertThrows(IOException.class, () -> repair(c, RULES, ROWS, before, prefix(2)));
        var last = JSON.createArrayNode().add(prefix(3).get(2));
        assertEquals(3, ProofBatch.append(ROWS.stream().map(Row::target).toList(), saved.prefix(), last).size());
        assertEquals(archive, snapshot(c.notebook().collection()));
        assertFalse(Files.exists(c.profile().resolve("claims")));
        assertFalse(Files.exists(c.profile().resolve("proof-checks")));
    }

    @Test void repairRechecksAllRowsAndKeepsNamesStatementsAndCountExact() throws IOException {
        prepareRepair(2);
        var before = load(c, RULES, ROWS);
        var file = file(RULES);
        var bytes = Files.readAllBytes(file);
        for (var invalid : List.of(prefix(0), prefix(1), prefix(3),
                edit(2, 0, "target", SECOND.target()), edit(2, 1, "statement", "(n : Nat) : n  = n"),
                edit(2, 1, "statement", ": True"), edit(2, 0, "extra", "Private"),
                edit(2, 0, "proof", "exact Example.second n"), edit(2, 1, "proof", "exact Example.second n"),
                edit(2, 1, "proof", "Private.unsupported"))) {
            var error = assertThrows(IOException.class, () -> repair(c, RULES, ROWS, before, invalid));
            assertFalse(error.getMessage().contains("Private"));
            assertArrayEquals(bytes, Files.readAllBytes(file));
        }
        var edited = edit(2, 1, "proof", "rfl");
        var changed = List.of(FIRST, SECOND, new Row("C3", List.of(3), "Third", "none", "Proof",
                "Example.third", List.of("C2")));
        assertThrows(IOException.class, () -> repair(c, RULES, changed, before, edited));
        assertThrows(IOException.class, () -> repair(c, "other", ROWS, before, edited));
        assertThrows(IOException.class, () -> repair(c, RULES, ROWS, new Snapshot(before.key(), changed, before.prefix()), edited));
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    @Test void declarationRepairChangesOnlyTheSelectedRowAndInvalidatesBothKindsOfOldEditor() throws IOException {
        prepareRepair(2);
        var archive = snapshot(c.notebook().collection());
        var before = load(c, RULES, ROWS);
        var edited = edit(2, 0, "statement", "(k : Nat) : k = k");
        ((ObjectNode) edited.get(0)).put("proof", "exact Eq.refl k");
        assertThrows(IOException.class, () -> repair(c, RULES, ROWS, before, edited));
        repairDeclaration(c, RULES, ROWS, before, 1, edited);
        var after = load(c, RULES, ROWS);
        assertEquals(before.key(), after.key());
        assertEquals(before.draft(), after.draft());
        assertEquals(edited, after.prefix());
        assertEquals(prefix(2), before.prefix());
        assertEquals(before.prefix().get(1), after.prefix().get(1));
        var other = edit(2, 1, "proof", "rfl");
        assertThrows(IOException.class, () -> repair(c, RULES, ROWS, before, other));
        assertThrows(IOException.class, () -> repairDeclaration(c, RULES, ROWS, before, 2, other));
        assertThrows(IOException.class, () -> save(c, RULES, ROWS, before.prefix()));
        assertEquals(after, load(c, RULES, ROWS));
        assertEquals(archive, snapshot(c.notebook().collection()));
    }

    @Test void declarationRepairRejectsCrossRowEditsInvalidScopeAndUnsafeSyntaxWithoutWriting() throws IOException {
        prepareRepair(2);
        var before = load(c, RULES, ROWS);
        var file = file(RULES);
        var bytes = Files.readAllBytes(file);
        var changed = edit(2, 0, "statement", "(m : Nat) : m = m");
        var both = changed.deepCopy();
        ((ObjectNode) both.get(1)).put("proof", "rfl");
        for (int number : List.of(-1, 0, 2, 3))
            assertThrows(IOException.class, () -> repairDeclaration(c, RULES, ROWS, before, number, changed));
        for (var invalid : List.of(prefix(0), prefix(1), prefix(3), both,
                edit(2, 1, "statement", ": True"), edit(2, 1, "proof", "rfl"),
                edit(2, 0, "target", "Other.claim"), edit(2, 0, "statement", ": Private.secret"),
                edit(2, 0, "proof", "exact Example.second n"), edit(2, 0, "extra", "Private"))) {
            var problem = assertThrows(IOException.class,
                    () -> repairDeclaration(c, RULES, ROWS, before, 1, invalid));
            assertFalse(problem.getMessage().contains("Private"));
            assertArrayEquals(bytes, Files.readAllBytes(file));
        }
        assertThrows(IOException.class, () -> repairDeclaration(c, "other", ROWS, before, 1, changed));
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    @Test void repairCannotRestoreAnOldPrefixOrReplaceMissingOrDamagedRecords() throws IOException {
        prepareRepair(1);
        var before = load(c, RULES, ROWS);
        var edited = edit(1, 0, "proof", "symm\nrfl");
        save(c, RULES, ROWS, prefix(2));
        assertThrows(IOException.class, () -> repair(c, RULES, ROWS, before, edited));
        var latest = load(c, RULES, ROWS);
        assertEquals(prefix(2), latest.prefix());
        var file = file(RULES);
        Files.writeString(file, "Private damaged proof");
        var failure = assertThrows(IOException.class, () -> repair(c, RULES, ROWS, latest, prefix(2)));
        assertFalse(failure.getMessage().contains("Private"));
        assertNull(failure.getCause());
        assertEquals("Private damaged proof", Files.readString(file));
        Files.delete(file);
        assertThrows(IOException.class, () -> repair(c, RULES, ROWS, latest, prefix(2)));
        assertFalse(Files.exists(file));
    }

    @Test void repairRequiresTheCurrentIdleCheckpointAndOriginalCollection() throws IOException {
        prepareRepair(1);
        var before = load(c, RULES, ROWS);
        var edited = edit(1, 0, "proof", "symm\nrfl");
        var book = new Notebook(root, c.profile(), Files.createDirectories(root.resolve("other")));
        var other = new Stage.Context(book, root, c.profile(), c.run(), 1, 70, c.revision());
        save(other, RULES, ROWS, prefix(1));
        assertThrows(IOException.class, () -> repair(other, RULES, ROWS, before, edited));
        assertEquals(prefix(1), load(other, RULES, ROWS).prefix());
        var run = c.notebook().saveRun(c.id(), c.run().dispatch(c.revision(), RULES));
        assertThrows(IOException.class, () -> repair(c, RULES, ROWS, before, edited));
        var pending = new Stage.Context(c.notebook(), root, c.profile(), run, 1, 70, c.revision());
        assertThrows(IOException.class, () -> repair(pending, RULES, ROWS, before, edited));
        assertEquals(before, load(c, RULES, ROWS));
    }

    @Test void concurrentRepairsFromTheSameSnapshotNeverSilentlyOverwrite() throws Exception {
        prepareRepair(2);
        var before = load(c, RULES, ROWS);
        var a = edit(2, 0, "proof", "exact Eq.refl n");
        var b = edit(2, 1, "proof", "rfl");
        var start = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = threads.submit(() -> tryRepair(start, before, a));
            var right = threads.submit(() -> tryRepair(start, before, b));
            start.countDown();
            assertNotEquals(left.get(), right.get());
            assertEquals(left.get() ? a : b, load(c, RULES, ROWS).prefix());
        }
    }

    private boolean tryRepair(CountDownLatch start, Snapshot expected, ArrayNode edited) throws InterruptedException {
        start.await();
        try {
            repair(c, RULES, ROWS, expected, edited);
            return true;
        } catch (IOException rejected) {
            return false;
        }
    }

    @Test void rejectsAndPreservesDamagedOversizedOrResealedInvalidDraftsWithoutLeakingContent() throws Exception {
        save(c, RULES, ROWS, prefix(1));
        Path file = file(RULES);
        String original = Files.readString(file);
        var wrong = prefix(1);
        ((ObjectNode) wrong.get(0)).put("target", "Example.second");
        String key = load(c, RULES, ROWS).key();
        var resealed = JSON.createObjectNode().put("key", key)
                .put("sha256", hash(JSON.writeValueAsBytes(List.of(key, wrong))));
        resealed.set("prefix", wrong);
        for (String damaged : List.of("", "null", original + " {}", original.replace("rfl", "simp"),
                "{\"key\":\"" + key + "\"," + original.substring(1),
                "{\"extra\":0," + original.substring(1), "{\"prefix\":PrivateClaim}", resealed.toString())) {
            Files.writeString(file, damaged);
            var failure = assertThrows(IOException.class, () -> load(c, RULES, ROWS));
            assertFalse(failure.toString().contains("PrivateClaim"));
            assertNull(failure.getCause());
            assertThrows(IOException.class, () -> save(c, RULES, ROWS, prefix(2)));
            assertEquals(damaged, Files.readString(file));
        }
        Files.write(file, new byte[4 * 1024 * 1024 + 1]);
        assertThrows(IOException.class, () -> load(c, RULES, ROWS));
        assertThrows(IOException.class, () -> save(c, RULES, ROWS, prefix(2)));
        assertEquals(4 * 1024 * 1024 + 1, Files.size(file));
    }
}
