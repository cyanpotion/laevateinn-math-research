package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RegisteredEvidenceTest {
    private static final String TREE = "https://example.org/trees";
    private static final String PATH = "https://example.org/paths";
    private static final String BODY = """
            # Introduction
            Every tree is connected [1]. A path is a tree [2].

            # Proof
            We use induction.

            # References
            [1] A. Example. Tree properties. 2025. https://example.org/trees
            [2] B. Example. Path properties. 2024. https://example.org/paths""";
    @TempDir Path root;

    private Stage.Context prepare(int step) throws Exception {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("A tree", "Is it connected?").id(), "", 1).id();
        book.saveDraft(id, 0, "Trees", BODY);
        var run = book.run(id).orElseThrow();
        String revision = Stage.revisionOf(book, id);
        while (run.step() < step) {
            run = run.dispatch(revision, "earlier");
            run = LegacySkip.skip(run.finish(run.pending().id(), StepReport.unverified(revision, "未核实")));
        }
        var pending = run.dispatch(revision, "current");
        book.saveRun(id, pending);
        return new Stage.Context(book, root, profile, pending, 1, 70, revision);
    }

    private Path register(Stage.Context c, String id, String origin) throws Exception {
        var file = Files.write(root.resolve(id + ".pdf"), PaperPdf.draft(id, "Every tree is connected."));
        String form = SourceDesk.template(c.notebook(), c.id(), c.edition(), c.home(), c.profile())
                .replace("\n编号=\n", "\n编号=" + id + "\n")
                .replace("\n题名=\n", "\n题名=Example\n")
                .replace("\n来源=\n", "\n来源=" + origin + "\n")
                .replace("\n版本=\n", "\n版本=v1\n")
                .replace("\n用途=\n", "\n用途=Definition\n")
                .replace("\n页码=\n", "\n页码=1\n")
                .replace("\nPDF=\n", "\nPDF=" + file + "\n");
        var reply = SourceDesk.save(c.notebook(), c.id(), c.edition(), c.home(), c.profile(), form);
        assertTrue(reply.contains("已登记"), reply);
        return file;
    }

    @Test void everyCurrentOriginalMustBeSearchableBeforeAndAfterTheWriterRound() throws Exception {
        var context = prepare(3);
        assertFalse(RegisteredEvidence.canReuse(context, false));
        register(context, "S1", TREE);
        assertFalse(RegisteredEvidence.canReuse(context, false));
        var file = register(context, "S2", PATH);
        assertTrue(RegisteredEvidence.canReuse(context, false));
        assertTrue(RegisteredEvidence.available(context, BODY.replace("induction", "strong induction")));
        assertFalse(RegisteredEvidence.available(context, BODY.replace("connected", "finite")));
        assertFalse(RegisteredEvidence.available(context, BODY.replace("2025", "2026")));
        assertFalse(RegisteredEvidence.available(context, BODY.replace(PATH, PATH + "-new")));
        Files.write(file, PaperPdf.draft("S2", "An unrelated article."));
        assertFalse(RegisteredEvidence.available(context, BODY));
        assertFalse(RegisteredEvidence.canReuse(context, false));
    }

    @Test void anInitialAuditCanReuseOriginalsButTheFinalReviewStillChecksForUpdates() throws Exception {
        var context = prepare(6);
        register(context, "S1", TREE);
        register(context, "S2", PATH);
        assertTrue(RegisteredEvidence.canReuse(context, true));
        assertFalse(RegisteredEvidence.canReuse(context, false));
    }

    @Test void openingStillRequiresANewSearchEvenWithTheEntireBibliographyRegistered() throws Exception {
        var context = prepare(1);
        register(context, "S1", TREE);
        register(context, "S2", PATH);
        assertTrue(RegisteredEvidence.available(context, BODY));
        assertFalse(RegisteredEvidence.canReuse(context, false));
    }
}
