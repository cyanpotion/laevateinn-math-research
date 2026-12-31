package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

public class JournalDraftTest {
    private static final Path HOME = Path.of(".");
    private static final String PAGE = "https://synthetic.invalid/evidence";
    private static final String UNRELATED = "https://synthetic.invalid/unrelated-history";
    private final JournalStage stage = new JournalStage();
    @TempDir Path profile;
    private Notebook book;
    private String id, revision, rules;

    public static ObjectNode sample() {
        return JournalStageTest.sample();
    }

    @BeforeEach void setup() throws IOException {
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        var card = book.topics().add("Finite trees", "Is a path unique?");
        id = book.start(card.id(), "stable", 1).id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        revision = Stage.revisionOf(book, id);
        rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        book.saveRun(id, ResearchRun.start(id, 2, 1).instruct("survey", "核查选刊政策"));
    }

    private Stage.Context reserve() throws IOException {
        var ready = book.run(id).orElseThrow();
        var pending = book.saveRun(id, ready.dispatch(revision, rules));
        return new Stage.Context(book, HOME, profile, pending, 1, 70, revision);
    }

    private static String path(Stage.Context pending) {
        return "research/journal/attempt-" + pending.run().history().size() + "-draft.json";
    }

    private static Stage.Answer answer(ObjectNode data, Meaning meaning, boolean searched) {
        var now = Instant.now();
        return new Stage.Answer(data, "survey", searched, now, now, false, meaning, List.of(PAGE, UNRELATED));
    }

    private ResearchRun settle(Stage.Context context, ObjectNode data, Meaning meaning) throws Exception {
        var evidence = stage.apply(context, answer(data, meaning, true), null);
        assertTrue(evidence.receipts().isEmpty());
        assertEquals(meaning == Meaning.BLOCKED, evidence.requiresPlayer());
        var pending = context.run();
        var report = new StepReport(revision, "选刊仍需核查。", meaning, "仍需核查", evidence.gaps(),
                evidence.receipts(), evidence.gaps().size());
        var saved = book.saveRun(id, pending.finish(pending.pending().id(), report));
        assertEquals(ResearchRun.Status.LIMIT, saved.status());
        assertEquals(pending.history().size(), JournalDraft.latestIndex(saved));
        return saved;
    }

    private void assertNoPlan() throws IOException {
        var desk = new VenueAutomation(book, id, 1, HOME, profile);
        assertTrue(desk.registered().isEmpty());
        assertFalse(desk.hasRecord());
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
    }

    private void assertUnreadable(ResearchRun saved, int index) {
        try {
            assertTrue(JournalDraft.read(book, saved, index).isEmpty());
        } catch (IOException invalid) {
            // A failed integrity check may also explicitly report an unreadable archive.
        }
    }

    @Test void incompleteAndBlockedSurveysReopenByAttemptWithoutReservingAFirstChoice() throws Exception {
        var first = reserve();
        var retry = settle(first, sample(), Meaning.INCOMPLETE);
        int earlier = JournalDraft.latestIndex(retry);
        assertEquals(ResearchRun.Action.RETRY, retry.history().get(earlier).action());
        assertNoPlan();
        book.saveRun(id, retry.extend());
        var second = reserve();
        var data = sample();
        var alternative = (ObjectNode) data.at("/routes/0");
        alternative.put("期刊", "Alternative Review");
        alternative.put("费用来源", alternative.path("费用来源").asText().replace(PAGE, "https://synthetic.invalid/fees"));
        var blocked = settle(second, data, Meaning.BLOCKED);
        int later = JournalDraft.latestIndex(blocked);
        assertEquals(ResearchRun.Action.BLOCK, blocked.history().get(later).action());
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        var reopened = book.run(id).orElseThrow();
        assertEquals(blocked, reopened);
        assertEquals(later, JournalDraft.latestIndex(reopened));
        String original = JournalDraft.read(book, reopened, earlier).orElseThrow().report();
        String latest = JournalDraft.read(book, reopened, later).orElseThrow().report();
        assertTrue(original.lines().count() > 1);
        for (var journal : List.of("Example 1", "Example 2", "Example 3")) assertTrue(original.contains(journal));
        assertFalse(original.contains("Alternative Review"));
        assertTrue(latest.contains("Alternative Review"));
        assertTrue(latest.contains("费用来源 · 未列出\nhttps://synthetic.invalid/fees"));
        assertTrue(latest.contains("分区来源 · 已列出\n" + PAGE));
        assertFalse(latest.contains(UNRELATED));
        assertUnreadable(retry, earlier);
        assertNoPlan();

        // An independently valid, committed survey from a different dispatch is still a substitution.
        var replacement = book.store().readCommittedEvidence(id, path(second), 1 << 20).orElseThrow();
        assertFalse(new String(replacement, UTF_8).contains(UNRELATED));
        book.store().saveEvidence(id, path(first), replacement);
        assertUnreadable(reopened, earlier);
        assertEquals(latest, JournalDraft.read(book, reopened, later).orElseThrow().report());
    }

    @Test void aCostVetoRetainsOnlyTheDraftEvenAfterReopening() throws Exception {
        var ready = book.run(id).orElseThrow();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertTrue(search);
                assertFalse(independent);
                assertEquals(2, step);
                var data = sample();
                data.putObject("selfCheck").put("policy", true).put("cost", false).put("fit", true);
                return """
                        {"status":"COMPLETE","summary":"选刊完成。",
                         "quote":"选刊完成","gaps":[],"data":%s}
                        """.formatted(data);
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(2, stage), ignored -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(60, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.LIMIT, result.status());
            var event = result.history().getLast();
            assertEquals(ResearchRun.Action.RETRY, event.action());
            assertEquals(Meaning.INCOMPLETE, event.report().meaning());
            assertTrue(event.gaps().stream().anyMatch(gap -> gap.contains("费用")));
            assertTrue(event.report().receipts().isEmpty());
            assertNoPlan();
            int index = JournalDraft.latestIndex(result);
            assertEquals(result.history().size() - 1, index);
            var draft = JournalDraft.read(book, result, index).orElseThrow();
            assertTrue(draft.report().contains("Example 1"));
            assertTrue(draft.report().contains("分区来源 · 未列出"));
            assertFalse(draft.toString().contains("Example 1"));
            book = new Notebook(HOME, profile, profile.resolve("collection"));
            var reopened = book.run(id).orElseThrow();
            assertEquals(result, reopened);
            assertEquals(index, JournalDraft.latestIndex(reopened));
            assertEquals(draft.report(), JournalDraft.read(book, reopened, index).orElseThrow().report());
        }
        assertNoPlan();
    }

    @Test void missingSearchAndMalformedRoutesCannotCreateDrafts() throws Exception {
        var context = reserve();
        var invalid = sample();
        ((ObjectNode) invalid.at("/routes/0")).remove("AI研究来源");
        for (var rejected : List.of(answer(sample(), Meaning.BLOCKED, false),
                answer(invalid, Meaning.INCOMPLETE, true))) {
            var evidence = stage.apply(context, rejected, null);
            assertTrue(evidence.receipts().isEmpty());
            assertEquals(rejected.searched(), evidence.gaps().getFirst().contains("草案未通过字段或隐私检查"));
            assertTrue(book.store().readEvidence(id, path(context)).isEmpty());
        }
        assertNoPlan();
    }

    @Test void aRejectedSurveyPreservesTheBlockWithoutKeepingOrQuotingPrivateFields() throws Exception {
        var context = reserve();
        var data = sample();
        ((ObjectNode) data.at("/routes/0")).put("理由", "API_KEY:PRIVATE_MARKER C:\\Users\\PRIVATE_OWNER");
        var evidence = stage.apply(context, answer(data, Meaning.BLOCKED, true), null);
        assertTrue(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, path(context)).isEmpty());
        var reason = "莱雯婷报告选刊受阻，本轮未登记首投。请查看报告中的原因和恢复条件。";
        var notice = "选刊草案未通过字段或隐私检查，未保存。第 1 条的理由含私人路径。";
        assertEquals(List.of(reason + "\n" + notice), evidence.gaps());
        checkMissing(context, evidence, Meaning.BLOCKED, ResearchRun.Action.BLOCK, reason, notice);
        assertNoPlan();
    }

    @Test void reopeningALegacyBlockPreservesTheExactReasonCoveredByTheDraftDigest() throws IOException {
        var context = reserve();
        String original = "博士报告选刊受阻，本轮未登记首投。请查看报告中的原因和恢复条件。";
        var evidence = JournalDraft.keep(context, answer(sample(), Meaning.BLOCKED, true),
                Stage.Evidence.awaiting(context, original));
        var pending = context.run();
        var report = new StepReport(revision, "选刊仍需核查。", Meaning.BLOCKED, "仍需核查", evidence.gaps(),
                evidence.receipts(), 1);
        book.saveRun(id, pending.finish(pending.pending().id(), report));

        var reopened = new Notebook(HOME, profile, profile.resolve("collection"));
        var run = reopened.run(id).orElseThrow();
        int index = JournalDraft.latestIndex(run);
        assertEquals(pending.history().size(), index);
        var event = run.history().get(index);
        assertEquals(evidence.gaps(), event.report().localGaps());
        String saved = JournalDraft.reason(event, event.report().localGaps().getFirst());
        assertEquals(original, saved);
        assertTrue(JournalStage.isReportedBlock(saved));
        assertTrue(JournalDraft.read(reopened, run, index).isPresent());
        assertNoPlan();
    }

    @Test void anInvalidSourceOnRetryShowsTheColumnWithoutTheUrlOrTheRejectedFinding() throws Exception {
        checkRejectedSource("https://synthetic.invalid/private", LocalDate.now().toString(),
                "第一栏请填公开的 HTTPS 或 HTTP 网页地址，去掉登录信息、私人路径和敏感参数。");
    }

    @Test void anInvalidCheckDateOnRetryShowsTheColumnWithoutQuotingTheSource() throws Exception {
        checkRejectedSource(PAGE, "bad date", "第三栏核查日请按 YYYY-MM-DD 填写真实日期。");
    }

    private void checkRejectedSource(String address, String checked, String hint) throws Exception {
        var context = reserve();
        var data = sample();
        ((ObjectNode) data.at("/routes/1")).put("费用来源",
                address + " | private finding | " + checked + " | 未注明");
        var evidence = stage.apply(context, answer(data, Meaning.INCOMPLETE, true), null);
        String reason = "本轮选刊答复尚未完成，请继续逐刊核查。";
        String notice = "选刊草案未通过字段或隐私检查，未保存。第 2 条的费用来源未通过字段检查。" + hint;
        assertEquals(List.of(reason + "\n" + notice), evidence.gaps());
        assertTrue(evidence.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, path(context)).isEmpty());
        checkMissing(context, evidence, Meaning.INCOMPLETE, ResearchRun.Action.RETRY, reason, notice);
        assertNoPlan();
    }

    @Test void onlyAnExactLocalNoticeIsRecognizedIncludingOlderGenericRejections() throws Exception {
        var pending = reserve().run();
        String reason = "本轮选刊答复尚未完成，请继续逐刊核查。";
        String old = "选刊草案未通过字段或隐私检查，未保存。";
        String detail = "第 2 条的费用来源未通过字段检查。";
        for (var notice : List.of(old, old + detail, old + detail + "private",
                old + "第 2 条的private未通过字段检查。", old + "第 2 条的费用含私人路径。\nprivate")) {
            String gap = reason + "\n" + notice;
            for (int local : List.of(0, 1)) {
                var report = new StepReport(revision, "仍需核查", Meaning.INCOMPLETE, "仍需核查",
                        List.of(gap), List.of(), local);
                var event = pending.finish(pending.pending().id(), report).history().getLast();
                boolean trusted = local == 1 && (notice.equals(old) || notice.equals(old + detail));
                assertEquals(trusted ? reason : gap, JournalDraft.reason(event, gap));
                assertEquals(trusted ? notice : "", JournalDraft.notice(event, gap));
            }
        }
    }

    @Test void aFailedLocalSaveNeverAdoptsTheExistingFileOrChangesTheRetry() throws Exception {
        var context = reserve();
        byte[] existing = "PRIVATE_EXISTING_DATA".getBytes(UTF_8);
        book.store().saveEvidence(id, path(context), existing);
        var evidence = stage.apply(context, answer(sample(), Meaning.INCOMPLETE, true), null);
        assertFalse(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        assertArrayEquals(existing, book.store().readCommittedEvidence(id, path(context), 1 << 20).orElseThrow());
        var reason = "本轮选刊答复尚未完成，请继续逐刊核查。";
        var notice = "选刊草案已通过字段检查，但本机保存或回读失败。";
        assertEquals(List.of(reason + "\n" + notice), evidence.gaps());
        checkMissing(context, evidence, Meaning.INCOMPLETE, ResearchRun.Action.RETRY, reason, notice);
        assertNoPlan();
    }

    private void checkMissing(Stage.Context context, Stage.Evidence evidence, Meaning meaning,
                              ResearchRun.Action action, String reason, String notice) throws IOException {
        var pending = context.run();
        var report = new StepReport(revision, "仍需核查", meaning, "仍需核查", evidence.gaps(), evidence.receipts(), 1);
        var saved = book.saveRun(id, pending.finish(pending.pending().id(), report));
        assertEquals(ResearchRun.Status.LIMIT, saved.status());
        var event = saved.history().getLast();
        assertEquals(action, event.action());
        assertEquals(-1, JournalDraft.latestIndex(saved));
        assertTrue(JournalDraft.read(book, saved, pending.history().size()).isEmpty());
        assertEquals(reason, JournalDraft.reason(event, evidence.gaps().getFirst()));
        assertEquals(notice, JournalDraft.notice(event, evidence.gaps().getFirst()));
    }

    @Test void anUncommittedEditInvalidatesEvenAnOtherwiseReadableDraft() throws Exception {
        var context = reserve();
        var saved = settle(context, sample(), Meaning.INCOMPLETE);
        int index = JournalDraft.latestIndex(saved);
        assertTrue(JournalDraft.read(book, saved, index).isPresent());
        var file = book.store().open(id).directory().resolve(path(context));
        Files.writeString(file, Files.readString(file) + "\n");
        assertUnreadable(saved, index);
    }

    @Test void oldReportWithoutALocalMarkerCannotAdoptAnExistingDraft() throws Exception {
        var context = reserve();
        var evidence = stage.apply(context, answer(sample(), Meaning.INCOMPLETE, true), null);
        assertTrue(book.store().readCommittedEvidence(id, path(context), 1 << 20).isPresent());
        var pending = context.run();
        assertEquals(-1, JournalDraft.latestIndex(pending));
        // A model can echo a marker string. Legacy reports have no trusted local gap suffix.
        var old = new StepReport(revision, "仍需核查。", Meaning.INCOMPLETE, "仍需核查", evidence.gaps(), List.of());
        var saved = book.saveRun(id, pending.finish(pending.pending().id(), old));
        assertEquals(-1, JournalDraft.latestIndex(saved));
        assertUnreadable(saved, pending.history().size());
    }

    @Test void aBlockedDraftLeavesAnAcceptedSurveyAndItsSlotUntouched() throws Exception {
        var context = reserve();
        var accepted = stage.apply(context, answer(sample(), Meaning.COMPLETE, true), null);
        assertTrue(accepted.gaps().isEmpty());
        assertTrue(book.store().readEvidence(id, path(context)).isEmpty());
        var before = new VenueAutomation(book, id, 1, HOME, profile);
        var slot = before.registered().orElseThrow();
        var generation = before.generation();
        var choice = book.store().readEvidence(id, JournalStage.FILE).orElseThrow();
        var sources = book.store().readEvidence(id, JournalSearchReport.FILE).orElseThrow();
        var pending = context.run();
        var stopped = book.saveRun(id, pending.finish(pending.pending().id(), StepReport.unverified(revision, "待复查")));
        book.saveRun(id, stopped.extend());
        var data = sample();
        ((ObjectNode) data.at("/routes/0")).put("期刊", "Alternative Review");
        var saved = settle(reserve(), data, Meaning.BLOCKED);
        var draft = JournalDraft.read(book, saved, JournalDraft.latestIndex(saved)).orElseThrow();
        assertTrue(draft.report().contains("Alternative Review"));
        var after = new VenueAutomation(book, id, 1, HOME, profile);
        assertEquals(slot, after.registered().orElseThrow());
        assertEquals(generation, after.generation());
        assertArrayEquals(choice, book.store().readEvidence(id, JournalStage.FILE).orElseThrow());
        assertArrayEquals(sources, book.store().readEvidence(id, JournalSearchReport.FILE).orElseThrow());
    }
}
