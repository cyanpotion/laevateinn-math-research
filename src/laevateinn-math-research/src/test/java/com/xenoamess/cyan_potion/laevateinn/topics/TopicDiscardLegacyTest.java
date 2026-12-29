package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** A pre-F archive has the original candidate numbers but no stored discard faces. */
final class TopicDiscardLegacyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String DATE = "2026-01-01";
    private final String id = UUID.randomUUID().toString();
    @TempDir Path profile;

    private Path topics() { return profile.resolve("topics"); }
    private Path archive() { return topics().resolve("pool.json"); }
    private Path batch() { return topics().resolve(id); }
    private TopicPool reopen() throws IOException { return new TopicPool(profile, profile.resolve("no-rules")); }

    private ObjectNode legacy() {
        var state = JSON.createObjectNode();
        state.putArray("cards");
        state.putArray("frozen");
        var record = state.putArray("batches").addObject().put("id", id).put("target", 1)
                .put("focus", "Trees").put("cutoff", DATE).put("registered", 2).put("report", "");
        record.putArray("cards");
        record.putArray("issues").add("T1 缺少 title").add("T2 冻结");
        record.putObject("weights");
        record.putObject("targets");
        return state;
    }

    private static ObjectNode record(ObjectNode state) { return (ObjectNode) state.at("/batches/0"); }

    private static ObjectNode response() {
        var reply = JSON.createObjectNode().put("cutoff", DATE);
        var candidates = reply.putArray("candidates");
        candidates.addObject().put("question", "Missing title");
        var row = candidates.addObject().put("title", "Trees").put("question", "How many trees?")
                .put("field", "Graphs").put("source", "https://example.org/trees")
                .put("evidence", "Section 2").put("reason", "Check the count").put("condition", "Check the root")
                .put("overlap", "clear").put("freeze", "Already counted").put("confidence", "中")
                .put("localDecision", true);
        var points = row.putArray("points");
        for (int i = 0; i < 8; i++) points.add(4);
        return reply;
    }

    private void save(ObjectNode state) throws IOException {
        Files.createDirectories(topics());
        Files.writeString(archive(), state.toPrettyString());
    }

    @Test void reconstructsOnlyTheNumberedCandidateWithoutRewritingEitherOriginal() throws IOException {
        save(legacy());
        var research = Files.createDirectory(batch()).resolve("research.json");
        Files.writeString(research, response().toPrettyString());
        byte[] before = Files.readAllBytes(archive()), reply = Files.readAllBytes(research);
        var replay = reopen().latestReveal().orElseThrow();
        assertEquals(2, replay.registered());
        assertEquals(1, replay.deficit());
        assertTrue(replay.cards().isEmpty());
        assertEquals(1, replay.discards().size());
        var face = replay.discards().getFirst();
        assertEquals(id, face.batchId());
        assertEquals("F", face.badge());
        assertEquals("Trees", face.title());
        assertEquals("How many trees?", face.question());
        assertEquals("https://example.org/trees", face.source());
        assertEquals("Section 2", face.evidence());
        assertEquals("T2 冻结", face.reason().lines().findFirst().orElseThrow());
        assertEquals(List.of(face), reopen().discards());
        assertEquals(replay, reopen().latestReveal().orElseThrow());
        assertTrue(reopen().cards().isEmpty());
        assertArrayEquals(before, Files.readAllBytes(archive()));
        assertArrayEquals(reply, Files.readAllBytes(research));
        try (var files = Files.list(batch())) {
            assertEquals(List.of(research), files.toList());
        }
    }

    @Test void aLargeLegacyReplyRestoresTheWholeEvidenceWithoutChangingTheOriginalDecision() throws IOException {
        var state = legacy();
        save(state);
        var reply = response();
        String evidence = "x".repeat(20_000_001) + " end";
        ((ObjectNode) reply.at("/candidates/1")).put("evidence", evidence);
        var file = Files.createDirectory(batch()).resolve("research.json");
        JSON.writeValue(file.toFile(), reply);
        assertTrue(Files.size(file) > 16 * 1024 * 1024);
        var face = reopen().latestReveal().orElseThrow().discards().getFirst();
        assertEquals("F", face.grade());
        assertEquals("T2 冻结", face.reason().lines().findFirst().orElseThrow());
        assertEquals(evidence, face.evidence());
        assertEquals(state.toPrettyString(), Files.readString(archive()));
    }

    @Test void aFiveDigitPendingFaceSurvivesLegacyArchiveAndCheckpointRecovery() throws IOException {
        var state = legacy();
        var issues = record(state).put("registered", 10_000).putArray("issues");
        String draw = UUID.randomUUID().toString();
        state.putObject("draws").putObject("a".repeat(64)).put("id", draw)
                .putArray("turns").addObject().put("rules", "b".repeat(64)).put("batch", id);
        var reply = JSON.createObjectNode().put("cutoff", DATE);
        var rows = reply.putArray("candidates");
        for (int i = 1; i < 10_000; i++) {
            issues.add("T" + i + " 缺少 title");
            rows.addNull();
        }
        issues.add("T10000 与前作的重合情况待核");
        rows.addObject().put("title", "Trees").put("question", "How many trees?");
        save(state);
        Files.writeString(Files.createDirectory(batch()).resolve("research.json"), reply.toString());
        var result = reopen().latestReveal().orElseThrow();
        assertEquals(draw, result.id());
        assertEquals(10_000, result.registered());
        assertEquals("T10000 与前作的重合情况待核", result.issues().getLast());
        assertEquals(1, result.discards().size());
        assertTrue(result.discards().getFirst().pendingReview());
        assertEquals("Trees", result.discards().getFirst().title());
        assertEquals(state.toPrettyString(), Files.readString(archive()));
    }

    @Test void issueNumbersStillRejectCorruptOrNoncanonicalPositions() throws IOException {
        Files.createDirectories(batch());
        Files.writeString(batch().resolve("research.json"), response().toString());
        for (String bad : List.of("T0", "T1", "T3", "T02", "T+2", "T-2", "T２", "T2147483648", "T4294967298")) {
            var state = legacy();
            record(state).putArray("issues").add("T1 缺少 title").add(bad + " 冻结");
            save(state);
            assertThrows(IOException.class, reopen()::latestReveal, bad);
            assertTrue(reopen().discards().isEmpty(), bad);
        }
    }

    private void noFace() throws IOException {
        byte[] before = Files.readAllBytes(archive());
        assertTrue(reopen().latestReveal().isEmpty());
        assertTrue(reopen().discards().isEmpty());
        assertTrue(reopen().cards().isEmpty());
        assertArrayEquals(before, Files.readAllBytes(archive()));
    }

    @Test void missingReplyNeverUsesTheReportPathOrANeighboringBatch() throws IOException {
        var state = legacy();
        var other = Files.createDirectory(profile.resolve("other"));
        record(state).put("report", other.resolve("topic-review.md").toString());
        save(state);
        var neighbor = Files.createDirectory(topics().resolve(UUID.randomUUID().toString()));
        for (var directory : List.of(other, neighbor)) {
            Files.writeString(directory.resolve("research.json"), response().toString());
        }
        noFace();
        assertTrue(Files.notExists(batch()));
        Files.createDirectory(batch());
        noFace();
        assertTrue(Files.notExists(batch().resolve("research.json")));
    }

    @Test void directoryTraversalIsNotABatchId() throws IOException {
        var state = legacy();
        record(state).put("id", "../other");
        save(state);
        var file = Files.createDirectory(profile.resolve("other")).resolve("research.json");
        var contents = response().toString();
        Files.writeString(file, contents);
        assertTrue(reopen().discards().isEmpty());
        assertThrows(IOException.class, reopen()::latestReveal);
        assertEquals(contents, Files.readString(file));
        assertEquals(state.toPrettyString(), Files.readString(archive()));
    }

    @Test void mismatchedOrIncompleteCandidateArchivesAreNotReused() throws IOException {
        save(legacy());
        var file = Files.createDirectory(batch()).resolve("research.json");
        var extra = response();
        extra.withArray("candidates").addObject().put("title", "Unexpected candidate");
        var missing = response();
        ((ObjectNode) missing.at("/candidates/1")).remove("question");
        for (var data : List.of(extra.toString(), response().put("cutoff", "2026-01-02").toString(),
                missing.toString(), response() + "{}", "{")) {
            Files.writeString(file, data);
            noFace();
            assertEquals(data, Files.readString(file));
        }
    }

    @Test void redirectedBatchOrSharedReplyCannotSupplyAnotherProfilesCandidate() throws Exception {
        save(legacy());
        var other = Files.createDirectory(profile.resolve("other"));
        var source = Files.writeString(other.resolve("research.json"), response().toString());
        var original = Files.readAllBytes(source);
        try {
            Files.createSymbolicLink(batch(), other);
        } catch (FileSystemException unavailable) {
            if (java.io.File.separatorChar != '\\') throw unavailable;
            // Windows can require elevation for symbolic links. A junction is also a redirected directory.
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", id, "..\\other")
                    .directory(topics().toFile()).start();
            assertEquals(0, child.waitFor());
        }
        try {
            noFace();
        } finally {
            Files.delete(batch());
        }
        var alias = Files.createLink(Files.createDirectory(batch()).resolve("research.json"), source);
        noFace();
        assertTrue(Files.isSameFile(alias, source));
        assertArrayEquals(original, Files.readAllBytes(source));
    }

    @Test void explicitEmptyListIsAuthoritativeEvenWhenTheOldReplyStillExists() throws IOException {
        var state = legacy();
        record(state).putArray("discards");
        save(state);
        Files.writeString(Files.createDirectory(batch()).resolve("research.json"), response().toString());
        noFace();
    }

    @Test void onlyTheMissingDiscardsPropertyIsOptional() throws IOException {
        var state = legacy();
        record(state).putNull("discards");
        reject(state);
        for (String field : List.of("id", "target", "focus", "cutoff", "registered", "cards", "issues",
                "report", "weights", "targets")) {
            var damaged = legacy();
            record(damaged).remove(field);
            reject(damaged);
        }
    }

    private void reject(ObjectNode state) throws IOException {
        save(state);
        byte[] before = Files.readAllBytes(archive());
        var pool = reopen();
        assertThrows(IOException.class, pool::latestReveal);
        assertThrows(IOException.class, pool::discards);
        assertThrows(IOException.class, pool::cards);
        assertArrayEquals(before, Files.readAllBytes(archive()));
    }
}
