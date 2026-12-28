package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** One untrusted proposal from either role. Only local stage checks can issue receipts. */
public record StageReply(StepReport.Meaning meaning, String summary, String quote, List<String> gaps, JsonNode data) {
    private static final int MAX_REPLY = 1 << 20, MAX_TOKENS = 65_536;
    private static final int MAX_SUMMARY = 4096, MAX_QUOTE = 1024, MAX_GAPS = 48, MAX_GAP = 512;
    private static final JsonMapper JSON = mapper(false), PROOF = mapper(true);

    private static JsonMapper mapper(boolean proof) {
        var constraints = StreamReadConstraints.builder().maxNestingDepth(32).maxNameLength(256).maxNumberLength(128);
        if (proof) constraints.maxStringLength(Integer.MAX_VALUE);
        else constraints.maxTokenCount(MAX_TOKENS).maxStringLength(MAX_REPLY);
        return JsonMapper.builder(JsonFactory.builder().streamReadConstraints(constraints.build())
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .build();
    }

    private static final String CREDENTIAL = "(?:(?:access|refresh|id|auth|session|bearer)[ _-]?)?token"
            + "|api[ _-]?key|authorization|cookie|password|passwd|(?:client[ _-]?)?secret|private[ _-]?key"
            + "|密码|口令|令牌|密钥|私钥|凭据";
    private static final Pattern KEY = Pattern.compile("(?i)(?:^|[_. -])(?:" + CREDENTIAL + ")$");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)[\\p{Cs}\\p{Cf}\\p{Cc}&&[^\\t\\r\\n]]|(?:^|[^a-z0-9])(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{6,}"
            + "|(?<![\\w-])eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"
            + "|\\bbearer\\s+[a-z0-9_./+=-]{6,}|https?://[^\\s/?#@]+@"
            + "|(?<![a-z0-9])(?:" + CREDENTIAL + ")[\"']?\\s*[:=]");

    public StageReply {
        gaps = List.copyOf(gaps);
        data = data.deepCopy();
    }

    @Override public JsonNode data() { return data.deepCopy(); }

    @Override public String toString() { return "StageReply[meaning=" + meaning + ", gaps=" + gaps.size() + "]"; }

    /** Parse exactly one envelope. Do not recover a fragment from a stream or combine answers from different roles. */
    public static StageReply parse(String reply) throws IOException {
        return parse(reply, 0, false);
    }

    /** Only the local dispatch can authorize a proof inventory or a revision with an attached draft. */
    public static StageReply parse(String reply, int step, boolean independent) throws IOException {
        boolean proof = !independent && (step == 4 || step == 5 || step == 6);
        if (reply == null || !proof && reply.length() > MAX_REPLY || reply.isBlank()) {
            throw new IOException("研究回复为空或超过长度上限。");
        }
        JsonNode root;
        try {
            String body = unfence(reply);
            if (proof && reply.length() > MAX_TOKENS) {
                checkEnvelope(body, reply.length(), step);
                root = PROOF.readTree(body);
            } else root = JSON.readTree(body);
        } catch (IOException | RuntimeException invalid) {
            // Parser diagnostics can contain the manuscript and credential values.
            throw new IOException("请返回单个完整的研究 JSON 对象，避免重复字段、额外文字或过深嵌套。");
        }
        if (root == null || !root.isObject() || root.size() != 5 || !root.path("data").isObject()
                || !root.path("gaps").isArray() || root.path("gaps").size() > MAX_GAPS) {
            throw new IOException("请检查研究回复的五个字段、缺口列表和阶段资料对象。");
        }
        check(root);
        StepReport.Meaning meaning;
        try {
            meaning = StepReport.Meaning.valueOf(text(root.path("status"), 32));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("研究回复须使用指定的状态名称。");
        }
        String summary = text(root.path("summary"), MAX_SUMMARY);
        String quote = text(root.path("quote"), MAX_QUOTE);
        if (summary.codePoints().noneMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)
                || !summary.contains(quote) || quote.codePoints().noneMatch(Character::isLetter)) {
            throw new IOException("请用中文说明本轮实际结论，并从中逐字摘录支持状态的原句。");
        }
        var gaps = new ArrayList<String>();
        for (var item : root.path("gaps")) gaps.add(text(item, MAX_GAP));
        return new StageReply(meaning, summary, quote, gaps, root.path("data"));
    }

    // Count a proof list as an empty array. Keep the original bounds everywhere else, including
    // the manuscript, outer whitespace and fences. The full tree still undergoes every safety check.
    private static void checkEnvelope(String body, int length, int step) throws IOException {
        int tokens = 0;
        long chars = length;
        try (var parser = PROOF.createParser(body)) {
            while (parser.nextToken() != null) {
                if (parser.currentToken() == JsonToken.START_ARRAY
                        && proofList(step, parser.getParsingContext().pathAsPointer().toString())) {
                    long start = parser.currentTokenLocation().getCharOffset();
                    parser.skipChildren();
                    chars -= parser.currentLocation().getCharOffset() - start - 2;
                    tokens++;
                }
                if (++tokens > MAX_TOKENS) throw new IOException();
            }
        }
        if (chars > MAX_REPLY) throw new IOException();
    }

    private static boolean proofList(int step, String path) {
        return step == 4
                ? path.equals("/data/claims") || path.equals("/data/declarations") || path.equals("/data/proofBatch/items")
                : path.equals("/data/proofDraft/data/claims") || path.equals("/data/proofDraft/data/declarations");
    }

    private static String unfence(String reply) throws IOException {
        String stripped = reply.strip();
        if (!stripped.startsWith("```")) return reply;
        int first = stripped.indexOf('\n'), last = stripped.lastIndexOf('\n');
        if (first < 0 || last <= first || !stripped.substring(last + 1).strip().equals("```")) throw new IOException();
        String label = stripped.substring(3, first).strip();
        if (!label.isEmpty() && !label.equalsIgnoreCase("json")) throw new IOException();
        return stripped.substring(first + 1, last);
    }

    private static String text(JsonNode node, int limit) throws IOException {
        if (!node.isTextual() || node.textValue().length() > limit || node.textValue().isBlank()) {
            throw new IOException("研究回复中的文字字段应为非空字符串，且不超过指定长度。");
        }
        return node.textValue();
    }

    // Inspect decoded keys and values, including escaped characters inside arrays and nested stage material.
    private static void check(JsonNode node) throws IOException {
        if (node.isObject()) {
            for (var field : node.properties()) {
                String name = checkedText(field.getKey());
                if (KEY.matcher(name.strip()).find() || name.equalsIgnoreCase("receipts")
                        || name.equalsIgnoreCase("receipt")) {
                    throw new IOException("研究回复含有凭据或回执字段，请只提供本步材料。");
                }
                check(field.getValue());
            }
        } else if (node.isArray()) {
            for (var item : node) check(item);
        } else if (node.isTextual()) {
            checkedText(node.textValue());
        } else if (node.isFloatingPointNumber() && Math.abs((long) node.decimalValue().scale()) > 1024) {
            throw new IOException("研究回复中的数值超出支持范围。");
        }
    }

    private static String checkedText(String value) throws IOException {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        if (UNSAFE.matcher(normalized).find()) throw new IOException("研究回复疑似包含凭据或隐藏字符，未采用。");
        return normalized;
    }

    /** Append the caller's live step and role requirements without interpreting their text as a format string. */
    public static String instruction(String dataFormat) {
        return """
                本轮只返回一个 JSON 对象，不加前言、围栏、注释或尾注。顶层恰有以下五个字段，字段不得重复。
                status 只能是 COMPLETE（本步任务已完成）、INCOMPLETE（仍有工作）、UNCLEAR（无法判断）、
                BLOCKED（受阻）或 COLLISION（与既有成果冲突）之一。只报告本轮实际情况。
                summary 用中文说明实际结论、限制与未完成事项，最多 %d 字。
                quote 从 summary 逐字复制支持该状态的连续原句，最多 %d 字。
                gaps 是未解决事项的字符串数组，最多 %d 条，每条最多 %d 字。确无缺口才填 []。
                data 是本步要求的 JSON 对象。不得虚构证据、提供本机回执或包含登录凭据。
                未完成也须交回本轮结果，是否通过由本机独立核验。
                本轮 data 的具体要求
                """.formatted(MAX_SUMMARY, MAX_QUOTE, MAX_GAPS, MAX_GAP) + dataFormat;
    }
}
