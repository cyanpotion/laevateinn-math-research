package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.LessonSubmission.Anchor;
import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewStage.withoutWhitespace;
import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action.*;

/** Only the two excerpts already selected for an automatic step-three comparison can travel. */
record LessonRevision(Anchor before, Anchor after, String source) {
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern VERSION = Pattern.compile("v([1-9][0-9]*)-[a-f0-9]{64}");

    @Override public String toString() { return "LessonRevision[local]"; }

    String material() {
        return "\n修订前摘句 " + excerpt(before) + "\n修订后摘句 " + excerpt(after);
    }

    private static String excerpt(Anchor item) {
        return "【第" + item.edition() + "版正文第" + item.line() + "行】" + item.quote();
    }

    String evidence() {
        return "第 " + before.edition() + " 版正文第 " + before.line()
                + " 行，修订后第 " + after.edition() + " 版正文第 " + after.line() + " 行";
    }

    boolean copiedIn(String note) {
        return note.contains(before.quote()) || note.contains(after.quote());
    }

    static List<LessonRevision> read(Stage.Context context) throws IOException {
        if (context.edition() < 2) return List.of();
        var events = context.run().history();
        int start = events.size();
        while (start > 0 && events.get(start - 1).action() != DERIVE) start--;
        var result = new ArrayList<LessonRevision>();
        String current = null;
        int dispatch = -1;
        for (int i = start; i < events.size(); i++) {
            var event = events.get(i);
            if (event.action() == DISPATCH) dispatch = i;
            if (event.step() != 3 || event.action() != PASS && event.action() != RETRY
                    || event.attempt() == null || event.report() == null || dispatch < 0) continue;
            var attempt = event.attempt();
            var sent = events.get(dispatch);
            if (sent.step() != 3 || sent.group() != event.group() || attempt.step() != 3
                    || attempt.group() != event.group() || !attempt.equals(sent.attempt())
                    || !attempt.id().equals(context.id() + "-attempt-" + (dispatch + 1))
                    || attempt.revision().equals(event.report().revision())) continue;
            var records = event.report().receipts().stream().filter(r -> r.check() == Check.REVISIONS).toList();
            if (records.size() != 1) continue;
            var receipt = records.getFirst();
            String path = "research/optimization/round-" + (dispatch + 1) + ".json";
            if (!path.equals(receipt.location()) || !receipt.revision().equals(event.report().revision())) continue;
            if (current == null) {
                context.ensureCurrent();
                var draft = context.notebook().draft(context.id(), context.edition());
                if (draft.isEmpty()) return List.of();
                current = withoutWhitespace(draft.get().body());
            }
            var revision = verify(context, event, path, receipt.source(), current);
            if (revision != null) result.add(revision);
        }
        return List.copyOf(result);
    }

    private static LessonRevision verify(Stage.Context c, ResearchRun.Event event, String path,
                                         String source, String current) throws IOException {
        var store = c.notebook().store();
        var bytes = store.readCommittedEvidence(c.id(), path);
        if (bytes.isEmpty() || !source.equals("optimization-" + ReferenceStageInventory.sha(bytes.get()))) return null;
        var attempt = event.attempt();
        var version = VERSION.matcher(attempt.revision());
        if (!version.matches()) return null;
        int old;
        JsonNode saved;
        try {
            old = Integer.parseInt(version.group(1));
            saved = JSON.readTree(bytes.get());
        } catch (NumberFormatException | JsonProcessingException invalid) {
            return null;
        }
        if (!attempt.id().equals(saved.path("attempt").textValue())
                || !attempt.rulesVersion().equals(saved.path("rulesVersion").textValue())
                || !attempt.revision().equals(saved.path("fromRevision").textValue())
                || !event.report().revision().equals(saved.path("revision").textValue())) return null;
        if (old >= c.edition() || !attempt.revision().equals(LessonBook.archivedRevision(store, c.id(), old))
                || !event.report().revision().equals(LessonBook.archivedRevision(store, c.id(), old + 1))) return null;
        var comparison = saved.path("comparison");
        String before = comparison.path("before").textValue();
        String after = comparison.path("after").textValue();
        if (!eligible(before) || !eligible(after) || current.contains(withoutWhitespace(before))) return null;
        var original = c.notebook().draft(c.id(), old);
        var revised = c.notebook().draft(c.id(), old + 1);
        if (original.isEmpty() || revised.isEmpty()) return null;
        String prior = original.get().body();
        String next = revised.get().body();
        if (withoutWhitespace(next).contains(withoutWhitespace(before))
                || withoutWhitespace(prior).contains(withoutWhitespace(after))) return null;
        int from = line(prior, before);
        int to = line(next, after);
        if (from == 0 || to == 0) return null;
        return new LessonRevision(new Anchor(old, from, before), new Anchor(old + 1, to, after), source);
    }

    private static boolean eligible(String quote) {
        return LessonSubmission.singleLine(quote) && OptimizeStageProposal.quoteFormat(quote) && safe(quote);
    }

    private static boolean safe(String text) {
        if (Lesson.privateField(text)) return false;
        try {
            OutboundMaterial.check(text, true);
            return true;
        } catch (IOException privateMaterial) {
            return false;
        }
    }

    private static int line(String body, String quote) {
        String text = OptimizeStageProposal.mainText(body);
        if (withoutWhitespace(text).equals(withoutWhitespace(quote))) return 0;
        int line = LessonsStage.locate(text, new Anchor(0, quote));
        // A substring can hide the fact that the line is an attribution or credential.
        if (line == 0 || !safe(text.lines().skip(line - 1L).findFirst().orElseThrow())) return 0;
        return line;
    }
}
