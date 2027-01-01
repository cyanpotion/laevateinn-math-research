package com.xenoamess.cyan_potion.laevateinn.autopilot;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.sha;
import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A local reading copy only. Never use a rejected survey to reserve a slot or issue a receipt. */
public record JournalDraft(String report) {
    private static final String REJECTED = "选刊草案未通过字段或隐私检查，未保存。";
    private static final String UNAVAILABLE = "选刊草案已通过字段检查，但本机保存或回读失败。";
    private static final String LABEL = "\n本轮另存选刊草案，未采纳。记录摘要 ";
    private static final Pattern MARK = Pattern.compile(Pattern.quote(LABEL) + "[0-9a-f]{64}\\z");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    @Override public String toString() { return "JournalDraft[unverified]"; }

    private static String path(int dispatch) {
        return "research/journal/attempt-" + dispatch + "-draft.json";
    }

    private static String mark(ResearchRun.Attempt a, byte[] bytes, String reason) {
        return reason + LABEL + sha((a.id() + "\n" + a.revision() + "\n" + a.rulesVersion()
                + "\n" + a.group() + "\n" + a.number() + "\n" + a.instructionCount()
                + "\n" + reason + "\n" + sha(bytes)).getBytes(UTF_8));
    }

    // Retain only whether the transport listed each proposed source, never unrelated browsing history.
    private static byte[] copy(JsonNode data, List<String> searchSources) throws IOException {
        var pages = new HashSet<String>();
        for (String url : searchSources) ResponsesClient.publicPage(url).ifPresent(pages::add);
        var matches = new StringBuilder();
        for (var row : data.path("routes")) {
            for (String key : JournalStage.SOURCES) {
                String address = row.path(key).asText().split("\\|", 2)[0].strip();
                matches.append(pages.contains(address) ? '1' : '0');
            }
        }
        var record = JSON.createObjectNode().put("listed", matches.toString());
        record.set("data", data);
        return JSON.writeValueAsBytes(record);
    }

    static Stage.Evidence keep(Stage.Context context, Stage.Answer answer, Stage.Evidence failure) throws IOException {
        var run = context.run();
        int dispatch = run.history().size();
        if (dispatch == 0 || run.history().getLast().action() != DISPATCH
                || answer.meaning() == StepReport.Meaning.COLLISION || Thread.currentThread().isInterrupted()) {
            return failure;
        }
        JsonNode data;
        try {
            data = JournalDraftFields.clean(answer.data());
        } catch (IOException | IllegalArgumentException invalid) {
            // An indexed field warning already identifies the rejection without a second diagnosis.
            if (JournalStage.isFieldWarning(failure.gaps().getFirst())) return failure;
            String detail = invalid.getMessage();
            return explain(failure, JournalDraftFields.isDiagnostic(detail) ? REJECTED + detail : REJECTED);
        }
        byte[] bytes;
        var store = context.notebook().store();
        String file = path(dispatch);
        try {
            bytes = copy(data, answer.searchSources());
            store.saveEvidenceIf(context.id(), file, Optional.empty(), bytes, () -> {
                context.ensureCurrent();
                return !Thread.currentThread().isInterrupted();
            });
            if (!Arrays.equals(bytes, store.readCommittedEvidence(context.id(), file).orElse(null))) {
                throw new IOException();
            }
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            // A failed optional write must not erase the original diagnosis.
            context.ensureCurrent();
            return Thread.currentThread().isInterrupted() ? failure : explain(failure, UNAVAILABLE);
        }
        context.ensureCurrent();
        var reason = mark(run.pending(), bytes, failure.gaps().getFirst());
        return new Stage.Evidence(failure.revision(), List.of(), List.of(reason), failure.requiresPlayer());
    }

    private static Stage.Evidence explain(Stage.Evidence failure, String notice) {
        return new Stage.Evidence(failure.revision(), failure.receipts(),
                List.of(failure.gaps().getFirst() + "\n" + notice), failure.requiresPlayer());
    }

    /** Only for matching local guidance. Reading any content still requires the Git and digest checks below. */
    public static String reason(ResearchRun.Event event, String gap) {
        var report = event.report();
        var attempt = event.attempt();
        if (event.step() != 2 || event.action() != RETRY && event.action() != BLOCK
                || attempt == null || attempt.step() != 2 || attempt.group() != event.group()
                || report == null || !report.revision().equals(attempt.revision()) || !report.receipts().isEmpty()
                || report.localGapCount() != 1 || !report.localGaps().getFirst().equals(gap)
                || event.gaps().size() < report.unresolved().size()
                || !event.gaps().subList(0, report.unresolved().size()).equals(report.unresolved())) return gap;
        var marker = MARK.matcher(gap);
        if (marker.find()) return gap.substring(0, marker.start());
        int split = gap.indexOf('\n');
        if (split <= 0) return gap;
        String notice = gap.substring(split + 1);
        if (notice.equals(REJECTED) || notice.equals(UNAVAILABLE)
                || notice.startsWith(REJECTED) && JournalDraftFields.isDiagnostic(notice.substring(REJECTED.length()))) {
            return gap.substring(0, split);
        }
        return gap;
    }

    /** Return only fixed local notices. The reason itself must pass the view's own allowlist. */
    public static String notice(ResearchRun.Event event, String gap) {
        String reason = reason(event, gap);
        if (reason.equals(gap) || MARK.matcher(gap).find()) return "";
        return gap.substring(reason.length() + 1);
    }

    /** No filesystem work during painting. A derived problem starts its own candidate history. */
    public static int latestIndex(ResearchRun run) {
        for (int i = run.history().size() - 1; i > 0; --i) {
            if (run.history().get(i).action() == DERIVE) break;
            if (recorded(run, i)) return i;
        }
        return -1;
    }

    private static boolean recorded(ResearchRun run, int index) {
        if (index < 1 || index >= run.history().size()) return false;
        var event = run.history().get(index);
        var prior = run.history().get(index - 1);
        var attempt = event.attempt();
        var report = event.report();
        return event.step() == 2 && (event.action() == RETRY || event.action() == BLOCK)
                && prior.step() == 2 && prior.action() == DISPATCH && attempt != null && attempt.step() == 2
                && attempt.equals(prior.attempt()) && attempt.id().equals(run.id() + "-attempt-" + index)
                && attempt.group() == event.group() && attempt.group() == prior.group()
                && report != null && report.localGapCount() == 1 && report.receipts().isEmpty()
                && report.revision().equals(attempt.revision()) && MARK.matcher(report.localGaps().getFirst()).find();
    }

    public static Optional<JournalDraft> read(Notebook book, ResearchRun run, int index) throws IOException {
        if (!recorded(run, index)) return Optional.empty();
        var event = run.history().get(index);
        var store = book.store();
        store.readCommittedEvidence(run.id(), "research/workflow/state.json").orElseThrow(IOException::new);
        byte[] bytes = store.readCommittedEvidence(run.id(), path(index)).orElseThrow(IOException::new);
        String gap = event.report().localGaps().getFirst();
        if (!gap.equals(mark(event.attempt(), bytes, gap.substring(0, gap.lastIndexOf(LABEL))))
                || book.run(run.id()).filter(run::acceptsConversation).isEmpty()) throw new IOException();
        try {
            var record = JSON.readTree(bytes);
            JsonNode data = JournalDraftFields.clean(record.path("data"));
            String flags = record.path("listed").asText();
            if (record.size() != 2 || !record.path("listed").isTextual() || !flags.matches("[01]+")
                    || flags.length() != data.path("routes").size() * JournalStage.SOURCES.size()
                    || !data.equals(record.path("data"))) throw new IOException();
            return Optional.of(new JournalDraft(render(event.attempt(), data, flags)));
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("无法核对选刊草案。");
        }
    }

    private static String render(ResearchRun.Attempt attempt, JsonNode data, String flags) {
        var out = new StringBuilder(reportText("第 2 步 · 第 ")).append(attempt.group()).append(reportText(" 组 · 第 "))
                .append(attempt.number()).append(reportText(" 轮 · 未采纳\n"))
                .append(reportText("仅供本机查看，不随研究请求发送。此草案不改变首投计划。\n"))
                .append(reportText("来源标记只说明本轮检索清单是否列出该页，投稿前请核对原文。\n"));
        int n = 0, index = 0;
        for (var row : data.path("routes")) {
            out.append("\n").append(++n).append(" · ").append(row.path(reportText("期刊")).asText())
                    .append(" · ").append(row.path(reportText("级别")).asText()).append("\n");
            for (var field : row.properties()) {
                String key = field.getKey();
                if (key.equals("期刊") || key.equals("级别") || JournalStage.SOURCES.contains(key)) continue;
                out.append(key).append("  ").append(field.getValue().asText()).append("\n");
            }
            for (String key : JournalStage.SOURCES) {
                out.append(key).append(flags.charAt(index++) == '1' ? reportText(" · 已列出\n") : reportText(" · 未列出\n"))
                        .append(row.path(key).asText()).append("\n");
            }
        }
        return out.toString();
    }
}
