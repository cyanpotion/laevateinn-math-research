package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.core.io.JsonEOFException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One untrusted proposal from either role. Only local stage checks can issue receipts. */
public record StageReply(StepReport.Meaning meaning, String summary, String quote, List<String> gaps, JsonNode data) {
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(Integer.MAX_VALUE).maxNameLength(Integer.MAX_VALUE).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
    // Relax only the model envelope. The decoded strings still pass the control-character checks.
    private static final ObjectReader PROPOSAL = JSON.reader().withFeatures(
            JsonReadFeature.ALLOW_UNQUOTED_FIELD_NAMES, JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS);
    private static final List<String> FIELDS = List.of("status", "summary", "quote", "gaps", "data");
    private static final Set<String> DATA_FIELDS = Set.of("body", "title", "replacement", "claims",
            "declarations", "statement", "proof", "proofDraft", "proofBatch", "items", "issues", "data");

    /** A correction that can be sent to the same role without exposing the rejected response. */
    public static final class Invalid extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;

        final List<String> missing;

        Invalid(String correction) { this(correction, List.of()); }

        private Invalid(String correction, List<String> missing) {
            super(correction);
            this.missing = missing;
        }
    }

    private static final String CREDENTIAL = "(?:(?:access|refresh|id|auth|session|bearer)[ _-]?)?token"
            + "|api[ _-]?key|authorization|cookie|password|passwd|(?:client[ _-]?)?secret|private[ _-]?key"
            + "|密码|口令|令牌|密钥|私钥|凭据";
    private static final Pattern KEY = Pattern.compile("(?i)(?:^|[_. -])(?:" + CREDENTIAL + ")$");
    private static final Pattern HIDDEN = Pattern.compile("[\\p{Cs}\\p{Cf}\\p{Cc}&&[^\\t\\r\\n]]");
    private static final Pattern ESCAPE = Pattern.compile("\\\\(u[0-9a-fA-F]{4}|[\"\\\\/bfnrt])");
    private static final Pattern NESTED_UNICODE = Pattern.compile("\\\\u[0-9a-fA-F]{4}");
    private static final Pattern REPAIR_LINK = Pattern.compile("(?i)https?://[^\\s\"<>]++");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)(?:^|[^a-z0-9])(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{6,}"
            + "|(?<![\\w-])eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"
            + "|\\bbearer\\s+[a-z0-9_./+=-]{6,}|https?://[^\\s/?#@]+@"
            + "|(?<![a-z0-9])(?:" + CREDENTIAL + ")[\"']?\\s*[:=]");

    public StageReply {
        gaps = List.copyOf(gaps);
        data = data.deepCopy();
    }

    @Override public JsonNode data() { return data.deepCopy(); }

    // Forward only checked envelope fields. Additional, unrecognized model output stays local.
    String reviewConclusion() {
        var result = JSON.createObjectNode();
        result.put("status", meaning.name()).put("summary", summary).put("quote", quote);
        var pending = result.putArray("gaps");
        gaps.forEach(pending::add);
        return result.toString();
    }

    @Override public String toString() { return "StageReply[meaning=" + meaning + ", gaps=" + gaps.size() + "]"; }

    /** Every research step and both roles use the same envelope. Local stage checks decide what data means. */
    public static StageReply parse(String reply, int step, boolean independent) throws Invalid {
        return parse(reply);
    }

    /** Parse one complete answer without recovering fragments or combining different replies. */
    public static StageReply parse(String reply) throws Invalid {
        var root = envelope(reply);
        var missing = FIELDS.stream().filter(field -> !root.has(field)).toList();
        if (!missing.isEmpty()) {
            // A data fragment alone contains no reported judgment to preserve.
            throw new Invalid("顶层缺少 " + String.join("、", missing) + "，请补齐后重交。",
                    root.has("summary") || root.has("status") ? missing : List.of());
        }
        StepReport.Meaning meaning;
        try {
            meaning = StepReport.Meaning.valueOf(text(root.get("status"), "status").strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new Invalid("status 只能填 COMPLETE、INCOMPLETE、UNCLEAR、BLOCKED 或 COLLISION。");
        }
        String summary = text(root.get("summary"), "summary");
        String quote = text(root.get("quote"), "quote");
        if (summary.codePoints().noneMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) {
            throw new Invalid("summary 缺少中文，请用中文说明本轮实际结论和未完成事项。");
        }
        if (!summary.contains(quote)) quote = quote.strip();
        if (!summary.contains(quote)) {
            throw new Invalid("quote 与 summary 不一致，请从 summary 逐字复制支持 status 的连续原句。");
        }
        if (quote.codePoints().noneMatch(Character::isLetter)) {
            throw new Invalid("quote 缺少实质文字，请摘录支持 status 的原句。");
        }
        var gaps = new ArrayList<String>();
        JsonNode unresolved = root.get("gaps");
        if (unresolved.isTextual()) gaps.add(text(unresolved, "gaps"));
        else if (unresolved.isArray()) {
            for (var item : unresolved) gaps.add(text(item, "gaps 第 " + (gaps.size() + 1) + " 项"));
        } else throw new Invalid("gaps 应填未解决事项的字符串数组，确无缺口才填 []。");
        if (!root.get("data").isObject()) {
            throw new Invalid("data 必须是本步要求的 JSON 对象，请直接填写对象，勿写成字符串或数组。");
        }
        return new StageReply(meaning, summary, quote, gaps, root.get("data"));
    }

    private static String label(String name) {
        String canonical = Normalizer.normalize(name, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
        return FIELDS.contains(canonical) ? canonical : name;
    }

    private static boolean encodedObject(JsonNode node) {
        return node.isTextual() && node.textValue().stripLeading().startsWith("{");
    }

    // Only the five known top-level labels have aliases. Never normalize manuscript text or stage data.
    private static ObjectNode envelope(String reply) throws Invalid {
        if (reply == null || reply.isBlank()) throw new Invalid("回复为空，请提交一个完整的 JSON 对象。");
        var root = checkedDocument(unfence(reply), PROPOSAL);
        if (encodedObject(root)) root = checkedDocument(root.textValue(), PROPOSAL);
        if (!root.isObject()) {
            throw new Invalid("JSON 顶层必须是一个对象，包含 status、summary、quote、gaps 和 data。");
        }
        var result = JSON.createObjectNode();
        for (var field : root.properties()) {
            String key = label(field.getKey());
            if (result.has(key)) throw new Invalid("顶层 " + key + " 有重复写法，请只保留一份明确的值。");
            var value = field.getValue();
            if (key.equals("data") && encodedObject(value)) value = checkedDocument(value.textValue(), PROPOSAL);
            result.set(key, value);
        }
        return result;
    }

    // Called only for a correction from the same role and request. A complete resubmission stands alone.
    static String supplement(String previous, String correction) throws Invalid {
        var additions = envelope(correction);
        if (FIELDS.stream().allMatch(additions::has)) return correction;
        if (additions.isEmpty()) throw new Invalid("未补交任何缺少的字段。");
        var original = envelope(previous);
        for (var field : additions.properties()) {
            if (!FIELDS.contains(field.getKey()) || original.has(field.getKey())) {
                throw new Invalid("补交内容包含已有或未要求的字段。");
            }
        }
        return original.setAll(additions).toString();
    }

    // Honor an explicit stop even when some other field required repair.
    static boolean requestedHold(String reply) {
        try {
            var status = envelope(reply).path("status").textValue();
            if (status == null) return false;
            return "BLOCKED".equalsIgnoreCase(status.strip()) || "COLLISION".equalsIgnoreCase(status.strip());
        } catch (Invalid malformed) {
            return false;
        }
    }

    static JsonNode checkedDocument(String body) throws Invalid {
        return checkedDocument(body, JSON.reader());
    }

    private static JsonNode checkedDocument(String body, ObjectReader reader) throws Invalid {
        JsonNode root;
        try {
            root = reader.readTree(body);
        } catch (JsonProcessingException malformed) {
            throw syntax(malformed);
        } catch (RuntimeException invalid) {
            throw new Invalid("JSON 无法解析，请检查字段类型和数值，重新提交完整对象。");
        }
        if (root == null || root.isMissingNode()) throw new Invalid("缺少 JSON 内容。");
        check(root);
        return root;
    }

    // Jackson messages may quote credentials, arbitrary field names or parts of the manuscript.
    // Only the category and numeric location may leave the parser.
    static Invalid syntax(JsonProcessingException error) {
        var location = error.getLocation();
        String where = location == null || location.getLineNr() < 1 ? "JSON "
                : "JSON 第 " + location.getLineNr() + " 行第 " + location.getColumnNr() + " 列附近";
        String message = String.valueOf(error.getOriginalMessage());
        if (error instanceof JsonEOFException) return new Invalid(where + "内容未写完，请补齐引号和括号后重交完整对象。");
        if (error instanceof StreamConstraintsException) {
            return new Invalid(where + (message.startsWith("Document nesting depth")
                    ? "嵌套过深，请减少对象和数组的嵌套层级。" : "数值表示超出解析范围，请检查数值及指数。"));
        }
        if (message.startsWith("Duplicate field")) return new Invalid(where + "字段名重复，同一对象内每个字段只能出现一次。");
        if (message.startsWith("Trailing token")) return new Invalid(where + "有多余内容，请只返回一个 JSON 对象。");
        if (message.startsWith("Unrecognized character escape") || message.startsWith("Illegal unquoted character")) {
            return new Invalid(where + "字符串转义无效，请将反斜杠写成双反斜杠，换行写成 \\n。");
        }
        return new Invalid(where + "语法错误，请检查双引号、逗号、冒号和括号，并删除对象前后的说明。");
    }

    private static String unfence(String reply) throws Invalid {
        String stripped = reply.strip();
        if (stripped.startsWith("\ufeff")) stripped = stripped.substring(1).stripLeading();
        if (!stripped.startsWith("```")) return stripped;
        int first = stripped.indexOf('\n'), last = stripped.lastIndexOf('\n');
        if (first < 0 || last <= first || !stripped.substring(last + 1).strip().equals("```")) {
            throw new Invalid("JSON 代码围栏未正确闭合或末尾有多余内容，请只提交一个完整对象。");
        }
        String label = stripped.substring(3, first).strip();
        if (!label.isEmpty() && !label.equalsIgnoreCase("json")) {
            throw new Invalid("代码围栏的语言应为 json 或留空。");
        }
        return stripped.substring(first + 1, last);
    }

    private static String text(JsonNode node, String field) throws Invalid {
        if (!node.isTextual()) throw new Invalid(field + " 必须是字符串。");
        if (node.textValue().isBlank()) throw new Invalid(field + " 不能为空，请填写实际内容。");
        return node.textValue();
    }

    // Use known schema labels and one-based positions. Never interpolate a model-provided key.
    private static void check(JsonNode node) throws Invalid {
        int position = 0;
        if (node.isObject()) {
            for (var field : node.properties()) {
                position++;
                try {
                    String name = checkedText(field.getKey()).strip();
                    if (KEY.matcher(name).find()) throw new Invalid("含凭据字段，请移除登录或认证信息。");
                    if (name.equalsIgnoreCase("receipts") || name.equalsIgnoreCase("receipt")) {
                        throw new Invalid("含本机回执字段，请移除回执，只交本轮材料。");
                    }
                    check(field.getValue());
                } catch (Invalid invalid) {
                    String key = field.getKey();
                    String label = FIELDS.contains(key) || DATA_FIELDS.contains(key) ? key : "第 " + position + " 个字段";
                    throw new Invalid(label + " " + invalid.getMessage());
                }
            }
        } else if (node.isArray()) {
            for (var item : node) {
                position++;
                try {
                    check(item);
                } catch (Invalid invalid) {
                    throw new Invalid("第 " + position + " 项 " + invalid.getMessage());
                }
            }
        } else if (node.isTextual()) {
            checkedText(node.textValue());
        } else if (node.isFloatingPointNumber() && Math.abs((long) node.decimalValue().scale()) > 1024) {
            throw new Invalid("数值指数或小数位数超出支持范围，请检查数值表示。");
        }
    }

    static String checkedText(String value) throws Invalid {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        if (HIDDEN.matcher(normalized).find()) throw new Invalid("含隐藏字符或无效控制字符，请移除后重交。");
        if (UNSAFE.matcher(normalized).find()) throw new Invalid("疑似包含凭据，请移除登录或认证信息后重交。");
        return normalized;
    }

    /** A broken envelope may still contain escaped credentials. Inspect a decoded copy for replay only. */
    static void checkForRepair(String previous) throws Invalid {
        inspectForRepair(previous);
        // A serialized envelope or data object has its own string escapes. Inspect these even if the
        // inner JSON is malformed. Do not unescape ordinary manuscript strings a second time.
        if (!previous.contains("\\\\") && !previous.contains("\\\"") && !previous.contains("\\u")) return;
        try {
            var root = PROPOSAL.readTree(unfence(previous));
            if (encodedObject(root)) {
                inspectForRepair(root.textValue());
                root = PROPOSAL.readTree(root.textValue());
            }
            for (var field : root.properties()) {
                if (label(field.getKey()).equals("data") && encodedObject(field.getValue())) {
                    inspectForRepair(field.getValue().textValue());
                }
            }
        } catch (JsonProcessingException malformed) {
            // The raw scan above also covers replies which cannot be parsed.
        } catch (RuntimeException unsafe) {
            throw new Invalid("无法安全核对上轮内容。");
        }
    }

    private static void inspectForRepair(String previous) throws Invalid {
        String raw = checkedText(previous);
        // Inspect escapes even after a syntax error. A JSON parser would stop at the first broken field.
        // A plain TeX answer can itself be the format error. Outside a JSON string,
        // \frac and \begin are commands, not form feed and backspace. Inspect all
        // Unicode escapes and ordinary separators even in malformed envelopes.
        boolean quoted = false;
        int cursor = 0;
        Matcher match = ESCAPE.matcher(raw);
        var inspected = new StringBuilder(raw.length());
        while (match.find()) {
            for (int i = cursor; i < match.start(); i++) {
                if (raw.charAt(i) == '"') quoted = !quoted;
            }
            cursor = match.end();
            String escape = match.group(1);
            if (!quoted && (escape.equals("f") || escape.equals("b"))
                    && cursor < raw.length() && Character.isLetter(raw.charAt(cursor))) continue;
            if (!quoted && (texCommand(raw, match.start(), "\\to")
                    || texCommand(raw, match.start(), "\\rightarrow"))) continue;
            match.appendReplacement(inspected, Matcher.quoteReplacement(switch (escape.charAt(0)) {
                case 'u' -> Character.toString(Integer.parseInt(escape, 1, 5, 16));
                case 'b' -> "\b";
                case 'f' -> "\f";
                case 'n' -> "\n";
                case 'r' -> "\r";
                case 't' -> "\t";
                default -> escape;
            }));
        }
        String decoded = match.appendTail(inspected).toString();
        if (NESTED_UNICODE.matcher(decoded).find()) throw new Invalid("含多层转义，请直接填写原文。");
        checkedText(decoded);
        // The draft itself can repeat a rejected sourceUrls entry. Replaying a correction sends the
        // original bytes, so removing a private parameter only from the tool receipt is insufficient.
        var links = REPAIR_LINK.matcher(decoded);
        while (links.find()) {
            String link = links.group();
            if (!link.contains("?") && !link.contains("#")) continue;
            int end = link.length();
            while (end > 0 && ".,;:)]}，。；）".indexOf(link.charAt(end - 1)) >= 0) end--;
            if (ResponsesClient.exactPublicPage(link.substring(0, end)).isEmpty())
                throw new Invalid("上轮答复含无法确认可公开的网址参数或定位，已隐藏原文。");
        }
        try {
            // An opening JSON quote can conceal a local path or author label from a line-anchored check.
            OutboundMaterial.check(decoded.replace('"', '\n'), true);
        } catch (IOException privateData) {
            throw new Invalid("上轮内容未通过匿名材料检查。");
        }
    }

    private static boolean texCommand(String text, int start, String command) {
        int end = start + command.length();
        return text.startsWith(command, start)
                && (end == text.length() || !Character.isLetter(text.charAt(end)));
    }

    /** Append the caller's live step and role requirements without interpreting their text as a format string. */
    public static String instruction(String dataFormat) {
        return """
                最终答复只返回一个 JSON 对象，不加前言、围栏、注释或尾注。顶层包含以下五个字段，字段不得重复。
                status 只能是 COMPLETE（本步任务已完成）、INCOMPLETE（仍有工作）、UNCLEAR（无法判断）、
                BLOCKED（受阻）或 COLLISION（与既有成果冲突）之一。只报告本轮实际情况。
                summary 用中文说明实际结论、限制与未完成事项。
                quote 从 summary 逐字复制支持该状态的连续原句。
                gaps 是未解决事项的字符串数组。确无缺口才填 []。
                data 是本步要求的 JSON 对象。不得虚构证据、提供本机回执或包含登录凭据。
                未完成也须交回本轮结果，是否通过由本机独立核验。
                本轮 data 的具体要求
                """ + dataFormat;
    }
}
