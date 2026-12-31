package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceStageSourcesTest {
    private static final String BODY = FIRST + "\n# References\n[1] " + CITATION + " ";
    private static final String PDF = "https://arxiv.org/pdf/2401.12345v2";
    private static final String DOI = "https://doi.org/10.48550/arXiv.2401.12345";
    private static final String MIRROR = "https://math.example.org/articles/trees.pdf";
    @TempDir Path home;

    private static Stage.Answer author(String origin, List<String> pages, String... sources) {
        var data = audit("核对同版证明。", origin);
        var row = (ObjectNode) data.at("/rows/0");
        var links = row.putArray("sources");
        for (var source : sources) links.add(source);
        return new Stage.Answer(data, "author", true, Instant.EPOCH, Instant.EPOCH, false,
                StepReport.Meaning.INCOMPLETE, pages);
    }

    @Test void onlyPublicHintsFromTheMatchingBibliographyRowAreEligible() throws Exception {
        var index = ReferenceStageInventory.scan("", "", BODY + PREPRINT, "[1][1]");
        var author = author(PREPRINT, List.of(MIRROR, PREPRINT + "/history"), MIRROR, MIRROR,
                "doi:10.48550/arXiv.2401.12345", DOI, "file:///local.pdf", "http://example.org/p.pdf",
                "https://name@example.org/p.pdf", "https://localhost/p.pdf", MIRROR + "?token=private");
        ((ObjectNode) author.data().at("/rows/1")).putArray("sources").add("https://ignored.example.org/other.pdf");
        var sites = ReferenceSourceCandidates.sites(index, author);
        assertEquals(Set.of("arxiv.org", "doi.org", "math.example.org"), sites.keySet());
        assertEquals(List.of(PREPRINT, MIRROR, DOI), sites.values().stream().flatMap(List::stream)
                .map(ReferenceSourceCandidates::address).toList());
        ((ObjectNode) author.data().at("/rows/0")).put("origin", PDF);
        assertEquals(Set.of("arxiv.org"), ReferenceSourceCandidates.sites(index, author).keySet());
    }

    @Test void searchResultsAreAssociatedByDoiWhenThereAreSeveralReferences() throws Exception {
        String journal = "https://journal.example.org/trees";
        String body = BODY.replace("[1].", "[1][2].") + "doi:10.1234/trees. " + journal + "\n[2] " + CITATION + " " + PREPRINT;
        var index = ReferenceStageInventory.scan("", "", body, "[1][2][1][2]");
        var linked = "https://archive.example.org/pdf/10.1234/trees";
        var sites = ReferenceSourceCandidates.sites(index, author(journal, List.of(MIRROR, linked, linked + "-other")));
        assertFalse(sites.containsKey("math.example.org"));
        assertEquals("https://doi.org/10.1234/trees", sites.get("doi.org").getFirst().address());
        assertEquals(1, sites.get("archive.example.org").size());
        assertEquals(List.of(new ReferenceSourceCandidates.Work("R1", journal)),
                sites.get("archive.example.org").getFirst().works());
    }

    @Test void anIncompleteInventoryCanRequestAPublicCopyWithoutInventingAQuote() throws Exception {
        var index = ReferenceStageInventory.scan("", "", BODY + DOI, "[1][1]");
        var author = author(DOI, List.of(PDF));
        var data = (ObjectNode) author.data();
        data.putArray("rows");
        var sources = data.putObject("sources");
        sources.putArray("R1").add(MIRROR);
        sources.putArray("R2").add("https://ignored.example.org/other.pdf");
        assertDoesNotThrow(() -> ReferenceSubmission.progress(data));
        var sites = ReferenceSourceCandidates.sites(index, author);
        assertEquals(Set.of("arxiv.org", "doi.org", "math.example.org"), sites.keySet());
        var blind = new Stage.Answer(data, "blind", true, Instant.EPOCH, Instant.EPOCH, true,
                StepReport.Meaning.INCOMPLETE, List.of(PDF));
        assertEquals(Set.of("doi.org"), ReferenceSourceCandidates.sites(index, blind).keySet());
    }

    private Stage.Context pending(String body) throws Exception {
        assumeTrue(TexCompiler.available());
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Are trees connected?").id(), "", 1).id();
        book.saveArticle(id, 0, "Trees", body);
        String revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4, 1);
        while (run.step() < 6) {
            run = run.dispatch(revision, "fixture");
            run = LegacySkip.skip(run.finish(run.pending().id(), StepReport.unverified(revision, "未核实")));
        }
        var saved = book.saveRun(id, run.dispatch(revision, "fixture"));
        return new Stage.Context(book, home, profile, saved, 1, 70, revision);
    }

    @Test void aVerifiedMirrorCanCompleteBeforeTheOriginalAndIsReusedOnReopen() throws Exception {
        var c = pending(BODY + DOI);
        var answer = author(DOI, List.of(PDF), PDF, PDF);
        var requests = new ConcurrentLinkedQueue<String>();
        var journalStarted = new CountDownLatch(1);
        var registered = new CountDownLatch(1);
        var pdf = PublicPreprintTest.stamped("2401.12345v2", QUOTE);
        var gaps = ReferenceStageSources.obtain(c, answer, (url, active) -> {
            requests.add(url);
            if (url.equals(DOI)) {
                journalStarted.countDown();
                assertTrue(registered.await(10, TimeUnit.SECONDS));
                assertFalse(active.getAsBoolean());
                throw new InterruptedException();
            }
            assertEquals(PDF, url);
            assertTrue(journalStarted.await(10, TimeUnit.SECONDS));
            return Optional.of(PublicPreprint.verify(url, pdf));
        }, () -> true, event -> {
            assertFalse(event.contains("https://"));
            if (event.startsWith("已登记 R1")) registered.countDown();
        });
        assertEquals(Map.of(), gaps);
        assertEquals(2, requests.size());
        var reopened = new Notebook(home, c.profile());
        assertEquals("sha256:" + ReferenceStageInventory.sha(pdf) + "#page=1",
                SourceDesk.matchQuote(reopened, c.id(), 1, c.profile(), DOI, QUOTE).orElseThrow());
        var next = new Stage.Context(reopened, home, c.profile(), c.run(), 1, 70, c.revision());
        ReferenceStageSources.obtain(next, answer, (url, active) -> fail("Duplicate fetch"), () -> true, ignored -> {});
    }

    @Test void theAuthorsVerifiedWorkspaceCopyPreventsAnotherRequest() throws Exception {
        var c = pending(BODY + PREPRINT);
        var folder = c.notebook().store().open(c.id()).directory().resolve("private/workspace/sources");
        var pdf = PublicPreprintTest.stamped("2401.12345v2", QUOTE);
        Files.write(Files.createDirectories(folder).resolve("trees.pdf"), pdf);
        var answer = author(PREPRINT, List.of(PDF), MIRROR);
        ReferenceStageSources.obtain(c, answer, (url, active) -> fail("No grant"), () -> false, ignored -> {});
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(c.notebook(), c.id(), 1, c.profile(), PREPRINT));
        ReferenceStageSources.obtain(c, answer, (url, active) -> fail("Already present"), () -> true, ignored -> {});
        assertEquals("sha256:" + ReferenceStageInventory.sha(pdf) + "#page=1",
                SourceDesk.matchQuote(c.notebook(), c.id(), 1, c.profile(), PREPRINT, QUOTE).orElseThrow());
    }

    @Test void aDifferentPapersPdfDoesNotProveTheClaimEvenIfItContainsTheQuote() throws Exception {
        var c = pending(BODY + PREPRINT);
        String other = "https://arxiv.org/abs/2401.12346v2";
        var requested = new ArrayList<String>();
        var gaps = ReferenceStageSources.obtain(c, author(PREPRINT, List.of(), other), (url, active) -> {
            requested.add(url);
            if (url.equals(PREPRINT)) throw new IOException("Private download detail");
            return Optional.of(PublicPreprint.verify(url, PublicPreprintTest.stamped("2401.12346v2", QUOTE)));
        }, () -> true, message -> assertFalse(message.contains("Private")));
        assertEquals(List.of(PREPRINT, other), requested);
        assertEquals(Set.of("R1"), gaps.keySet());
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(c.notebook(), c.id(), 1, c.profile(), PREPRINT));
        var diagnosis = ReferenceStageSources.diagnose(c, ReferenceStageInventory.read(c), null, gaps);
        assertTrue(diagnosis.automatic());
    }

    @Test void aPlayerWithdrawalBlocksTheCompiledUrlAndEveryMirror() throws Exception {
        var c = pending(BODY + PREPRINT);
        registerSource(c.notebook(), c.id(), 1, home, c.profile(), PREPRINT);
        Files.writeString(home.resolve("revised-source.pdf"), "Invalidated copy");
        String remove = "操作=移除\n编号=S1";
        String warning = SourceDesk.save(c.notebook(), c.id(), 1, home, c.profile(), remove);
        String confirmed = remove + "\n" + warning.substring(warning.indexOf("确认码="));
        ReferenceStageSources.obtain(c, (url, active) -> fail("Withdrawn before sending"), () -> true, message -> {
            if (message.startsWith("正在从")) {
                String saved = assertDoesNotThrow(() -> SourceDesk.save(c.notebook(), c.id(), 1, home, c.profile(), confirmed));
                assertTrue(saved.contains("已移除"));
            }
        });
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(c.notebook(), c.id(), 1, c.profile(), PREPRINT));
        var gaps = ReferenceStageSources.obtain(c, author(PREPRINT, List.of(MIRROR), PDF, DOI),
                (url, active) -> fail("Revoked work"), () -> true, ignored -> {});
        assertTrue(gaps.isEmpty());
        assertFalse(ReferenceStageSources.diagnose(c, ReferenceStageInventory.read(c), null, gaps).automatic());
    }

    @Test void anInvalidatedCopyRemainsRecoverableWhileTheOldFileIsPreserved() throws Exception {
        var c = pending(BODY + PREPRINT);
        registerSource(c.notebook(), c.id(), 1, home, c.profile(), PREPRINT);
        var old = Files.writeString(home.resolve("revised-source.pdf"), "Old file changed");
        var index = ReferenceStageInventory.read(c);
        var absent = ReferenceStageSources.obtain(c, (url, active) -> Optional.empty(), () -> true, ignored -> {});
        assertEquals(Map.of("R1", ReferenceStageSources.Missing.FETCH), absent);
        assertTrue(ReferenceStageSources.diagnose(c, index, null, absent).automatic());
        var answer = author(PREPRINT, List.of(), PDF);
        var recovered = ReferenceStageSources.obtain(c, answer, (url, active) -> url.equals(PDF)
                ? Optional.of(PublicPreprint.verify(url, PublicPreprintTest.stamped("2401.12345v2", QUOTE)))
                : Optional.empty(), () -> true, ignored -> {});
        assertTrue(recovered.isEmpty());
        assertEquals("Old file changed", Files.readString(old));
        assertTrue(SourceDesk.matchQuote(c.notebook(), c.id(), 1, c.profile(), PREPRINT, QUOTE).isPresent());
    }
}
