package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings.Cadence;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings.Scope;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchTarget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Approval is bound to the actual paper IDs and subjects shown in this local editor. */
final class LiteratureWatchForm {
    private final WatchSettings original;
    private final Map<String, List<WatchTarget>> published = new LinkedHashMap<>();
    private final Set<String> active = new LinkedHashSet<>();
    private final Set<String> subjects = new LinkedHashSet<>();
    private final Set<String> papers = new LinkedHashSet<>();
    private final List<String> keys = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();

    LiteratureWatchForm(WatchSettings original, List<WatchTarget> publications, List<String> inProgress, String focus) {
        this.original = original;
        for (var item : publications) {
            published.computeIfAbsent(item.paperId(), id -> new ArrayList<>()).add(item);
            if (!item.subject().isEmpty()) subjects.add(item.subject());
        }
        // Retain unmatched authorizations so a change of collection never hides the option to revoke.
        if (original.scope() == Scope.SUBJECTS) subjects.addAll(original.selected());
        if (original.scope() == Scope.PAPERS) {
            for (String id : original.selected()) published.putIfAbsent(id, List.of());
        }
        active.addAll(inProgress);
        active.addAll(original.activeTerms().keySet());
        if (focus != null) papers.add(focus);
        papers.addAll(published.keySet());
        papers.addAll(active);
        papers.addAll(original.paused());
        text.append("""
                # 只向所选索引发送已核实发表的期刊 DOI 或你填写的公开检索词。不调用模型。
                # 填关闭、全部、指定论文或指定学科。全部和指定学科会自动纳入以后符合条件的发表记录。
                """);
        field("发表范围", scope(original.scope()));
        text.append("# 发表周期填每周、每月或自定义。自定义天数填 1 到 365。\n");
        field("发表周期", switch (original.cadence()) {
            case WEEKLY -> "每周";
            case MONTHLY -> "每月";
            case CUSTOM -> "自定义";
        });
        field("自定义天数", original.days());
        text.append("# 来源填 crossref 或 opencitations，可用逗号分隔。仅 Crossref 支持在研检索。\n");
        field("来源", String.join(",", original.sources().stream().sorted().toList()));
        text.append("# 单轮预算为 1 到 100 次查询。安静时段用本地整点，如 22-7，相同表示不限。\n");
        field("单轮预算", original.budget());
        field("安静时段", original.quietStart() + "-" + original.quietEnd());
        text.append("""
                # 下方开关填是或否。订阅只在指定论文时生效，学科只在指定学科时生效。切换范围会清除旧选择。
                # 暂停会同时暂停该篇发表与在研跟踪。将暂停改回否即可恢复。
                # 在研每 48 小时查一次，与发表开关独立。仅填公开词，勿填私稿或笔记。清空该行等号后内容可取消。
                """);
        if (publications.isEmpty()) text.append("# 暂无可查的期刊 DOI，请先在投稿记录核对正式发表。\n");
        for (String id : papers) {
            if (id.equals(focus)) text.append("# 当前论文  ").append(id).append('\n');
            if (published.containsKey(id)) {
                for (var target : published.get(id)) {
                    text.append("# DOI  ").append(target.term());
                    if (!target.subject().isEmpty()) text.append("  ·  ").append(target.subject());
                    text.append('\n');
                }
                if (published.get(id).isEmpty()) text.append("# 暂未匹配已核实的期刊 DOI。\n");
                field("订阅 " + id, yes(original.scope() == Scope.PAPERS && original.selected().contains(id)));
            }
            if (active.contains(id)) field("在研 " + id, original.activeTerms().getOrDefault(id, ""));
            if (published.containsKey(id) || active.contains(id) || original.paused().contains(id)) {
                field("暂停 " + id, yes(original.paused().contains(id)));
            } else text.append("# 本篇暂无可跟踪的在研任务或已核实的期刊 DOI。\n");
        }
        for (String subject : subjects) {
            field("学科 " + subject, yes(original.scope() == Scope.SUBJECTS && original.selected().contains(subject)));
        }
    }

    static String scope(Scope scope) {
        return switch (scope) {
            case OFF -> "关闭";
            case ALL -> "全部";
            case PAPERS -> "指定论文";
            case SUBJECTS -> "指定学科";
        };
    }

    private static String yes(boolean value) { return value ? "是" : "否"; }

    private void field(String key, Object value) {
        keys.add(key);
        text.append(key).append('=').append(value).append('\n');
    }

    String template() { return text.toString(); }

    private Map<String, String> fields(String input) {
        if (input == null || input.length() > text.length() + 4096L + 256L * active.size()
                || input.matches("(?s).*[\u0085\u2028\u2029].*")) {
            throw new IllegalArgumentException("请使用原表单，只改等号后的内容。");
        }
        var values = new HashMap<String, String>();
        var expected = keys.iterator();
        for (String line : input.lines().toList()) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String key = expected.hasNext() ? expected.next() : null;
            if (key == null || !line.startsWith(key + "=")) {
                throw new IllegalArgumentException("请保留原表各行名称和顺序，只改等号后的内容。");
            }
            values.put(key, line.substring(key.length() + 1));
        }
        if (expected.hasNext()) throw new IllegalArgumentException("表单缺行，请保留全部设置。");
        return values;
    }

    WatchSettings parse(String input) {
        var values = fields(input);
        Scope scope = switch (values.get("发表范围").strip()) {
            case "关闭" -> Scope.OFF;
            case "全部" -> Scope.ALL;
            case "指定论文" -> Scope.PAPERS;
            case "指定学科" -> Scope.SUBJECTS;
            default -> throw new IllegalArgumentException("发表范围填关闭、全部、指定论文或指定学科。");
        };
        Cadence cadence = switch (values.get("发表周期").strip()) {
            case "每周" -> Cadence.WEEKLY;
            case "每月" -> Cadence.MONTHLY;
            case "自定义" -> Cadence.CUSTOM;
            default -> throw new IllegalArgumentException("发表周期填每周、每月或自定义。");
        };
        var sources = new HashSet<String>();
        for (String source : values.get("来源").toLowerCase(Locale.ROOT).split("[,，]", -1)) {
            if (!sources.add(source.strip())) throw new IllegalArgumentException("请勿重复填写同一来源。");
        }
        var quiet = values.get("安静时段").strip().split("-", -1);
        if (quiet.length != 2) throw new IllegalArgumentException("安静时段请用本地整点，如 22-7。");
        var selected = new HashSet<String>();
        var paused = new HashSet<String>();
        var terms = new HashMap<String, String>();
        for (String id : published.keySet()) {
            if (enabled(values.get("订阅 " + id)) && scope == Scope.PAPERS) selected.add(id);
        }
        for (String subject : subjects) {
            if (enabled(values.get("学科 " + subject)) && scope == Scope.SUBJECTS) selected.add(subject);
        }
        for (String id : papers) {
            if (enabled(values.getOrDefault("暂停 " + id, "否"))) paused.add(id);
        }
        for (String id : active) {
            String term = values.get("在研 " + id);
            if (!term.isBlank()) terms.put(id, term);
        }
        if (!sources.contains("crossref") && !original.activeTerms().entrySet().containsAll(terms.entrySet())) {
            throw new IllegalArgumentException("新增或修改在研检索词时，请在来源中加入 crossref。");
        }
        return new WatchSettings(scope, selected, paused, terms, cadence, number(values.get("自定义天数")),
                sources, number(values.get("单轮预算")), number(quiet[0]), number(quiet[1]));
    }

    private static boolean enabled(String value) {
        return switch (value.strip()) {
            case "是" -> true;
            case "否" -> false;
            default -> throw new IllegalArgumentException("订阅、暂停和学科请填是或否。");
        };
    }

    private static int number(String value) {
        String digits = value.strip();
        if (!digits.matches("[0-9０-９]{1,3}")) throw new IllegalArgumentException("请核对天数、预算和小时的整数格式。");
        return Integer.parseInt(digits);
    }
}
