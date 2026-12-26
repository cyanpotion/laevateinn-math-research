package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Budget;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Candidate;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Preference;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Request;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Target;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Use;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** A Chinese editor with one budget and one or more independently sourced publication routes. */
record VenueForm(Request request, Target choice, boolean release) {
    private static final Set<String> HEADER = Set.of("首投", "实际AI辅助", "费用偏好", "要求开放获取",
            "已付", "预算上限", "预算币种");
    private static final Set<String> INSTRUCTIONS = template().lines().filter(line -> line.startsWith("#"))
            .collect(Collectors.toUnmodifiableSet());

    static String template() {
        return """
                # 保留首行绑定。仅存本机，勿填身份、凭据或私人链接。保存表单将重新比较并登记可行的本机计划。
                # 首投填 自动 或 期刊名 | 路线。填 取消计划 只释放本机选刊名额，不改变投稿记录。
                首投=自动
                # 据实选 研究和写作、仅研究、仅写作、无。
                实际AI辅助=研究和写作
                # 费用偏好可填 优先免费、只投免费、设上限、不限制费用。要求开放获取填 是 或 否。
                费用偏好=优先免费
                要求开放获取=否
                # 已付填本篇不可退费用。设上限时填写上限和三位币种代码，金额使用同一币种。
                已付=0
                预算上限=
                预算币种=

                # 按本稿学术适配度从高到低排列。每条路线复制一整段，含 [期刊] 标题和来源栏。
                [期刊]
                """ + VenueCandidate.template();
    }

    // The store preserves comments verbatim. Check them on write so old forms remain readable and repairable.
    static VenueForm parseForSave(String text, String paperId, String revision) {
        if (text.lines().map(String::strip).anyMatch(line -> line.startsWith("#")
                && !INSTRUCTIONS.contains(line) && !VenueSources.safe(line))) {
            throw new IllegalArgumentException("请移除注释中的身份信息、私人路径或凭据");
        }
        return parse(text, paperId, revision);
    }

    static VenueForm parse(String text, String paperId, String revision) {
        Map<String, String> header = new HashMap<>();
        var sections = new ArrayList<Map<String, String>>();
        Map<String, String> section = header;
        int number = 0;
        for (String raw : text.lines().toList()) {
            number++;
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.equals("[期刊]")) {
                if (sections.size() == 50) throw new IllegalArgumentException("一次最多比较 50 条发表路线");
                section = new HashMap<>();
                sections.add(section);
                continue;
            }
            int sep = line.indexOf('=');
            if (sep < 1) throw new IllegalArgumentException("选刊表第 " + number + " 行须填写字段名和等号");
            String key = line.substring(0, sep).strip();
            if (key.isEmpty() || section.putIfAbsent(key, line.substring(sep + 1).strip()) != null)
                throw new IllegalArgumentException("选刊表第 " + number + " 行的字段重复或未命名");
        }
        if (!HEADER.containsAll(header.keySet())) throw new IllegalArgumentException("请核对期刊段之前的字段名");
        if (sections.isEmpty()) throw new IllegalArgumentException("请至少填写一段 [期刊]");
        Set<Use> assistance = switch (header.getOrDefault("实际AI辅助", "")) {
            case "研究和写作" -> Set.of(Use.RESEARCH, Use.WRITING);
            case "仅研究" -> Set.of(Use.RESEARCH);
            case "仅写作" -> Set.of(Use.WRITING);
            case "无" -> Set.of();
            default -> throw new IllegalArgumentException("请核对实际采用的 AI 辅助方式");
        };
        var options = new ArrayList<Candidate>();
        for (var fields : sections) {
            try {
                options.add(VenueCandidate.parse(fields, paperId, revision));
            } catch (IllegalArgumentException | DateTimeException invalid) {
                throw new IllegalArgumentException("请核对第 " + (options.size() + 1) + " 段期刊字段、金额、日期及来源");
            }
        }
        Request request = new Request(paperId, revision, options, assistance, budget(header));
        String selection = header.getOrDefault("首投", "");
        if ("自动".equals(selection)) return new VenueForm(request, null, false);
        if ("取消计划".equals(selection)) return new VenueForm(request, null, true);
        String[] pair = selection.split("\\|", 3);
        if (pair.length == 2) {
            for (var option : options) {
                var target = option.target();
                if (target.journal().name().equals(pair[0].strip()) && target.routeId().equals(pair[1].strip())) {
                    return new VenueForm(request, target, false);
                }
            }
        }
        throw new IllegalArgumentException("指定首投时请按期刊名 | 路线填写，并保留对应的期刊段");
    }

    private static Budget budget(Map<String, String> fields) {
        var preference = switch (fields.getOrDefault("费用偏好", "")) {
            case "优先免费" -> Preference.PREFER_FREE;
            case "只投免费" -> Preference.FREE_ONLY;
            case "设上限" -> Preference.CAP;
            case "不限制费用" -> Preference.UNRESTRICTED;
            default -> throw new IllegalArgumentException("请核对费用偏好");
        };
        boolean needOpen = switch (fields.getOrDefault("要求开放获取", "")) {
            case "是" -> true;
            case "否" -> false;
            default -> throw new IllegalArgumentException("请说明是否要求开放获取");
        };
        BigDecimal paid = amount(fields.getOrDefault("已付", ""));
        String currency = fields.getOrDefault("预算币种", "").toUpperCase(Locale.ROOT);
        if (currency.isEmpty() ? paid.signum() > 0 || preference == Preference.CAP : !currency.matches("[A-Z]{3}"))
            throw new IllegalArgumentException("请填写三位预算币种代码");
        String cap = fields.getOrDefault("预算上限", "");
        if (preference != Preference.CAP && !cap.isBlank())
            throw new IllegalArgumentException("请将费用偏好改成设上限，或清空预算上限");
        return new Budget(preference, needOpen, paid, preference == Preference.CAP ? amount(cap) : null, currency);
    }

    private static BigDecimal amount(String value) {
        if (!value.matches("[0-9]{1,12}(\\.[0-9]{1,4})?"))
            throw new IllegalArgumentException("请用非负数填写已付金额和适用的预算上限");
        return new BigDecimal(value);
    }

    @Override public String toString() { return "VenueForm[选刊方案]"; }
}
