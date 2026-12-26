package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Answer;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Evidence;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceStageTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ORIGIN = "https://example.org/trees";
    private static final String QUOTE = "Every tree is connected";
    private static final String BODY = "# Introduction\nEvery tree is connected [1].\n\n"
            + "# References\n[1] A. Example. Tree properties. 2025. " + ORIGIN;
    private static final Path HOME = Path.of("").toAbsolutePath();
    private final ReferenceStage stage = new ReferenceStage();
    @TempDir Path root;

    private static Answer answer(ObjectNode data, String id, long t, boolean blind) {
        return new Answer(data, id, true, Instant.ofEpochSecond(t), Instant.ofEpochSecond(t + 1), blind, Meaning.COMPLETE);
    }

    private static ObjectNode table() {
        var audit = JSON.createObjectNode().put("mode", "audit");
        var rows = audit.putArray("rows");
        var ref = rows.addObject().put("id", "R1").put("origin", ORIGIN).put("locator", "p.1")
                .put("corrections", ORIGIN + "/history").put("quote", QUOTE);
        var citation = rows.addObject().put("id", "C1").put("claim", QUOTE).put("ref", "R1")
                .put("locator", "p.1").put("quote", QUOTE).put("use", "MATHEMATICAL");
        var refChecks = ref.putObject("checks");
        for (var metric : List.of("AUTHENTICITY", "METADATA", "CORRESPONDENCE", "CORRECTIONS")) {
            refChecks.putObject(metric).put("result", "PASS").put("basis", "合成样例书目与来源逐项对照");
        }
        var citeChecks = citation.putObject("checks");
        for (var metric : List.of("CORRESPONDENCE", "ORIGINAL_TEXT", "MATHEMATICS")) {
            citeChecks.putObject(metric).put("result", "PASS").put("basis", "引用中的树与给定定义一致");
        }
        var faults = audit.putObject("faults");
        for (var fault : List.of("UNDISCLOSED_SECONDARY", "FABRICATION_OR_ATTRIBUTION", "SUBSTANTIVE_ERROR")) {
            faults.putArray(fault);
        }
        audit.putArray("pending");
        return audit;
    }

    private static ObjectNode compare() {
        var data = JSON.createObjectNode().put("mode", "compare");
        data.putArray("compared").add("R1").add("C1");
        data.putArray("pending");
        data.putArray("rulings");
        data.putArray("rechecks");
        return data;
    }

    private Context start() throws Exception {
        assumeTrue(TexCompiler.available(), "A local TeX engine is needed to exercise actual edition receipts");
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String id = notebook.start(notebook.topics().add("A tree", "Is it connected?").id(), "").id();
        notebook.saveArticle(id, 0, "Trees", BODY);
        var run = notebook.run(id).orElseThrow();
        String revision = Stage.revisionOf(notebook, id);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(revision, "earlier");
                run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
            }
            run = run.skip();
        }
        return pending(notebook, profile, run);
    }

    private Context pending(Notebook notebook, Path profile, ResearchRun ready) throws Exception {
        var rules = new RuleLoader(HOME.resolve("math_research_public")).snapshot(6, RuleLoader.Role.COORDINATOR);
        String revision = Stage.revisionOf(notebook, ready.id());
        var pending = ready.dispatch(revision, rules.digest());
        notebook.saveRun(ready.id(), pending);
        int edition = notebook.store().open(ready.id()).versions().size();
        return new Context(notebook, HOME, profile, pending, edition, 70, revision);
    }

    private Path register(Context c) throws IOException {
        var pdf = Files.write(root.resolve("local-example.pdf"), PaperPdf.draft("Property", QUOTE));
        String form = SourceDesk.template(c.notebook(), c.id(), c.edition(), HOME, c.profile())
                .replace("\n编号=\n", "\n编号=S1\n")
                .replace("\n题名=\n", "\n题名=Tree properties\n")
                .replace("\n来源=\n", "\n来源=" + ORIGIN + "\n")
                .replace("\n版本=\n", "\n版本=v1\n")
                .replace("\n用途=\n", "\n用途=Definition\n")
                .replace("\n页码=\n", "\n页码=1\n")
                .replace("\nPDF=\n", "\nPDF=" + pdf + "\n");
        String saved = SourceDesk.save(c.notebook(), c.id(), c.edition(), HOME, c.profile(), form);
        assertTrue(saved.contains("已登记"), saved);
        return pdf;
    }

    private ResearchRun finish(Context c, Evidence checked) {
        var report = new StepReport(checked.revision(), "本轮核验已完成。", Meaning.COMPLETE, "已完成",
                checked.gaps(), checked.receipts());
        return c.run().finish(c.run().pending().id(), checked.revision(), report);
    }

    @Test void lexicalInventoryPreservesRepeatedKeysAndRejectsUnknownDenominators() throws IOException {
        var repeated = BODY.replace("[1].", "[1][1].");
        String math = "For $x \\in [0,1]$, set $a[2] = 3$.\\[0 \\le x \\le 1\\]\n" + repeated;
        var index = ReferenceStageInventory.scan("test", "test", math, math);
        assertEquals(2, index.uses().size());
        assertNotEquals(index.uses().getFirst().column(), index.uses().getLast().column());
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("test", "test", repeated, BODY));
        for (String bad : List.of("", "No citations.", BODY.replace("[1].", "[2]."),
                BODY.replace("[1].", "[1,2]."), BODY + "\n[2] A. Year 2023. " + ORIGIN)) {
            assertThrows(IOException.class, () -> ReferenceStageInventory.scan("test", "test", bad, bad));
        }
    }

    @Test void commitsInitialThenRequiresFreshBlindReviewAndLocalPdfMatch() throws Exception {
        var c = start();
        assertFalse(stage.needsIndependent(c));
        var audit = answer(table(), "one", 10, false);
        assertTrue(stage.apply(c, audit, answer(table(), "blind", 11, true)).receipts().isEmpty());
        var noSource = stage.apply(c, audit, null);
        assertTrue(noSource.gaps().contains("R1 缺原文"), noSource.gaps().toString());
        assertTrue(noSource.receipts().stream().noneMatch(r -> r.check() == Check.INITIAL));
        var first = pending(c.notebook(), c.profile(), finish(c, noSource));
        var source = register(first);
        Path head = c.notebook().store().open(c.id()).directory().resolve(".git/refs/heads/master");
        String before = Files.readString(head);
        var sealed = stage.apply(first, audit, null);
        assertTrue(sealed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL), sealed.gaps().toString());
        assertNotEquals(before, Files.readString(head));
        assertEquals(first.run(), first.notebook().run(first.id()).orElseThrow());
        var second = pending(c.notebook(), c.profile(), finish(first, sealed));
        assertTrue(stage.needsIndependent(second));
        assertFalse(stage.context(second).contains(source.toString()));
        var comparison = answer(compare(), "three", 14, false);
        for (Answer invalid : List.of(answer(table(), "early", 5, true), answer(table(), "one", 12, true),
                answer(table(), "two", 12, false))) {
            assertTrue(stage.apply(second, comparison, invalid).receipts().isEmpty());
        }
        var checked = stage.apply(second, comparison, answer(table(), "two", 12, true));
        assertEquals(List.of(), checked.gaps());
        var completed = finish(second, checked);
        assertEquals(7, completed.step());
        c.notebook().saveRun(c.id(), completed);
        var passed = completed.history().getLast();
        ReferenceStage.verifyPublication(c.notebook(), c.id(), passed);
        Path evidence = c.notebook().store().open(c.id()).directory().resolve("references");
        Path seal;
        try (var files = Files.list(evidence)) {
            seal = files.filter(path -> {
                try { return Files.readString(path).contains("\"sealed\":true"); }
                catch (IOException error) { throw new AssertionError(error); }
            }).findFirst().orElseThrow();
        }
        Files.writeString(seal, "{}");
        assertThrows(IOException.class, () -> ReferenceStage.verifyPublication(c.notebook(), c.id(), passed));
    }

    @Test void missingBlindEvidenceCannotPassByAssertingSuccess() throws Exception {
        var c = start();
        register(c);
        var seal = stage.apply(c, answer(table(), "initial", 3, false), null);
        var second = pending(c.notebook(), c.profile(), finish(c, seal));
        var blind = table();
        ((ObjectNode) blind.path("rows").get(1)).put("quote", "Every tree contains a cycle");
        var evidence = stage.apply(second, answer(compare(), "reviewer", 9, false), answer(blind, "blind", 6, true));
        assertTrue(evidence.gaps().contains("C1 缺原文"), evidence.gaps().toString());
        assertEquals(6, finish(second, evidence).step());
        assertFalse(evidence.receipts().stream().anyMatch(r -> r.check() == Check.BLIND));
    }

    @Test void changesAreCompiledButDoNotReuseEarlierChecks() throws Exception {
        var c = start();
        var data = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace("Every tree", "Each tree")).put("reason", "合成样例中澄清术语，原文来源第一段。");
        data.putArray("issues").add("C1");
        var edited = stage.apply(c, answer(data, "revision", 10, false), null);
        assertNotEquals(c.revision(), edited.revision());
        assertTrue(c.notebook().articleBuildVerified(c.id(), 2));
        assertEquals(BODY, c.notebook().draft(c.id(), 1).orElseThrow().body());
        var current = pending(c.notebook(), c.profile(), finish(c, edited));
        assertFalse(stage.needsIndependent(current));
        assertTrue(stage.context(current).contains("C1"));
        assertThrows(IOException.class, () -> stage.apply(c, answer(data, "old", 11, false), null));
        register(current);
        var newTable = table();
        ((ObjectNode) newTable.path("rows").get(1)).put("claim", "Each tree is connected");
        var sealed = stage.apply(current, answer(newTable, "revised-first", 12, false), null);
        var next = pending(current.notebook(), current.profile(), finish(current, sealed));
        assertTrue(stage.needsIndependent(next));
        var audit = stage.apply(next, answer(compare(), "reviewer", 16, false),
                answer(newTable, "revised-second", 14, true));
        assertTrue(audit.gaps().stream().anyMatch(gap -> gap.contains("C1") && gap.contains("复查")), audit.gaps().toString());
        assertEquals(6, finish(next, audit).step());
    }
}
