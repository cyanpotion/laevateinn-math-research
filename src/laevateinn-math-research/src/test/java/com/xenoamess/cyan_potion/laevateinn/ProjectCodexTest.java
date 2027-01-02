package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static java.nio.file.StandardOpenOption.APPEND;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic native transcripts only. No player profile or server process is needed. */
final class ProjectCodexTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String FIRST = "{\"type\":\"response_item\",\"payload\":\"初稿 𝔸\"}\r\n";
    private static final String NEXT = "{\"type\":\"response_item\",\"payload\":\"复核\"}\n";
    private final UUID owner = UUID.randomUUID(), request = UUID.randomUUID(), thread = UUID.randomUUID();
    @TempDir Path temp;
    private Path paper, state, run;

    @BeforeEach void prepare() throws IOException {
        paper = Files.createDirectories(temp.resolve("论文集合/trees"));
        state = paper.resolve(".local/threads");
        run = state.resolve(owner.toString()).resolve(request.toString());
    }

    private static String session(UUID id) {
        return "sessions/2026/11/08/rollout-2026-11-08T20-10-09-" + id + ".jsonl";
    }

    private static Path source(Path run, UUID thread, String content) throws IOException {
        Path path = run.resolve("codex-home").resolve(session(thread));
        Files.createDirectories(path.getParent());
        return Files.writeString(path, content);
    }

    private Path saved(UUID id) {
        return paper.resolve("private/codex").resolve(session(id));
    }

    private Path index(UUID id) {
        return paper.resolve("private/codex/requests/" + id + ".json");
    }

    @Test void nativeCwdIsOnlyDataAndReopeningDoesNotNeedTheProcessDirectory() throws Exception {
        ProjectCodex.sync(paper);
        assertFalse(Files.exists(state));
        assertFalse(Files.exists(paper.resolve("private")));

        assertEquals(state, ProjectCodex.state(paper));
        assertTrue(Files.isDirectory(state));
        var cwd = Files.createDirectories(run.resolve("work"));
        String header = JSON.writeValueAsString(Map.of("type", "session_meta",
                "payload", Map.of("cwd", cwd.toString(), "id", thread))) + "\n";
        var file = source(run, thread, header + FIRST);
        Files.writeString(run.resolve("codex-home/auth.json"), "synthetic-login");
        Files.writeString(run.resolve("codex-home/history.jsonl"), "unrelated history");
        Files.writeString(file.resolveSibling("auth.json"), "nested-login");
        Files.writeString(file.resolveSibling("rollout-copy.jsonl"), NEXT);
        Files.writeString(file.resolveSibling(file.getFileName() + ".bak"), NEXT);
        Files.delete(cwd);

        assertEquals(state, ProjectCodex.state(paper.toRealPath()));
        ProjectCodex.sync(paper);
        assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(saved(thread)));
        assertEquals(JSON.valueToTree(Map.of("threadId", thread.toString(), "requestId", request.toString(),
                "session", "private/codex/" + session(thread))), JSON.readTree(Files.readString(index(request))));
        try (var files = Files.walk(paper.resolve("private"))) {
            assertEquals(Set.of(saved(thread), index(request)),
                    files.filter(Files::isRegularFile).collect(Collectors.toSet()));
        }
    }

    @Test void nativeArchiveAndUnarchivePreserveTheSameIndexAndFullTranscript() throws Exception {
        var file = source(run, thread, FIRST);
        var folder = Files.createDirectories(run.resolve("codex-home/archived_sessions"));
        var archived = Files.move(file, folder.resolve(file.getFileName()));
        Files.writeString(folder.resolve("auth.json"), "private");
        ProjectCodex.sync(paper, owner, request);
        assertEquals(FIRST, Files.readString(saved(thread)));
        var metadata = RecoveryFiles.fileKey(index(request));
        Files.move(archived, file);
        Files.writeString(file, NEXT, APPEND);
        ProjectCodex.sync(paper);
        assertEquals(FIRST + NEXT, Files.readString(saved(thread)));
        assertEquals(metadata, RecoveryFiles.fileKey(index(request)));
        Files.copy(file, archived);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        assertEquals(FIRST + NEXT, Files.readString(saved(thread)));
    }

    @Test void liveCoordinatorAppendsOnlyTheSuffixAndRepeatedArchiveIsIdempotent() throws Exception {
        String first = FIRST.repeat(5000);
        var file = source(run, thread, first);
        ProjectCodex.sync(paper, owner, request);
        var key = RecoveryFiles.fileKey(saved(thread));
        var metadata = RecoveryFiles.fileKey(index(request));
        Files.writeString(file, NEXT, APPEND);
        var followUp = UUID.randomUUID();
        Files.createDirectory(run.resolveSibling(followUp.toString()));
        ProjectCodex.sync(paper, owner, request);
        assertEquals(first + NEXT, Files.readString(saved(thread)));
        ProjectCodex.sync(paper);
        assertEquals(key, RecoveryFiles.fileKey(saved(thread)));
        assertEquals(metadata, RecoveryFiles.fileKey(index(request)));
        assertEquals(first + NEXT, Files.readString(saved(thread)));
        assertFalse(Files.exists(index(followUp)));
    }

    @Test void coldResumeKeepsTheOriginalAndTheRevertedBranchUnderSeparateRequestIndexes() throws Exception {
        var original = source(run, thread, FIRST + NEXT);
        ProjectCodex.sync(paper, owner, request);
        var id = UUID.randomUUID();
        var later = run.resolveSibling(id.toString());
        var branch = source(later, thread, FIRST + "different ending\n");
        var checkpoints = Files.createDirectory(run.resolve("checkpoints"));
        var descriptor = Files.writeString(checkpoints.resolve("local"), "verified checkpoint");
        var digest = RecoveryFiles.digest(descriptor);
        Files.move(descriptor, checkpoints.resolve(digest + ".json"));
        var marker = later.resolve("resumed-from");
        Files.writeString(marker, request + " " + UUID.randomUUID() + " " + digest);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper, owner, id));
        assertFalse(Files.exists(index(id)));
        Files.writeString(marker, request + " " + thread + " " + digest);
        ProjectCodex.sync(paper, owner, id);
        var resumed = saved(thread).getParent().resolve("resumed-" + id).resolve(branch.getFileName());
        assertEquals(paper.relativize(resumed).toString().replace('\\', '/'),
                JSON.readTree(Files.readString(index(id))).get("session").textValue());
        assertEquals(thread.toString(), JSON.readTree(Files.readString(index(id))).get("threadId").textValue());
        Files.writeString(branch, NEXT, APPEND);
        ProjectCodex.sync(paper);
        ProjectCodex.sync(paper);
        assertEquals(Files.readString(original), Files.readString(saved(thread)));
        assertEquals(Files.readString(branch), Files.readString(resumed));
        Files.writeString(branch, FIRST);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper, owner, id));
        assertEquals(FIRST + "different ending\n" + NEXT, Files.readString(resumed));
    }

    @Test void acknowledgedFollowUpIsRecoveredWhenTheFirstSyncPrecedesTheRollout() throws Exception {
        var follow = UUID.randomUUID();
        var turn = UUID.randomUUID();
        Files.createDirectories(run);
        Files.createDirectory(run.resolveSibling(follow.toString()));
        ProjectCodex.followUp(paper, owner, request, follow, thread, turn);
        ProjectCodex.sync(paper);
        assertFalse(Files.exists(index(follow)));
        source(run, thread, FIRST + NEXT);
        ProjectCodex.sync(paper);
        var key = RecoveryFiles.fileKey(index(follow));
        ProjectCodex.sync(paper, owner, request);
        assertEquals(key, RecoveryFiles.fileKey(index(follow)));
        assertEquals(JSON.valueToTree(Map.of("requestId", follow.toString(), "firstRequestId", request.toString(),
                "threadId", thread.toString(), "turnId", turn.toString(), "session", "private/codex/" + session(thread))),
                JSON.readTree(Files.readString(index(follow))));
        assertThrows(IOException.class, () -> ProjectCodex.followUp(paper, owner, request, follow, thread, UUID.randomUUID()));
    }

    @Test void followUpRequiresTheSameOwnerAndThreadAndCannotReplaceAnIndex() throws Exception {
        var other = UUID.randomUUID();
        var follow = UUID.randomUUID();
        var turn = UUID.randomUUID();
        var file = source(run, thread, FIRST);
        Files.createDirectories(state.resolve(other.toString()).resolve(follow.toString()));
        assertThrows(IOException.class, () -> ProjectCodex.followUp(paper, owner, request, follow, thread, turn));
        Files.createDirectory(run.resolveSibling(follow.toString()));
        ProjectCodex.sync(paper);
        Files.writeString(file, NEXT, APPEND);
        ProjectCodex.followUp(paper, owner, request, follow, thread, turn);
        Files.writeString(index(follow), "unrelated");
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        assertEquals("unrelated", Files.readString(index(follow)));
        assertEquals(FIRST, Files.readString(saved(thread)));
        Files.delete(index(follow));
        Files.writeString(run.resolve("paper-turns").resolve(follow.toString()), UUID.randomUUID() + " " + turn);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        assertFalse(Files.exists(index(follow)));
    }

    @Test void singleRunSyncIsScopedAndFullSyncFindsBothAccountLayouts() throws Exception {
        var otherOwner = UUID.randomUUID();
        var other = UUID.randomUUID();
        var otherThread = UUID.randomUUID();
        var legacy = UUID.randomUUID();
        var legacyThread = UUID.randomUUID();
        source(run, thread, FIRST);
        source(state.resolve(otherOwner.toString()).resolve(other.toString()), otherThread, NEXT);
        var old = source(state.resolve(legacy.toString()), legacyThread, FIRST);
        ProjectCodex.sync(paper, owner, request);
        assertEquals(FIRST, Files.readString(saved(thread)));
        assertFalse(Files.exists(saved(otherThread)));
        assertFalse(Files.exists(saved(legacyThread)));
        ProjectCodex.sync(paper, null, legacy);
        assertEquals(FIRST, Files.readString(saved(legacyThread)));
        Files.writeString(old, NEXT, APPEND);
        var follow = UUID.randomUUID();
        Files.createDirectory(state.resolve(follow.toString()));
        ProjectCodex.followUp(paper, null, legacy, follow, legacyThread, UUID.randomUUID());
        ProjectCodex.sync(paper);
        assertEquals(legacy.toString(), JSON.readTree(Files.readString(index(follow))).required("firstRequestId").textValue());
        assertEquals(FIRST + NEXT, Files.readString(saved(legacyThread)));
        assertEquals(NEXT, Files.readString(saved(otherThread)));
        assertTrue(Files.isRegularFile(index(legacy)));
        assertTrue(Files.isRegularFile(index(other)));
    }

    @Test void sameNameOnAnotherShelfIsIsolatedAndAReopenedPaperNeedsNoProfileState() throws Exception {
        var other = Files.createDirectories(temp.resolve("other/trees"));
        var newProfile = temp.resolve("other-player");
        assertNotEquals(state, ProjectCodex.state(other));
        assertEquals(state, ProjectCodex.state(paper));
        source(run, thread, FIRST);
        source(ProjectCodex.state(other).resolve(owner.toString()).resolve(request.toString()), thread, NEXT);
        ProjectCodex.sync(other);
        assertFalse(Files.exists(saved(thread)));
        ProjectCodex.sync(paper);
        assertEquals(FIRST, Files.readString(saved(thread)));
        assertEquals(NEXT, Files.readString(other.resolve("private/codex").resolve(session(thread))));
        assertFalse(Files.exists(newProfile));
    }

    @Test void neitherDivergentNorShortenedSourcesCanOverwriteTheArchive() throws Exception {
        var file = source(run, thread, FIRST);
        ProjectCodex.sync(paper);
        Files.writeString(file, NEXT + FIRST);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        Files.writeString(file, "");
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper, owner, request));
        assertEquals(FIRST, Files.readString(saved(thread)));
        Files.writeString(index(request), "other record");
        Files.writeString(file, FIRST + NEXT);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        assertEquals("other record", Files.readString(index(request)));
        assertEquals(FIRST, Files.readString(saved(thread)));
    }

    @Test void twoNativeThreadsForOneProcessCannotProduceAnAmbiguousIndex() throws Exception {
        source(run, thread, FIRST);
        source(run, UUID.randomUUID(), NEXT);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        assertFalse(Files.exists(index(request)));
        assertFalse(Files.exists(saved(thread)));
    }

    @Test void aHardLinkedSourceOrTargetIsNeverTrusted() throws Exception {
        var file = source(run, thread, FIRST);
        var outside = Files.createLink(temp.resolve("unrelated"), file);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        assertFalse(Files.exists(saved(thread)));
        Files.delete(outside);
        Files.createDirectories(saved(thread).getParent());
        Files.createLink(saved(thread), Files.writeString(outside, ""));
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper, owner, request));
        assertEquals("", Files.readString(outside));
        assertFalse(Files.exists(index(request)));
    }

    private static void link(Path path, Path outside) throws Exception {
        if (java.io.File.separatorChar == '\\') {
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    path.toString(), outside.toString()).start();
            assertEquals(0, process.waitFor());
        } else {
            Files.createSymbolicLink(path, outside);
        }
    }

    @Test void redirectedSourceAndDestinationFoldersAreRejected() throws Exception {
        var outside = Files.createDirectory(temp.resolve("unrelated"));
        link(paper.resolve(".local"), outside);
        assertThrows(IOException.class, () -> ProjectCodex.state(paper));
        assertFalse(Files.exists(outside.resolve("threads")));
        Files.delete(paper.resolve(".local"));
        Files.createDirectories(run);
        link(run.resolve("codex-home"), outside);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper));
        Files.delete(run.resolve("codex-home"));
        source(run, thread, FIRST);
        link(paper.resolve("private"), outside);
        assertThrows(IOException.class, () -> ProjectCodex.sync(paper, owner, request));
        assertFalse(Files.exists(outside.resolve("codex")));
        Files.delete(paper.resolve("private"));
    }
}
