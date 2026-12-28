package com.xenoamess.cyan_potion.laevateinn.storage;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PaperStoreProofTest {
    private static final int COUNT = 20_001;
    private static final String REGISTER = "research/claims.json";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path shelf;

    private static String digest(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test void committedRegisterAndInterruptedSaveUseTheWholeManuscript() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("paper", "Weighted paths").directory();
        String source = "For each path, the total weight is nonnegative.";
        store.saveDraft("paper", source, null);
        var evidence = new KnowledgeIndex.Evidence("lean/Challenge.lean", "Test", "a".repeat(64));
        var assumptions = IntStream.rangeClosed(1, 48).mapToObj(i ->
                "The weight of edge " + i + " is a nonnegative integer bounded above by n.").toList();
        var rows = IntStream.rangeClosed(1, COUNT).mapToObj(i ->
                new KnowledgeIndex.Claim("P" + i, "Path.weight" + i, "", "Path " + i + " has nonnegative weight.",
                        assumptions, KnowledgeIndex.Status.UNCHECKED, "", List.of(), List.of("L1"), evidence,
                        List.of())).toList();
        var register = new KnowledgeIndex.Manuscript("paper", 1, digest(source.getBytes(UTF_8)), rows);
        byte[] bytes = JSON.writeValueAsBytes(register);
        assertTrue(bytes.length > 64 << 20);
        store.saveEvidenceIf("paper", REGISTER, Optional.empty(), bytes, () -> true);
        var reopened = new PaperStore(shelf);
        assertThrows(IOException.class, () -> reopened.readCommittedEvidence("paper", REGISTER, bytes.length - 1));
        assertArrayEquals(bytes, reopened.readCommittedEvidence("paper", REGISTER).orElseThrow());

        // The write reached master but its reservation survived. Reopening never retires it.
        Path marker = Files.writeString(root.resolve(".local/evidence-pending.json"),
                "{\"relative\":\"" + REGISTER + "\",\"sha256\":\"-\"}");
        assertTrue(PaperStore.committedEvidence(root));
        assertArrayEquals(bytes, reopened.readEvidence("paper", REGISTER).orElseThrow());
        assertTrue(Files.exists(marker));

        // A later replacement may have a small current file but a large .local/evidence-prior.
        byte[] next = JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript("paper", 1,
                register.sourceSha256(), List.of(rows.getFirst())));
        reopened.saveEvidence("paper", REGISTER, Optional.of(bytes), next);
        assertFalse(Files.exists(marker));
        Files.write(root.resolve(".local/evidence-prior"), bytes);
        Files.writeString(marker, "{\"relative\":\"" + REGISTER + "\",\"sha256\":\"" + digest(bytes) + "\"}");
        assertTrue(PaperStore.committedEvidence(root));
        assertArrayEquals(next, reopened.readCommittedEvidence("paper", REGISTER).orElseThrow());
    }

    @Test void bothToolsKeepEveryTargetInOneCommittedReplay() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("paper", "Paths").directory();
        var targets = IntStream.rangeClosed(1, COUNT).mapToObj(i ->
                new Formalization.Target("P" + i, "Path.weight" + i, "a".repeat(64), false, false,
                        false, false, false, List.of("Path.weight"), List.of())).toList();
        var inputs = new Formalization.Inputs("local", "b".repeat(64), "Challenge", "c".repeat(64),
                "Solution", "d".repeat(64), "");
        var runs = List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR).stream().map(tool ->
                new Formalization.Run(tool, inputs, "local", "local", "test", "test", true, false,
                        true, List.of("test"), "missing definition", 1, false, targets)).toList();
        var replay = new Formalization.Replay("v1", "session", "e".repeat(64), runs);
        byte[] bytes = JSON.writeValueAsBytes(replay);
        assertTrue(bytes.length > 8 << 20);
        String path = "research/proofs/" + digest(bytes) + ".json";
        store.saveEvidence("paper", path, Optional.empty(), bytes);
        var reopened = new PaperStore(shelf);
        assertThrows(IOException.class, () -> reopened.readEvidence("paper", path, 2 << 20));
        byte[] saved = reopened.readCommittedEvidence("paper", path, bytes.length).orElseThrow();
        assertArrayEquals(bytes, saved);
        assertEquals(replay, JSON.readValue(saved, Formalization.Replay.class));
        saved[saved.length - 1] ^= 1;
        Files.write(root.resolve(path), saved);
        assertThrows(IOException.class, () -> reopened.readCommittedEvidence("paper", path));
    }
}
