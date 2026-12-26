package com.xenoamess.cyan_potion.laevateinn.ideas;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exact native fields. A pasted line cannot silently change the kind of record being created. */
record IdeaForm(Map<String, String> fields) {
    static final class Invalid extends IOException {
        private static final long serialVersionUID = 1L;
        Invalid(String message) { super(message); }
    }

    String get(String key) { return fields.getOrDefault(key, ""); }

    static IdeaForm parse(String text, String ticket) throws Invalid {
        if (text == null || text.length() > 64_000) throw new Invalid("请使用简短的猜想簿表单。");
        var values = new HashMap<String, String>();
        for (String line : text.lines().toList()) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int index = line.indexOf('=');
            if (index <= 0) throw new Invalid("每项写一行，用等号分开名称和内容。");
            String key = line.substring(0, index).strip();
            String value = line.substring(index + 1).strip();
            if (value.length() > 1000 || IdeaDesk.PRIVATE.matcher(value).find()) {
                throw new Invalid("每项请控制在 1000 字内，不要填写本机路径、联系方式或凭据。");
            }
            if (values.putIfAbsent(key, value) != null) throw new Invalid("表单有重复项目，请核对后重试。");
        }
        if (!ticket.equals(values.remove("版签"))) throw new Invalid("版签与当前稿件不符，请重新打开猜想簿。");
        values.values().removeIf(String::isEmpty);
        var form = new IdeaForm(values);
        String op = form.get("操作");
        var required = switch (op) {
            case "猜想" -> form.get("猜想号").isEmpty() ? List.of("陈述", "条件") : List.of("陈述", "条件", "猜想号", "理由");
            case "反例" -> List.of("猜想号", "对象", "假设核对", "违反结论", "复验");
            case "实验" -> List.of("猜想号", "范围", "检查数", "枚举或种子", "程序", "输出");
            case "复核" -> List.of("猜想号", "证据号", "决定", "理由");
            case "回顾" -> List.of("猜想号");
            default -> throw new Invalid("请在操作栏选择猜想、反例、实验、复核或回顾。");
        };
        for (var key : required) if (form.get(key).isEmpty()) throw new Invalid("请补全「" + key + "」。");
        for (var key : values.keySet()) {
            if (required.contains(key) || key.equals("操作")) continue;
            if (op.equals("回顾") && key.equals("回顾页")) {
                if (!form.get(key).matches("[1-9][0-9]{0,6}")) throw new Invalid("回顾页请填写正整数。");
                continue;
            }
            if (!op.equals("猜想") || !Set.of("动机", "卡点").contains(key)) {
                throw new Invalid("一次只填一组，请清空本次操作以外的字段。");
            }
        }
        if (op.equals("实验") && !form.get("检查数").matches("[1-9][0-9]{0,17}")) {
            throw new Invalid("检查数请填写实际检查的对象个数，限 18 位以内的正整数。");
        }
        return form;
    }
}
