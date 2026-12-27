package com.xenoamess.cyan_potion.laevateinn.recovery;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery.Issue;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CheckpointRecoveryTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String STATE = "research/workflow/state.json";

    @TempDir Path temp;

    private Path shelf() { return temp.resolve("恢复书架 æ"); }

    private Notebook reopen() throws IOException {
        return new Notebook(temp, temp.resolve("profile"), shelf());
    }

    @Test void oldReportInVerifiedBackupStillWarnsAboutAReservedRequestAfterRestart() throws Exception {
        var book = reopen();
        var paper = book.start(book.topics().add("Trees", "Count leaves.").id(), "");
        var sent = book.run(paper.id()).orElseThrow().dispatch("draft", "rules");
        var retry = sent.finish(sent.pending().id(), StepReport.unverified("draft", "Private reply"));
        var pending = retry.dispatch("revision", "rules").pause();
        book.saveRun(paper.id(), pending);
        Path root = paper.directory();
        Path state = root.resolve(STATE);
        var tree = JSON.readTree(Files.readAllBytes(state));
        ((ObjectNode) tree.at("/run/history/1/report")).remove("localGapCount");
        byte[] original = JSON.writeValueAsBytes(tree);
        book.store().saveEvidence(paper.id(), STATE, original);

        Path backup = Files.copy(state, root.resolve(".local/evidence-prior"));
        Path marker = Files.writeString(root.resolve(".local/evidence-pending.json"),
                "{\"relative\":\"" + STATE + "\",\"sha256\":\"" + RecoveryFiles.digest(backup) + "\"}");
        Files.writeString(state, "Interrupted replacement");
        var lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        var locked = CollectionRecovery.inspectPassive(shelf());
        assertTrue(locked.findings().stream().anyMatch(f -> f.issue() == Issue.SAVE_UNKNOWN));
        assertFalse(locked.findings().stream().anyMatch(f -> f.issue() == Issue.PENDING));
        Files.delete(lock);

        assertEquals(pending, reopen().run(paper.id()).orElseThrow());
        var report = CollectionRecovery.inspect(shelf(), book.topics().cards());
        assertEquals(List.of(Issue.UNFINISHED_EVIDENCE, Issue.PENDING),
                report.findings().stream().map(CollectionRecovery.Finding::issue).toList(), report::chinese);
        assertFalse(report.chinese().contains("Private reply"));
        assertTrue(Files.exists(marker));
        assertArrayEquals(original, Files.readAllBytes(backup));
        assertEquals("Interrupted replacement", Files.readString(state));

        Path moved = Files.move(shelf(), temp.resolve("异地恢复 乙"));
        var restored = new Notebook(temp, temp.resolve("profile"), moved);
        assertEquals(pending, restored.run(paper.id()).orElseThrow());
        assertEquals(report, CollectionRecovery.inspect(moved, restored.topics().cards()));
        assertTrue(Files.notExists(shelf()));
    }

    @Test void legacyPdfHistoryIsCheckedEvenWhenTheArchivedReadingCopyIsIntact() throws Exception {
        Path workspace = temp.resolve("old");
        Path source = Files.createDirectories(workspace.resolve("papers/trees"));
        Path pdf = Files.write(source.resolve("main.pdf"), PaperPdf.draft("Trees", "An archived tree."));
        var book = reopen();
        var entry = LegacyPreview.scan(workspace).papers().getFirst();
        var paper = book.importLegacy(LegacyCopy.prepare(workspace, entry));
        book.importPdf(pdf);
        var intact = CollectionRecovery.inspectPassive(shelf());
        assertTrue(intact.findings().isEmpty(), intact::chinese);
        assertEquals(2, intact.intactEditions());

        Path history = paper.directory().resolve("research/legacy");
        Path original = history.resolve("item-00001.bin");
        Files.writeString(original, "Damaged private attachment");
        assertThrows(IOException.class, () -> reopen().legacySource(paper.id()));
        var damaged = CollectionRecovery.inspectPassive(shelf());
        assertEquals(2, damaged.intactEditions());
        assertEquals(List.of(Issue.BAD_CHECKPOINT), damaged.findings().stream()
                .map(CollectionRecovery.Finding::issue).toList(), damaged::chinese);
        assertEquals("Damaged private attachment", Files.readString(original));
        assertFalse(damaged.chinese().contains("private"));

        Files.move(history, temp.resolve("detached"));
        var missing = CollectionRecovery.inspectPassive(shelf());
        assertEquals(List.of(Issue.BAD_CHECKPOINT), missing.findings().stream()
                .map(CollectionRecovery.Finding::issue).toList(), missing::chinese);
        assertTrue(Files.notExists(history));
    }

    @Test void reportRejectsInvalidWorkflowPhasesExactlyAsReopeningDoes() throws Exception {
        var book = reopen();
        var paper = book.start(book.topics().add("Trees", "Count edges.").id(), "");
        Path state = paper.directory().resolve(STATE);
        byte[] original = Files.readAllBytes(state);
        var tree = (ObjectNode) JSON.readTree(original);
        var run = (ObjectNode) tree.get("run");
        for (var invalid : List.of(run.deepCopy().put("phase", "SHELVED"),
                run.deepCopy().put("phase", "POOL"), run.deepCopy().put("hold", 0))) {
            tree.set("run", invalid);
            byte[] replacement = JSON.writeValueAsBytes(tree);
            Files.write(state, replacement);
            assertThrows(IOException.class, () -> reopen().run(paper.id()));
            var report = CollectionRecovery.inspectPassive(shelf());
            assertEquals(List.of(Issue.BAD_CHECKPOINT),
                    report.findings().stream().map(CollectionRecovery.Finding::issue).toList(), report::chinese);
            assertArrayEquals(replacement, Files.readAllBytes(state));
        }
        Files.write(state, original);
        assertTrue(CollectionRecovery.inspectPassive(shelf()).findings().isEmpty());
    }
}
