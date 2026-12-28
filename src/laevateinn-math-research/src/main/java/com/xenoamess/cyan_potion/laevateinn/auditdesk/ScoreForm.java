package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.stream.Stream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Only records raw scores. The audited tool computes composite values and compares reviews. */
final class ScoreForm {
    private static final String POLICY = "docs/research/RESEARCH_REVIEW_V2.json";
    private static final int LIMIT = 256 * 1024;
    private static final JsonMapper JSON = new JsonMapper();

    private record Dimension(String key, boolean verified, boolean optional, String description) {}
    private record Rubric(String digest, Map<String, Dimension> fields, String composites) {}

    private ScoreForm() { }

    static Map<String, Boolean> optionalScores(Path publicRules, RuleLoader.Snapshot snapshot) throws IOException {
        var options = new LinkedHashMap<String, Boolean>();
        load(publicRules, snapshot).fields().forEach((field, dimension) -> options.put(field, dimension.optional()));
        return Map.copyOf(options);
    }

    static String template(Path publicRules) throws IOException {
        return template(publicRules, new RuleLoader(publicRules).snapshot(5, RuleLoader.Role.INDEPENDENT));
    }

    static String template(Path publicRules, RuleLoader.Snapshot snapshot) throws IOException {
        var rubric = load(publicRules, snapshot);
        var text = new StringJoiner("\n");
        text.add("# 填 0 至 5 分，允许半分。证据不足请留空。每项依据请记下证据位置、理由、缺口和把握度。");
        text.add("# 证据基准请填两轮共用的外部文献对照编号。保留评分规范行。");
        text.add("评分规范=" + rubric.digest());
        text.add("证据基准=");
        text.add("# 若各项评分依据与前轮相同，请在此记录本轮独立复核的具体位置或修订补验依据。");
        text.add("本轮复核=");
        var optional = new StringJoiner("、");
        rubric.fields().forEach((field, dim) -> { if (dim.optional()) optional.add(field); });
        if (optional.length() != 0) text.add("# 仅以下维度可填「不适用」  " + optional);
        text.add("# 已验证贡献仅评有原始来源对照及稳定结果编号的已验证新贡献。");
        rubric.fields().forEach((field, dimension) -> {
            if (!dimension.verified()) text.add("# " + dimension.description());
            text.add(field + "=");
            text.add("依据·" + field + "=");
        });
        text.add("# 以下综合分由评分器计算，无需填写。");
        text.add(rubric.composites());
        return text.toString();
    }

    static ReviewScorer.Input parse(Path publicRules, String paperId, String revision,
                                    String reviewId, String form) throws IOException {
        return parse(publicRules, new RuleLoader(publicRules).snapshot(5, RuleLoader.Role.INDEPENDENT),
                paperId, revision, reviewId, form);
    }

    static ReviewScorer.Input parse(Path publicRules, RuleLoader.Snapshot snapshot, String paperId, String revision,
                                    String reviewId, String form) throws IOException {
        var rubric = load(publicRules, snapshot);
        var values = entries(form);
        if (!rubric.digest().equals(values.remove("评分规范"))) {
            throw new IllegalArgumentException("评分规范已变化或缺失，请重新打开审稿表。");
        }
        String basis = values.remove("证据基准");
        values.remove("本轮复核");
        if (basis == null || basis.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请保留证据基准行，用简短的单行编号标记外部文献对照。");
        }
        var foundation = new LinkedHashMap<String, BigDecimal>();
        var contribution = new LinkedHashMap<String, BigDecimal>();
        var applicable = new HashSet<String>();
        rubric.fields().forEach((field, dim) -> {
            String raw = values.remove(field);
            values.remove("依据·" + field);
            if (raw == null) throw new IllegalArgumentException("请保留评分行「" + field + "」。");
            if (dim.optional() && raw.equals("不适用")) return;
            if (!dim.verified()) applicable.add(dim.key());
            if (raw.isEmpty() || raw.equals("未评分")) return;
            if (!raw.matches("[0-4](?:[.][05])?|5(?:[.]0)?")) {
                throw new IllegalArgumentException("「" + field + "」应填 0 至 5 分，允许半分，未评分请留空。");
            }
            (dim.verified() ? contribution : foundation).put(dim.key(), new BigDecimal(raw));
        });
        if (!values.isEmpty()) throw new IllegalArgumentException("存在量表之外的评分字段，请按模板填写。");
        return new ReviewScorer.Input(paperId, revision, reviewId, basis, foundation, contribution, applicable);
    }

    /** Count omissions in a submitted sheet even after the public rubric changes. */
    static int missingReasons(String form) {
        return missingFields(form).size();
    }

    static boolean hasReviewNote(String form) {
        return !evidence(entries(form).getOrDefault("本轮复核", "")).isEmpty();
    }

    /** Return known rubric labels only. Do not copy free text into the report. */
    static Set<String> missingFields(String form) {
        var values = entries(form);
        var missing = new LinkedHashSet<String>();
        for (var entry : values.entrySet()) {
            String field = entry.getKey(), score = entry.getValue();
            if ((field.startsWith("基础·") || field.startsWith("已验证贡献·")) && scored(score)
                    && evidence(values.getOrDefault("依据·" + field, "")).isEmpty()) missing.add(field);
        }
        return missing;
    }

    private static boolean scored(String value) {
        return value != null && !value.isBlank() && !value.equals("未评分") && !value.equals("不适用");
    }

    /** Check completion and freshness on the same review note and scored dimensions. */
    static Stream<Map.Entry<String, String>> observations(String form) {
        var values = entries(form);
        return values.entrySet().stream().filter(item -> {
            String key = item.getKey();
            return key.equals("本轮复核") || key.startsWith("依据·") && scored(values.get(key.substring(3)));
        });
    }

    /** Different numbers, review IDs or formatting alone cannot demonstrate a fresh check. */
    static boolean freshEvidence(String previous, String current) {
        var prior = entries(previous);
        return observations(current).anyMatch(item -> {
            String value = evidence(item.getValue());
            return !value.isEmpty() && !value.equals(evidence(prior.getOrDefault(item.getKey(), "")));
        });
    }

    private static String evidence(String text) {
        // The automatic scorecard records confidence separately from the facts it reviewed.
        int confidence = text.lastIndexOf(" · 把握度 ");
        if (confidence > 0 && text.contains(" · 缺口 ")) text = text.substring(0, confidence);
        // A pasted review can pick up Markdown, full-width letters and sentence punctuation.
        // Keep internal numeric delimiters so that e.g. locations 1.23 and 12.3 stay distinct.
        String value = Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("[\\p{Z}\\p{Cf}\\s]", "")
                .replaceAll("(?<![0-9])\\p{P}|\\p{P}(?![0-9])", "");
        return switch (value) {
            case "无", "略", "同上", "待补", "未复核", "待复核" -> "";
            default -> value.codePoints().anyMatch(Character::isLetterOrDigit) ? value : "";
        };
    }

    private static Map<String, String> entries(String form) {
        var values = new LinkedHashMap<String, String>();
        for (String line : form.lines().map(String::strip).toList()) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            int equal = line.indexOf('=');
            if (equal <= 0 || values.put(line.substring(0, equal).strip(), line.substring(equal + 1).strip()) != null) {
                throw new IllegalArgumentException("评分字段缺少等号或有重复项。");
            }
        }
        return values;
    }

    private static Rubric load(Path root, RuleLoader.Snapshot snapshot) throws IOException {
        Path file = root.resolve(POLICY);
        if (!file.toRealPath().startsWith(root.toRealPath()) || !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw new IOException("审稿量表路径无效。");
        }
        byte[] bytes;
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(LIMIT + 1);
            var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if (bytes.length > LIMIT || !digest.equals(snapshot.hashes().get(POLICY))) {
                throw new IOException("审稿量表已变化或超出大小限制。");
            }
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        var policy = JSON.readTree(bytes);
        var required = new HashSet<String>();
        var verified = new LinkedHashSet<String>();
        for (var item : policy.path("composite")) {
            var keys = item.has("score_source") ? verified : required;
            for (var weight : item.get("weights").properties()) keys.add(weight.getKey());
        }
        var labels = new LinkedHashMap<String, String>();
        var fields = new LinkedHashMap<String, Dimension>();
        for (var item : policy.path("foundation")) {
            String key = item.get("key").textValue();
            String label = item.get("label_zh").textValue().strip();
            if (label.contains("=") || label.chars().anyMatch(Character::isISOControl) || labels.containsValue(label)) {
                throw new IOException("审稿维度中文名称重复或无法作为表单字段。");
            }
            labels.put(key, label);
            fields.put("基础·" + label, new Dimension(key, false, !required.contains(key),
                    caption(item.get("description_zh").textValue())));
        }
        for (String key : verified) fields.put("已验证贡献·" + labels.get(key), new Dimension(key, true, false, ""));
        var composites = new StringJoiner("\n");
        for (var item : policy.path("composite")) {
            var source = item.has("score_source") ? "已验证贡献" : "基础";
            var weights = new StringJoiner("、");
            for (var weight : item.get("weights").properties()) {
                weights.add(caption(labels.get(weight.getKey())) + " " + weight.getValue().asText() + "%");
            }
            composites.add("# " + caption(item.get("label_zh").textValue()) + "（" + source + "）"
                    + caption(item.get("description_zh").textValue()));
            composites.add("# 权重  " + weights);
        }
        return new Rubric(snapshot.digest(), fields, composites.toString());
    }

    // Editable rule prose must remain one comment, even if a description contains line breaks.
    private static String caption(String value) {
        String line = value.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+", " ").strip();
        return line.codePointCount(0, line.length()) <= 160
                ? line : line.substring(0, line.offsetByCodePoints(0, 160)) + "…";
    }
}
