package com.xenoamess.cyan_potion.laevateinn;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A reversible view over a particular key=value form, captured when it opens.
 * Only registered field names, fixed choices and generated comments are localised.
 * Never run free text, a manuscript, a pasted letter or a whole save file through this adapter.
 */
final class StudioFormLanguage {
    private static final Set<String> SWITCHES = Set.of("触碰", "动态光照", "按时问候", "安静时段", "静音", "季节窗景",
            "窗景动态", "减少揭牌动效", "确认重置", "并行论文", "每步轮次", "全室同时请求", "全室累计请求",
            "全室活跃分钟", "本篇同时请求", "本篇累计请求", "本篇活跃分钟", "评级", "复评", "开题",
            "站点", "发表范围", "发表周期", "停止全部跟踪", "库", "操作", "处理", "事件", "已核对", "分区已核对",
            "无实质改进空间", "无建设性意见", "前作结论", "实际AI辅助", "费用偏好", "首投", "级别", "匹配",
            "AI研究", "AI写作", "AI署名", "AI披露", "AI代投", "名额", "冷却天数", "冷却适用", "开放获取", "本稿录用区间",
            "关系", "覆盖关系", "状态筛选", "确认转入", "决定", "席位", "立场", "全文核定", "要求开放获取");
    private static final Set<String> PREFIXES = Set.of("学科", "订阅", "暂停", "在研");
    private static final Set<String> HOTKEYS = Set.of("研究室", "思维池", "论文书架", "研究设置", "更多功能",
            "研究成就", "研究状态", "操作手册");
    private final Map<String, String> fields = new HashMap<>();
    private final Map<String, String> originals = new HashMap<>();
    private final Map<String, String> choices = new HashMap<>();
    private final Map<String, String> tokens = new HashMap<>();
    private final Map<String, String> commands = new HashMap<>();
    private final Map<String, String> comments = new HashMap<>();
    private final boolean filter, search;
    private final String display, originalTemplate;

    StudioFormLanguage(StudioLanguage language, String template) {
        originalTemplate = template;
        filter = template.startsWith("关键词=") || template.contains("\n评级=");
        search = template.startsWith("词句=") || template.contains("\n词句=");
        if (!language.english()) {
            display = template;
            return;
        }
        Map<String, String> labels = new HashMap<>();
        Map<String, String> guides = new HashMap<>();
        var texts = language.texts();
        texts.catalog().entries("zh-CN").forEach((key, entry) -> {
            if (!key.startsWith("form.")) return;
            String original = entry.text(), translated = texts.get(key);
            if (key.startsWith("form.field.")) labels.put(original, translated);
            if (key.startsWith("form.guide.")) guides.put(original, translated);
            if (key.startsWith("form.command.")) commands.put(lower(translated), original);
            if (key.startsWith("form.choice.")) {
                choices.put(original, translated);
                tokens.put(lower(translated), original);
            }
        });
        for (String line : template.lines().toList()) {
            if (line.startsWith("#")) {
                String translated = guides.getOrDefault(line, guide(line));
                if (!translated.equals(line)) comments.put(translated, line);
                guides.put(line, translated);
                continue;
            }
            int split = line.indexOf('=');
            if (split < 1) continue;
            String field = line.substring(0, split);
            String prefix = field.split(" ", 2)[0];
            String alias = labels.get(field);
            if (alias == null && PREFIXES.contains(prefix) && labels.containsKey(prefix))
                alias = labels.get(prefix) + field.substring(prefix.length());
            if (alias == null || alias.contains("=") || alias.contains("\n")) continue;
            fields.put(field, alias);
            originals.put(alias, field);
        }
        display = transform(template, guides, false);
    }

    private String guide(String line) {
        if (line.matches("# 第 [0-9]+ 版猜想簿只供查阅。.*"))
            return "# Conjectures for v" + line.split(" ")[2] + " are read-only. Keep the edition key. Choose one action.";
        if (line.startsWith("# 请保留本行和上一行。绑定 ")) return line.replaceFirst("# 请保留本行和上一行。绑定 ", "# Keep both header lines. Binding ");
        if (line.startsWith("# 请保留本行  第 ")) return line.replaceFirst("# 请保留本行  第 ", "# Keep this line. Version ").replaceFirst(" 版  绑定=", "  Binding=");
        if (line.startsWith("# 设置版本 ")) return line.replaceFirst("# 设置版本 ", "# Revision ")
                .replaceFirst(" 全室$", " Lab").replaceFirst(" 本篇 ", " Paper ");
        if (line.startsWith("# 当前论文  ")) return line.replaceFirst("# 当前论文  ", "# Current paper  ");
        if (line.startsWith("# 只改等号右侧。")) return "# Edit values only. Enter Inherit, Latest or a number and effort, e.g. 1 "
                + line.substring(line.lastIndexOf(' ') + 1).replace("。", ".");
        if (line.startsWith("# 账号默认偏好  ")) return line.replaceFirst("# 账号默认偏好  ", "# Account default  ")
                .replace("（当前不可用）", " (unavailable)");
        if (line.matches("# 第 [0-7] 步继承 .*")) {
            String inherited = line.substring(line.lastIndexOf(' ') + 1);
            return "# Step " + line.charAt(4) + " inherits " + choices.getOrDefault(inherited, inherited);
        }
        if (line.startsWith("# 最新稿为第 ")) return "# Latest draft v" + line.split(" ")[2]
                + ". Enter the submitted version and the new manuscript ID if the journal assigned one.";
        return line;
    }

    String display() { return display; }

    String canonical(String edited) {
        if (edited == null || commands.isEmpty()) return edited;
        if (edited.equals(display)) return originalTemplate;
        String command = commands.get(lower(edited.strip()));
        if (command != null && (fields.containsKey("统一目标") && command.equals("确认清空")
                || fields.containsKey("研究室") && !command.equals("确认清空"))) return command;
        return transform(edited, comments, true);
    }

    private String transform(String text, Map<String, String> guides, boolean reverse) {
        String[] lines = text.splitWithDelimiters("\\r\\n|[\\r\\n]", -1);
        for (int i = 0; i < lines.length; i += 2) {
            String line = lines[i];
            if (line.startsWith("#")) {
                lines[i] = guides.getOrDefault(line, line);
                continue;
            }
            int split = line.indexOf('=');
            if (split < 1) continue;
            String key = line.substring(0, split);
            String field = reverse ? originals.getOrDefault(key, key) : key;
            if (!fields.containsKey(field)) continue;
            String value = line.substring(split + 1);
            lines[i] = (reverse ? field : fields.get(field)) + "=" + translateValue(field, value, reverse);
        }
        return String.join("", lines);
    }

    private static String lower(String value) { return value.toLowerCase(Locale.ROOT); }

    private String translateValue(String field, String value, boolean reverse) {
        boolean hotkey = HOTKEYS.contains(field);
        if (!(SWITCHES.contains(field) || hotkey || field.matches("[0-7] .+")
                || field.startsWith("订阅 ") || field.startsWith("学科 ") || field.startsWith("暂停 ")
                || filter && field.equals("来源") || search && Set.of("范围", "版本", "类型", "状态").contains(field)))
            return value;
        if (field.equals("库")) {
            if (reverse && value.matches("(?i)Group[0-9]+")) return "群组" + value.substring(5);
            if (!reverse && value.matches("群组[0-9]+")) return "Group" + value.substring(2);
        }
        if (field.equals("席位")) value = reverse ? value.replace(",", "、") : value.replace("、", ",");
        if (hotkey) value = reverse ? value.replace(",", "、") : value.replace("、", ",");
        String[] parts = value.splitWithDelimiters("[,，、]", -1);
        for (int i = 0; i < parts.length; i += 2) {
            String token = parts[i].strip();
            String converted = reverse ? tokens.get(lower(token)) : choices.get(token);
            if (converted != null) parts[i] = converted;
        }
        return String.join("", parts);
    }
}
