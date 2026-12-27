package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueFieldIssue;

import java.io.IOException;
import java.net.URI;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.regex.Pattern;

/** Unverified local journal drafts only. These fields confer no approval, reservation or workflow credit. */
final class JournalDraftFields {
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

    private JournalDraftFields() {}

    static ObjectNode clean(JsonNode data) throws IOException {
        try {
            var routes = JournalStage.routes(data, null);
            var result = JsonNodeFactory.instance.objectNode();
            var rows = result.putArray("routes");
            for (int i = 0; i < routes.size(); i++) {
                var row = rows.addObject();
                for (var field : routes.get(i).entrySet()) {
                    String key = field.getKey();
                    // Check the original before strip() can erase a terminal control character.
                    require(!HIDDEN.matcher(data.get("routes").get(i).get(key).textValue()).find());
                    String value = field.getValue();
                    if (JournalStage.SOURCES.contains(key)) value = source(value);
                    else checkField(key, value);
                    require(value.length() <= 1_024);
                    row.put(key, value);
                }
            }
            return result;
        } catch (IOException | RuntimeException invalid) {
            // Date and URI diagnostics can quote the model's input.
            throw new IOException("选刊草案含异常字段或非公开资料，未采用。");
        }
    }

    private static String source(String value) throws IOException {
        String[] parts = value.split("\\|", -1);
        String address = parts[0].strip();
        String page = ResponsesClient.publicPage(address).orElseThrow(IOException::new);
        URI original = URI.create(address);
        checkPrivate(original.getPath());
        if (original.getQuery() != null) checkPrivate(original.getQuery());
        if (original.getFragment() != null) checkPrivate(original.getFragment());
        String finding = parts[1].strip();
        checkText(finding);
        // An old draft remains readable. Only the formal survey can determine current validity.
        LocalDate checked = date(parts[2].strip());
        LocalDate until = date(parts[3].strip());
        require(!until.isBefore(checked));
        return String.join(" | ", page, finding, checked.toString(), until.toString());
    }

    private static LocalDate date(String value) throws IOException {
        require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"));
        return LocalDate.parse(value);
    }

    private static void checkField(String key, String value) throws IOException {
        // routes() has already validated public labels, including journal punctuation and route separators.
        if (key.equals("期刊") || key.equals("路线") || key.equals("分区")) {
            OutboundMaterial.check(checkPrivate(value), true);
            return;
        }
        checkText(value);
        require(switch (key) {
            case "匹配", "开放获取" -> value.matches("是|否");
            case "AI研究", "AI写作", "AI披露", "AI署名", "AI代投" -> value.matches("允许|禁止|要求|未知");
            case "冷却适用" -> value.matches("是|否|未知");
            case "名额", "冷却天数" -> value.matches("[0-9]{1,9}|未知");
            case "费用" -> value.matches("[0-9]{1,12}(\\.[0-9]{1,4})?|未知");
            case "币种" -> value.matches("[a-zA-Z]{3}");
            case "本稿录用区间" -> {
                if (value.equals("无法估计")) yield true;
                require(value.matches("[0-9]{1,3}-[0-9]{1,3}"));
                String[] bounds = value.split("-");
                int high = Integer.parseInt(bounds[1]);
                yield Integer.parseInt(bounds[0]) <= high && high <= 100;
            }
            case "别名", "ISSN" -> {
                if (!value.isEmpty()) {
                    for (String item : value.split("\\|", -1)) {
                        require(!item.isBlank());
                        if (key.equals("ISSN")) require(item.strip().matches("[0-9]{4}-?[0-9]{3}[0-9Xx]"));
                    }
                }
                yield true;
            }
            default -> !value.contains("|");
        });
    }

    private static void checkText(String value) throws IOException {
        String text = checkPrivate(value);
        require((value.isEmpty() || !text.isBlank()) && !LOCATION.matcher(text).find());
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
