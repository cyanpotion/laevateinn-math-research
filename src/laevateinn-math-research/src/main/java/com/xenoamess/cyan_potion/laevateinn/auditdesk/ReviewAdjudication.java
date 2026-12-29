package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.NumericNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** The coordinator's evidence for differences between two reviews. Neither original score is changed. */
public record ReviewAdjudication(String previous, Map<String, Finding> differences) {
    private static final String TAG = "@review-adjudication";
    private static final String HEADER = "# " + TAG + "/1 ";
    private static final Pattern REQUEST = Pattern.compile("auto-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxStringLength(Integer.MAX_VALUE).maxNameLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    public record Finding(BigDecimal previous, BigDecimal current, String excerpt, String reason) {
        public Finding {
            previous = score(previous);
            current = score(current);
            if (!line(excerpt) || !line(reason)) {
                throw invalid("请为每项分别填写本版摘句 excerpt 和裁定理由 reason，均须为非空单行文本。");
            }
        }

        @Override public String toString() { return "Finding[local]"; }
    }

    public ReviewAdjudication {
        if (previous == null || !REQUEST.matcher(previous).matches()) {
            throw invalid("previous 须填写上轮自动审稿编号，格式为 auto- 加小写 UUID。");
        }
        if (differences == null || differences.isEmpty()) throw invalid("differences 须为非空的逐项分歧对象。");
        var copy = new LinkedHashMap<String, Finding>();
        differences.forEach((field, finding) -> {
            // Labels come from the active rubric. Membership is checked against the two score sheets.
            if (field == null || !field.startsWith("基础·") && !field.startsWith("已验证贡献·")) throw dimension();
            String label = field.substring(field.indexOf('·') + 1);
            if (!line(label) || !label.equals(label.strip()) || label.contains("=")) throw dimension();
            if (finding == null || copy.putIfAbsent(field, finding) != null) {
                throw invalid("differences 中每个维度须且只能填写一个裁定对象。");
            }
        });
        differences = Collections.unmodifiableMap(copy);
    }

    public static ReviewAdjudication parse(JsonNode node) {
        if (node == null || !node.isObject() || node.size() != 2 || !node.has("previous") || !node.has("differences")) {
            throw invalid("须为只含 previous 和 differences 的对象，无需裁定时请省略该字段。");
        }
        JsonNode entries = node.get("differences");
        if (!entries.isObject()) throw invalid("differences 须为按量表维度命名的非空对象。");
        var findings = new LinkedHashMap<String, Finding>();
        for (var entry : entries.properties()) {
            var row = entry.getValue();
            if (!row.isObject() || row.size() != 4 || !row.has("previous") || !row.has("current")
                    || !row.has("excerpt") || !row.has("reason")) {
                throw invalid("differences 每项仅填写 previous、current、excerpt 和 reason 四个字段。");
            }
            findings.put(entry.getKey(), new Finding(number(row.get("previous")), number(row.get("current")),
                    row.get("excerpt").textValue(), row.get("reason").textValue()));
        }
        return new ReviewAdjudication(node.get("previous").textValue(), findings);
    }

    public void verifyExcerpt(String body) {
        for (var finding : differences.values()) {
            if (body == null || !body.contains(finding.excerpt())) {
                throw invalid("每项 excerpt 须逐字摘录本版正文中的连续原文，保留大小写、空格和标点。");
            }
        }
    }

    public String marker() {
        try {
            return HEADER + JSON.writeValueAsString(this);
        } catch (IOException invalid) {
            throw damaged();
        }
    }

    /** Legacy forms have no marker. A broken marker must not silently restore legacy handling. */
    public static ReviewAdjudication read(String comments) {
        if (comments == null || !comments.contains(TAG)) return null;
        ReviewAdjudication result = null;
        var lines = comments.lines().iterator();
        while (lines.hasNext()) {
            String line = lines.next();
            String stripped = line.stripLeading();
            if (stripped.startsWith(TAG)) throw damaged();
            if (!stripped.startsWith("#") || !stripped.substring(1).stripLeading().startsWith(TAG)) continue;
            if (result != null || !line.startsWith(HEADER)) throw damaged();
            JsonNode node;
            try {
                node = JSON.readTree(line.substring(HEADER.length()));
            } catch (IOException | RuntimeException malformed) {
                // Jackson diagnostics can contain text from the local review or manuscript.
                throw damaged();
            }
            result = parse(node);
        }
        return result;
    }

    private static boolean line(String text) {
        return text != null && !UNSAFE.matcher(text).find()
                && text.codePoints().anyMatch(c -> !Character.isSpaceChar(c));
    }

    private static BigDecimal number(JsonNode node) {
        if (!(node instanceof NumericNode number) || number.isNaN()) throw badScore();
        return number.decimalValue();
    }

    private static BigDecimal score(BigDecimal value) {
        if (value == null || value.signum() < 0 || value.compareTo(BigDecimal.valueOf(5)) > 0
                || value.multiply(BigDecimal.TWO).stripTrailingZeros().scale() > 0) throw badScore();
        return value.stripTrailingZeros();
    }

    private static IllegalArgumentException invalid(String detail) {
        return new IllegalArgumentException("data.adjudication " + detail);
    }

    private static IllegalArgumentException dimension() {
        return invalid("differences 的键须照录 scores 的完整中文维度名，保留“基础·”或“已验证贡献·”前缀。");
    }

    private static IllegalArgumentException badScore() {
        return invalid("每项 previous 和 current 须填写本轮对前后两份评审按同一口径重新裁定的分数，范围为 0 至 5，允许半分。");
    }

    private static IllegalArgumentException damaged() {
        return invalid("裁定记录重复或格式受损，请保留唯一的 # @review-adjudication/1 单行 JSON。");
    }

    @Override public String toString() { return "ReviewAdjudication[local]"; }
}
