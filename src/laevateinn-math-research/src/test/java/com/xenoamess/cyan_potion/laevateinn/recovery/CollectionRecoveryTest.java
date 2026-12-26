package com.xenoamess.cyan_potion.laevateinn.recovery;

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
