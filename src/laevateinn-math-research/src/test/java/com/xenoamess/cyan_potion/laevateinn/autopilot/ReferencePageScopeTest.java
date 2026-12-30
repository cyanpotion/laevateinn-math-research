package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferencePageScopeTest {
    private static final Path HOME = Path.of("").toAbsolutePath();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ORIGIN = "https://example.invalid/trees";
    private static final String QUOTE = "Every tree is connected";
    private static final String INTRO = "An accessible introduction";
    private final ReferenceStage stage = new ReferenceStage();
    @TempDir Path root;
    private Path profile, pdf;
    private Notebook book;
    private String id, revision;

    private ResearchRun ready(int limit) throws Exception {
        return ready(limit, 2);
    }

    private ResearchRun ready(int limit, int quotePage) throws Exception {
        assumeTrue(TexCompiler.available(), "A real TeX engine is required to freeze the manuscript");
        profile = root.resolve("profile");
        book = new Notebook(root, profile);
        id = book.start(book.topics().add("Trees", "Are they connected?").id(), "", limit).id();
        book.saveArticle(id, 0, "Trees", "# Introduction\n" + QUOTE
                + " [1].\n\n# References\n[1] A. Example. Tree properties. 2025. " + ORIGIN);
        revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 5, limit);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(revision, "earlier");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
        }
        run = run.skip();
        book.saveRun(id, run);
        pdf = root.resolve("private-source.pdf");
        byte[] source = PaperPdf.draft("Trees", INTRO + "\n" + "Background\n".repeat(56) + QUOTE + "\nBackground");
        if (quotePage == 2) {
            Files.write(pdf, source);
            assertEquals(2, PaperPdf.pageCount(pdf));
        } else {
            try (var document = Loader.loadPDF(source)) {
                assertEquals(2, document.getNumberOfPages());
                var last = document.getPage(1);
                document.removePage(1);
                for (int page = 2; page < quotePage; page++) document.addPage(new PDPage());
                document.addPage(last);
                document.save(pdf.toFile());
            }
        }
        register(1);
        assertEquals(SourceDesk.Availability.READY, SourceDesk.probe(book, id, 1, profile, ORIGIN));
        assertTrue(SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, QUOTE).isEmpty());
        return run;
    }

    private void register(int page) throws IOException {
        String form = "操作=登记\n编号=S" + page + "\n题名=Trees\n来源=" + ORIGIN + "\n版本=v1\n页码=" + page + "\nPDF=" + pdf;
        assertTrue(SourceDesk.save(book, id, 1, HOME, profile, form).contains("已登记"));
    }

    private static ObjectNode table(String locator) {
        var audit = JSON.createObjectNode().put("mode", "audit");
        var rows = audit.putArray("rows");
        var ref = rows.addObject().put("id", "R1").put("origin", ORIGIN).put("corrections", ORIGIN + "/history")
                .put("locator", "PDF p.1").put("quote", INTRO).putObject("checks");
        for (String metric : List.of("AUTHENTICITY", "METADATA", "CORRESPONDENCE", "CORRECTIONS")) {
            ref.putObject(metric).put("result", "PASS").put("basis", "合成样例书目信息已核对");
        }
        var cite = rows.addObject().put("id", "C1").put("ref", "R1").put("use", "NAVIGATION")
                .put("claim", QUOTE).put("locator", locator).put("quote", QUOTE).putObject("checks");
        cite.putObject("CORRESPONDENCE").put("result", "PASS").put("basis", "合成样例指向同一篇文献");
        var faults = audit.putObject("faults");
        for (String fault : List.of("UNDISCLOSED_SECONDARY", "FABRICATION_OR_ATTRIBUTION", "SUBSTANTIVE_ERROR")) {
            faults.putArray(fault);
        }
        audit.putArray("pending");
        return audit;
    }

    private Stage.Context dispatch(ResearchRun run) throws IOException {
        var rules = new RuleLoader(HOME.resolve("math_research_public")).snapshot(6, RuleLoader.Role.COORDINATOR);
        run = run.dispatch(revision, rules.digest());
        book.saveRun(id, run);
        return new Stage.Context(book, HOME, profile, run, 1, 70, revision);
    }

    private Stage.Evidence apply(Stage.Context c, String locator) throws Exception {
        var answer = new Stage.Answer(table(locator), "test", true, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                false, StepReport.Meaning.COMPLETE);
        return stage.apply(c, answer, null);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 1001})
    void knownPhysicalPageOutsideRegistrationPausesOnceAndResumesWithUpdatedScope(int quotePage) throws Exception {
        var run = ready(3, quotePage);
        String locator = "PDF p." + quotePage;
        var script = new ResearchPilot.Channel() {
            int calls;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                calls++;
                assertEquals(6, step);
                assertFalse(independent);
                var reply = JSON.createObjectNode().put("status", "COMPLETE").put("summary", "本轮初核已完成。")
                        .put("quote", "已完成");
                reply.putArray("gaps");
                reply.set("data", table(locator));
                return reply.toString();
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(6, stage), ignored -> {})) {
            var blocked = pilot.start(run, 70, revision, script).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(1, script.calls);
            assertEquals(ResearchRun.Status.BLOCKED, blocked.status());
            assertEquals(1, blocked.used());
            var last = blocked.history().getLast();
            var gaps = last.report().localGaps();
            assertTrue(gaps.contains("C1 缺原文"));
            String hint = gaps.stream().filter(ReferenceStage::sourceGuidance).findFirst().orElseThrow();
            assertTrue(hint.contains("C1 指定的 PDF 第 " + quotePage + " 页不在登记范围"));
            assertFalse(ReferenceStage.sourceGuidance(hint.replace("第 " + quotePage + " 页", "第 2147483648 页")));
            assertFalse(ReferenceStage.sourceGuidance(hint + " 私人记录"));
            assertFalse(ReferenceStage.sourceGuidance(hint.replace("C1", "C0")));
            assertFalse(gaps.toString().contains(QUOTE) || gaps.toString().contains(ORIGIN)
                    || gaps.toString().contains(pdf.getFileName().toString()));
            assertEquals(JSON.valueToTree(gaps), ReferenceStageArchive.committed(book, id, last).path("sourceGaps"));
            register(quotePage);
            assertTrue(SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, INTRO, quotePage).isEmpty());
            assertTrue(SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, QUOTE, quotePage).isPresent());
            var next = apply(dispatch(blocked.recover()), locator);
            assertFalse(next.requiresPlayer());
            assertTrue(next.receipts().stream().anyMatch(r -> r.check() == StepReport.Check.INITIAL), next.gaps().toString());
        }
    }

    @Test void onlyAnExplicitPhysicalPageCanRestrictTheQuoteMatch() {
        for (String instructions : List.of(stage.format(false), stage.format(true))) {
            assertTrue(instructions.contains("原文须在该登记页命中"));
            assertTrue(instructions.contains("未指定实际页序时，原文须在登记范围内只命中一页"));
        }
        assertEquals(2, ReferenceStageSources.physicalPage("PDF p. 2"));
        assertEquals(9999, ReferenceStageSources.physicalPage("PDF p.9999"));
        assertEquals(-1, ReferenceStageSources.physicalPage("PDF p.2147483648"));
        for (String locator : List.of("p.2", "printed p.2", "PDF p.2-3", "PDF p.2 or p.3", "PDF p.2.1",
                "PDF p.0", "PDF p.023", "Chapter 1 (PDF p.2)")) {
            assertEquals(0, ReferenceStageSources.physicalPage(locator), locator);
        }
    }

    @Test void aRepeatedPassageRequiresAnExactPageInTheAuditTable() throws Exception {
        var context = dispatch(ready(3));
        register(2);
        var index = ReferenceStageInventory.read(context);
        var freeze = new Freeze(id, revision, context.run().pending().id(), index.manifest());
        var data = table("PDF p.2");
        var row = (ObjectNode) data.at("/rows/0");
        row.put("quote", "Background").put("locator", "p.1");
        var answer = new Stage.Answer(data, "test", true, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                false, StepReport.Meaning.COMPLETE);
        assertThrows(ReferenceStageIssues.SourceMismatch.class,
                () -> ReferenceStageTable.read(context, index, freeze, answer, "test"));
        row.put("locator", "PDF p.1");
        var audit = ReferenceStageTable.read(context, index, freeze, answer, "test");
        assertTrue(audit.locations().get("R1").endsWith("#page=1"));
        row.putArray("quote").addObject().put("page", 2).put("text", "Background");
        row.put("locator", "Section two");
        audit = ReferenceStageTable.read(context, index, freeze, answer, "test");
        assertTrue(audit.locations().get("R1").endsWith("#page=2"));
    }

    @Test void everyPartMustMatchItsRegisteredPageAndCannotBeSplicedIntoOneQuote() throws Exception {
        var context = dispatch(ready(3));
        var index = ReferenceStageInventory.read(context);
        var freeze = new Freeze(id, revision, context.run().pending().id(), index.manifest());
        var data = table("Definition and proof");
        var row = (ObjectNode) data.at("/rows/1");
        var parts = row.putArray("quote");
        parts.addObject().put("page", 1).put("text", INTRO);
        var last = parts.addObject().put("page", 2).put("text", QUOTE);
        var answer = new Stage.Answer(data, "test", true, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                false, StepReport.Meaning.COMPLETE);
        assertThrows(ReferenceStageSources.OutsideRegistration.class,
                () -> ReferenceStageTable.read(context, index, freeze, answer, "test"));
        register(2);
        var table = ReferenceStageTable.read(context, index, freeze, answer, "test");
        assertTrue(table.locations().get("C1").endsWith("#page=1,2"));
        last.put("page", 1);
        assertThrows(ReferenceStageInventory.Missing.class,
                () -> ReferenceStageTable.read(context, index, freeze, answer, "test"));
        last.put("page", 2).put("text", "Every tree has a cycle");
        assertThrows(ReferenceStageInventory.Missing.class,
                () -> ReferenceStageTable.read(context, index, freeze, answer, "test"));
        row.put("quote", INTRO + " " + QUOTE);
        assertThrows(ReferenceStageInventory.Missing.class,
                () -> ReferenceStageTable.read(context, index, freeze, answer, "test"));
    }

    @Test void printedAndImpossiblePagesKeepTheConfiguredRetryLimit() throws Exception {
        var run = ready(2);
        assertTrue(SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, QUOTE, 1).isEmpty());
        assertTrue(SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, "p.2", 2).isEmpty());
        assertThrows(SourceDesk.UnregisteredPage.class,
                () -> SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, "connected", 2));
        for (String locator : List.of("p.2", "PDF p.99")) {
            var c = dispatch(run);
            var result = apply(c, locator);
            assertFalse(result.requiresPlayer(), locator);
            assertEquals(List.of("C1 摘录未能唯一定位"), result.gaps());
            var report = new StepReport(revision, "本轮初核已完成。", StepReport.Meaning.COMPLETE, "已完成",
                    result.gaps(), result.receipts(), result.gaps().size());
            run = c.run().finish(c.run().pending().id(), report);
            book.saveRun(id, run);
        }
        assertEquals(ResearchRun.Status.LIMIT, run.status());
    }
}
