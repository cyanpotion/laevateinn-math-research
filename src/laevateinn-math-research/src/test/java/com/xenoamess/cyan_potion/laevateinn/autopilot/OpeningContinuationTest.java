package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class OpeningContinuationTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String FIELD = "上轮开题线索（未核实）";
    private static final String QUESTION = "How does removing a leaf change the sum of degrees?";
    private static final String EARLY = "假设有限树至少有两个顶点。下一步尝试按最大度归纳。";
    private static final String HANDOFF = "假设有限树至少有两个顶点。按最大度归纳失败，删叶后最大度可能不变。"
            + "中间引理已证，单独删去叶及其边后，剩余图仍连通且无环。下一步核对邻点度数变化。";
    private static final String DRAFT = "A private draft on leaf deletion.";
    private static final String GAP = "本机另存的缺口原文";
    @TempDir Path profile;

    @Test void aFreshGrantCanContinueFromTheApprovedFindingsAlone() throws Exception {
        var message = reopen(HANDOFF);
        assertEquals(HANDOFF, JSON.readTree(PaperWorkspace.preview(message.input())).required(FIELD).textValue());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    void aPagedOpeningCanRecoverTheAssumptionsFailedRouteAndLemmaFromTheNewWorkspace() throws Exception {
        String summary = "已核对树 𝑇 的定义及前作适用范围。".repeat(850) + HANDOFF;
        var message = reopen(summary);
        String first = PaperWorkspace.preview(message.input());
        assertFalse(first.contains(HANDOFF));
        var next = Pattern.compile("\\n\\[next offset=(\\d+)]$").matcher(first);
        assertTrue(next.find());
        try (var work = PaperWorkspace.open(profile, message.input(), "", () -> true)) {
            var args = JSON.createObjectNode().put("path", "request.txt")
                    .put("offset", Integer.parseInt(next.group(1))).putNull("length");
            String tail = work.tools().call("resume", "read_file", args);
            var input = first.substring(0, next.start()) + tail;
            assertEquals(message.input(), input);
            assertEquals(summary, JSON.readTree(input).required(FIELD).textValue());
        }
    }

    private static String reply(String summary, String quote) {
        var data = JSON.createObjectNode().put("status", "INCOMPLETE").put("summary", summary)
                .put("quote", quote);
        data.putArray("gaps").add(GAP);
        data.putObject("data").put("body", DRAFT);
        return data.toString();
    }

    private Message reopen(String summary) throws Exception {
        var home = Path.of(".");
        var collection = profile.resolve("collection");
        var book = new Notebook(home, profile, collection);
        String id = book.start(book.topics().add("Leaves", QUESTION).id(), "", 2).id();
        String revision = Stage.revisionOf(book, id);
        var first = new Channel(EARLY, reply(EARLY, "下一步尝试按最大度归纳。"), reply(summary, "下一步核对邻点度数变化。"));
        var limit = first.run(book, book.run(id).orElseThrow(), revision);
        assertEquals(ResearchRun.Status.LIMIT, limit.status());
        assertEquals(2, first.sent.size());
        assertFalse(JSON.readTree(first.sent.getFirst().input()).has(FIELD));
        assertEquals(EARLY, JSON.readTree(first.sent.getLast().input()).required(FIELD).textValue());

        var reopened = new Notebook(home, profile, collection);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(limit, saved);
        assertEquals(DRAFT, OpeningDraft.read(reopened, saved, OpeningDraft.latestIndex(saved)).orElseThrow().body());
        var ready = reopened.saveRun(id, saved.extend(1));
        String rules = saved.history().getLast().attempt().rulesVersion();
        var approved = ResearchInstructions.openingFindings(ready, revision, rules).orElseThrow();
        assertEquals(summary, approved);
        var second = new Channel(approved);
        var interrupted = second.run(reopened, ready, revision);
        assertTrue(first.checked);
        assertTrue(second.checked);
        assertEquals(1, second.sent.size());
        assertEquals(ResearchRun.Action.INTERRUPT, interrupted.history().getLast().action());
        assertTrue(ResearchInstructions.openingFindings(interrupted.recover().extend(), revision, rules).isEmpty());
        assertTrue(reopened.store().open(id).versions().isEmpty());
        var resumed = second.sent.getFirst();
        for (var message : List.of(first.sent.getFirst(), first.sent.getLast(), resumed)) {
            for (var cue : List.of("顶层 summary", "假设", "失败路线", "中间引理", "重新检索核实", "request.txt"))
                assertTrue(message.instructions().contains(cue), cue);
            assertFalse(message.instructions().contains(HANDOFF));
            assertFalse(message.input().contains(DRAFT) || message.input().contains(GAP));
        }
        assertFalse(resumed.input().contains(EARLY));
        assertEquals(QUESTION, JSON.readTree(resumed.input()).required("研究目标").textValue());
        return resumed;
    }

    private final class Channel implements ResearchPilot.Channel {
        private final List<String> answers;
        private final String approved;
        private boolean checked;
        private final List<Message> sent = new ArrayList<>();

        private Channel(String approved, String... answers) {
            this.answers = List.of(answers);
            this.approved = approved;
        }
        @Override public boolean valid() { return true; }
        @Override public boolean workspaces() { return true; }
        @Override public boolean allowsOpeningSummary(String summary) {
            checked = true;
            return summary.equals(approved);
        }
        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            assertEquals(1, step);
            assertTrue(search);
            assertFalse(independent);
            sent.add(message);
            if (answers.isEmpty()) throw ResearchPilot.Unavailable.accepted(ResearchPilot.Unavailable.Issue.DISCONNECTED);
            return answers.get(sent.size() - 1);
        }

        private ResearchRun run(Notebook book, ResearchRun ready, String revision) throws Exception {
            try (var pilot = new ResearchPilot(book, Path.of("."), profile, 1,
                    Map.of(1, new OpeningStage()), ignored -> {})) {
                return pilot.start(ready, 70, revision, this).toCompletableFuture().get(60, TimeUnit.SECONDS);
            }
        }
    }
}
