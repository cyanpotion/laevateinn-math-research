package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Fault;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Use;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Verdict;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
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
            for (var metric : metrics) decision(checks.path(metric.name()), path + ".checks." + metric.name());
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
            require(cells.add(id + "-" + metric.name()), path, "同一编号的同一指标只能裁定一次。");
            location(row, path);
            decision(row, path);
        }
        var rechecks = array(data, "rechecks", "data");
        var issues = new HashSet<String>();
        for (int i = 0; i < rechecks.size(); i++) {
            String path = "data.rechecks[" + i + "]";
            var row = rechecks.get(i);
            String issue = field(row, "id", path);
            require(ReferenceStageIssues.issue(issue), path + ".id",
                    "请照抄原问题号，例如 I2-C1-MATHEMATICS 或 I2-L5-OMISSION1。当前编号填在 now。");
            require(issues.add(issue), path + ".id", "同一原问题号只能复查一次。");
            subject(row, "now", path);
            location(row, path);
            decision(row, path);
        }
    }

    private static void revise(JsonNode data) throws IOException {
        ids(data, "issues", "data");
        if (data.has("pending")) ids(data, "pending", "data");
        require(field(data, "reason", "data").length() >= 10, "data.reason", "请用至少 10 个字符说明原因、来源位置和影响。");
        field(data, "title", "data");
        var body = data.path("body");
        require(body.isTextual() && !body.textValue().isBlank(), "data.body", "须提交修订后的完整英文正文和书目字符串。");
    }

    private static void location(JsonNode row, String path) throws IOException {
        require(SourceDesk.hasQuoteContent(field(row, "quote", path)), path + ".quote",
                "请从同一页连续摘录足以核对和定位的最短原文，不能只填页码、标点或不可见字符。");
        field(row, "locator", path);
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
