package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Source;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueFieldIssue;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.journalKey;

/** Format feedback for a completed proposal. Only the local survey can assess evidence or reserve a route. */
final class JournalSubmission {
    private static final List<String> TIERS = List.of("冲刺", "主投", "备选");

    private JournalSubmission() {}

    static void validate(JsonNode data) throws IOException {
        if (data == null || !data.isObject() || data.size() != 1 || !data.path("routes").isArray())
            throw new IOException("选刊 data 只含 routes 数组，每条路线写成一个 JSON 对象。");
        var routes = data.path("routes");
        if (routes.size() < 3)
            throw new IOException("data.routes 至少需要 3 条路线，分别列出冲刺、主投和备选。");
        var missing = new HashSet<>(TIERS);
        for (int i = 0; i < routes.size(); i++) {
            JsonNode row = routes.get(i);
            String path = "data.routes[" + i + "]";
            if (!row.isObject()) throw new IOException(path + " 应是单条路线的 JSON 对象。");
            for (String key : JournalStage.FIELDS) field(row, key, path);
            for (String key : JournalStage.REVIEW_FIELDS) field(row, key, path);
            for (String key : JournalStage.SOURCES) field(row, key, path);
            // Unrecognised JSON keys and raw values must never be copied into an outbound correction.
            for (var entry : row.properties()) {
                String key = entry.getKey();
                if (!JournalStage.ROUTE_KEYS.contains(key))
                    throw new IOException(path + " 含模板外字段。除必填项外，只能另填别名和 ISSN。");
                if (key.equals("别名") || key.equals("ISSN")) field(row, key, path);
            }
            missing.remove(row.path("级别").textValue().strip());
        }
        for (String tier : TIERS) {
            if (missing.contains(tier)) throw new IOException("data.routes 缺少级别为「" + tier + "」的路线。");
        }
    }

    private static void field(JsonNode row, String key, String path) throws IOException {
        var node = row.path(key);
        String prefix = path + "." + key + " ";
        if (!node.isTextual())
            throw new IOException(prefix + "须填单行字符串，数字也要加双引号。");
        String raw = node.textValue();
        var issue = VenueFieldIssue.detect(raw);
        if (issue.isPresent())
            throw new IOException(prefix + "含" + issue.get().label() + "，请仅保留公开的单行文字。");
        String value = raw.strip();
        if (JournalStage.SOURCES.contains(key)) {
            source(prefix, value);
        } else if (key.equals("期刊") || key.equals("路线") || key.equals("分区")) {
            try {
                VenueAutomation.publicLabel(value);
            } catch (IOException invalid) {
                throw new IOException(prefix + "请填公开标签，网址、费用和说明另填对应字段。");
            }
        } else {
            String correction = correction(key, value, row.path("费用").asText().strip());
            if (correction != null) throw new IOException(prefix + correction);
        }
    }

    /** Shared with the unverified draft reader. Do not infer a value from a related field. */
    static String correction(String key, String value, String fee) {
        return switch (key) {
            case "级别" -> TIERS.contains(value) ? null : "请填冲刺、主投或备选。";
            case "匹配", "开放获取", "条款支持", "费用有据", "可预留" -> value.matches("是|否") ? null : "请填是或否。";
            case "AI研究", "AI写作", "AI披露", "AI署名", "AI代投" ->
                    value.matches("允许|禁止|要求|未知") ? null : "请据实填写允许、禁止、要求或未知。";
            case "冷却适用" -> value.matches("是|否|未知") ? null : "请填是、否或未知。";
            case "名额", "冷却天数" -> value.matches("[0-9]{1,9}|未知") ? null : "请填至多 9 位的非负整数或未知，未知不能填零。";
            case "费用" -> value.matches("[0-9]{1,12}(\\.[0-9]{1,4})?|未知") ? null
                    : "请填新增必付金额上限或未知。非负金额最多 12 位整数、4 位小数，币种另填，只有免费才填 0。";
            case "币种" -> value.matches("[a-zA-Z]{3}") || value.equals("未知") && fee.equals("未知")
                    ? null : "请填三位英文字母的币种代码。仅当费用也未查明时，币种可填「未知」。";
            case "本稿录用区间" -> {
                if (value.equals("无法估计")) yield null;
                if (value.matches("[0-9]{1,3}-[0-9]{1,3}")) {
                    String[] bounds = value.split("-");
                    int high = Integer.parseInt(bounds[1]);
                    if (Integer.parseInt(bounds[0]) <= high && high <= 100) yield null;
                }
                yield "请填 0 到 100 的整数百分比区间，如 20-35，下界不得超过上界。无依据填「无法估计」。";
            }
            case "别名", "ISSN" -> {
                if (value.isEmpty()) yield null;
                var seen = new HashSet<String>();
                for (String part : value.split("\\|", -1)) {
                    String item = part.strip();
                    String normalized = journalKey(item);
                    if (normalized.isEmpty() || !seen.add(item)) yield "多项用 | 分隔，不能有空项或重复项。";
                    if (key.equals("ISSN") && !normalized.matches("[0-9]{7}[0-9x]"))
                        yield "请填八位刊号，末位可为 X。多个刊号用 | 分隔。";
                }
                yield null;
            }
            default -> value.isBlank() ? "须填写非空单行文字。" : null;
        };
    }

    private static void source(String prefix, String value) throws IOException {
        String[] parts = value.split("\\|", 5);
        if (parts.length != 4 || parts[1].isBlank())
            throw new IOException(prefix + "须分四栏填写「公开网址 | 条款定位与核查结果 | 核查日 | 有效至」。");
        String address = parts[0].strip();
        if (!(address.startsWith("https://") || address.startsWith("http://"))
                || ResponsesClient.publicPage(address).isEmpty()
                || VenueFieldIssue.detect(URLDecoder.decode(address, StandardCharsets.UTF_8)).isPresent())
            throw new IOException(prefix + "第一栏须是公开的 https:// 或 http:// 网址，不能含凭据或私人路径。");
        String checked = parts[2].strip();
        String until = parts[3].strip();
        try {
            var expiry = Source.parseValidThrough(until);
            var day = LocalDate.parse(checked);
            if (checked.length() == 10 && (expiry == null || until.length() == 10)) {
                if (expiry != null && expiry.isBefore(day))
                    throw new IOException(prefix + "第四栏有效至不能早于第三栏核查日。");
                return;
            }
        } catch (DateTimeParseException invalid) {
            // Parser messages quote the submitted text.
        }
        throw new IOException(prefix + "第三栏核查日和第四栏有效至须为 YYYY-MM-DD 格式的真实日期。来源未公布截止日时，第四栏填「未注明」。");
    }
}
