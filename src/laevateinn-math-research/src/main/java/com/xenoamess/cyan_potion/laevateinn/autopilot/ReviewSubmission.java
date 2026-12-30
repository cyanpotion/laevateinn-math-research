package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewAdjudication;

import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Pattern;

/** Only wire-format checks against a supplied rubric. No local files, history or receipts. */
final class ReviewSubmission {
    private static final Pattern SCORE = Pattern.compile("[0-4](?:[.][05])?|5(?:[.]0)?");
    private static final Pattern ISSUE = Pattern.compile("[1-9][0-9]*\\.[1-9][0-9]*");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    private ReviewSubmission() {}

    static void validate(JsonNode data, boolean independent) throws IOException {
        validate(data, independent, Map.of());
    }

    static void validate(JsonNode data, boolean independent, Map<String, Boolean> optionalScores) throws IOException {
        if (data == null || !data.isObject()) throw new IOException("审稿 data 必须是 JSON 对象。");
        // A supplementary review can carry a public digest. Private digests are bound locally.
        int extra = version(data, "reviewRules", "data");
        if (data.has("adjudication")) {
            if (independent)
                throw new IOException("独立审稿请省略 data.adjudication，依据本版材料独立评分。");
            try {
                ReviewAdjudication.parse(data.get("adjudication"));
            } catch (IllegalArgumentException invalid) {
                throw new IOException(invalid.getMessage());
            }
            extra++;
        }
        if (independent) {
            fields(data, "独立审稿 data", extra, "basis", "excerpt", "review", "scores", "issues", "noAdvice", "exhausted");
            line(data.get("basis"), "data.basis");
            line(data.get("excerpt"), "data.excerpt");
            judgment(data.get("review"), "data.review");
            boolean none = flag(data, "noAdvice");
            boolean exhausted = flag(data, "exhausted");
            var issues = data.get("issues");
            if (!issues.isArray()) throw new IOException("data.issues 必须是中文意见字符串数组，没有意见时填 []。");
            if (!issues.isEmpty() && (none || exhausted))
                throw new IOException("data.issues 有意见时，noAdvice 与 exhausted 必须都填 false。");
            int number = 0;
            for (var issue : issues) judgment(issue, "data.issues 第 " + ++number + " 项");
            scores(data.get("scores"), optionalScores);
        } else {
            fields(data, "协调审稿 data", extra + (data.has("proofDraft") ? 1 : 0),
                    "excerpt", "impact", "clear", "resolutions", "replacement");
            line(data.get("excerpt"), "data.excerpt");
            judgment(data.get("impact"), "data.impact");
            boolean clear = flag(data, "clear");
            resolutions(data.get("resolutions"));
            var edit = data.get("replacement");
            if (!edit.isNull()) {
                fields(edit, "data.replacement", 0, "title", "body");
                if (clear) throw new IOException("提交 data.replacement 修订稿时，data.clear 必须填 false。");
                String title = line(edit.get("title"), "data.replacement.title");
                if (!title.matches(".*[a-zA-Z]{2}.*") || hasHan(title))
                    throw new IOException("data.replacement.title 必须为单行英文标题。");
                try {
                    String body = ReviewStage.body(edit.get("body"));
                    if (body.codePoints().noneMatch(Character::isLetter) || hasHan(body))
                        throw new IOException("data.replacement.body 必须为完整英文正文。");
                    ManuscriptSubmission.layout("data.replacement", edit.get("title").textValue(), edit.get("body").textValue());
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("data.replacement.body 必须为非空正文字符串，不要加代码围栏或控制字符。");
                }
            }
            if (data.has("proofDraft")) {
                if (edit.isNull()) throw new IOException("无修订稿时请省略整个 data.proofDraft，不填 null。");
                proofDraft(data.get("proofDraft"));
            }
        }
    }

    static void scores(JsonNode scores, Map<String, Boolean> optionalScores) throws IOException {
        if (!scores.isObject() || scores.isEmpty())
            throw new IOException("data.scores 必须为非空对象，按本轮量表逐项填写基础分和已验证贡献分。");
        var labels = new HashSet<String>();
        var verified = new HashSet<String>();
        int number = 0;
        for (var item : scores.properties()) {
            String path = "data.scores 第 " + ++number + " 项";
            String key = item.getKey();
            boolean foundation = key.startsWith("基础·");
            String label = key.substring(key.indexOf('·') + 1);
            if ((!foundation && !key.startsWith("已验证贡献·")) || label.isBlank() || !label.equals(label.strip())
                    || label.contains("=") || label.chars().anyMatch(Character::isISOControl))
                throw new IOException(path + " 的键应为“基础·”或“已验证贡献·”加量表中的中文标签。");
            if (!optionalScores.isEmpty() && !optionalScores.containsKey(key))
                throw new IOException(path + " 的键与本轮量表不符，请逐字沿用该项的前缀和中文标签。");
            (foundation ? labels : verified).add(label);
            var row = item.getValue();
            fields(row, path, 0, "score", "at", "reason", "gap", "confidence");
            var score = row.get("score");
            boolean optional = foundation && (optionalScores.isEmpty() || optionalScores.get(key));
            if (!score.isNull() && !(score.isNumber() && SCORE.matcher(score.asText()).matches())
                    && !(optional && "不适用".equals(score.textValue())))
                throw new IOException(path + ".score 应为 0 至 5 的半分数值或 null，只有可选基础项能填“不适用”。");
            String at = line(row.get("at"), path + ".at");
            if (score.isNumber() && !ReviewStage.detail(at))
                throw new IOException(path + ".at 有分数时须写具体证据位置，不能只填“无”或“同上”。");
            judgment(row.get("reason"), path + ".reason");
            line(row.get("gap"), path + ".gap");
            line(row.get("confidence"), path + ".confidence");
        }
        // The v2 scoring engine fixes the keys and the two contribution dimensions. Labels are local.
        if (labels.size() != 10 || verified.size() != 2 || !labels.containsAll(verified))
            throw new IOException("data.scores 请按本轮 V2 量表交齐 10 个基础项和 2 个已验证贡献项。"
                    + "贡献项沿用对应基础项的中文标签，缺证据的项保留并把 score 填 null。");
    }

    private static void resolutions(JsonNode resolutions) throws IOException {
        if (!resolutions.isArray())
            throw new IOException("data.resolutions 必须是旧意见处理数组，没有可关闭的旧意见时填 []。");
        var seen = new HashSet<String>();
        int number = 0;
        for (var row : resolutions) {
            String path = "data.resolutions 第 " + ++number + " 项";
            int optional = evidenceFields(row);
            if (optional > 1) throw new IOException(path + " 的 before、proofTargets 和 sourceUrls 仅可选填一种。");
            fields(row, path, optional, "id", "change", "excerpt");
            String id = line(row.get("id"), path + ".id");
            if (!ISSUE.matcher(id).matches() || !seen.add(id))
                throw new IOException(path + ".id 请填写旧意见编号字符串，格式如“1.2”，每个编号只用一次。");
            if (judgment(row.get("change"), path + ".change").contains("|"))
                throw new IOException(path + ".change 只填修改说明，不要加入分隔符 | 。复核原句单独填 excerpt。");
            line(row.get("excerpt"), path + ".excerpt");
            if (row.has("before")) line(row.get("before"), path + ".before");
            for (String field : new String[]{"proofTargets", "sourceUrls"}) {
                if (!row.has(field)) continue;
                var entries = row.get(field);
                if (!entries.isArray() || entries.isEmpty())
                    throw new IOException(path + "." + field + " 须为非空字符串数组。");
                for (var value : entries) line(value, path + "." + field);
            }
        }
    }

    static int evidenceFields(JsonNode row) {
        return (row.has("before") ? 1 : 0) + (row.has("proofTargets") ? 1 : 0) + (row.has("sourceUrls") ? 1 : 0);
    }

    private static void proofDraft(JsonNode draft) throws IOException {
        fields(draft, "data.proofDraft", version(draft, "rulesVersion", "data.proofDraft"), "data");
        var data = draft.get("data");
        fields(data, "data.proofDraft.data", 0, "claims", "declarations");
        if (!data.path("claims").isArray() || data.path("claims").isEmpty() || !data.path("declarations").isArray()
                || data.get("claims").size() != data.get("declarations").size())
            throw new IOException("data.proofDraft.data 需填写一一对应的非空 claims 和 declarations 数组，缺项时请省略整个 proofDraft。");
        try {
            ProofSubmission.validate(data, false);
        } catch (IOException invalid) {
            throw new IOException("请修正 data.proofDraft 内的证明草案。" + invalid.getMessage());
        }
    }

    private static int version(JsonNode node, String field, String path) throws IOException {
        if (!node.has(field)) return 0;
        if (!node.get(field).isTextual() || !DIGEST.matcher(node.get(field).textValue()).matches())
            throw new IOException(path + "." + field + " 应原样填写给定的 64 位小写十六进制规范摘要，未要求时省略。");
        return 1;
    }

    private static void fields(JsonNode node, String path, int extra, String... required) throws IOException {
        if (!node.isObject()) throw new IOException(path + " 必须是对象，需填写 " + String.join("、", required) + "。");
        for (String field : required) {
            if (!node.has(field)) throw new IOException(path + " 缺少必填字段 " + field + "。");
        }
        if (node.size() != required.length + extra)
            throw new IOException(path + " 有多余字段。请保留 " + String.join("、", required) + " 和本轮明确指定的附加字段。");
    }

    private static boolean flag(JsonNode data, String field) throws IOException {
        if (!data.get(field).isBoolean()) throw new IOException("data." + field + " 必须为布尔值 true 或 false。");
        return data.get(field).booleanValue();
    }

    private static String line(JsonNode item, String path) throws IOException {
        try {
            return ReviewStage.text(item);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(path + " 必须为非空单行字符串，不要含换行或控制字符。");
        }
    }

    private static String judgment(JsonNode item, String path) throws IOException {
        try {
            return ReviewStage.judgment(item);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(path + " 请填写具体的单行中文说明，不能只写“无”或“同上”。");
        }
    }

    private static boolean hasHan(String text) {
        return text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
    }
}
