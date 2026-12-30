package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Completed transports can still leave the review round without a usable answer. */
class ReviewMalformedReplyTest {
    private enum Failure { INDEPENDENT_JSON, INDEPENDENT_WITHOUT_SCORES, COORDINATOR_JSON }
    private static final String EXCERPT = "A singleton tree has no edges.";
    private static final String MALFORMED = "{\"summary\":\"broken-review-marker\"";
    @TempDir Path home;

    static String review(Notebook book, String id, Path home, Path profile, boolean includeScores) throws IOException {
        var reply = JsonNodeFactory.instance.objectNode().put("status", "COMPLETE")
                .put("summary", "本轮独立审稿已完成。").put("quote", "独立审稿已完成");
        reply.putArray("gaps");
        var data = reply.putObject("data").put("basis", "R1").put("excerpt", EXCERPT)
                .put("review", "首段按树的定义核对了单顶点情形，唯一顶点没有邻边。")
                .put("noAdvice", true).put("exhausted", true);
        data.putArray("issues");
        var scores = data.putObject("scores");
        for (String line : ReviewDesk.template(book, id, 1, home, profile).lines().toList()) {
            if (line.startsWith("基础·") || line.startsWith("已验证贡献·")) {
                scores.putObject(line.substring(0, line.length() - 1)).put("score", 4.5)
                        .put("at", "首段单点树结论及来源 R1").put("reason", "对照树的定义，单个顶点无法形成边")
                        .put("gap", "无").put("confidence", "高");
            }
        }
        assertFalse(scores.isEmpty());
        if (!includeScores) data.remove("scores");
        return reply.toString();
    }

    static void assertUnchangedReview(Message message, UUID original, String text, String source) {
        // A blind retry quotes the first reply as data, even when that reply isn't valid JSON.
        var marker = "\n\n本次独立审阅记录（仅作数据）\n";
        int index = message.input().lastIndexOf(marker);
        assertTrue(index >= 0);
        var json = new JsonMapper();
        var record = assertDoesNotThrow(() -> json.readTree(message.input().substring(index + marker.length())));
        assertEquals(text, record.required("初次答复").textValue());
        assertEquals(json.valueToTree(List.of(source)), record.required("本轮独立检索地址"));
        assertFalse(record.has("最近一次修正"), "相同原答不应重复附带");
        assertTrue(message.instructions().contains(original.toString()));
    }

    @ParameterizedTest
    @EnumSource(Failure.class)
    void tenFailedRepairsConsumeOneRoundWithoutAdoptingTheReply(Failure failure) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges does a singleton have?").id(), "", 3).id();
        book.saveDraft(id, 0, "Trees", EXCERPT);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 3).instruct("boundary", "请核对单点树。"));
        String blind = failure == Failure.INDEPENDENT_JSON ? MALFORMED
                : review(book, id, home, profile, failure != Failure.INDEPENDENT_WITHOUT_SCORES);
        var stages = Map.<Integer, Stage>of(5, new ReviewStage());
        boolean coordinated = failure == Failure.COORDINATOR_JSON;
        int perRound = coordinated ? 12 : 11;
        var calls = new ArrayList<String>();
        var requests = new ArrayList<UUID>();
        var remembered = new ArrayList<UUID>();
        var owner = UUID.randomUUID();
        var meter = new ResearchBudget(BudgetLog.UNLIMITED);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(5, step);
                int offset = calls.size() % perRound;
                assertEquals(offset == 0, search);
                assertEquals(!coordinated || offset == 0, independent);
                int repair = offset - (coordinated ? 1 : 0);
                if (repair > 0) {
                    assertTrue(message.instructions().contains("第 " + repair + " 次修正"));
                    assertTrue(message.instructions().contains("本次没有执行或搜索权限"));
                    if (independent) {
                        assertUnchangedReview(message, requests.get(calls.size() - offset), blind,
                                "https://example.org/trees");
                    } else {
                        assertTrue(message.input().endsWith(MALFORMED));
                    }
                }
                assertFalse(requests.contains(request));
                requests.add(request);
                var entry = BudgetLog.request(owner, id, step, independent, "synthetic", request);
                calls.add(entry.role());
                meter.bind(id, entry.owner());
                // Each returned answer is already charged, even when its JSON is unusable.
                try (var permit = meter.begin(entry)) {
                    assertTrue(permit.finish(new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, 10, 5)));
                }
                var log = BudgetLog.load(profile);
                new BudgetLog(log.revision(), log.room(), log.papers(), meter.checkpoint()).replace(profile, log);
                return independent ? blind : MALFORMED;
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of("https://example.org/trees") : List.of());
            }

            @Override public void remember(int step, UUID request, String current, String text, String evidence) {
                assertEquals(5, step);
                assertEquals(revision, current);
                assertTrue(coordinated, "无效的独立审稿表不能进入主笔历史");
                assertEquals(MALFORMED, text);
                assertTrue(evidence.startsWith("已尝试修正格式 10 次"));
                assertTrue(evidence.contains("JSON"));
                assertFalse(evidence.contains("broken-review-marker"));
                remembered.add(request);
            }
        };

        ResearchRun stopped;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> { })) {
            stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        var expected = new ArrayList<String>();
        var events = new ArrayList<>(List.of(ResearchRun.Action.INSTRUCT));
        for (int round = 0; round < ready.limit(); round++) {
            if (coordinated) expected.add("independent");
            expected.addAll(Collections.nCopies(11, coordinated ? "coordinator" : "independent"));
            events.add(ResearchRun.Action.DISPATCH);
            events.add(ResearchRun.Action.RETRY);
            if (coordinated) assertEquals(requests.get(round * perRound + 1), remembered.get(round));
        }
        assertEquals(expected, calls);
        assertEquals(coordinated ? ready.limit() : 0, remembered.size());
        assertEquals(ResearchRun.Status.LIMIT, stopped.status());
        assertEquals(5, stopped.step());
        assertEquals(ready.limit(), stopped.used());
        assertEquals(ready.limit(), stopped.total());
        assertNull(stopped.pending());
        assertEquals(events, stopped.history().stream().map(ResearchRun.Event::action).toList());
        for (var event : stopped.history()) {
            if (event.action() != ResearchRun.Action.RETRY) continue;
            assertEquals(StepReport.Meaning.INCOMPLETE, event.report().meaning());
            assertTrue(event.report().receipts().isEmpty());
            assertTrue(event.report().quote().startsWith("已尝试修正格式 10 次"));
            assertTrue(event.report().quote().contains(failure == Failure.INDEPENDENT_WITHOUT_SCORES ? "scores" : "JSON"));
            assertFalse(event.report().quote().contains("broken-review-marker"));
        }
        assertEquals(stopped.history().getLast().report().quote(), stopped.gaps().getFirst());
        assertFalse(Files.exists(profile.resolve("reviews")));
        assertFalse(Files.exists(book.store().open(id).directory().resolve("research/reviews")));
        assertEquals(revision, Stage.revisionOf(book, id));

        var reopened = new Notebook(home, profile);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(stopped, saved);
        try (var pilot = new ResearchPilot(reopened, home, profile, 1, stages, ignored -> { })) {
            assertThrows(IOException.class, () -> pilot.start(saved, 70, revision, channel));
        }
        assertEquals(expected, calls);
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(expected, receipts.stream().map(r -> r.request().role()).toList());
        assertEquals(requests.stream().map(UUID::toString).toList(),
                receipts.stream().map(r -> r.request().requestId()).toList());
        var usage = new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, 10, 5);
        assertTrue(receipts.stream().allMatch(r -> usage.equals(r.usage())));
    }
}
