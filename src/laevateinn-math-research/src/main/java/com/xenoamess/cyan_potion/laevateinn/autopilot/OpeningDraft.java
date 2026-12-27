package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.sha;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local reading copy only. An unfinished proposal never becomes a manuscript, prompt or receipt. */
public record OpeningDraft(String title, String body) {
    private static final int MAX_BYTES = 4 << 20;
    private static final String HEADER = "开题阶段稿 · 未核验，未写入正式稿\n";
    private static final String PENDING = "本轮未确认完整初稿，保留原稿待继续。";
    private static final String SAVED = "本机已留存未核验的开题阶段稿，仍需完成初稿。记录摘要 ";
    private static final Pattern MARK = Pattern.compile(Pattern.quote(SAVED) + "[0-9a-f]{64}");

    @Override public String toString() { return "OpeningDraft[unverified]"; }

    private static String path(int dispatch) {
        return "research/opening/attempt-" + dispatch + "-partial.txt";
    }

    // Only a digest enters the verifier's local gap. The coordinator gets neither the text nor this marker.
    private static String mark(ResearchRun.Attempt attempt, byte[] bytes, String prefix) {
        return prefix + SAVED + sha((attempt.id() + "\n" + attempt.revision() + "\n" + attempt.rulesVersion()
                + "\n" + attempt.group() + "\n" + attempt.number() + "\n" + attempt.instructionCount()
                + "\n" + prefix + sha(bytes)).getBytes(UTF_8));
    }

    private static OpeningDraft checked(String title, String body) throws IOException {
        if (body.length() > 1_000_000 || !OpeningStage.english(body) || !title.isEmpty() && !OpeningStage.english(title)
                || body.contains("```")) throw new IOException();
        OutboundMaterial.check(title, true);
        OutboundMaterial.check(body, true);
        // Validate only the permitted text and math grammar. Do not typeset, append references or invent a title.
        ArticleSource.write(title.isEmpty() ? "Draft" : title, body);
        return new OpeningDraft(title, body);
    }

    static Stage.Evidence keep(Stage.Context context, JsonNode data) throws IOException, InterruptedException {
        return keep(context, data, "");
    }

    static Stage.Evidence keep(Stage.Context context, JsonNode data, String failure)
            throws IOException, InterruptedException {
        var missing = Stage.Evidence.missing(context, failure.isEmpty() ? PENDING : failure);
        var run = context.run();
        int dispatch = run.history().size();
        if (run.history().getLast().action() != ResearchRun.Action.DISPATCH || !data.path("body").isTextual()) {
            return missing;
        }
        // Parsing can stop on an earlier missing field before reaching a later coverage declaration.
        var prior = data.path("prior");
        if (data.hasNonNull("prior") && !prior.isArray()) return missing;
        for (var work : prior) {
            if ("covered".equalsIgnoreCase(work.path("relation").asText().strip())) return missing;
        }
        byte[] bytes;
        try {
            var supplied = data.path("title");
            String title = !data.hasNonNull("title") || supplied.isTextual() && supplied.textValue().isBlank()
                    ? "" : OpeningStageSearch.field(data, "title");
            var draft = checked(title, data.path("body").textValue());
            bytes = (HEADER + draft.title + "\n" + draft.body).getBytes(UTF_8);
            if (bytes.length > MAX_BYTES) return missing;
        } catch (IOException invalid) {
            return missing;
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var store = context.notebook().store();
        String file = path(dispatch);
        try {
            store.saveEvidenceIf(context.id(), file, Optional.empty(), bytes, () -> {
                context.ensureCurrent();
                // A prior comparison means this dispatch already entered the formal write path.
                return !Thread.currentThread().isInterrupted()
                        && store.readEvidence(context.id(), OpeningStage.priorPath(dispatch), MAX_BYTES).isEmpty();
            });
            if (!Arrays.equals(bytes, store.readCommittedEvidence(context.id(), file, MAX_BYTES).orElse(null))) {
                throw new IOException();
            }
        } catch (IOException failed) {
            // A failed optional copy must not erase the received conclusion or claim an existing file.
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            context.ensureCurrent();
            return missing;
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        context.ensureCurrent();
        // Preserve the original diagnostic in its one existing local gap. Empty prefix keeps older
        // INCOMPLETE records byte-compatible. A rejected COMPLETE binds the reason into its digest.
        return Stage.Evidence.missing(context, mark(run.pending(), bytes, failure.isEmpty() ? "" : failure + "\n"));
    }

    /** Zero-based result event for the latest retained copy on this target, or -1. No disk access. */
    public static int latestIndex(ResearchRun run) {
        for (int i = run.history().size() - 1; i > 0; i--) {
            if (run.history().get(i).action() == ResearchRun.Action.DERIVE) break;
            if (recorded(run, i)) return i;
        }
        return -1;
    }

    private static boolean recorded(ResearchRun run, int index) {
        if (index < 1 || index >= run.history().size()) return false;
        var event = run.history().get(index);
        var dispatch = run.history().get(index - 1);
        var attempt = event.attempt();
        var report = event.report();
        return event.step() == 1 && event.action() == ResearchRun.Action.RETRY
                && dispatch.action() == ResearchRun.Action.DISPATCH && dispatch.step() == 1
                && attempt != null && attempt.equals(dispatch.attempt()) && attempt.step() == 1
                && attempt.group() == event.group() && attempt.group() == dispatch.group()
                && attempt.id().equals(run.id() + "-attempt-" + index)
                && report != null && report.localGapCount() == 1
                && report.revision().equals(attempt.revision()) && report.receipts().isEmpty()
                && marked(report, run.id());
    }

    private static boolean marked(StepReport report, String id) {
        String gap = report.localGaps().getFirst();
        if (report.meaning() == StepReport.Meaning.INCOMPLETE) return MARK.matcher(gap).matches();
        int end = gap.indexOf('\n');
        return report.meaning() == StepReport.Meaning.COMPLETE && report.revision().equals("opening-" + id)
                && end > 0 && MARK.matcher(gap.substring(end + 1)).matches();
    }

    /** Verify a specific historical result, never a nearby file or an orphan from an interrupted save. */
    public static Optional<OpeningDraft> read(Notebook book, ResearchRun run, int eventIndex) throws IOException {
        if (!recorded(run, eventIndex)) return Optional.empty();
        var event = run.history().get(eventIndex);
        var store = book.store();
        if (store.readCommittedEvidence(run.id(), "research/workflow/state.json", 64 << 20).isEmpty()) {
            throw new IOException();
        }
        byte[] bytes = store.readCommittedEvidence(run.id(), path(eventIndex), MAX_BYTES).orElseThrow(IOException::new);
        String gap = event.report().localGaps().getFirst();
        String prefix = gap.substring(0, gap.indexOf('\n') + 1);
        if (!gap.equals(mark(event.attempt(), bytes, prefix))
                || book.run(run.id()).filter(run::equals).isEmpty()) throw new IOException();
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        int end = text.indexOf('\n', HEADER.length());
        if (!text.startsWith(HEADER) || end < 0) throw new IOException();
        return Optional.of(checked(text.substring(HEADER.length(), end), text.substring(end + 1)));
    }
}
