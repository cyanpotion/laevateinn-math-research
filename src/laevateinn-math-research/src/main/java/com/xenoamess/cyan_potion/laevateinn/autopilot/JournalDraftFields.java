package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Source;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueFieldIssue;

import java.io.IOException;
import java.net.URI;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Unverified local journal drafts only. These fields confer no approval, reservation or workflow credit. */
final class JournalDraftFields {
    private static final String REJECTED = "选刊草案含异常字段或非公开资料，未采用。";
    private static final String TIERS = "请至少提交三条路线，分别列出冲刺、主投和备选。";
    private static final String EMPTY = "请至少提交一条有检索依据的路线。";
    private static final String FINDINGS = "请逐项核查各来源的条款并分别记录判断，不能整行照抄同一条结论。";
    private static final String STRING = "请填单行字符串，数字也要加双引号。";
    private static final String VISIBLE = "请删除不可见字符，重新输入单行文字。";
    private static final String PUBLIC_TEXT = "请只填公开的单行文字，删除私有信息、路径和链接。";
    private static final String SINGLE = "本栏只填一项，请去掉半角竖线。";
    private static final String COLUMNS = "请用三个半角竖线分成四栏「公开网址 | 条款定位与核查结果 | 核查日 | 有效至」。";
    private static final String PAGE = "第一栏请填公开的 HTTPS 或 HTTP 网页地址，去掉登录信息、私人路径和敏感参数。";
    private static final String FINDING = "第二栏请用单行文字写明公开条款的位置和核查结果，删除额外链接、路径和私人信息。";
    private static final String CHECKED = "第三栏核查日请按 YYYY-MM-DD 填写真实日期。";
    private static final String OLD_UNTIL = "第四栏有效至请按 YYYY-MM-DD 填写真实日期。";
    private static final String UNTIL = OLD_UNTIL + "来源未公布截止日时填「未注明」或留空。";
    private static final String ORDER = "第四栏有效至不能早于第三栏核查日，请重新核实有效期。";
    private static final List<String> SOURCE_HELP = List.of(COLUMNS, PAGE, FINDING, CHECKED, OLD_UNTIL, UNTIL, ORDER);
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    // Only these fixed labels may appear in a local notice. JournalStage still owns the actual route validation.
    private static final Pattern FIELD = Pattern.compile(JournalStage.ROW_PREFIX + "(.{1,16})未通过字段检查。");
    private static final Pattern HIDDEN = Pattern.compile(
            "[\\p{C}\\p{Zl}\\p{Zp}\\uFFFD\\u034F\\u115F\\u1160\\u2800\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}]");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)私钥"
            + "|(?:机构|单位|住址|地址|通讯作者|作者|署名|\\b(?:name|authors?|user(?:name)?|e-?mail|address|phone))\\s*[:=]"
            + "|(?:token|auth(?:orization)?|bearer|secret|passwd|password|credential|api[ _-]?key|cookie|"
            + "session(?:id)?|signature|private[ _-]?key)[\"']?\\s*[:=]"
            + "|(?<![a-z0-9])(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{6,}|eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+"
            + "|(?:file:|[a-z]:/|/(?:users|home|root|mnt|var|tmp|etc|private)/|(?:^|/|\\s)\\.\\.?/)");
    // Only the first column of a source may contain a URL. Never let a second link bypass publicPage.
    private static final Pattern LOCATION = Pattern.compile(
            "(?i)://|(?:^|[\\s(\\[:=])~?/|(?:mailto|data|javascript):|%[a-f0-9]{2}"
            + "|(?:^|[\\s(\\[:=])(?:\\.git|\\.codex|\\.laevateinn|researches|manuscript|private|profiles?)/");
    // A public heading may separate words with a spaced slash, as in "Aims / Scope".
    private static final Pattern HEADING_SEPARATOR = Pattern.compile(
            "(?<=[\\p{L}0-9] )/(?= [\\p{L}0-9]+(?: |$|[,。、;]|:[ \\p{IsHan}]))");

    private JournalDraftFields() {}

    static boolean isDiagnostic(String detail) {
        if (detail == null) return false;
        if (JournalStage.isFieldWarning(detail) || TIERS.equals(detail) || EMPTY.equals(detail) || FINDINGS.equals(detail)) return true;
        var match = FIELD.matcher(detail);
        if (!match.lookingAt() || !known(match.group(1))) return false;
        String key = match.group(1);
        String help = detail.substring(match.end());
        // Old receipts end at the field name and rejection. Never accept an arbitrary suffix.
        if (help.isEmpty() || STRING.equals(help) || VISIBLE.equals(help)) return true;
        return JournalStage.SOURCES.contains(key) ? SOURCE_HELP.contains(help)
                : PUBLIC_TEXT.equals(help) || SINGLE.equals(help) || help.equals(fieldHelp(key));
    }

    private static boolean known(String key) {
        return JournalStage.ROUTE_KEYS.contains(key);
    }

    private static String fieldHelp(String key) {
        return switch (key) {
            case "期刊", "路线", "分区" -> "请只填公开的简短标签，网址和依据另填来源栏。";
            case "别名" -> "多个别名用半角竖线分隔，不能留空项。";
            case "ISSN" -> "请填八位刊号，第四位后可加短横线，末位可为 X。多项用半角竖线分隔，不能留空项。";
            // An empty value selects the fixed format instruction without passing model text.
            default -> JournalSubmission.correction(key, "", "");
        };
    }

    private static String diagnostic(int index, String key, JsonNode original) {
        return diagnostic(index, key, original, null);
    }

    private static String diagnostic(int index, String key, JsonNode original, String help) {
        if (index < 0 || !known(key)) return REJECTED;
        String prefix = "第 " + (index + 1) + " 条的" + key;
        if (original.isTextual()) {
            var issue = VenueFieldIssue.detect(original.textValue());
            if (issue.isPresent()) return prefix + "含" + issue.get().label() + "。";
            if (HIDDEN.matcher(original.textValue()).find()) help = VISIBLE;
        } else if (!original.isMissingNode()) help = STRING;
        if (help == null) help = JournalStage.SOURCES.contains(key) ? COLUMNS : fieldHelp(key);
        return prefix + "未通过字段检查。" + help;
    }

    // A malformed route may have been rejected before the per-field cleanup below. Locate only
    // unambiguous template errors. Never expose an extra key, a raw value or a parser exception.
    private static String structuralDiagnostic(JsonNode data) {
        if (data == null || !data.isObject() || data.size() != 1) return REJECTED;
        var rows = data.path("routes");
        if (!rows.isArray() || rows.isEmpty()) return EMPTY;
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (!row.isObject()) return REJECTED;
            for (var field : row.properties()) {
                if (!known(field.getKey())) return REJECTED;
                if (!field.getValue().isTextual()) {
                    return diagnostic(i, field.getKey(), field.getValue());
                }
            }
            for (var key : JournalStage.FIELDS) {
                if (!JournalStage.DEFERRED.contains(key) && row.path(key).asText().isBlank()) return diagnostic(i, key, row.path(key));
            }
            var findings = new HashSet<String>();
            for (var key : JournalStage.SOURCES) {
                if (JournalStage.DEFERRED.contains(key) && row.path(key).asText().isBlank()) continue;
                var parts = row.path(key).asText().split("\\|", -1);
                if (parts.length != 4) return diagnostic(i, key, row.path(key));
                if (parts[1].isBlank()) return diagnostic(i, key, row.path(key), FINDING);
                findings.add(parts[1].strip());
            }
            if (findings.size() == 1) return FINDINGS;
            for (var key : List.of("期刊", "路线", "分区")) {
                try {
                    VenueAutomation.publicLabel(row.path(key).asText().strip());
                } catch (IOException invalid) {
                    return diagnostic(i, key, row.path(key));
                }
            }
            if (!List.of("主投", "冲刺", "备选").contains(row.path("级别").asText().strip())) {
                return diagnostic(i, "级别", row.path("级别"));
            }
        }
        return REJECTED;
    }

    static ObjectNode clean(JsonNode data) throws IOException {
        int index = -1;
        String key = null;
        try {
            var routes = JournalStage.routes(data, null);
            var result = JsonNodeFactory.instance.objectNode();
            var rows = result.putArray("routes");
            for (index = 0; index < routes.size(); index++) {
                var row = rows.addObject();
                for (var field : routes.get(index).entrySet()) {
                    key = field.getKey();
                    // Check the original before strip() can erase a terminal control character.
                    require(!HIDDEN.matcher(data.get("routes").get(index).get(key).textValue()).find());
                    String value = field.getValue();
                    if (JournalStage.SOURCES.contains(key)) value = source(value);
                    else checkField(key, value, routes.get(index).get("费用"));
                    row.put(key, value);
                }
            }
            return result;
        } catch (IOException | RuntimeException invalid) {
            // Date and URI diagnostics can quote the model's input.
            throw new IOException(index < 0 || key == null ? structuralDiagnostic(data)
                    : diagnostic(index, key, data.path("routes").path(index).path(key),
                            invalid instanceof FieldFailure failure ? failure.help : null));
        }
    }

    private static final class FieldFailure extends IOException {
        final String help;

        FieldFailure(String help) { this.help = help; }
    }

    private static String source(String value) throws IOException {
        String[] parts = value.split("\\|", -1);
        String help = PAGE;
        try {
            String address = parts[0].strip();
            String page = ResponsesClient.publicPage(address).orElseThrow(IOException::new);
            URI original = URI.create(address);
            checkPrivate(original.getPath());
            if (original.getQuery() != null) checkPrivate(original.getQuery());
            if (original.getFragment() != null) checkPrivate(original.getFragment());
            help = FINDING;
            String finding = parts[1].strip();
            checkText(finding, true);
            // An old draft remains readable. Only the formal survey can determine current validity.
            help = CHECKED;
            String day = parts[2].strip();
            require(DATE.matcher(day).matches());
            LocalDate checked = LocalDate.parse(day);
            help = UNTIL;
            String expiry = parts[3].strip();
            LocalDate until = Source.parseValidThrough(expiry);
            require(until == null || DATE.matcher(expiry).matches());
            help = ORDER;
            require(until == null || !until.isBefore(checked));
            return String.join(" | ", page, finding, day, expiry.isEmpty() ? "未注明" : expiry);
        } catch (IOException | RuntimeException invalid) {
            throw new FieldFailure(help);
        }
    }

    private static void checkField(String key, String value, String fee) throws IOException {
        // routes() has already validated public labels, including journal punctuation and route separators.
        if (key.equals("期刊") || key.equals("路线") || key.equals("分区")) {
            OutboundMaterial.check(checkPrivate(value), true);
            return;
        }
        try {
            checkText(value, false);
        } catch (IOException invalid) {
            throw new FieldFailure(PUBLIC_TEXT);
        }
        // Historical drafts permit duplicate aliases, but only display conventionally formatted ISSNs.
        if (key.equals("别名") || key.equals("ISSN")) {
            if (value.isEmpty()) return;
            for (String item : value.split("\\|", -1)) {
                require(!item.isBlank());
                if (key.equals("ISSN")) require(item.strip().matches("[0-9]{4}-?[0-9]{3}[0-9Xx]"));
            }
        } else {
            if (value.contains("|")) throw new FieldFailure(SINGLE);
            require(JournalSubmission.correction(key, value, fee) == null);
        }
    }

    private static void checkText(String value, boolean finding) throws IOException {
        String text = checkPrivate(value);
        String location = finding ? HEADING_SEPARATOR.matcher(text).replaceAll(" ") : text;
        require((value.isEmpty() || !text.isBlank()) && !LOCATION.matcher(location).find());
        OutboundMaterial.check(text, true);
    }

    private static String checkPrivate(String value) throws IOException {
        String text = Normalizer.normalize(value, Normalizer.Form.NFKC);
        require(!HIDDEN.matcher(text).find() && !PRIVATE.matcher(text).find() && VenueFieldIssue.detect(text).isEmpty());
        return text;
    }

    private static void require(boolean condition) throws IOException {
        if (!condition) throw new IOException();
    }
}
