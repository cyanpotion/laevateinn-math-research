package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Fault;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Recheck;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Use;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Verdict;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Shape checks only. Paths in diagnostics use locally known keys and array indices, never submitted values. */
final class ReferenceSubmission {
    private ReferenceSubmission() {}

    // A sealed initial table and a revision are normally reported as INCOMPLETE. A progress
    // note or an empty inventory can instead signal missing local evidence. Keep that route open.
    static void progress(JsonNode data) throws IOException {
        if (data == null || !data.isObject()) return;
        switch (data.path("mode").asText("").strip()) {
            case "audit" -> {
                var rows = data.path("rows");
                if (data.hasNonNull("rows") && (!rows.isArray() || !rows.isEmpty())) validate(data, false);
            }
            case "revise" -> {
                if (data.hasNonNull("body") || data.hasNonNull("title") && data.hasNonNull("reason")) {
                    validate(data, false);
                }
            }
        }
    }

    // A populated comparison with no declared work left needs an unambiguous
    // hand-off. Ask its author for the missing fields, never infer a verdict.
    static void comparisonStatus(StageReply reply) throws StageReply.Invalid {
        if (reply.meaning() != Meaning.INCOMPLETE || !reply.gaps().isEmpty()) return;
        var data = reply.data();
        if (!"compare".equals(mode(data)) || !data.path("compared").isArray() || data.path("compared").isEmpty()
                || !data.path("pending").isArray() || !data.path("pending").isEmpty()
                || !data.path("omissions").isArray() || !data.path("omissions").isEmpty()) return;
        for (String name : List.of("rulings", "rechecks")) {
            if (!data.path(name).isArray()) return;
            for (var row : data.path(name)) {
                if (!Verdict.PASS.name().equals(row.path("result").asText().strip())) return;
            }
        }
        throw new StageReply.Invalid("对照填了 INCOMPLETE，但未列出未决事项。请按原证据核对状态。"
                + "仍有任何疑点时保留 INCOMPLETE，在 gaps 具体说明，补全待核编号或漏引。"
                + "只有本版引用确已全部核清且无误，才填 COMPLETE 并同步说明结论。"
                + "本机文件、回执与独立复核由游戏随后检查，不得代报验收。");
    }

    private static String mode(JsonNode data) {
        String mode = data.path("mode").textValue();
        // Table readers trim surrounding spaces. The revision dispatch uses an exact match.
        if (!ReferenceStageTable.validField(mode)) return null;
        String trimmed = mode.strip();
        return "revise".equals(trimmed) ? mode : trimmed;
    }

    static boolean isAudit(JsonNode data) {
        return "audit".equals(mode(data));
    }

    static void validate(JsonNode data, boolean independent) throws IOException {
        require(data != null && data.isObject(), "data", "须为核验资料对象。");
        String mode = mode(data);
        if (independent) require("audit".equals(mode), "data.mode", "独立只读盲核只能填写 audit。");
        switch (mode) {
            case "audit" -> audit(data);
            case "compare" -> compare(data);
            case "revise" -> revise(data);
            case null, default -> throw new IOException("data.mode 须填写 audit（初核）、compare（对照）或 revise（修订）。");
        }
        // Older tables omit omissions. Repeated lines represent distinct uncited claims.
        if (data.has("omissions")) {
            var lines = array(data, "omissions", "data");
            for (int i = 0; i < lines.size(); i++) {
                var line = lines.get(i);
                require(line.isIntegralNumber() && line.canConvertToInt() && line.intValue() > 0,
                        "data.omissions[" + i + "]", "须填从 1 起算的正文行号，一处漏引填一次，同行可重复。");
            }
        }
    }

    private static void audit(JsonNode data) throws IOException {
        var rows = array(data, "rows", "data");
        var seen = new HashSet<String>();
        for (int i = 0; i < rows.size(); i++) {
            String path = "data.rows[" + i + "]";
            var row = rows.get(i);
            String id = subject(row, "id", path);
            require(seen.add(id), path + ".id", "编号重复，每条书目和每次正文引用各交一行。");
            location(row, path);
            var checks = row.path("checks");
            require(checks.isObject(), path + ".checks", "须为以适用指标名作键的对象，每项填写 result 和 basis。");
            List<Metric> metrics;
            if (id.startsWith("R")) {
                https(row, "origin", path);
                https(row, "corrections", path);
                // Only the frozen bibliography can establish whether DOI applies.
                metrics = ReferenceStageTable.workMetrics(checks.has("DOI"));
            } else {
                require(subject(row, "ref", path).startsWith("R"), path + ".ref", "须填写书目编号，例如 R1。");
                field(row, "claim", path);
                metrics = ReferenceStageTable.citationMetrics(member(Use.class, row, "use", path));
            }
            for (var metric : metrics) {
                var check = checks.path(metric.name());
                String at = path + ".checks." + metric.name();
                if (metric == Metric.DOI && check.isArray()) {
                    require(!check.isEmpty(), at, "请按书目顺序逐个填写 DOI 标识及各自的核验依据和结论。");
                    var identifiers = new HashSet<String>();
                    for (int j = 0; j < check.size(); j++) {
                        String part = at + "[" + j + "]";
                        require(identifiers.add(field(check.get(j), "doi", part).toLowerCase(Locale.ROOT)),
                                part + ".doi", "同一标识只核验一次。");
                        decision(check.get(j), part);
                    }
                } else {
                    decision(check, at);
                    if (metric == Metric.DOI && check.has("doi")) field(check, "doi", at);
                }
            }
            if (checks.size() != metrics.size()) {
                throw new IOException(path + ".checks 仅填写本行适用指标 "
                        + metrics.stream().map(Metric::name).collect(Collectors.joining("、")) + "。");
            }
        }
        // An empty inventory supplies no evidence. Leave coverage and missing local originals to the audit.
        if (!rows.isEmpty() || data.has("faults")) {
            var faults = data.path("faults");
            require(faults.isObject(), "data.faults", "须为三类错误对象，逐类填写受影响的 R/C 编号数组。");
            for (var fault : Fault.values()) ids(faults, fault.name(), "data.faults");
        }
        if (!rows.isEmpty() || data.has("pending")) ids(data, "pending", "data");
    }

    private static void compare(JsonNode data) throws IOException {
        ids(data, "compared", "data");
        ids(data, "pending", "data");
        var rulings = array(data, "rulings", "data");
        var cells = new HashSet<String>();
        for (int i = 0; i < rulings.size(); i++) {
            String path = "data.rulings[" + i + "]";
            var row = rulings.get(i);
            String id = subject(row, "id", path);
            var metric = member(Metric.class, row, "metric", path);
            String doi = metric == Metric.DOI && row.has("doi") ? field(row, "doi", path).toLowerCase(Locale.ROOT) : "";
            require(cells.add(id + "-" + metric.name() + "-" + doi), path, "同一编号的同一核验项只能裁定一次。");
            location(row, path);
            decision(row, path);
        }
        var rechecks = array(data, "rechecks", "data");
        var issues = new HashSet<Recheck>();
        for (int i = 0; i < rechecks.size(); i++) {
            String path = "data.rechecks[" + i + "]";
            var row = rechecks.get(i);
            String issue = field(row, "id", path);
            require(ReferenceStageIssues.issue(issue), path + ".id",
                    "请照抄原问题号，例如 I2-C1-MATHEMATICS 或 I2-L5-OMISSION1。当前编号填在 now。");
            boolean omission = ReferenceOmissions.issue(issue);
            boolean local = row.path("now").isNull();
            String now = local ? null : subject(row, "now", path);
            if (local) {
                require(omission, path + ".now", "仅同版误报且确实无需外引的主张可填 null。");
                require(!row.has("quote") && !row.has("locator"), path, "无需外引时请省略 quote 和 locator，文内依据和位置写入 basis。");
            } else {
                require(!omission || now.startsWith("C"), path + ".now", "复核漏引须提供对应的 C 编号。");
                location(row, path);
            }
            if (omission && (local || row.has("claim"))) {
                String claim = field(row, "claim", path);
                require(ReferenceOmissions.prose(claim), path + ".claim", "请逐字摘录原行主张，不能只填引用标记。");
            }
            require(issues.add(new Recheck(issue, now)), path + ".id",
                    "同一原问题号与本版 now 的组合只能填写一次。拆分后每个不同位置各填一行完整证据。");
            decision(row, path);
        }
    }

    private static void revise(JsonNode data) throws IOException {
        ids(data, "issues", "data");
        if (data.has("pending")) ids(data, "pending", "data");
        field(data, "reason", "data");
        field(data, "title", "data");
        var body = data.path("body");
        require(body.isTextual() && !body.textValue().isBlank(), "data.body", "须提交修订后的完整英文正文和书目字符串。");
        ManuscriptSubmission.layout("data", data.path("title").textValue(), body.textValue());
    }

    record Passage(int page, String text) {
        @Override public String toString() { return "Passage[private]"; }
    }

    /** Legacy text has one locator. Each separately quoted passage names its own physical PDF page. */
    static List<Passage> location(JsonNode row, String path) throws IOException {
        int requested = ReferenceStageSources.physicalPage(field(row, "locator", path));
        var quote = row.path("quote");
        String key = path + ".quote";
        String guidance = "请逐段摘录足以核对和定位的连续原文，不能只填页码、标点或不可见字符。";
        if (quote.isTextual()) {
            String text = field(row, "quote", path);
            require(SourceDesk.hasQuoteContent(text), key, guidance);
            return List.of(new Passage(requested, text));
        }
        require(quote.isArray() && !quote.isEmpty(), key, "请填连续原文字符串或非空的分段引文数组，每段含 page 和 text。");
        var passages = new ArrayList<Passage>();
        for (int i = 0; i < quote.size(); i++) {
            var part = quote.get(i);
            String at = key + "[" + i + "]";
            var page = part.path("page");
            require(page.isIntegralNumber() && page.canConvertToInt() && page.intValue() > 0,
                    at + ".page", "须填写来源 PDF 从 1 起算的实际页序。");
            require(requested == 0 || requested == page.intValue(), path + ".locator",
                    "单页定位与分段引文页序冲突。跨页请在 locator 写明章节或论证位置，逐段填写实际页序。");
            String text = field(part, "text", at);
            require(SourceDesk.hasQuoteContent(text), at + ".text", guidance);
            passages.add(new Passage(page.intValue(), text));
        }
        return passages;
    }

    private static void decision(JsonNode item, String path) throws IOException {
        require(item.isObject(), path, "须为含 result 和 basis 的对象。");
        member(Verdict.class, item, "result", path);
        field(item, "basis", path);
    }

    private static <T extends Enum<T>> T member(Class<T> type, JsonNode row, String key, String path) throws IOException {
        String value = row.path(key).textValue();
        if (ReferenceStageTable.validField(value)) {
            for (T option : type.getEnumConstants()) if (option.name().equals(value.strip())) return option;
        }
        throw new IOException(path + "." + key + " 须填写 "
                + java.util.Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.joining("、")) + " 之一。");
    }

    private static void https(JsonNode row, String key, String path) throws IOException {
        require(ReferenceStageInventory.https(field(row, key, path)), path + "." + key, "须为有效的 HTTPS 来源地址。");
    }

    private static String field(JsonNode row, String key, String path) throws IOException {
        String value = row.path(key).textValue();
        require(ReferenceStageTable.validField(value), path + "." + key, "须为不含控制符的非空单行字符串。");
        return value.strip();
    }

    private static String subject(JsonNode row, String key, String path) throws IOException {
        String id = field(row, key, path);
        require(ReferenceStageIssues.subject(id), path + "." + key, "须填写 R 或 C 加正整数的编号，例如 R1、C2。");
        return id;
    }

    private static JsonNode array(JsonNode data, String key, String path) throws IOException {
        var value = data.path(key);
        require(value.isArray(), path + "." + key, "须为数组，核对后确实没有条目才填 []。");
        return value;
    }

    private static void ids(JsonNode data, String key, String path) throws IOException {
        var list = array(data, key, path);
        var seen = new HashSet<String>();
        for (int i = 0; i < list.size(); i++) {
            var id = list.get(i);
            require(id.isTextual() && ReferenceStageIssues.subject(id.textValue()) && seen.add(id.textValue()),
                    path + "." + key + "[" + i + "]", "请逐项填写不重复的 R/C 编号字符串，例如 R1、C2。");
        }
    }

    private static void require(boolean valid, String path, String reason) throws IOException {
        if (!valid) throw new IOException(path + " " + reason);
    }
}
