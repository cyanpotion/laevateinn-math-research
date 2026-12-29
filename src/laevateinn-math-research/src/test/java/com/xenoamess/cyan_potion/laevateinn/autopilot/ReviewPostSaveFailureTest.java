package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReviewPostSaveFailureTest {
    private enum Review { COMPLETE, MISSING_SCORE, INCOMPLETE }
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ORIGINAL = "A singleton tree has no edges.";
    private static final String ISSUE = "首段请明确说明简单图约定，以排除自环。";

    @ParameterizedTest
    @EnumSource(Review.class)
    void preflightRejectionRetriesOnlyWithinTheGroupAndNeverEarnsReviewCredit(Review review, @TempDir Path home)
            throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 3).id();
        book.saveDraft(id, "Trees", ORIGINAL);
        var revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 3).instruct("boundary", "请复核单点树。"));
        var blind = (ObjectNode) JSON.readTree(ReviewMalformedReplyTest.review(book, id, home, profile, true));
        var data = (ObjectNode) blind.required("data");
        data.put("noAdvice", false).put("exhausted", false).putArray("issues").add(ISSUE);
        if (review == Review.MISSING_SCORE) {
            ((ObjectNode) data.required("scores").required("基础·数学正确性")).putNull("score");
        } else if (review == Review.INCOMPLETE) {
            blind.put("status", "INCOMPLETE").put("summary", "独立审稿尚未完成。").put("quote", "审稿尚未完成");
            blind.putArray("gaps").add("仍需核查自环约定。");
        }

        // ArticleSource accepts the command. The missing paired delimiter fails local preflight
        // inside saveArticle, after the review commit and before any external compiler can run.
        String edited = ORIGINAL + " We use simple graphs, so the degree is $\\left(0)$.";
        var inspection = TexPreflight.inspect(ArticleSource.write("Trees", edited));
        assertTrue(inspection.issues().stream().anyMatch(i -> i.kind() == TexPreflight.Kind.STRUCTURE));
        var main = JSON.createObjectNode().put("status", "COMPLETE")
                .put("summary", "修订提案已完成。").put("quote", "修订提案已完成");
        main.putArray("gaps");
        var change = main.putObject("data").put("clear", false).put("excerpt", ORIGINAL)
                .put("impact", "首段加入简单图约定，复核了无自环时的度数。");
        change.putArray("resolutions");
        change.putObject("replacement").put("title", "Trees").put("body", edited);

        record Dispatch(UUID request, int step, boolean search, boolean independent) {}
        var dispatches = new LinkedBlockingQueue<Optional<Dispatch>>();
        var sent = new ArrayList<UUID>();
        var inputs = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                sent.add(request);
                inputs.add(message.input());
                dispatches.add(Optional.of(new Dispatch(request, step, search, independent)));
                return independent ? blind.toString() : main.toString();
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of("https://example.invalid/trees") : List.of());
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage());
        ResearchRun stopped;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> { })) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture();
            result.whenComplete((run, failure) -> dispatches.add(Optional.empty()));
            // Each pair includes fresh rule checks and a local Git commit. Only an expected
            // dispatch can renew the wait, never a progress notification or an extra repair.
            var seen = new HashSet<UUID>();
            while (true) {
                var next = dispatches.poll(90, TimeUnit.SECONDS);
                assertNotNull(next, () -> "No further dispatch or settlement after " + seen.size() + " requests");
                if (next.isEmpty()) break;
                var call = next.get();
                assertTrue(seen.size() < 2 * ready.limit(), "Unexpected extra request");
                boolean blindTurn = seen.size() % 2 == 0;
                assertEquals(5, call.step());
                assertEquals(blindTurn, call.independent());
                assertEquals(blindTurn, call.search());
                assertTrue(seen.add(call.request()), "Reused request ID");
            }
            stopped = result.get();
        }
        var reopened = new Notebook(home, profile);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(stopped, saved);
        assertEquals(ResearchRun.Status.LIMIT, saved.status());
        assertEquals(5, saved.step());
        assertEquals(3, saved.used());
        assertEquals(saved.limit(), saved.used());
        assertNull(saved.pending());
        var attempts = saved.history().stream().filter(e -> e.action() == ResearchRun.Action.RETRY).toList();
        assertEquals(saved.limit(), attempts.size());
        assertEquals(2 * saved.limit(), sent.size());
        assertEquals(sent.size(), sent.stream().distinct().count());
        for (int i = 0; i < attempts.size(); i++) {
            var event = attempts.get(i);
            var calls = event.attempt().calls();
            assertEquals(List.of(calls.independent(), calls.coordinator()), sent.subList(2 * i, 2 * i + 2));
            var report = event.report();
            assertTrue(report.receipts().isEmpty());
            assertEquals(revision, report.revision());
            var notices = report.localGaps().stream().filter(ReviewStage::revisionNotice).toList();
            assertEquals(List.of("修订稿未通过本机排版预检，请核对公式定界符、命令和外部路径。"), notices);
            assertEquals(review == Review.INCOMPLETE, report.localGaps().contains(ResearchPilot.INDEPENDENT_INCOMPLETE));
            var notice = notices.getFirst();
            assertFalse(ReviewStage.revisionNotice(notice + edited));
            assertFalse(inputs.get(2 * i).contains(notice));
            assertEquals(i > 0, inputs.get(2 * i + 1).contains(notice));
        }
        assertTrue(inputs.stream().noneMatch(input -> input.contains("simple graphs")));
        try (var pilot = new ResearchPilot(reopened, home, profile, 1, stages, ignored -> { })) {
            assertThrows(IOException.class, () -> pilot.start(saved, 70, revision, channel));
        }
        assertEquals(2 * saved.limit(), sent.size());
        assertTrue(RevisionRecovery.load(reopened, id, 1, profile).isEmpty());
        assertEquals(1, reopened.store().open(id).versions().size());
        assertEquals(ORIGINAL, reopened.draft(id).orElseThrow().body());
        assertEquals(revision, Stage.revisionOf(reopened, id));

        var calls = attempts.getFirst().attempt().calls();
        String reviewer = "auto-" + UUID.nameUUIDFromBytes(calls.independent().toString().getBytes(UTF_8));
        String location = "research/reviews/" + reviewer + ".json";
        var sheet = JSON.readTree(reopened.store().readCommittedEvidence(id, location, 1 << 20).orElseThrow());
        assertEquals(1, sheet.required("edition").asInt());
        assertEquals(id, sheet.required("paperId").asText());
        assertEquals(reviewer, sheet.required("reviewer").asText());
        String score = review == Review.MISSING_SCORE ? "未评分" : "4.5";
        assertTrue(sheet.required("scores").asText().contains("基础·数学正确性=" + score));
        assertTrue(ReviewStageArchive.outstanding(reopened, id, profile).values().stream()
                .anyMatch(issue -> issue.edition() == 1 && ISSUE.equals(issue.text())));
        for (var check : StepReport.required(5)) {
            assertTrue(saved.gaps().contains("缺少核验 · " + check.description()), check::name);
        }
    }

    @Test void onlyAnExplicitPageLimitIsACorrectablePdfFailure(@TempDir Path home) throws Exception {
        var file = home.resolve("long.pdf");
        try (var pdf = new PDDocument()) {
            for (int i = 0; i < 301; i++) pdf.addPage(new PDPage());
            pdf.save(file.toFile());
        }
        var limit = assertThrows(PaperPdf.PageLimitExceeded.class, () -> PaperPdf.pageCount(file));
        var notice = ReviewStage.referenceCorrection(limit);
        assertTrue(notice.contains("页数上限"));
        assertTrue(ReviewStage.revisionNotice(notice));
        assertNull(ReviewStage.referenceCorrection(new IOException(limit.getMessage())));
    }

    @Test void fileErrorsAndCompilerFailuresHaveDistinctFixedNoticesWithoutRawDiagnostics() {
        String secret = "private-manuscript-marker";
        var files = ReviewStage.revisionGaps(new AccessDeniedException(secret), false);
        assertNull(ReviewStage.referenceCorrection(new AccessDeniedException(secret)));
        assertNull(ReviewStage.referenceCorrection(new AccessDeniedException(
                "仅可编译本程序生成且通过预检的独立英文稿，请移除外部路径和自定义命令。")));
        assertTrue(files.get(1).contains("文件操作失败"));
        assertTrue(files.getLast().contains("未能保留待修稿"));
        assertFalse(files.toString().contains(secret));
        assertTrue(files.stream().allMatch(ReviewStage::revisionNotice));

        String compiler = "本机排版未通过，请检查公式、宏包、字体及临时目录权限。";
        var failed = ReviewStage.revisionGaps(new IOException(compiler), false);
        assertNull(ReviewStage.referenceCorrection(new IOException(compiler)));
        assertEquals(compiler, failed.get(1));
        assertEquals(files.getFirst(), failed.getFirst());
        assertTrue(failed.stream().allMatch(ReviewStage::revisionNotice));
        for (var unknown : List.of(new IOException(compiler + secret), new IOException(), new IllegalArgumentException(secret))) {
            assertNull(ReviewStage.referenceCorrection(unknown));
            assertEquals(List.of(files.getFirst(), files.getLast()), ReviewStage.revisionGaps(unknown, false));
        }
    }
}
