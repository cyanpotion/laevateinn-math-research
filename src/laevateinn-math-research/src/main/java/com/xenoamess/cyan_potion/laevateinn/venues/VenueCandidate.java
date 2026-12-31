package com.xenoamess.cyan_potion.laevateinn.venues;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;

/** One reviewed journal route. Empty answers never imply policy clearance. */
final class VenueCandidate {
    private static final Map<Use, String> POLICIES = Map.of(Use.RESEARCH, "AI研究", Use.WRITING, "AI写作",
            Use.DISCLOSURE, "AI披露", Use.AUTHORSHIP, "AI署名", Use.AUTOMATIC_SUBMISSION, "AI代投");
    private static final Set<String> FIELDS = Set.of("期刊", "别名", "ISSN", "路线", "级别",
            "分区体系", "学科", "分区版本", "分区", "匹配", "理由", "名额", "冷却天数", "冷却适用",
            "触发条件", "起算日期", "开放获取", "费用", "币种", "本稿录用区间", "不确定性");

    private VenueCandidate() {}

    static String template() {
        return """
                # 别名及 ISSN 可留空，多项用 | 分隔。期刊和路线禁用 |，不同路线分段填写。
                期刊=
                别名=
                ISSN=
                路线=
                # 冲刺、主投或备选
                级别=
                分区体系=
                学科=
                分区版本=
                分区=
                # 学科与稿型是否匹配，填是或否，并结合近期同类成果说明
                匹配=
                理由=
                # 允许、禁止、要求或未知。未查留空，查过仍未知须留核查依据。
                AI研究=
                AI写作=
                AI披露=
                AI署名=
                AI代投=
                # 名额和冷却天数填非负整数，未知可留空或填「未知」。冷却适用填是、否或未知。
                # 「名额」只填同刊同时在审的稿件数上限，不得用每位作者在滚动期内的投稿次数替代。
                # 仅有滚动限额时，「名额」填「未知」，在「名额来源」写明适用对象、滚动周期和投稿次数上限。
                名额=
                # 若期刊规定拒稿后不得重投，在「冷却来源」写明禁令及适用条件，不得折算为冷却天数。
                冷却天数=
                冷却适用=
                触发条件=
                # 有起算事件时填 YYYY-MM-DD
                起算日期=
                # 开放获取填是或否。新增必付费用填上限，免费填 0，未知留空。币种用三位字母。
                开放获取=
                费用=
                币种=
                # 仅有本稿专门依据时填整数百分比范围，如 20-30。也可填无法估计，附不确定性和检索来源
                本稿录用区间=
                不确定性=
                """ + VenueSources.template();
    }

    static Candidate parse(Map<String, String> fields, String paperId, String revision) {
        for (String key : fields.keySet()) {
            if (VenueSources.handles(key)) continue;
            if (!FIELDS.contains(key) && !POLICIES.containsValue(key))
                throw new IllegalArgumentException("期刊段含未知字段，请对照模板");
            if (!VenueSources.safe(fields.get(key)))
                throw new IllegalArgumentException("请移除期刊段中的身份信息、私人路径或凭据");
        }
        var sources = VenueSources.from(fields);
        var target = new Target(new Journal(label(fields, "期刊"), list(fields.get("别名")), list(fields.get("ISSN"))),
                label(fields, "路线"));
        Tier tier = switch (fields.getOrDefault("级别", "")) {
            case "冲刺" -> Tier.STRETCH;
            case "主投" -> Tier.MAIN;
            case "备选" -> Tier.BACKUP;
            default -> throw new IllegalArgumentException("请选择冲刺、主投或备选");
        };
        var ranking = new Ranking(fields.get("分区体系"), fields.get("学科"), fields.get("分区版本"),
                fields.get("分区"), sources.get("分区"));
        var policies = new EnumMap<Use, Clause>(Use.class);
        for (Use use : Use.values()) {
            String key = POLICIES.get(use);
            String value = fields.getOrDefault(key, "");
            if (value.isBlank()) continue;
            Rule rule = switch (value) {
                case "允许" -> Rule.PERMITTED;
                case "禁止" -> Rule.PROHIBITED;
                case "要求" -> Rule.REQUIRED;
                case "未知" -> Rule.UNKNOWN;
                default -> throw new IllegalArgumentException(key + "请填允许、禁止、要求或未知");
            };
            policies.put(use, new Clause(rule, sources.get(key)));
        }
        var applies = switch (fields.getOrDefault("冷却适用", "")) {
            case "是" -> Applicability.APPLIES;
            case "否" -> Applicability.DOES_NOT_APPLY;
            case "", "未知" -> Applicability.UNKNOWN;
            default -> throw new IllegalArgumentException("冷却适用请填是、否或未知");
        };
        String trigger = fields.getOrDefault("触发条件", "");
        var waiting = count(fields, "名额");
        var days = count(fields, "冷却天数");
        var event = date(fields.get("起算日期"));
        var limits = new Limits(waiting, waiting == null ? sources.find("名额") : sources.get("名额"), days,
                trigger.isBlank() ? "未查明" : trigger, applies, event,
                days == null && applies == Applicability.UNKNOWN && event == null ? sources.find("冷却") : sources.get("冷却"));
        return new Candidate(target, tier, ranking, sources.get("同类成果"), fields.get("理由"),
                yes(fields, "匹配"), policies, limits, price(fields, sources),
                forecast(fields, target, sources, paperId, revision));
    }

    private static String label(Map<String, String> fields, String key) {
        String value = fields.getOrDefault(key, "");
        if (value.isBlank() || value.contains("|")) throw new IllegalArgumentException("请填写期刊和路线，勿用竖线");
        return value;
    }

    private static Set<String> list(String value) {
        if (value == null || value.isBlank()) return Set.of();
        var result = new HashSet<String>();
        for (String part : value.split("\\|", -1)) {
            if (part.isBlank() || !result.add(part.strip())) throw new IllegalArgumentException("别名或 ISSN 空缺或重复");
        }
        return result;
    }

    private static boolean yes(Map<String, String> fields, String key) {
        return switch (fields.getOrDefault(key, "")) {
            case "是" -> true;
            case "否" -> false;
            default -> throw new IllegalArgumentException(key + "请填是或否");
        };
    }

    private static Integer count(Map<String, String> fields, String key) {
        String value = fields.getOrDefault(key, "");
        if (value.isBlank() || value.equals("未知")) return null;
        if (!value.matches("[0-9]{1,9}")) throw new IllegalArgumentException(key + "请填非负整数");
        return Integer.valueOf(value);
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) return null;
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException("起算日期请填 YYYY-MM-DD");
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException invalid) {
            throw new IllegalArgumentException("起算日期请填 YYYY-MM-DD");
        }
    }

    private static Price price(Map<String, String> fields, VenueSources sources) {
        String value = fields.getOrDefault("费用", "");
        String currency = fields.getOrDefault("币种", "");
        BigDecimal maximum = null;
        if (!value.isBlank() && !value.equals("未知")) {
            if (!value.matches("[0-9]{1,12}(\\.[0-9]{1,4})?"))
                throw new IllegalArgumentException("费用请填非负金额");
            maximum = new BigDecimal(value);
        }
        if (value.equals("未知") && currency.equals("未知")) currency = "";
        if ((maximum != null || !currency.isBlank()) && !currency.matches("[a-zA-Z]{3}"))
            throw new IllegalArgumentException("已知费用请注明三位币种代码");
        return new Price(yes(fields, "开放获取"), maximum, currency.toUpperCase(Locale.ROOT), sources.get("费用"));
    }

    private static Forecast forecast(Map<String, String> fields, Target target, VenueSources sources,
                                     String paperId, String revision) {
        String range = fields.getOrDefault("本稿录用区间", "");
        String uncertainty = fields.getOrDefault("不确定性", "");
        boolean hasBasis = !fields.getOrDefault("录用估计来源", "").isBlank();
        if (range.isBlank() && uncertainty.isBlank() && !hasBasis) return null;
        if (range.equals("无法估计") && !uncertainty.isBlank() && hasBasis) return null;
        if (!range.matches("[0-9]{1,3}-[0-9]{1,3}") || uncertainty.isBlank() || !hasBasis)
            throw new IllegalArgumentException("请同时填本稿录用区间、不确定性及本稿专用的录用估计来源");
        String[] bounds = range.split("-");
        return new Forecast(paperId, revision, target, Integer.parseInt(bounds[0]), Integer.parseInt(bounds[1]),
                sources.get("录用估计"), uncertainty);
    }
}
