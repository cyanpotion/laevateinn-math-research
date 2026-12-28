package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Replays each paper's local forms. Declarations do not constitute a verified review. */
final class ReviewIssues {
    private static final String NO_ADVICE = "无建设性意见";
    private static final String NO_GAIN = "无实质改进空间";
    private static final String RESOLVE = "处理.";
    // A change and a citation can both be present while the author explicitly defers the fix.
    // Limit this veto to the disposition itself. An old opinion may quote unfinished work.
    private static final Pattern DEFERRED = Pattern.compile(
            "(?:^|\\||尚|还|仍|暂|并|本轮|目前|此项|该项)(?:未能?|没有?)(?:实际|完全|全部|逐项)?"
            + "(?:修改|修订|修复|处理|解决|落实|完成|复核|核对|核实|补齐|补充|改完)"
            + "|(?:下一?轮|下次|以后|后续)再(?:补|修|改|处理|核对|复核|确认)"
            + "|暂缓(?:处理|修改|复核)|(?:^|\\||仍|尚)待(?:处理|修改|修订|解决|复核|核对|补充)");

    record Status(String summary, boolean clear, boolean improvementsExhausted, List<String> pending) {
        String followUp(int firstRound) {
            long inherited = pending.stream()
                    .filter(id -> Integer.parseInt(id.substring(0, id.indexOf('.'))) < firstRound)
                    .count();
            String counts = "本版新增意见中待修 " + (pending.size() - inherited) + " 条，旧版仍待修 " + inherited + " 条。";
            return pending.isEmpty() ? counts : counts
                    + "\n下轮请逐项核对未关闭的建设性意见，登记修改说明和复核依据。";
        }
    }

    private final Map<String, String> pending = new LinkedHashMap<>();
    private boolean noAdvice, noGain;
    private int closed;

    private ReviewIssues(List<String> archived) {
        int round = 0;
        for (String form : archived) apply(++round, form);
    }

    static String template(List<String> archived) {
        var state = new ReviewIssues(archived);
        var form = new StringBuilder("""
                # 协调者请在独立审稿结束后填写，请勿将此表传给审稿者。
                # 每条建议另写一行「意见=位置、理由和建议」。没有新建议可留空。
                意见=
                # 以下分别填是或否，留空表示待核。旧问题不会随声明自动关闭。
                无建设性意见=
                无实质改进空间=
                """);
        if (!state.pending.isEmpty()) {
            form.append("# 处理旧意见请填「修改说明 | 复核依据」，未复核请留空。\n");
            state.pending.forEach((id, text) -> form.append("# ").append(id).append("  ").append(text)
                    .append('\n').append(RESOLVE).append(id).append("=\n"));
        }
        return form.toString();
    }

    static Status evaluate(List<String> archived) {
        var state = new ReviewIssues(archived);
        if (archived.isEmpty()) return new Status("尚未登记审稿意见。", false, false, List.of());
        int count = state.pending.size();
        String summary = "已登记处理 " + state.closed + " 条，待修 " + count + " 条。";
        if (count > 0) {
            summary += "\n待修编号  " + state.pending.keySet().stream().limit(20).collect(Collectors.joining("、"))
                    + (count > 20 ? " 等" : "") + "，请在本机表单查看原文。";
        }
        if (!state.noAdvice) summary += "\n本轮尚未声明无建设性意见。";
        if (!state.noGain) summary += "\n本轮尚未声明无实质改进空间。";
        return new Status(summary, count == 0 && state.noAdvice, count == 0 && state.noGain,
                List.copyOf(state.pending.keySet()));
    }

    /** Call after replay has checked every disposition against the outstanding issues. */
    static boolean hasDisposition(String form) {
        boolean structured = ReviewDecision.read(form) != null;
        return dispositions(form).anyMatch(value -> structured || !deferred(value));
    }

    static boolean hasDeferredDisposition(String form) {
        return ReviewDecision.read(form) == null && dispositions(form).anyMatch(ReviewIssues::deferred);
    }

    private static Stream<String> dispositions(String form) {
        return form.lines().map(String::strip).filter(line -> line.startsWith(RESOLVE))
                .filter(line -> line.contains("=")).map(line -> line.substring(line.indexOf('=') + 1))
                .filter(value -> !value.isBlank());
    }

    private static boolean deferred(String value) {
        return DEFERRED.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)
                .replaceAll("[\\p{Z}\\p{Cf}\\s*_~]", "")).find();
    }

    private void apply(int round, String form) {
        noAdvice = noGain = false;
        var newIssues = new LinkedHashMap<String, String>();
        var seen = new HashSet<String>();
        boolean entered = false;
        if (form == null) throw new IllegalArgumentException("缺少审稿意见表。");
        boolean structured = ReviewDecision.read(form) != null;
        for (var line : form.lines().map(String::strip).toList()) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            int sep = line.indexOf('=');
            if (sep <= 0) throw new IllegalArgumentException("请用等号分隔字段和内容。");
            String key = line.substring(0, sep).strip();
            String value = line.substring(sep + 1).strip();
            if (!key.equals("意见") && !seen.add(key)) throw new IllegalArgumentException("声明或处理编号重复。");
            entered |= !value.isEmpty();
            switch (key) {
                case "意见" -> {
                    if (!value.isEmpty()) newIssues.put(round + "." + (newIssues.size() + 1), value);
                }
                case NO_ADVICE -> noAdvice = declared(value);
                case NO_GAIN -> noGain = declared(value);
                default -> {
                    if (!key.startsWith(RESOLVE) || !pending.containsKey(key.substring(RESOLVE.length()))) {
                        throw new IllegalArgumentException("请核对意见字段及待修编号。");
                    }
                    if (value.isEmpty()) continue;
                    String[] proof = value.split("\\|", 2);
                    if (proof.length != 2 || (structured ? proof[0].isBlank() || proof[1].isBlank()
                            : missingDetail(proof[0]) || missingDetail(proof[1]))) {
                        throw new IllegalArgumentException("关闭意见须同时写明修改说明和复核依据，以 | 分隔。");
                    }
                    // Keep the original number available for a future verified resolution,
                    // including when replaying an older history that already contains this note.
                    if (!structured && deferred(value)) continue;
                    pending.remove(key.substring(RESOLVE.length()));
                    closed++;
                }
            }
        }
        if (!entered) throw new IllegalArgumentException("请登记审稿意见、处理记录或本轮判断。");
        if (!newIssues.isEmpty() && (noAdvice || noGain)) {
            throw new IllegalArgumentException("本轮有新的待修意见，请核对两项声明。");
        }
        pending.putAll(newIssues);
    }

    private static boolean missingDetail(String value) {
        return switch (value.strip()) {
            case "修改说明", "复核依据", "未复核", "待复核", "待补", "无" -> true;
            default -> value.codePoints().noneMatch(Character::isLetterOrDigit);
        };
    }

    private static boolean declared(String value) {
        return switch (value) {
            case "是" -> true;
            case "否", "" -> false;
            default -> throw new IllegalArgumentException("两项声明只能填是、否或留空。");
        };
    }
}
