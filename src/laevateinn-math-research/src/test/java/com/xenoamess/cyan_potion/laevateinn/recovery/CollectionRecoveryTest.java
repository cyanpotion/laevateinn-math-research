package com.xenoamess.cyan_potion.laevateinn.recovery;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery.Issue;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery.Report;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class CollectionRecoveryTest {
    @TempDir Path temp;

    private Path shelf() { return temp.resolve("临时书架 æ"); }

    private Notebook notes() throws IOException {
        return new Notebook(temp, temp.resolve("profile"), shelf());
    }

    private static void contains(Report report, Issue... issues) {
        for (var issue : issues) {
            assertTrue(report.findings().stream().anyMatch(f -> f.issue() == issue), report::chinese);
        }
    }

    private static Map<Path, String> contents(Path folder) throws IOException {
        var result = new TreeMap<Path, String>();
        try (var paths = Files.walk(folder)) {
            for (var path : paths.toList()) {
                result.put(path, Files.isRegularFile(path) ? Files.getLastModifiedTime(path) + " "
                        + java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(path)) : "");
            }
        }
        return result;
    }

    @Test void missingShelfIsDifferentFromAnEmptyShelfAndNeitherIsWritten() throws Exception {
        contains(CollectionRecovery.inspect(shelf()), Issue.UNAVAILABLE);
        assertTrue(Files.notExists(shelf()));
        var report = CollectionRecovery.inspect(Files.createDirectory(shelf()));
        assertTrue(report.findings().isEmpty());
        assertEquals(0, report.recognized());
        assertTrue(report.chinese().contains("只读自检"));
        assertTrue(report.chinese().contains("核对盘符"));
    }

    @Test void intactNotebookAndReadOnlyImportRemainUnchanged() throws Exception {
        var notebook = notes();
        var card = notebook.topics().add("Sensitive title", "What are the consequences?");
        var book = notebook.start(card.id(), "stable");
        notebook.saveDraft(book.id(), "Draft", "This is private.");
        notebook.store().saveDraft(book.id(), "Source only", null);
        Files.move(book.directory(), shelf().resolve("renamed"));
        notebook.importPdf(Files.write(temp.resolve("archive.pdf"), PaperPdf.draft("A", "Example.")));
        Map<Path, String> before = contents(shelf());
        var report = CollectionRecovery.inspect(shelf(), notebook.topics().cards());
        assertTrue(report.findings().isEmpty(), report::chinese);
        assertEquals(2, report.recognized());
        assertEquals(3, report.intactEditions());
        assertEquals(before, contents(shelf()));
        assertFalse(report.chinese().contains("Sensitive title"));
    }

    @Test void damagedEntriesAreNotSilentlyOmittedByTheReport() throws Exception {
        Path root = Files.createDirectories(shelf());
        Files.createDirectory(root.resolve(".creating-123"));
        Files.createDirectory(root.resolve("unknown"));
        Files.writeString(Files.createDirectory(root.resolve("bad")).resolve("paper.json"), "{ private-text");
        Files.writeString(Files.createDirectory(root.resolve("future")).resolve("paper.json"),
                "{\"schema\":2,\"title\":\"A\",\"paper_id\":\"q\",\"versions\":[]}");
        Files.writeString(Files.createDirectory(root.resolve("duplicate")).resolve("paper.json"),
                "{\"schema\":1,\"title\":\"A\",\"paper_id\":\"q\",\"paper_id\":\"p\",\"versions\":[]}");
        assertTrue(new PaperStore(root).list().isEmpty());
        var report = CollectionRecovery.inspect(root);
        contains(report, Issue.PARTIAL_CREATE, Issue.UNRECOGNIZED, Issue.BAD_METADATA);
        assertEquals(5, report.findings().size());
        assertFalse(report.chinese().contains("private-text"));
        assertFalse(report.chinese().contains(temp.toString()));
        assertEquals(report, CollectionRecovery.inspectPassive(root));
    }

    @Test void reportsBothCopiesIncompleteArchivesWorkingEditsAndInterruptedSaves() throws Exception {
        var notebook = notes();
        var book = notebook.start(notebook.topics().add("Note", "How?").id(), "");
        notebook.saveDraft(book.id(), "Draft", "First draft");
        Path root = book.directory();
        Path duplicate = Files.createDirectory(shelf().resolve("backup"));
        Files.copy(root.resolve("paper.json"), duplicate.resolve("paper.json"));
        Files.writeString(root.resolve("editions/v001/main.tex"), "changed");
        Files.delete(root.resolve("editions/v001/main.pdf"));
        Files.writeString(root.resolve("manuscript/main.tex"), "manual");
        Files.createDirectory(root.resolve("editions/v002"));
        Files.createFile(root.resolve(".git/index.lock"));
        Files.createDirectory(root.resolve(".local/edition-1"));
        Files.createFile(root.resolve(".local/save-previous.tmp"));
        var before = contents(root);
        var report = CollectionRecovery.inspect(shelf());
        contains(report, Issue.ALTERED_EDITION, Issue.MISSING_EDITION, Issue.WORKING_COPY, Issue.ORPHAN,
                Issue.STAGED, Issue.GIT_CONFLICT, Issue.DUPLICATE, Issue.MISSING_GIT, Issue.NO_CHECKPOINT);
        assertEquals(2, report.findings().stream().filter(f -> f.issue() == Issue.DUPLICATE).count());
        assertEquals(0, report.intactEditions());
        assertEquals(before, contents(root));
    }

    @Test void checksOptionalBuildRecordsAlongsideLegacySourceOnlyEditions() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Paths", "Count edges.").id(), "");
        Path root = paper.directory();
        notebook.store().saveDraft(paper.id(), "Legacy", null);
        byte[] build = "{\"edition\":2}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        notebook.store().saveDraft(paper.id(), 1, "Current", PaperPdf.draft("Paths", "Example"), build);
        Path record = root.resolve("editions/v002/build.json");
        var intact = CollectionRecovery.inspectPassive(shelf());
        assertEquals(2, intact.intactEditions(), intact::chinese);
        assertTrue(intact.findings().isEmpty(), intact::chinese);
        Files.writeString(record, "{\"edition\":3}");
        var damaged = CollectionRecovery.inspectPassive(shelf());
        assertEquals(1, damaged.intactEditions());
        contains(damaged, Issue.ALTERED_EDITION);
        Files.delete(record);
        contains(CollectionRecovery.inspectPassive(shelf()), Issue.MISSING_EDITION);
        Files.write(record, build);
        Files.write(root.resolve("editions/v001/build.json"), build);
        contains(CollectionRecovery.inspectPassive(shelf()), Issue.ORPHAN);
        Path metadata = root.resolve("paper.json");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var manifest = mapper.readTree(Files.readAllBytes(metadata));
        ((com.fasterxml.jackson.databind.node.ObjectNode) manifest.path("versions").get(0)).remove("pdfSha256");
        Files.write(metadata, mapper.writeValueAsBytes(manifest));
        contains(CollectionRecovery.inspectPassive(shelf()), Issue.BAD_METADATA);
    }

    @Test void aDraftMarkerWithAnActiveBranchLockHidesTheUnconfirmedEdition() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Paths", "Count edges.").id(), "");
        Path root = paper.directory();
        notebook.store().saveDraft(paper.id(), "Committed", null);
        String prior = Files.readString(root.resolve("paper.json"));
        notebook.store().saveDraft(paper.id(), "Private candidate", null);
        // Even a matching revision cannot be accepted while its Git ref is locked.
        Path marker = Files.writeString(root.resolve(".local/save-pending.json"), prior);
        Path lock = Files.writeString(root.resolve(".git/refs/heads/master.lock"), "held");
        Files.createFile(root.resolve(".git/refs/heads/master.lock.backup"));
        var before = contents(root);
        var report = CollectionRecovery.inspectPassive(shelf());
        contains(report, Issue.SAVE_UNKNOWN, Issue.GIT_CONFLICT, Issue.MATCHING_ARCHIVE);
        assertFalse(report.findings().stream().anyMatch(f -> f.issue() == Issue.COMMITTED_DRAFT));
        assertEquals(1, report.intactEditions());
        assertEquals(1, report.findings().stream().filter(f -> f.issue() == Issue.GIT_CONFLICT).count());
        assertFalse(report.chinese().contains("Private candidate"));
        var reader = new PaperStore(shelf());
        assertEquals(1, reader.open(paper.id()).versions().size());
        assertEquals("Committed", reader.readVersion(paper.id(), 1));
        assertThrows(IOException.class, () -> reader.readVersion(paper.id(), 2));
        assertEquals(before, contents(root));
        Files.delete(lock);
        Files.writeString(marker, prior.replace(paper.id(), "another"));
        var mismatch = CollectionRecovery.inspect(shelf());
        contains(mismatch, Issue.BAD_PRIOR);
        assertEquals(0, mismatch.recognized());
        assertTrue(reader.list().isEmpty());
    }

    @Test void committedDraftWithUnclearedMarkerCountsTheNewEditionWithoutRepairingIt() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Paths", "Count edges.").id(), "");
        Path root = paper.directory();
        notebook.store().saveDraft(paper.id(), "Earlier", null);
        byte[] prior = Files.readAllBytes(root.resolve("paper.json"));
        notebook.store().saveDraft(paper.id(), 1, "Committed source", PaperPdf.draft("Test", "Private PDF"),
                "{\"edition\":2}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.write(root.resolve(".local/save-pending.json"), prior);
        var before = contents(root);
        var report = CollectionRecovery.inspectPassive(shelf());
        assertEquals(1, report.recognized());
        assertEquals(2, report.intactEditions(), report::chinese);
        assertEquals(1, report.findings().size(), report::chinese);
        contains(report, Issue.COMMITTED_DRAFT);
        assertTrue(report.chinese().contains("标记待清理"));
        assertFalse(report.chinese().contains("Committed source"));
        assertEquals(before, contents(root));
    }

    @Test void legacySourceOnlyArchiveNeedsItsOwnBaselineInsteadOfAPdf() throws Exception {
        Path workspace = temp.resolve("old");
        Path old = Files.createDirectories(workspace.resolve("papers/trees"));
        Files.writeString(old.resolve("main.tex"), "Trees are connected.");
        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        var paper = notes().importLegacy(LegacyCopy.prepare(workspace, candidate));
        var before = contents(shelf());
        var report = CollectionRecovery.inspectPassive(shelf());
        assertEquals(1, report.intactEditions());
        assertTrue(report.findings().isEmpty(), report::chinese);
        assertEquals(before, contents(shelf()));
        Files.writeString(paper.directory().resolve("research/legacy/item-00001.bin"), "Unrelated");
        contains(CollectionRecovery.inspectPassive(shelf()), Issue.BAD_CHECKPOINT);
    }

    @Test void aFailedDraftCommitIsStillRecognizedAfterItsGitLockIsReleased() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Paths", "Count edges.").id(), "");
        var root = paper.directory();
        notebook.store().saveDraft(paper.id(), "Prior", null);
        var lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        try {
            assertThrows(IOException.class, () -> notebook.store().saveDraft(paper.id(), "Unconfirmed", null));
        } finally {
            Files.delete(lock);
        }
        var before = contents(root);
        var report = CollectionRecovery.inspectPassive(shelf());
        contains(report, Issue.UNFINISHED_DRAFT, Issue.MATCHING_ARCHIVE);
        assertEquals(1, report.intactEditions());
        assertFalse(report.findings().stream().anyMatch(f -> f.issue() == Issue.COMMITTED_DRAFT));
        assertEquals(before, contents(root));
    }

    @Test void aCommittedEvidenceMarkerUsesTheNewCheckpointEvenIfItsPriorWasIdle() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Paths", "Count edges.").id(), "");
        var root = paper.directory();
        Path state = root.resolve("research/workflow/state.json");
        byte[] prior = Files.readAllBytes(state);
        var pending = notebook.run(paper.id()).orElseThrow().dispatch("v1", "rules").pause();
        notebook.saveRun(paper.id(), pending);
        Path backup = Files.write(root.resolve(".local/evidence-prior"), prior);
        Files.writeString(root.resolve(".local/evidence-pending.json"),
                "{\"relative\":\"research/workflow/state.json\",\"sha256\":\"" + RecoveryFiles.digest(backup) + "\"}");
        var before = contents(root);
        var report = CollectionRecovery.inspect(shelf(), notebook.topics().cards());
        assertEquals(2, report.findings().size(), report::chinese);
        contains(report, Issue.COMMITTED_EVIDENCE, Issue.PENDING);
        assertTrue(report.chinese().contains("标记待清理"));
        assertEquals(before, contents(root));

        Files.writeString(state, "Different candidate");
        var unknown = CollectionRecovery.inspectPassive(shelf());
        assertEquals(1, unknown.findings().size(), unknown::chinese);
        contains(unknown, Issue.SAVE_UNKNOWN);
    }

    @Test void unrelatedOrUnavailableEvidenceCannotBeReportedAsCommitted() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Pairs", "How many pairs?").id(), "");
        var root = paper.directory();
        notebook.store().saveEvidence(paper.id(), "research/notes.txt", new byte[]{1});
        Path marker = Files.writeString(root.resolve(".local/evidence-pending.json"),
                "{\"relative\":\"research/notes.txt\",\"sha256\":\"-\"}");
        var report = CollectionRecovery.inspectPassive(shelf());
        contains(report, Issue.COMMITTED_EVIDENCE);
        assertEquals(1, report.findings().size(), report::chinese);
        Files.delete(root.resolve(".git/refs/heads/master"));
        var unknown = CollectionRecovery.inspectPassive(shelf());
        contains(unknown, Issue.SAVE_UNKNOWN, Issue.MISSING_GIT);
        assertFalse(unknown.findings().stream().anyMatch(f -> f.issue() == Issue.COMMITTED_EVIDENCE));
        Files.writeString(marker, "{\"relative\":\"research/../../private.txt\",\"sha256\":\"-\"}");
        var invalid = CollectionRecovery.inspectPassive(shelf());
        contains(invalid, Issue.BAD_PRIOR);
        assertFalse(invalid.chinese().contains("private.txt"));
    }

    @Test void releasedGitRefLockCannotHideAnInterruptedEvidenceReplacement() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Counting", "How many pairs?").id(), "");
        Path root = paper.directory();
        String file = "research/claims.json";
        byte[] committed = "{\"claims\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] proposed = "{\"claims\":[{\"id\":\"SyntheticOnly\"}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        notebook.store().saveEvidence(paper.id(), file, committed);
        Path lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        try {
            assertThrows(IOException.class, () -> notebook.store().saveEvidence(paper.id(), file, proposed));
        } finally {
            Files.delete(lock);
        }
        assertArrayEquals(proposed, Files.readAllBytes(root.resolve(file)));
        assertArrayEquals(committed, Files.readAllBytes(root.resolve(".local/evidence-prior")));
        var before = contents(root);
        var report = CollectionRecovery.inspectPassive(shelf());
        assertEquals(1, report.findings().size(), report::chinese);
        var finding = report.findings().getFirst();
        assertEquals(Issue.UNFINISHED_EVIDENCE, finding.issue());
        assertTrue(finding.location().endsWith(".local/evidence-pending.json"));
        assertFalse(report.chinese().contains("SyntheticOnly"));
        assertArrayEquals(committed, new PaperStore(shelf()).readEvidence(paper.id(), file).orElseThrow());
        assertEquals(before, contents(root));
    }

    @Test void interruptedEvidenceUsesOnlyTheVerifiedPriorCheckpoint() throws Exception {
        var notebook = notes();
        var book = notebook.start(notebook.topics().add("Notes", "How many?").id(), "");
        var pending = notebook.run(book.id()).orElseThrow().dispatch("v1", "rules").pause();
        notebook.saveRun(book.id(), pending);
        Path root = book.directory();
        Path state = root.resolve("research/workflow/state.json");
        Path backup = Files.copy(state, root.resolve(".local/evidence-prior"));
        Files.writeString(root.resolve(".local/evidence-pending.json"),
                "{\"relative\":\"research/workflow/state.json\",\"sha256\":\"" + RecoveryFiles.digest(backup) + "\"}");
        Files.writeString(state, "Incomplete replacement");
        var before = contents(root);
        var report = CollectionRecovery.inspect(shelf());
        contains(report, Issue.UNFINISHED_EVIDENCE, Issue.PENDING);
        assertFalse(report.findings().stream().anyMatch(f -> f.issue() == Issue.BAD_CHECKPOINT));
        assertEquals(pending, notes().run(book.id()).orElseThrow());
        assertEquals(before, contents(root));

        Files.writeString(backup, "Damaged prior");
        var invalid = CollectionRecovery.inspect(shelf());
        contains(invalid, Issue.SAVE_UNKNOWN, Issue.BAD_PRIOR);
        assertFalse(invalid.findings().stream().anyMatch(f -> f.issue() == Issue.PENDING));
        assertThrows(IOException.class, () -> notes().run(book.id()));
    }

    @Test void readOnlyWorkingFileDoesNotInvalidateAnIntactArchiveOrConcealAnotherDamagedPaper() throws Exception {
        var notebook = notes();
        var paper = notebook.start(notebook.topics().add("Trees", "Count leaves.").id(), "");
        notebook.store().saveDraft(paper.id(), "Saved", null);
        var second = notebook.start(notebook.topics().add("Cycles", "Count arcs.").id(), "");
        notebook.store().saveDraft(second.id(), "Independent", null);
        Files.writeString(second.directory().resolve("manuscript/main.tex"), "Changed outside");
        Path current = paper.directory().resolve("manuscript/main.tex");
        boolean dos = java.io.File.separatorChar == '\\';
        var prior = dos ? null : Files.getPosixFilePermissions(current);
        try {
            if (dos) Files.setAttribute(current, "dos:readonly", true);
            else Files.setPosixFilePermissions(current, java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--"));
            org.junit.jupiter.api.Assumptions.assumeFalse(!dos && Files.isWritable(current), "privileged filesystem");
            var before = contents(shelf());
            var report = CollectionRecovery.inspectPassive(shelf());
            contains(report, Issue.READ_ONLY, Issue.WORKING_COPY, Issue.MATCHING_ARCHIVE);
            assertEquals(2, report.intactEditions());
            assertEquals(2, report.recognized());
            assertEquals("Saved", new PaperStore(shelf()).readVersion(paper.id(), 1));
            assertEquals(before, contents(shelf()));
        } finally {
            if (dos) Files.setAttribute(current, "dos:readonly", false);
            else Files.setPosixFilePermissions(current, prior);
        }
    }

    @Test void unsettledRequestRemainsPendingAndMismatchedCardsAreVisible() throws Exception {
        var notebook = notes();
        var book = notebook.start(notebook.topics().add("Test", "Unsent question").id(), "");
        var pending = notebook.run(book.id()).orElseThrow().dispatch("v1", "rules").pause();
        notebook.saveRun(book.id(), pending);
        var report = CollectionRecovery.inspect(shelf(), List.of());
        contains(report, Issue.PENDING, Issue.UNLINKED);
        assertEquals(pending, notebook.run(book.id()).orElseThrow());
        Files.writeString(book.directory().resolve("research/workflow/state.json"), "null");
        contains(CollectionRecovery.inspect(shelf()), Issue.BAD_CHECKPOINT);
        contains(CollectionRecovery.inspect(Files.createDirectory(temp.resolve("other")), notebook.topics().cards()),
                Issue.MISSING_PAPER);
    }

    @Test void identifiesInterruptedMovesAndWrongCollectionLevelWithoutRestoringAnything() throws Exception {
        Path root = Files.createDirectory(shelf());
        Files.createDirectories(root.resolve("renamed/manuscript"));
        Files.writeString(root.resolve("renamed/manuscript/main.tex"), "private manuscript");
        Files.writeString(root.resolve("paper.json"), "private metadata");
        Files.writeString(root.resolve("loose.pdf"), "private file");
        var before = contents(root);
        var report = CollectionRecovery.inspectPassive(root);
        contains(report, Issue.PARTIAL_PAPER, Issue.WRONG_LEVEL, Issue.LOOSE_FILE);
        assertEquals(0, report.recognized());
        assertTrue(report.chinese().contains("上一级"));
        assertTrue(report.chinese().contains("备份"));
        assertFalse(report.chinese().contains("private"));
        assertEquals(before, contents(root));
    }

    @Test void suggestsOnlyDigestMatchedCounterpartsAfterManualDeletion() throws Exception {
        var notebook = notes();
        var book = notebook.start(notebook.topics().add("Title", "Example?").id(), "");
        notebook.saveDraft(book.id(), "Draft", "Example");
        Path dir = book.directory();
        Files.delete(dir.resolve("manuscript/main.tex"));
        Files.delete(dir.resolve("editions/v001/main.pdf"));
        var before = contents(dir);
        var report = CollectionRecovery.inspectPassive(shelf());
        contains(report, Issue.MISSING_EDITION, Issue.WORKING_COPY, Issue.MATCHING_ARCHIVE, Issue.MATCHING_WORKING);
        assertEquals(0, report.intactEditions());
        assertTrue(report.findings().stream().anyMatch(f -> f.issue() == Issue.MATCHING_ARCHIVE
                && f.location().endsWith("editions/v001/main.tex")));
        assertTrue(report.findings().stream().anyMatch(f -> f.issue() == Issue.MATCHING_WORKING
                && f.location().endsWith("manuscript/main.pdf")));
        assertEquals(before, contents(dir));

        Files.writeString(dir.resolve("manuscript/main.pdf"), "changed");
        Files.writeString(dir.resolve("editions/v001/main.tex"), "changed");
        var damaged = CollectionRecovery.inspectPassive(shelf());
        assertFalse(damaged.findings().stream().anyMatch(f -> f.issue() == Issue.MATCHING_ARCHIVE
                || f.issue() == Issue.MATCHING_WORKING));
    }

    @Test void missingBranchAndOversizeCheckpointsDoNotHideReadableEditions() throws Exception {
        var notebook = notes();
        var book = notebook.start(notebook.topics().add("T", "Test").id(), "");
        notebook.store().saveDraft(book.id(), "Proof", null);
        Files.delete(book.directory().resolve(".git/refs/heads/master"));
        try (var file = java.nio.channels.FileChannel.open(book.directory().resolve("research/workflow/state.json"),
                java.nio.file.StandardOpenOption.WRITE)) {
            file.position(16 * 1024 * 1024);
            file.write(java.nio.ByteBuffer.wrap(new byte[]{1}));
        }
        var report = CollectionRecovery.inspect(shelf());
        assertEquals(1, report.intactEditions());
        contains(report, Issue.MISSING_GIT, Issue.TOO_LARGE);
        assertFalse(Files.exists(book.directory().resolve(".git/refs/heads/master")));
    }

    @Test void aPackedTagDoesNotRestoreAMissingMasterAfterCopyingTheLibrary() throws Exception {
        var notebook = notes();
        var book = notebook.start(notebook.topics().add("Counting", "How many pairs?").id(), "");
        notebook.store().saveDraft(book.id(), "Pairs", null);
        Path git = book.directory().resolve(".git");
        Path master = git.resolve("refs/heads/master");
        String commit = Files.readString(master).strip();
        Files.delete(master);
        Path packed = git.resolve("packed-refs");
        String header = "# pack-refs with: peeled fully-peeled sorted \n";
        Files.writeString(packed, header + commit + " refs/tags/master\n");
        var before = contents(shelf());
        var missing = CollectionRecovery.inspectPassive(shelf());
        contains(missing, Issue.MISSING_GIT);
        assertEquals(1, missing.intactEditions());
        assertEquals(before, contents(shelf()));

        Files.writeString(packed, header + commit + " refs/heads/master\n");
        var restored = CollectionRecovery.inspectPassive(shelf());
        assertTrue(restored.findings().isEmpty(), restored::chinese);
        assertTrue(Files.notExists(master));

        // A torn loose reference shadows an older packed one.
        Files.writeString(master, commit.substring(0, 8));
        contains(CollectionRecovery.inspectPassive(shelf()), Issue.GIT_CONFLICT);
        assertEquals(commit.substring(0, 8), Files.readString(master));
    }

    @Test void flagsRemoteAndIncludedConfigWithoutRevealingOrFollowingThem() throws Exception {
        var notebook = notes();
        var book = notebook.start(notebook.topics().add("Synthetic", "Trees?").id(), "stable");
        notebook.store().saveDraft(book.id(), "Proof", null);
        Path config = book.directory().resolve(".git/config");
        String local = Files.readString(config) + "# [remote \"example\"]\n[remotehelper]\n";
        Files.writeString(config, local);
        assertTrue(CollectionRecovery.inspectPassive(shelf()).findings().isEmpty());

        Files.writeString(config, local + """
                [REMOTE "private-origin"]
                    url = https://example.invalid/private-project
                [remote.another]
                [includeIf "gitdir:private-location"]
                    path = ../private-config
                [include]
                    path = private-config
                """);
        var before = contents(shelf());
        var report = CollectionRecovery.inspectPassive(shelf());
        contains(report, Issue.REMOTE_GIT, Issue.INCLUDED_GIT);
        assertEquals(2, report.findings().size(), report::chinese);
        assertEquals(1, report.intactEditions());
        assertFalse(report.chinese().contains("private"));
        assertFalse(report.chinese().contains("example.invalid"));
        assertEquals(before, contents(shelf()));
    }

    @Test void detectsCollectionGitMarkersAndPerPaperWorktreePointers() throws Exception {
        Path root = Files.createDirectory(shelf());
        Files.createDirectory(root.resolve(".git"));
        Files.writeString(root.resolve(".gitmodules"), "[submodule \"private\"]");
        Path paper = Files.createDirectory(root.resolve("paper-copy"));
        Files.writeString(paper.resolve("paper.json"),
                "{\"schema\":1,\"title\":\"Data\",\"paper_id\":\"draft\",\"versions\":[]}");
        Files.writeString(paper.resolve(".git"), "gitdir: ../../private");
        var before = contents(root);
        var report = CollectionRecovery.inspectPassive(root);
        contains(report, Issue.ROOT_GIT, Issue.LINKED_GIT, Issue.NO_CHECKPOINT);
        assertEquals(2, report.findings().stream().filter(f -> f.issue() == Issue.ROOT_GIT).count());
        assertFalse(report.chinese().contains("private"));
        assertFalse(report.findings().stream().anyMatch(f -> f.issue() == Issue.UNRECOGNIZED));
        assertEquals(before, contents(root));
    }

    @Test void hardLinksAndDirectoryAliasesAreSkipped() throws Exception {
        Path root = Files.createDirectory(shelf());
        Path outside = Files.createDirectory(temp.resolve("external"));
        Path secret = Files.writeString(outside.resolve("paper.json"), "secret");
        Files.createLink(Files.createDirectory(root.resolve("hard")).resolve("paper.json"), secret);
        Path link = root.resolve("link");
        if (java.io.File.separatorChar == '\\') {
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    link.toString(), outside.toString()).start();
            assertEquals(0, child.waitFor());
        } else {
            Files.createSymbolicLink(link, outside);
        }
        try {
            var report = CollectionRecovery.inspect(root);
            assertEquals(2, report.findings().size(), report::chinese);
            assertTrue(report.findings().stream().allMatch(f -> f.issue() == Issue.UNSAFE), report::chinese);
            contains(CollectionRecovery.inspect(link), Issue.UNSAFE);
            assertFalse(report.chinese().contains("secret"));
        } finally {
            Files.delete(link);
        }
    }
}
