package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/** Public progress for one turn. No access to the writer, tool grants, research settings or receipts. */
final class CodexPlans {
    static final String DELTA = "item/plan/delta";
    private static final String STEPS = "turn/plan/updated";
    private static final String DIFF = "turn/diff/updated";
    private static final String MODERATION = "turn/moderationMetadata";
    private static final Set<String> WARNINGS = Set.of("warning", "configWarning", "deprecationNotice");
    private static final Pattern HUNK = Pattern.compile("^@@ -([0-9]+)(?:,[0-9]+)? \\+([0-9]+)(?:,[0-9]+)? @@");
    private final BiConsumer<String, String> display;
    private final Map<String, StringBuilder> lines = new HashMap<>();
    private final Set<String> closed = new HashSet<>(), superseded = new HashSet<>(), reviews = new HashSet<>();
    private long boundary;
    private boolean restarted;
    private String proposal, proposedId, lastSteps, lastDiff, pendingId;

    CodexPlans(BiConsumer<String, String> display, long start) {
        this.display = display;
        boundary = start;
    }

    static boolean subscribed(String method) {
        // Private item/reasoning/textDelta is deliberately excluded, even if it carries a summaryIndex.
        return DELTA.equals(method) || STEPS.equals(method) || DIFF.equals(method)
                || MODERATION.equals(method) || WARNINGS.contains(method);
    }

    void after(long sequence) {
        if (sequence <= boundary) return;
        boundary = sequence;
        restarted = true;
        superseded.addAll(lines.keySet());
        superseded.addAll(closed);
        lines.clear();
        closed.clear();
        proposal = proposedId = lastSteps = lastDiff = pendingId = null;
    }

    void notification(String method, JsonNode params, String thread, String turn, long sequence) {
        if (!params.isObject()) return;
        if (WARNINGS.contains(method)) {
            // Startup warnings can precede thread/start. Only consume warnings from this dedicated child.
            if (params.hasNonNull("threadId") && !thread.equals(params.path("threadId").textValue())) return;
            if (params.hasNonNull("turnId") && (sequence <= boundary || !turn.equals(params.path("turnId").textValue()))) return;
            warning(method, params);
            return;
        }
        if (sequence <= boundary || !thread.equals(params.path("threadId").textValue())
                || !turn.equals(params.path("turnId").textValue())) return;
        switch (method) {
            case DELTA -> delta(params);
            case STEPS -> steps(params);
            case DIFF -> diff(params.path("diff").textValue());
            case MODERATION -> show("本轮审核信息已更新", "");
        }
    }

    // Warning text, file paths, review findings and arbitrary moderation metadata can contain secrets.
    private void warning(String method, JsonNode params) {
        String summary = params.path("summary").asText("");
        switch (method) {
            case "warning" -> show(params.hasNonNull("threadId") ? "当前会话有警告" : "本地服务有警告", "");
            case "deprecationNotice" -> show(summary.startsWith("Full-history hydration is deprecated")
                    ? "完整历史读取方式已弃用" : "服务使用了即将停用的功能", "");
            case "configWarning" -> {
                String title = summary.startsWith("Error parsing rules") ? "自定义规则未生效"
                        : summary.startsWith("Project-local config") ? "项目配置已停用"
                        : summary.startsWith("Invalid configuration; using defaults") ? "配置无效，已改用默认值"
                        : "配置警告";
                var line = params.at("/range/start/line");
                var column = params.at("/range/start/column");
                boolean located = line.isIntegralNumber() && line.canConvertToInt() && line.intValue() > 0
                        && column.isIntegralNumber() && column.canConvertToInt() && column.intValue() > 0;
                show(title, located ? "L" + line.intValue() + " C" + column.intValue() : "");
            }
        }
    }

    void item(JsonNode item, boolean complete, boolean snapshot, long sequence) {
        if (sequence <= boundary) return;
        String type = item.path("type").asText("");
        String id = item.path("id").textValue();
        if (id == null || id.isBlank()) return;
        if ("enteredReviewMode".equals(type) || "exitedReviewMode".equals(type)) {
            if (reviews.add(type + "/" + id)) show("enteredReviewMode".equals(type) ? "进入审阅" : "退出审阅", "");
            return;
        }
        if (!"plan".equals(type)) return;
        if (!complete) superseded.remove(id);
        if (superseded.contains(id)) return;
        boolean visible = CodexAppServer.visibleProgress(item)
                && (!complete || !item.hasNonNull("status") || "completed".equals(item.path("status").textValue()));
        if (closed.contains(id)) {
            // Never approve stale text after a contradictory final snapshot or a later restriction.
            if (complete && id.equals(proposedId) && (!visible || !proposal.equals(publicText(item.path("text").textValue()))))
                proposal = proposedId = null;
            return;
        }
        // A repeated terminal snapshot can contain plans from before a steer or retry.
        if (snapshot && restarted && !lines.containsKey(id)) return;
        if (!complete && visible) {
            if (lines.putIfAbsent(id, new StringBuilder()) == null) begin(id);
            return;
        }
        closed.add(id);
        boolean started = lines.remove(id) != null;
        if (started && !id.equals(pendingId)) return;
        proposal = proposedId = pendingId = null;
        if (!visible) return;
        // The completed text is authoritative. In 0.180.0 the deltas may disagree with it.
        proposal = publicText(item.path("text").textValue());
        if (proposal == null) show("计划内容已隐藏", "");
        else {
            proposedId = id;
            show("拟议计划", proposal);
        }
    }

    private void begin(String id) {
        proposal = proposedId = null;
        pendingId = id;
        show("正在拟订计划", "");
    }

    private void delta(JsonNode params) {
        String id = params.path("itemId").textValue();
        String part = params.path("delta").textValue();
        if (id == null || id.isBlank() || part == null || part.isEmpty()
                || superseded.contains(id) || closed.contains(id)) return;
        if (!CodexAppServer.visibleProgress(params)) {
            closed.add(id);
            lines.remove(id);
            proposal = proposedId = pendingId = null;
            return;
        }
        var pending = lines.computeIfAbsent(id, key -> {
            begin(key);
            return new StringBuilder();
        });
        if (!id.equals(pendingId)) return;
        // Check whole lines so a credential split across transport frames cannot leak in a preview.
        int from = 0;
        for (int end; (end = part.indexOf('\n', from)) >= 0; from = end + 1) {
            String text = publicText(pending.append(part, from, end).toString());
            pending.setLength(0);
            if (text != null) show("计划草稿", text);
        }
        pending.append(part, from, part.length());
    }

    private void steps(JsonNode params) {
        var steps = params.path("plan");
        proposal = proposedId = null;
        if (!steps.isArray() || !CodexAppServer.visibleProgress(params)) return;
        var text = new StringBuilder();
        if (params.hasNonNull("explanation")) {
            String explanation = publicText(params.path("explanation").textValue());
            if (explanation == null && !params.path("explanation").asText().isBlank()) {
                show("计划内容已隐藏", "");
                return;
            }
            if (explanation != null) text.append(explanation).append('\n');
        }
        int done = 0;
        for (var step : steps) {
            String title = publicText(step.path("step").textValue());
            if (title == null) {
                show("计划内容已隐藏", "");
                return;
            }
            switch (step.path("status").asText("")) {
                case "completed" -> { text.append("[x] "); done++; }
                case "inProgress" -> text.append("[>] ");
                case "pending" -> text.append("[ ] ");
                default -> { return; }
            }
            text.append(title).append('\n');
        }
        String current = text.toString().stripTrailing();
        if (done < steps.size() && pendingId == null) proposal = current;
        if (current.equals(lastSteps)) return;
        lastSteps = current;
        if (steps.isEmpty()) show("已清空计划", "");
        else show("计划进度", done + "/" + steps.size() + "\n" + current);
    }

    // Aggregated unified diff, never a patch to apply. Compare changed line locations and counts,
    // without exposing filenames, hunk headings, line contents, binary data or command output.
    private void diff(String patch) {
        if (patch == null) return;
        var summary = new StringBuilder();
        int file = 0, added = 0, removed = 0;
        boolean inHunk = false;
        for (var it = patch.lines().iterator(); it.hasNext();) {
            String line = it.next();
            if (line.startsWith("diff --git ")) {
                file++;
                inHunk = false;
            } else if (line.startsWith("@@ ")) {
                var range = HUNK.matcher(line);
                inHunk = range.find();
                if (!inHunk) continue;
                if (file == 0) file = 1;
                summary.append("\n#").append(file).append("  L").append(range.group(1))
                        .append(" → L").append(range.group(2));
            } else if (inHunk && line.startsWith("+")) added++;
            else if (inHunk && line.startsWith("-")) removed++;
        }
        String current = patch.isBlank() ? "" : "#" + file + "  +" + added + "  −" + removed + summary;
        if (current.equals(lastDiff)) return;
        lastDiff = current;
        if (patch.isBlank()) show("本轮无差异", "");
        else if (file == 0) show("差异内容已隐藏", "");
        else show("本轮文件变更", current);
    }

    String proposal() { return proposal; }

    private static String publicText(String text) {
        if (text == null || text.isBlank() || ResponsesClient.structuredProgress(text)
                || ResponsesClient.publicProgress(text).filter(text::equals).isEmpty()) return null;
        try {
            OutboundMaterial.check(text, true);
            return text.strip();
        } catch (IOException hidden) {
            return null;
        }
    }

    private void show(String title, String details) {
        if (display != null) display.accept("Codex", details.isEmpty() ? title : title + " · " + details);
    }
}
