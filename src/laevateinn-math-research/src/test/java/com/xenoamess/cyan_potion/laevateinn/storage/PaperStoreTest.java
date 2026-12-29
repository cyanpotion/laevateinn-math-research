package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PaperStoreTest {
    private static final String WORKFLOW = "research/workflow/state.json";
    private static final String TITLE = "四叶树 · Lævateinn";
    private static final byte[] PDF = "%PDF-1.4\n% test\n%%EOF".getBytes(StandardCharsets.US_ASCII);

    @TempDir
    Path temp;

    private Path shelfCopy(String directory, String id) throws IOException {
        var root = Files.createDirectory(temp.resolve(directory));
        Files.writeString(root.resolve("paper.json"), """
                {"schema":1,"paper_id":"%s","title":"Private title","versions":[]}
                """.formatted(id));
        return root;
    }

    @Test
    void workflowBatchProjectsEachUniquePaperOnceInDirectoryOrderAndCountsEveryAmbiguousCopy() throws Exception {
        var expected = new ArrayList<String>();
        for (int i = 0; i < 100; i++) {
            String id = "id" + (100 - i);
            shelfCopy("folder-%03d".formatted(i), id);
            expected.add(id);
        }
        shelfCopy("duplicate-a", "ambiguous");
        shelfCopy("duplicate-b", "ambiguous");
        shelfCopy("duplicate-c", "ambiguous");
        shelfCopy(".creating-not-ready", "id1");
        var visits = new ArrayList<String>();
        var batch = new PaperStore(temp).readWorkflows((entry, bytes) -> {
            assertTrue(bytes.isEmpty());
            visits.add(entry.paper().id());
            return entry.paper().id();
        });
        assertEquals(expected, visits);
        assertEquals(expected, batch.readable());
        assertEquals(List.of("ambiguous", "ambiguous", "ambiguous"), batch.unavailable());
        assertFalse(batch.toString().contains("id100"));
    }

    @Test
    void workflowBatchDropsStaleResultsBeforePublishingAndDoesNotCacheFailures() throws Exception {
        Path renamed = shelfCopy("a", "a");
        Path replaced = shelfCopy("b", "b");
        Path updated = shelfCopy("c", "c");
        Path state = shelfCopy("d", "d").resolve(WORKFLOW);
        Files.createDirectories(state.getParent());
        Files.writeString(state, "old");
        shelfCopy("e", "e");
        shelfCopy("f", "f");
        shelfCopy("g", "g");
        var store = new PaperStore(temp);
        var batch = store.readWorkflows((entry, bytes) -> {
            String id = entry.paper().id();
            if (id.equals("f")) throw new IOException("unreadable");
            if (id.equals("g")) {
                // Simulate a second window changing earlier entries while projection is still in progress.
                Files.move(renamed, temp.resolve("renamed"));
                Files.move(replaced, temp.resolve(".creating-old"));
                shelfCopy("b", "b");
                Path manifest = updated.resolve("paper.json");
                Files.writeString(manifest, Files.readString(manifest).replace("Private title", "New title"));
                Files.writeString(state, "new");
                shelfCopy("copy", "e");
            }
            return id;
        });
        assertEquals(List.of("g"), batch.readable());
        assertEquals(List.of("a", "b", "c", "d", "e", "f"), batch.unavailable());
        var fresh = store.readWorkflows((entry, bytes) -> entry.paper().id());
        assertEquals(List.of("b", "c", "d", "f", "g", "a"), fresh.readable());
        assertEquals(List.of("e", "e"), fresh.unavailable());
    }

    @Test
    void interruptedWorkflowBatchNeverPublishesPartialResults() throws Exception {
        shelfCopy("a", "a");
        shelfCopy("b", "b");
        try {
            assertThrows(InterruptedIOException.class, () -> new PaperStore(temp).readWorkflows((entry, bytes) -> {
                Thread.currentThread().interrupt();
                return entry.paper();
            }));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void archivesReopenIndependentlyByIdAndVersion() throws Exception {
        var shelf = temp.resolve("我的 书架 æ");
        var store = new PaperStore(shelf);
        assertTrue(store.list().isEmpty());
        assertFalse(Files.exists(shelf));
        var a = store.create("a", TITLE);
        var b = store.create("b", TITLE);
        assertEquals(a, store.create("a", "changed title"));
        assertEquals("", store.readDraft("a"));
        assertFalse(Files.exists(shelf.resolve(".git")));
        assertEquals("", git(a.directory(), "remote"));
        assertEquals("Research Desk <desk@example.invalid>", git(a.directory(), "log", "-1", "--format=%an <%ae>"));
        String head = git(b.directory(), "rev-parse", "HEAD");

        String first = "\\section{四叶树}\r\nA ∩ B";
        store.saveDraft("a", first, PDF);
        assertArrayEquals(PDF, Files.readAllBytes(store.pdf("a", 0).orElseThrow()));
        store.saveDraft("a", "next", null);

        Path moved = Files.move(a.directory(), shelf.resolve("移动后的工作目录"));
        var reopened = new PaperStore(shelf);
        assertEquals(2, reopened.list().size());
        var versions = reopened.open("a").versions();
        assertEquals(2, versions.size());
        assertEquals(first, Files.readString(versions.getFirst().source()));
        assertEquals(first, reopened.readVersion("a", 1));
        assertEquals("next", reopened.readDraft("a"));
        assertEquals(moved.resolve("editions/v001/main.pdf").toRealPath(), reopened.pdf("a", 1).orElseThrow());
        assertArrayEquals(PDF, Files.readAllBytes(reopened.pdf("a", 1).orElseThrow()));
        assertTrue(reopened.pdf("a", 2).isEmpty());
        assertTrue(reopened.pdf("a", 0).isEmpty());
        assertEquals("3", git(moved, "rev-list", "--count", "HEAD"));
        assertEquals(head, git(b.directory(), "rev-parse", "HEAD"));
        Path archived = reopened.pdf("a", 1).orElseThrow();
        Files.writeString(archived, "changed");
        Files.writeString(versions.getFirst().source(), "changed");
        assertThrows(IOException.class, () -> reopened.pdf("a", 1));
        assertThrows(IOException.class, () -> reopened.readVersion("a", 1));
        Files.delete(archived);
        assertTrue(reopened.pdf("a", 1).isEmpty());
    }

    @Test
    void buildRecordSharesTheEditionCommitAndRequiresAllThreeArchivedFiles() throws Exception {
        var store = new PaperStore(temp);
        Path root = store.create("p", TITLE).directory();
        store.saveDraft("p", "older source", null);
        assertFalse(Files.readString(root.resolve("paper.json")).contains("buildSha256"));
        byte[] build = "{\"edition\":2,\"log\":\"合成测试\"}\n".getBytes(StandardCharsets.UTF_8);
        store.saveDraft("p", 1, "new source", PDF, build);
        Path archived = root.resolve("editions/v002");
        assertEquals("3", git(root, "rev-list", "--count", "HEAD"));
        assertEquals(List.of("editions/v002/build.json", "editions/v002/main.pdf", "editions/v002/main.tex",
                        "manuscript/main.pdf", "manuscript/main.tex", "paper.json"),
                git(root, "diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD").lines().toList());
        assertEquals(new String(build, StandardCharsets.UTF_8).strip(), git(root, "show", "HEAD:editions/v002/build.json"));
        assertFalse(Files.exists(root.resolve("manuscript/build.json")));
        assertTrue(store.readBuildRecord("p", 1, 0).isEmpty());
        assertThrows(IOException.class, () -> store.readBuildRecord("p", 2, build.length - 1));
        assertThrows(IOException.class, () -> store.readBuildRecord("p", 3, build.length));
        assertThrows(IOException.class, () -> store.saveDraft("p", 1, "stale", PDF, build));
        assertFalse(Files.exists(root.resolve("editions/v003")));
        store.saveDraft("p", 2, "later notes", PDF);
        var reopened = new PaperStore(temp);
        assertTrue(reopened.readBuildRecord("p", 3, build.length).isEmpty());
        assertArrayEquals(build, reopened.readBuildRecord("p", 2, build.length).orElseThrow());
        for (String name : List.of("main.tex", "main.pdf", "build.json")) {
            Path path = archived.resolve(name);
            byte[] good = Files.readAllBytes(path);
            Files.writeString(path, "{\"other\":true}");
            assertThrows(IOException.class, () -> reopened.readBuildRecord("p", 2, 65536));
            Files.delete(path);
            assertThrows(IOException.class, () -> reopened.readBuildRecord("p", 2, 65536));
            Files.write(path, good);
        }
        assertArrayEquals(build, reopened.readBuildRecord("p", 2, build.length).orElseThrow());
    }

    @Test
    void malformedOrUnpairedBuildsCannotReserveAnEdition() throws Exception {
        var store = new PaperStore(temp);
        Path root = store.create("p", TITLE).directory();
        byte[] valid = "{\"edition\":1}".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> store.saveDraft("p", 0, "text", null, valid));
        for (String bad : List.of("", "{}", "[]", "null", "{\"key\":1,\"key\":2}", "{\"key\":1} []",
                "{\"key\":\"" + "x".repeat(65536) + "\"}")) {
            assertThrows(IOException.class,
                    () -> store.saveDraft("p", 0, "text", PDF, bad.getBytes(StandardCharsets.UTF_8)));
        }
        assertThrows(IOException.class, () -> store.saveDraft("p", 0, "text", PDF, new byte[]{(byte) 0xff}));
        assertFalse(Files.exists(root.resolve(".local/save-pending.json")));
        assertFalse(Files.exists(root.resolve("editions")));
        assertEquals("1", git(root, "rev-list", "--count", "HEAD"));
    }

    @Test
    void verifiedReadsAreBoundedAndReturnTheBytesThatWereChecked() throws IOException {
        var store = new PaperStore(temp);
        store.create("p", TITLE);
        String latex = "四叶树";
        var saved = store.saveDraft("p", latex, PDF).versions().getFirst();
        store.saveDraft("p", "source only", null);
        store.verifyArchivedPdf("p", 1);
        store.verifyArchivedPdf("p", 2);
        assertThrows(IOException.class, () -> store.verifyArchivedPdf("p", 0));
        assertThrows(IOException.class, () -> store.verifyArchivedPdf("p", 3));

        int size = latex.getBytes(StandardCharsets.UTF_8).length;
        assertEquals(latex, store.readVersion("p", 1, size));
        assertThrows(IOException.class, () -> store.readVersion("p", 1, size - 1));
        assertThrows(IOException.class, () -> store.readPdf("p", 0, PDF.length));
        assertThrows(IOException.class, () -> store.readPdf("p", 2, PDF.length));
        assertThrows(IOException.class, () -> store.readPdf("p", 1, PDF.length - 1));
        byte[] approved = store.readPdf("p", 1, PDF.length);
        assertArrayEquals(PDF, approved);

        Path original = saved.pdf().orElseThrow();
        byte[] replacement = PDF.clone();
        replacement[7] = '7';
        Files.write(original, replacement);
        assertArrayEquals(PDF, approved);
        assertThrows(IOException.class, () -> store.verifyArchivedPdf("p", 1));
        assertThrows(IOException.class, () -> store.readPdf("p", 1, PDF.length));
        Files.delete(original);
        assertThrows(IOException.class, () -> store.verifyArchivedPdf("p", 1));
        store.verifyArchivedPdf("p", 2);
        assertThrows(IOException.class, () -> store.readPdf("p", 1, PDF.length));
    }

    @Test
    void invalidUtf8NeverBecomesAnApparentlyVerifiedReplacementCharacter() throws Exception {
        var store = new PaperStore(temp);
        Path root = store.create("p", TITLE).directory();
        Path source = store.saveDraft("p", "ok", null).versions().getFirst().source();
        var sha = java.security.MessageDigest.getInstance("SHA-256");
        var hex = java.util.HexFormat.of();
        String oldDigest = hex.formatHex(sha.digest(Files.readAllBytes(source)));
        byte[] invalid = {(byte) 0xc3};
        Files.write(source, invalid);
        Path manifest = root.resolve("paper.json");
        Files.writeString(manifest, Files.readString(manifest).replace(oldDigest, hex.formatHex(sha.digest(invalid))));
        assertThrows(java.nio.charset.CharacterCodingException.class, () -> store.readVersion("p", 1, 1));
        var item = store.readShelf(1).getFirst();
        assertTrue(item.incomplete());
        assertTrue(item.source().isEmpty());
    }

    @Test
    void shelfRetainsUsableFieldsAndOnlyExposesTheLatestVerifiedArchive() throws IOException {
        var store = new PaperStore(temp);
        assertTrue(store.readShelf(0).isEmpty());
        assertThrows(IOException.class, () -> store.readShelf(-1));
        assertTrue(store.readShelf(Integer.MAX_VALUE).isEmpty());
        Path root = store.create("a", TITLE).directory();
        byte[] state = "{\"step\":2}".getBytes(StandardCharsets.UTF_8);
        store.saveEvidence("a", WORKFLOW, state);
        store.saveDraft("a", "old", null);
        Path archive = store.saveDraft("a", "latest", null).versions().getLast().source();
        Files.writeString(root.resolve("manuscript/main.tex"), "private unsaved draft");

        var item = store.readShelf(1).getFirst();
        assertEquals("a", item.id());
        assertEquals(TITLE, item.title());
        assertEquals(Optional.of("latest"), item.source());
        assertArrayEquals(state, item.workflow().orElseThrow());
        assertFalse(item.incomplete());

        Files.writeString(archive, "edited");
        var changed = store.readShelf(1).getFirst();
        assertTrue(changed.incomplete());
        assertTrue(changed.source().isEmpty());
        assertArrayEquals(state, changed.workflow().orElseThrow());
        Files.writeString(archive, "latest");
        Files.createLink(temp.resolve("aliased-state.json"), root.resolve(WORKFLOW));
        var aliased = store.readShelf(1).getFirst();
        assertTrue(aliased.incomplete());
        assertTrue(aliased.workflow().isEmpty());
        assertEquals(Optional.of("latest"), aliased.source());
        store.create("b", "empty");
        assertEquals(List.of("a"), store.readShelf(1).stream().map(PaperStore.ShelfItem::id).toList());
        assertEquals(List.of("a", "b"), store.readShelf(2).stream().map(PaperStore.ShelfItem::id).toList());
    }

    @Test
    void topicComparisonsReadCompleteLargeEditionsWorkflowsAndDerivativeGoals() throws IOException {
        var store = new PaperStore(temp);
        store.create("paper", TITLE);
        String body = "a".repeat(4 * 1024 * 1024);
        String source = body + "末稿";
        byte[] state = ("{\"history\":\"" + body + "最后一步\"}").getBytes(StandardCharsets.UTF_8);
        String location = "research/opening/goal-" + "a".repeat(64) + ".txt";
        byte[] goal = ("g".repeat(8192) + "目标").getBytes(StandardCharsets.UTF_8);
        var saved = store.saveDraft("paper", source, null).versions().getFirst();
        store.saveEvidence("paper", WORKFLOW, state);
        store.saveEvidence("paper", location, goal);

        var archive = store.topicArchives().getFirst();
        assertEquals(source, archive.source(1));
        assertArrayEquals(state, archive.workflow().orElseThrow());
        assertArrayEquals(goal, archive.goal(location).orElseThrow());
        assertThrows(IOException.class, () -> archive.goal(WORKFLOW));
        var item = store.readShelf(1).getFirst();
        assertFalse(item.incomplete());
        assertEquals(source, item.source().orElseThrow());
        assertArrayEquals(state, item.workflow().orElseThrow());

        Files.writeString(saved.source(), body + "改稿");
        assertThrows(IOException.class, () -> archive.source(1));
        assertTrue(store.readShelf(1).getFirst().incomplete());
    }

    @Test
    void evidenceExpectationSeparatesAbsentAndEmptyAndRejectsStaleChanges() throws Exception {
        var first = new PaperStore(temp);
        var second = new PaperStore(temp);
        var root = first.create("p", TITLE).directory();
        first.saveEvidence("p", WORKFLOW, Optional.empty(), new byte[0]);
        var initial = second.readEvidence("p", WORKFLOW);
        assertTrue(initial.isPresent());
        assertThrows(IOException.class, () -> second.saveEvidence("p", WORKFLOW, Optional.empty(), PDF));
        first.saveEvidence("p", WORKFLOW, initial, PDF);
        String head = git(root, "rev-parse", "HEAD");
        assertThrows(IOException.class, () -> second.saveEvidence("p", WORKFLOW, initial, new byte[]{1}));
        second.saveEvidence("p", WORKFLOW, Optional.of(PDF.clone()), PDF);
        assertEquals(head, git(root, "rev-parse", "HEAD"));
        assertArrayEquals(PDF, first.readEvidence("p", WORKFLOW).orElseThrow());
    }

    @Test
    void staleEditorAndRepeatedRequestCannotAppendAfterWriterReleasesLock() throws Exception {
        var first = new PaperStore(temp);
        var second = new PaperStore(temp);
        var root = first.create("p", TITLE).directory();
        int initial = second.open("p").versions().size();
        first.saveDraft("p", initial, "first", PDF);
        byte[] metadata = Files.readAllBytes(root.resolve("paper.json"));
        String head = git(root, "rev-parse", "HEAD");

        assertThrows(IOException.class, () -> second.saveDraft("p", initial, "stale", null));
        assertThrows(IOException.class, () -> first.saveDraft("p", initial, "first", PDF));
        assertThrows(IOException.class, () -> second.saveDraft("p", -1, "invalid", PDF));
        assertArrayEquals(metadata, Files.readAllBytes(root.resolve("paper.json")));
        assertEquals(head, git(root, "rev-parse", "HEAD"));
        assertEquals("first", second.readDraft("p"));
        assertArrayEquals(PDF, Files.readAllBytes(second.pdf("p", 0).orElseThrow()));
        assertFalse(Files.exists(root.resolve("editions/v002")));

        second.saveDraft("p", second.open("p").versions().size(), "merged", null);
        assertEquals("first", first.readVersion("p", 1));
        assertEquals("merged", first.readVersion("p", 2));
    }

    @Test
    void twoStoresAppendingFromOneSnapshotPublishExactlyOneMatchingSourceAndPdf() throws Exception {
        var store = new PaperStore(temp);
        var root = store.create("p", TITLE).directory();
        store.saveDraft("p", 0, "original", PDF);
        var ready = new CyclicBarrier(2);
        String winner;
        try (var writers = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = writers.submit(() -> appendAfterBothOpen(ready, "left"));
            var right = writers.submit(() -> appendAfterBothOpen(ready, "right"));
            boolean leftSaved = left.get(30, TimeUnit.SECONDS);
            assertNotEquals(leftSaved, right.get(30, TimeUnit.SECONDS));
            winner = leftSaved ? "left" : "right";
        }
        assertEquals(2, store.open("p").versions().size());
        assertEquals("original", store.readVersion("p", 1));
        assertEquals(winner, store.readDraft("p"));
        assertEquals(winner, store.readVersion("p", 2));
        assertEquals("%PDF-" + winner, Files.readString(store.pdf("p", 0).orElseThrow()));
        assertEquals("%PDF-" + winner, Files.readString(store.pdf("p", 2).orElseThrow()));
        assertFalse(Files.exists(root.resolve("editions/v003")));
        assertEquals("3", git(root, "rev-list", "--count", "HEAD"));
        assertEquals("", git(root, "status", "--porcelain"));
    }

    private boolean appendAfterBothOpen(CyclicBarrier ready, String source) throws Exception {
        var editor = new PaperStore(temp);
        int baseline = editor.open("p").versions().size();
        ready.await(10, TimeUnit.SECONDS);
        try {
            editor.saveDraft("p", baseline, source, ("%PDF-" + source).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException conflict) {
            if (!conflict.getMessage().contains("正在写入") && !conflict.getMessage().contains("版本已变化")) {
                throw conflict;
            }
            return false;
        }
    }

    @Test
    void commitsOnlyOwnedEvidenceAndNeverRunsHooksOrForeignConfig() throws Exception {
        var store = new PaperStore(temp);
        var root = store.create("p", TITLE).directory();
        Files.writeString(root.resolve("scratch.md"), "not selected");
        Files.writeString(Files.createDirectories(root.resolve("private")).resolve("name"), "private");
        var hook = Files.createDirectories(root.resolve(".git/hooks")).resolve("pre-commit");
        Files.writeString(hook, "#!/bin/sh\ntouch hook-was-run\nexit 1\n");
        assertTrue(hook.toFile().setExecutable(true));

        assertTrue(store.readEvidence("p", WORKFLOW).isEmpty());
        byte[] data = "{\"step\":2}".getBytes(StandardCharsets.UTF_8);
        store.saveEvidence("p", WORKFLOW, data);
        store.saveEvidence("p", WORKFLOW, data);
        assertArrayEquals(data, store.readEvidence("p", WORKFLOW).orElseThrow());
        assertEquals("2", git(root, "rev-list", "--count", "HEAD"));
        assertEquals(WORKFLOW, git(root, "show", "--pretty=format:", "--name-only", "HEAD"));
        assertFalse(Files.exists(root.resolve("hook-was-run")));
        assertEquals("?? scratch.md", git(root, "status", "--porcelain"));

        Files.writeString(root.resolve(".git/config"), "[core]\n\tfsmonitor = foreign\n", StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> store.saveEvidence("p", WORKFLOW, PDF));
        assertArrayEquals(data, store.readEvidence("p", WORKFLOW).orElseThrow());
    }

    @Test
    void concurrentWriterStagedFileOrExternalEditStopsPublication() throws Exception {
        var store = new PaperStore(temp);
        var root = store.create("p", TITLE).directory();
        store.saveDraft("p", "v1", PDF);
        try (var channel = FileChannel.open(root.resolve(".local/writer.lock"), StandardOpenOption.WRITE);
             var writer = channel.lock()) {
            assertTrue(writer.isValid());
            assertThrows(IOException.class, () -> store.saveDraft("p", "v2", null));
        }

        Path lock = Files.createFile(root.resolve(".git/index.lock"));
        assertThrows(IOException.class, () -> store.saveDraft("p", "v2", null));
        assertEquals("v1", store.readDraft("p"));
        Files.delete(lock);

        git(root, "update-index", "--assume-unchanged", "manuscript/main.tex");
        Files.writeString(root.resolve("manuscript/main.tex"), "external");
        assertThrows(IOException.class, () -> store.saveDraft("p", "v2", null));
        git(root, "update-index", "--no-assume-unchanged", "manuscript/main.tex");
        assertThrows(IOException.class, () -> store.saveDraft("p", "v2", null));
        assertEquals("external", store.readDraft("p"));
        assertFalse(Files.exists(root.resolve("editions/v002")));
        git(root, "add", "--", "manuscript/main.tex");
        assertThrows(IOException.class, () -> store.saveEvidence("p", WORKFLOW, PDF));
        assertEquals("manuscript/main.tex", git(root, "diff", "--cached", "--name-only"));
        assertTrue(store.readEvidence("p", WORKFLOW).isEmpty());
    }

    @Test
    void hiddenGitEditsCannotBeOverwrittenOrCountedAsSavedEvidence() throws Exception {
        var store = new PaperStore(temp);
        var root = store.create("p", TITLE).directory();
        store.saveDraft("p", "v1", PDF);
        byte[] before = "old evidence".getBytes(StandardCharsets.UTF_8);
        byte[] external = "manual changes".getBytes(StandardCharsets.UTF_8);
        store.saveEvidence("p", WORKFLOW, before);
        String head = git(root, "rev-parse", "HEAD");

        // Both flags suppress status, including when the file differs from the last commit.
        for (var flag : List.of("assume-unchanged", "skip-worktree")) {
            git(root, "update-index", "--" + flag, WORKFLOW);
            Files.write(root.resolve(WORKFLOW), external);
            assertEquals("", git(root, "status", "--porcelain", "--", WORKFLOW));
            assertThrows(IOException.class, () -> store.saveEvidence("p", WORKFLOW, PDF));
            assertArrayEquals(external, Files.readAllBytes(root.resolve(WORKFLOW)));
            assertThrows(IOException.class, () -> store.saveEvidence("p", WORKFLOW, external));
            assertEquals(head, git(root, "rev-parse", "HEAD"));
            git(root, "update-index", "--no-" + flag, WORKFLOW);
            Files.write(root.resolve(WORKFLOW), before);
        }

        git(root, "update-index", "--assume-unchanged", "manuscript/main.pdf");
        Files.write(root.resolve("manuscript/main.pdf"), external);
        assertThrows(IOException.class, () -> store.saveDraft("p", "v2", PDF));
        assertArrayEquals(external, Files.readAllBytes(root.resolve("manuscript/main.pdf")));
        assertEquals(1, store.open("p").versions().size());
        assertFalse(Files.exists(root.resolve("editions/v002")));
        assertFalse(Files.exists(root.resolve(".local/save-pending.json")));
        assertEquals(head, git(root, "rev-parse", "HEAD"));
        // A hidden file outside the selected write set must not prevent unrelated work.
        store.saveEvidence("p", WORKFLOW, PDF);
        assertArrayEquals(PDF, store.readEvidence("p", WORKFLOW).orElseThrow());
    }

    @Test
    void rejectsMalformedEntriesDuplicateIdentitiesAndUnsafePaths() throws Exception {
        var store = new PaperStore(temp);
        var root = store.create("p", TITLE).directory();
        for (String path : List.of("../sibling", ".git/config", "research/../paper.json", "research/.git/config",
                "private/name", "research/..\\escape", "research/CON.txt", "research/aux.", "research/x:y")) {
            assertThrows(IOException.class, () -> store.saveEvidence("p", path, PDF));
            assertThrows(IOException.class, () -> store.readEvidence("p", path));
        }
        assertThrows(IOException.class, () -> store.create("../x", TITLE));
        Path damaged = Files.createDirectory(temp.resolve("paper-q")).resolve("paper.json");
        Files.writeString(damaged, "bad");
        assertEquals(1, store.list().size());
        assertThrows(IOException.class, () -> store.create("q", TITLE));
        assertEquals("bad", Files.readString(damaged));

        Path copy = Files.createDirectory(temp.resolve("copy"));
        Files.copy(root.resolve("paper.json"), copy.resolve("paper.json"));
        assertEquals(2, store.list().size());
        assertThrows(IOException.class, () -> store.saveDraft("p", "new", PDF));
    }

    @Test
    void listingRechecksBothEditionParentsAndLeavesEvenForUnrelatedOlderVersions() throws Exception {
        var store = new PaperStore(temp);
        Path root = store.create("p", TITLE).directory();
        store.saveDraft("p", "first", PDF);
        store.saveDraft("p", "second", PDF);
        String head = git(root, "rev-parse", "HEAD");
        Path missing = temp.resolve("removed");
        Path target = Files.createDirectory(temp.resolve("other"));
        for (var relative : List.of("editions", "editions/v001", "editions/v001/main.tex", "editions/v001/main.pdf")) {
            Path original = root.resolve(relative);
            Files.move(original, missing);
            var earlier = store.open("p").versions().getFirst();
            assertEquals(root.resolve("editions/v001/main.tex"), earlier.source());
            assertEquals(relative.endsWith("main.tex"), earlier.pdf().isPresent());
            // A missing leaf is permitted. A redirected parent is not, even if its
            // target is empty and the caller is interested only in another edition.
            linkDirectory(original, target);
            try {
                assertThrows(IOException.class, () -> store.open("p"));
                assertThrows(IOException.class, () -> store.readVersion("p", 2));
                assertTrue(store.list().isEmpty());
                assertEquals(List.of("p"), store.readWorkflows((entry, bytes) -> fail("redirected")).unavailable());
            } finally {
                Files.delete(original);
                Files.move(missing, original);
            }
            assertEquals("second", store.readVersion("p", 2));
            assertArrayEquals(PDF, store.readPdf("p", 1));
        }
        assertEquals(head, git(root, "rev-parse", "HEAD"));
    }

    private static void linkDirectory(Path link, Path external) throws Exception {
        if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows")) {
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", link.toString(),
                    external.toString()).start();
            assertEquals(0, process.waitFor());
        } else {
            Files.createSymbolicLink(link, external);
        }
    }

    @Test
    void rejectsLinkedDirectoriesIncludingWindowsJunctions() throws Exception {
        var store = new PaperStore(temp);
        var root = store.create("p", TITLE).directory();
        Path link = root.resolve("research");
        Path external = Files.createDirectory(temp.resolve("other"));
        linkDirectory(link, external);
        try {
            assertThrows(IOException.class, () -> store.saveEvidence("p", WORKFLOW, PDF));
            assertThrows(IOException.class, () -> store.readEvidence("p", WORKFLOW));
            var batch = store.readWorkflows((entry, bytes) -> fail("linked workflow"));
            assertEquals(List.of("p"), batch.unavailable());
            assertTrue(batch.readable().isEmpty());
            var item = store.readShelf(1).getFirst();
            assertTrue(item.incomplete());
            assertTrue(item.workflow().isEmpty());
            assertFalse(Files.exists(external.resolve("workflow")));
        } finally {
            Files.delete(link);
        }
    }

    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        String result = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), result);
        return result.strip();
    }
}
