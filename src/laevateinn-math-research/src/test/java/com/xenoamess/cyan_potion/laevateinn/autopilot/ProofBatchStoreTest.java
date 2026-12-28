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
        for (String invalid : List.of("", "not a name", "bad..name", "A".repeat(241), SECOND.target())) {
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
