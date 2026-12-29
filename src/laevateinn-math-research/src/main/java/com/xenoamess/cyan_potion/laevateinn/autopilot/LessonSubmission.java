package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Checks the reply shape without consulting the manuscript, request or shared lesson book. */
final class LessonSubmission {
    static final List<String> NOTES = List.of("judgment", "discovery", "scope", "nextCheck");
    private static final String SHAPE = "data 须为 JSON 对象，只含 binding、anchor、judgment、discovery、scope、nextCheck 六个字符串字段。";
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final Pattern ENGLISH = Pattern.compile("[a-zA-Z]");
    private static final Pattern CHINESE = Pattern.compile("\\p{IsHan}");
    private static final Pattern LINE = Pattern.compile(
            "【(?:第([1-9][0-9]*+)版)?正文第([1-9][0-9]*+)(?:至([1-9][0-9]*+))?行】");

    private LessonSubmission() {}

    /** A zero line asks the stage to find a single match across the whole body. */
    record Anchor(int edition, int line, int lastLine, String quote) {
        Anchor(int edition, int line, String quote) { this(edition, line, line, quote); }
        Anchor(int line, String quote) { this(0, line, quote); }
        String lines(String separator) {
            return line == lastLine ? Integer.toString(line) : line + separator + lastLine;
        }
        @Override public String toString() { return "Anchor[local]"; }
    }

    static void validate(JsonNode data) throws IOException {
        checkedAnchor(data);
    }

    static Anchor checkedAnchor(JsonNode data) throws IOException {
        if (data == null || !data.isObject()) throw new IOException(SHAPE);
        var errors = new ArrayList<String>();
        for (var entry : data.properties()) {
            String key = entry.getKey();
            if (!key.equals("binding") && !key.equals("anchor") && !NOTES.contains(key)) {
                errors.add(SHAPE);
                break;
            }
        }
        check(data, "binding", "原样填写本轮经验绑定码", null, errors);
        check(data, "anchor", "摘录英文正文，重复时标明【正文第N行】，折行时标明【正文第N至M行】，或照录本轮列出的修订前摘句和定位", ENGLISH, errors);
        check(data, "judgment", "用中文说明当时的判断", CHINESE, errors);
        check(data, "discovery", "用中文说明实际发现或修正", CHINESE, errors);
        check(data, "scope", "用中文说明适用边界", CHINESE, errors);
        check(data, "nextCheck", "用中文说明下一篇的具体检查办法", CHINESE, errors);
        if (!errors.isEmpty()) throw new IOException(String.join("", errors));
        String text = data.get("anchor").textValue();
        if (!text.startsWith("【正文第") && !text.startsWith("【第")) return new Anchor(0, text);
        var prefix = LINE.matcher(text);
        if (prefix.lookingAt()) {
            try {
                int edition = prefix.group(1) == null ? 0 : Integer.parseInt(prefix.group(1));
                int first = Integer.parseInt(prefix.group(2));
                if (prefix.group(3) == null) return new Anchor(edition, first, text.substring(prefix.end()));
                int last = Integer.parseInt(prefix.group(3));
                if (last > first) return new Anchor(edition, first, last, text.substring(prefix.end()));
            } catch (NumberFormatException invalid) {
                // The input and the parser's exception can contain private text.
            }
        }
        throw new IOException("data.anchor 须用【正文第N行】或【正文第N至M行】，从 1 起算且 M 大于 N，紧接英文原文。旧稿照录本轮含版号的定位和摘句。");
    }

    static boolean singleLine(String value) {
        return value != null && !value.isBlank() && !CONTROL.matcher(value).find();
    }

    private static void check(JsonNode data, String field, String hint, Pattern language, List<String> errors) {
        String text = data.path(field).textValue();
        if (!singleLine(text)
                || language != null && !language.matcher(text).find()) {
            errors.add("data." + field + " 须为非空单行字符串，请" + hint + "。");
        }
    }
}
