package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ProofBatchRelocationTest {
    private static final Path GAME = Path.of(".").toAbsolutePath().normalize();
    private static final Pattern POSITION = Pattern.compile("清单码 ([0-9a-f]{16})，start=([0-9]+)");
    private static final List<String> CLAIMS = List.of(
            "Adding zero on the right preserves every natural number.",
            "Adding zero on the left preserves every natural number.",
            "Adding zero on both sides also preserves the number.");
    private final ProofStage stage = new ProofStage();
    @TempDir Path root;
    private Path profile, source;
    private String id, sourceKey;
    private ResearchRun checkpoint;

    private Notebook reopen() throws IOException {
        return new Notebook(GAME, profile, Path.of(Preference.COLLECTION.read(profile).orElseThrow()));
    }

    private Stage.Context context(Notebook book) throws IOException {
        return new Stage.Context(book, GAME, profile, book.run(id).orElseThrow(), 1, 70, Stage.revisionOf(book, id));
    }

    private String position(Notebook book, int expected) throws IOException {
        var current = context(book);
        var prompt = stage.context(current);
        var match = POSITION.matcher(prompt);
        assertTrue(match.find());
        assertEquals(Integer.toString(expected), match.group(2));
        assertFalse(prompt.contains("PrivateClaims") || prompt.contains("Nat.add_zero"));
        assertEquals(CLAIMS.size(), ClaimDesk.pendingCount(book, id, 1, profile));
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v1.json").isEmpty());
        return match.group(1);
    }

    private void checkPrefix(String key, int expected) throws IOException {
        try (var files = Files.list(profile.resolve("proof-batches"))) {
            var records = files.filter(file -> file.getFileName().toString().matches(key + "[0-9a-f]{48}\\.json"))
                    .toList();
            assertEquals(1, records.size());
            var prefix = JSON.readTree(Files.readAllBytes(records.getFirst())).path("prefix");
            assertEquals(expected, prefix.size());
            assertEquals("PrivateClaims.first", prefix.at("/0/target").asText());
            assertEquals("(n : Nat) : n + 0 = n", prefix.at("/0/statement").asText());
            assertEquals("exact Nat.add_zero n", prefix.at("/0/proof").asText());
        }
    }

    private void submit(Notebook book, ResearchRun before, ObjectNode data) throws Exception {
        String rules = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var reserved = book.saveRun(id, before.dispatch(Stage.revisionOf(book, id), rules));
        var now = Instant.now();
        var answer = new Stage.Answer(data, "synthetic", false, now, now, false, StepReport.Meaning.INCOMPLETE);
        var evidence = stage.apply(context(book), answer, null);
        assertFalse(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        var report = new StepReport(evidence.revision(), "尚未完成。", StepReport.Meaning.INCOMPLETE, "尚未完成",
                evidence.gaps(), evidence.receipts(), evidence.gaps().size());
        book.saveRun(id, reserved.finish(reserved.pending().id(), report));
    }

    private static ObjectNode inventory(String firstTarget) {
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        for (int i = 0; i < CLAIMS.size(); i++) {
            claims.addObject().put("line", i + 1).put("statement", CLAIMS.get(i)).put("evidenceLine", i + 1)
                    .put("target", i == 0 ? firstTarget : "PrivateClaims.name" + i).put("premises", "Natural numbers");
        }
        return data;
    }

    @BeforeEach void saveOneOfThree() throws Exception {
        profile = root.resolve("profile");
        source = Files.createDirectory(root.resolve("source"));
        Preference.COLLECTION.save(profile, source.toString());
        var original = reopen();
        id = original.start(original.topics().add("Identities", "Check the identities.").id(),
                "leanprover/lean4:v4.37.1", 2).id();
        original.saveDraft(id, "Identities", String.join("\n", CLAIMS));
        submit(original, ResearchRun.start(id, 4, 2), inventory("PrivateClaims.first"));
        sourceKey = position(original, 1);
        var batch = JSON.createObjectNode();
        batch.putArray("claims");
        batch.putObject("proofBatch").put("key", sourceKey).put("start", 1).putArray("items").addObject()
                .put("statement", "(n : Nat) : n + 0 = n").put("proof", "exact Nat.add_zero n");
        submit(original, original.run(id).orElseThrow(), batch);
        checkpoint = original.run(id).orElseThrow();
        assertEquals(ResearchRun.Status.LIMIT, checkpoint.status());
        assertEquals(sourceKey, position(reopen(), 2));
    }

    private void switchTo(Path target, CollectionMigration.Verified copy) throws IOException {
        StudioCollectionSwitch.prepare(GAME, profile, reopen(), target, copy).commit(copy != null);
        assertEquals(target, reopen().collection());
    }

    private void returnToOriginal() throws IOException {
        switchTo(source, null);
        var book = reopen();
        assertEquals(checkpoint, book.run(id).orElseThrow());
        assertEquals("PrivateClaims.first", ClaimDesk.pendingCandidates(book, id, 1, profile).getFirst().target());
        assertEquals(sourceKey, position(book, 2));
        checkPrefix(sourceKey, 1);
    }

    @Test void verifiedSwitchRebindsThePrefixWithoutSharingSubsequentEdits() throws Exception {
        Path target = root.resolve("copy");
        var copy = CollectionMigration.preview(source, target, profile).copy();
        assertEquals(sourceKey, position(reopen(), 2));
        switchTo(target, copy);
        var duplicate = reopen();
        assertEquals(checkpoint, duplicate.run(id).orElseThrow());
        String targetKey = position(duplicate, 2);
        assertNotEquals(sourceKey, targetKey);
        assertFalse(Files.exists(target.resolve("proof-batches")));
        checkPrefix(targetKey, 1);

        var second = JSON.createObjectNode();
        second.putArray("claims");
        second.putObject("proofBatch").put("key", targetKey).put("start", 2).putArray("items").addObject()
                .put("statement", "(n : Nat) : 0 + n = n").put("proof", "exact Nat.zero_add n");
        submit(duplicate, checkpoint.extend(), second);
        assertEquals(targetKey, position(reopen(), 3));
        checkPrefix(targetKey, 2);
        returnToOriginal();

        switchTo(target, null);
        assertEquals(targetKey, position(reopen(), 3));
        var resumed = reopen();
        submit(resumed, resumed.run(id).orElseThrow(), inventory("PrivateClaims.revised"));
        assertNotEquals(targetKey, position(reopen(), 1));
        returnToOriginal();
    }

    @Test void aCopyOfAnotherLibraryDoesNotAuthorizeTransferringThisLibrarysDraft() throws Exception {
        Path other = root.resolve("other");
        CollectionMigration.preview(source, other, profile).copy();
        Path target = root.resolve("copy");
        var unrelated = CollectionMigration.preview(other, target, profile).copy();
        assertThrows(IOException.class, () -> StudioCollectionSwitch.prepare(GAME, profile, reopen(), target, unrelated));
        assertEquals(source, reopen().collection());
        var result = StudioCollectionSwitch.prepare(GAME, profile, reopen(), target, null).commit(true);
        assertEquals(target, result.notebook().collection());
        assertEquals(0, ClaimDesk.pendingCount(reopen(), id, 1, profile));
        returnToOriginal();
    }

    @Test void aDamagedPartialProofDoesNotGrantProgressOrRollbackADurableSwitch() throws Exception {
        Path target = root.resolve("copy");
        var copy = CollectionMigration.preview(source, target, profile).copy();
        Path file;
        try (var files = Files.list(profile.resolve("proof-batches"))) {
            file = files.filter(f -> f.getFileName().toString().startsWith(sourceKey)).findFirst().orElseThrow();
        }
        Files.writeString(file, "broken");
        var result = StudioCollectionSwitch.prepare(GAME, profile, reopen(), target, copy).commit(true);
        assertEquals(target, reopen().collection());
        assertTrue(result.message().contains("证明草稿未能核对"), result.message());
        assertFalse(POSITION.matcher(stage.context(context(reopen()))).find());
        assertEquals("broken", Files.readString(file));
    }

    @Test void manualSwitchToAnIdenticalCopyDoesNotInheritThePrefix() throws Exception {
        Path target = root.resolve("separate");
        CollectionMigration.preview(source, target, profile).copy();
        switchTo(target, null);
        var other = reopen();
        assertEquals(checkpoint, other.run(id).orElseThrow());
        assertEquals(0, ClaimDesk.pendingCount(other, id, 1, profile));
        assertFalse(POSITION.matcher(stage.context(context(other))).find());
        submit(other, checkpoint.extend(), inventory("PrivateClaims.first"));
        assertNotEquals(sourceKey, position(reopen(), 1));
        returnToOriginal();
    }
}
