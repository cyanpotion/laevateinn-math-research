package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.apache.pdfbox.Loader;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceSpacingJourneyTest {
    private static final Path HOME = Path.of("").toAbsolutePath();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String VERSION = "2401.12345v2";
    private static final String ORIGIN = "https://arxiv.org/abs/" + VERSION;
    private static final String TITLE = "Counting ordered pairs";
    private static final String CLAIM = "We use the indexing convention";
    private static final String BODY = CLAIM + " [1].\n# References\n[1] A. Example. " + TITLE + ". 2024. " + ORIGIN;

    private static Stage.Answer submission(String quote, int round) {
        var data = JSON.createObjectNode().put("mode", "audit");
        var rows = data.putArray("rows");
        var work = rows.addObject().put("id", "R1").put("origin", ORIGIN).put("corrections", ORIGIN)
                .put("locator", "PDF p.1").put("quote", TITLE);
        var use = rows.addObject().put("id", "C1").put("ref", "R1").put("claim", CLAIM)
                .put("use", "MATHEMATICAL").put("locator", "PDF p.1");
        var parts = use.putArray("quote");
        parts.addObject().put("page", 1).put("text", "Indexing convention");
        parts.addObject().put("page", 1).put("text", quote);
        for (var row : List.of(work, use)) {
            var checks = row.putObject("checks");
            var metrics = row == work ? ReferenceStageTable.workMetrics(false)
                    : ReferenceStageTable.citationMetrics(ReferenceAudit.Use.MATHEMATICAL);
            for (var metric : metrics) checks.putObject(metric.name()).put("result", "PASS").put("basis", "已核对合成样例");
        }
        var faults = data.putObject("faults");
        for (var fault : ReferenceAudit.Fault.values()) faults.putArray(fault.name());
        data.putArray("pending");
        return new Stage.Answer(data, "initial-" + round, true, Instant.ofEpochSecond(round),
                Instant.ofEpochSecond(round + 1), false, StepReport.Meaning.COMPLETE);
    }

    private static ReferenceStageTable read(Stage.Context c, ReferenceStageInventory index, Stage.Answer answer)
            throws IOException {
        ReferenceSubmission.validate(answer.data(), false);
        var freeze = new ReferenceAudit.Freeze(c.id(), c.revision(), c.run().pending().id(), index.manifest());
        return ReferenceStageTable.read(c, index, freeze, answer, ReferenceStageArchive.digest(answer.data()));
    }

    private static byte[] withSecondPage(byte[] first, String text) throws IOException {
        try (var document = Loader.loadPDF(first);
             var second = Loader.loadPDF(PublicPreprintTest.stamped(VERSION, text))) {
            document.importPage(second.getPage(0));
            var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    @ParameterizedTest
    @CsvSource({"'(n + 1)st entry', '(n+ 1)st entry', -2, 第 2 个字符后删一个空格, QUOTE",
            "'(t,u) pair', '(t, u) pair', 3, 第 3 个字符后加一个空格, QUOTE",
            "'Claim x + y = z', 'Claim x+ y = z', -7, 第 7 个字符后删一个空格, PAGE"})
    void onlyAnExactResubmissionAfterReopeningCanLocateTheCitation(String draft, String printed,
                                                                  int offset, String hint, String kind, @TempDir Path root)
            throws Exception {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var id = book.start(book.topics().add(TITLE, "How are the pairs indexed?").id(), "", 2).id();
        book.saveDraft(id, 0, TITLE, BODY);
        // The same sentence wraps in the source PDF, away from the disputed formula.
        String tail = " in the ordered list of all such pairs\nwith nonnegative indices and fixed total weight.";
        String supplied = draft + tail.replace('\n', ' ');
        String exact = printed + tail.replace('\n', ' ');
        var pdf = PublicPreprintTest.stamped(VERSION, TITLE + "\nIndexing convention\n" + printed + tail);
        if (kind.equals("PAGE")) pdf = withSecondPage(pdf, draft + tail);
        assertTrue(SourceDesk.registerPublic(book, id, 1, profile, ORIGIN, VERSION, pdf));
        assertTrue(SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, supplied, 1).isEmpty());
        if (kind.equals("PAGE")) assertTrue(SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, supplied, 2).isPresent());

        String revision = Stage.revisionOf(book, id);
        var rules = RuleLoader.selected(HOME, profile).snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var run = ResearchRun.start(id, 6, 2).dispatch(revision, rules);
        book.saveRun(id, run);
        var c = new Stage.Context(book, HOME, profile, run, 1, 70, revision);
        var index = ReferenceStageInventory.scan("manifest", "pdf", BODY, BODY);
        var first = submission(supplied, 1);
        var failure = assertThrows(ReferenceStageIssues.SourceMismatch.class, () -> read(c, index, first));
        assertEquals("C1 缺原文", failure.getMessage());
        assertTrue(ReferenceStageSources.gaps(c, index, failure).isEmpty());
        var packet = ReferenceStageArchive.packet(c, first, null, Set.of()).put("gap", failure.getMessage());
        var sites = packet.putObject("manuscriptSites");
        index.sites().forEach((key, site) -> sites.put(key, site.locator()));
        failure.record(packet);
        var receipt = ReferenceStageArchive.save(c, packet);
        var report = new StepReport(revision, "待核", StepReport.Meaning.INCOMPLETE, "待核",
                List.of(failure.getMessage()), List.of(receipt), 1);
        book.saveRun(id, run.finish(run.pending().id(), report));

        var reopened = new Notebook(root, profile);
        var retry = reopened.run(id).orElseThrow();
        var event = retry.history().getLast();
        assertEquals(ResearchRun.Action.RETRY, event.action());
        var saved = ReferenceStageArchive.committed(reopened, id, event);
        assertEquals(JSON.readTree("""
                {"id":"C1","kind":"%s","position":2,"page":1,"spaces":[%d]}
                """.formatted(kind, offset)), saved.path("sourceRepair"));
        var advice = ReferenceStageIssues.followUp(saved, event.report());
        assertTrue(advice.contains("C1 缺原文。quote 第 2 段") && advice.contains(hint));
        if (kind.equals("PAGE")) {
            assertTrue(advice.contains("若页序有误") && advice.contains("更正该段 page") && advice.contains("若所填页无误"));
            assertTrue(advice.contains("来源 PDF 第 1 页"));
            assertFalse(advice.contains("第 2 页"));
        }
        for (var secret : List.of(draft, printed, "Indexing convention", "fixed total weight", ORIGIN, "sha256:"))
            assertFalse(advice.contains(secret));

        var next = reopened.saveRun(id, retry.dispatch(revision, rules));
        var current = new Stage.Context(reopened, HOME, profile, next, 1, 70, revision);
        assertEquals(advice, ReferenceStageArchive.previous(current).followUp());
        assertThrows(ReferenceStageIssues.SourceMismatch.class, () -> read(current, index, first));

        String prior = saved.at("/coordinator/data/rows/1/quote/1/text").textValue();
        assertEquals(supplied, prior);
        int edit = saved.at("/sourceRepair/spaces/0").intValue();
        int at = prior.offsetByCodePoints(0, Math.abs(edit));
        String revised = prior.substring(0, at) + (edit > 0 ? " " + prior.substring(at) : prior.substring(at + 1));
        assertEquals(exact, revised);
        var corrected = read(current, index, submission(revised, 2));
        assertEquals("sha256:" + ReferenceStageInventory.sha(pdf) + "#page=1,1", corrected.locations().get("C1"));
    }
}
