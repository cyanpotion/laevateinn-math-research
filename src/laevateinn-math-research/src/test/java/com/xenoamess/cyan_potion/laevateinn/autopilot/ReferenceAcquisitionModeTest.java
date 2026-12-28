package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.PREPRINT;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReferenceAcquisitionModeTest {
    @Test void invalidFieldsAndEditsNeverSelectAuditMode() throws IOException {
        var data = new JsonMapper().createObjectNode();
        assertFalse(ReferenceSubmission.isAudit(data));
        assertFalse(ReferenceSubmission.isAudit(data.put("mode", 1)));
        for (String value : List.of("audit\n", "\taudit", "au dit", "AUDIT", "compare", "revise", " revise ")) {
            assertFalse(ReferenceSubmission.isAudit(data.put("mode", value)));
        }
        data.put("mode", "revise").put("title", "Trees").put("body", "Trees are connected.")
                .put("reason", "本版需要补齐遗漏的引用和书目").putArray("issues").add("C1");
        ReferenceSubmission.validate(data, false);
        data.put("mode", " revise ");
        assertThrows(IOException.class, () -> ReferenceSubmission.progress(data));
    }

    @ParameterizedTest
    @CsvSource({"audit, true", "' audit ', true", "' audit ', false"})
    void initialAuditArchivesSearchAndObtainsTheOriginalOnlyWhenAuthorized(
            String mode, boolean authorized, @TempDir Path home) throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 1).id();
        book.saveArticle(id, 0, "Trees", AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
                + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + PREPRINT);
        String revision = Stage.revisionOf(book, id);
        // Stop after the first seal, before the scheduler can dispatch a blind reader.
        var run = ResearchRun.start(id, 4, 1);
        while (run.step() < 6) {
            run = run.dispatch(revision, "legacy");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
            run = LegacySkip.skip(run);
        }
        book.saveRun(id, run);
        var script = new AuditJourneyTest.Script(book, id, 1, home, profile, true);
        var fetched = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public Optional<ResearchPilot.Preprints> preprints() {
                if (!authorized) return Optional.empty();
                return Optional.of((origin, active) -> {
                    assertTrue(active.getAsBoolean());
                    assertEquals(PREPRINT, origin);
                    fetched.add(origin);
                    return Optional.of(PublicPreprint.verify(origin,
                            PublicPreprintTest.stamped("2401.12345v2", "Every tree is connected.")));
                });
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                String reply = script.send(request, message, search, independent, step);
                var result = new JsonMapper().readTree(reply);
                var data = ((ObjectNode) result.path("data")).put("mode", mode);
                ReferenceSubmission.progress(data);
                assertEquals("audit", ReferenceStageTable.field(data, "mode"));
                return result.toString();
            }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        List.of(PREPRINT + "/history"));
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            result = pilot.start(run, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
        }
        assertEquals(List.of("6.1.main"), script.calls);
        var event = result.history().getLast();
        var packet = ReferenceStageArchive.committed(book, id, event);
        assertAll(
                () -> assertEquals(mode, packet.at("/coordinator/data/mode").textValue()),
                () -> assertEquals(authorized ? StepReport.Meaning.INCOMPLETE : StepReport.Meaning.BLOCKED,
                        event.report().meaning(), event.gaps()::toString),
                () -> assertEquals(authorized ? List.of(PREPRINT) : List.of(), fetched),
                () -> assertEquals(authorized ? SourceDesk.Availability.READY : SourceDesk.Availability.MISSING,
                        SourceDesk.probe(book, id, 1, profile, PREPRINT)),
                () -> assertEquals(ResearchRun.Status.LIMIT, result.status(), result.gaps()::toString),
                () -> assertEquals(authorized, event.report().receipts().stream()
                        .anyMatch(r -> r.check() == StepReport.Check.INITIAL)),
                () -> assertEquals(1, packet.at("/coordinator/correctionSearch/listed").asInt()));
    }
}
