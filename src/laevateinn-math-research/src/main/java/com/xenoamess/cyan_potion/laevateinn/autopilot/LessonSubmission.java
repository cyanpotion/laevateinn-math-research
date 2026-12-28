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

    private LessonSubmission() {}

    static void validate(JsonNode data) throws IOException {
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
        check(data, "anchor", "摘录当前英文正文同一行中唯一出现的连续原文", ENGLISH, errors);
        check(data, "judgment", "用中文说明当时的判断", CHINESE, errors);
        check(data, "discovery", "用中文说明实际发现或修正", CHINESE, errors);
        check(data, "scope", "用中文说明适用边界", CHINESE, errors);
        check(data, "nextCheck", "用中文说明下一篇的具体检查办法", CHINESE, errors);
        if (!errors.isEmpty()) throw new IOException(String.join("", errors));
    }

    private static void check(JsonNode data, String field, String hint, Pattern language, List<String> errors) {
        String text = data.path(field).textValue();
        if (text == null || text.isBlank() || CONTROL.matcher(text).find()
                || language != null && !language.matcher(text).find()) {
            errors.add("data." + field + " 须为非空单行字符串，请" + hint + "。");
        }
    }
}
