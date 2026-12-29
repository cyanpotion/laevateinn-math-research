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

    // Both views have fewer pages than entries. Oversized positive numbers should get the
    // same page-count hint as any other request past the last page.
    int page(String key) {
        String value = get(key);
        if (value.isEmpty()) return 1;
        long page = 0;
        for (int i = 0; i < value.length(); i++) {
            page = page * 10 + value.charAt(i) - '0';
            if (page >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return (int) page;
    }

    static IdeaForm parse(String text, String ticket) throws Invalid {
        if (text == null) throw new Invalid("请填写猜想簿表单。");
        var values = new HashMap<String, String>();
        for (var lines = text.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int index = line.indexOf('=');
            if (index <= 0) throw new Invalid("每项写一行，用等号分开名称和内容。");
            String key = line.substring(0, index).strip();
            // String.lines() leaves Unicode line and paragraph separators inside a pasted field.
            if ((key.equals("选题标题") || key.equals("研究问题"))
                    && (line.indexOf('\u2028') >= 0 || line.indexOf('\u2029') >= 0)) {
                throw new Invalid("选题标题和研究问题各写一行，请移除内容中的换行符。");
            }
            String value = line.substring(index + 1).strip();
            if (IdeaDesk.PRIVATE.matcher(value).find()) {
                throw new Invalid("每项只写一行，不要填写本机路径、联系方式、不可见字符或凭据。");
            }
            if (values.putIfAbsent(key, value) != null) throw new Invalid("表单有重复项目，请核对后重试。");
        }
        if (!ticket.equals(values.remove("版签"))) throw new Invalid("版签与当前稿件不符，请重新打开猜想簿。");
        values.values().removeIf(String::isEmpty);
        var form = new IdeaForm(values);
        String op = form.get("操作");
        var required = switch (op) {
            case "猜想" -> form.get("猜想号").isEmpty() ? List.of("陈述", "条件") : List.of("陈述", "条件", "猜想号", "理由");
            case "证明" -> List.of("猜想号", "证明正文", "假设核对", "依赖核对");
            case "前作" -> List.of("猜想号", "原作者", "文献", "出处版本", "原文定位", "覆盖关系", "前作结论");
            case "反例" -> List.of("猜想号", "对象", "假设核对", "违反结论", "复验");
            case "实验" -> List.of("猜想号", "范围", "检查数", "枚举或种子", "程序", "输出");
            case "复核" -> List.of("猜想号", "证据号", "决定", "理由", "复核签");
            case "回顾" -> List.of("猜想号");
            case "放入思维池" -> List.of("猜想号", "选题标题", "研究问题", "确认转入");
            case "检索" -> List.<String>of();
            default -> throw new Invalid("请在操作栏选择猜想、证明、反例、实验、前作、复核、回顾、检索或放入思维池。");
        };
        for (var key : required) if (form.get(key).isEmpty()) throw new Invalid("请补全「" + key + "」。");
        for (var key : values.keySet()) {
            if (required.contains(key) || key.equals("操作") || key.equals("复核签")) continue;
            if (op.equals("检索") && Set.of("关键词", "猜想号", "状态筛选").contains(key)) continue;
            if ((op.equals("回顾") && key.equals("回顾页")) || (op.equals("检索") && key.equals("检索页"))) {
                if (!form.get(key).matches("[1-9][0-9]*+")) throw new Invalid(key + "请填写正整数。");
                continue;
            }
            if (!op.equals("猜想") || !Set.of("动机", "卡点").contains(key)) {
                throw new Invalid("一次只填一组，请清空本次操作以外的字段。");
            }
        }
        if (op.equals("放入思维池") && !form.get("确认转入").equals("是")) {
            throw new Invalid("只有确认转入填「是」才会新增待评题目。");
        }
        if (op.equals("实验")) {
            String count = form.get("检查数");
            String max = Long.toString(Long.MAX_VALUE);
            if (count.length() > max.length() || count.length() == max.length() && count.compareTo(max) > 0
                    || !count.matches("[1-9][0-9]*+")) {
                throw new Invalid("检查数请填写实际检查的对象个数，须为不超过 " + max + " 的正整数。");
            }
        }
        if (op.equals("前作") && !Set.of("证明", "否定").contains(form.get("前作结论"))) {
            throw new Invalid("前作结论请填证明或否定，并说明原文适用范围。");
        }
        if (!Set.of("", "无证据", "待复核", "已否决", "有限实验", "纸面证明", "反例", "前作").contains(form.get("状态筛选"))) {
            throw new Invalid("请按表单给出的状态筛选，留空表示全部。");
        }
        return form;
    }
}
