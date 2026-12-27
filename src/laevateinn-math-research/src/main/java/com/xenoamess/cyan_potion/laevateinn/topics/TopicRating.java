package com.xenoamess.cyan_potion.laevateinn.topics;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.StringJoiner;

import static com.xenoamess.cyan_potion.laevateinn.topics.TopicRatingTable.CANDIDATES;
import static com.xenoamess.cyan_potion.laevateinn.topics.TopicRatingTable.DIMENSIONS;
import static com.xenoamess.cyan_potion.laevateinn.topics.TopicRatingTable.REVIEWS;

/** Opening rubric v1.0, tied to the public review_topics.py digest checked by TopicReview. */
record TopicRating(Integer value, Integer evidence, Integer total, String grade) {
    private static final List<String> GRADES = List.of("A", "B", "C", "D", "X", "待补");
    private static final String PRIORITY = "优先审议", CONDITIONAL = "有条件预研";
    private static final String LOW = "未入选 · D 档低分暂缓", PILOT = "未入选 · C 档仅预研";
    private static final String OTHER = "未入选 · 冻结、待补或其他原因";

    static TopicRating rate(List<String> points, boolean frozen) throws IOException {
        if (points.size() != DIMENSIONS.size()) throw new IOException("缺少八维原分");
        int[] levels = new int[points.size()];
        boolean missing = false;
        for (int i = 0; i < points.size(); i++) {
            String raw = points.get(i);
            if (raw.isEmpty()) {
                levels[i] = -1;
                missing = true;
            } else if (raw.length() == 1 && raw.charAt(0) >= '0' && raw.charAt(0) <= '5') {
                levels[i] = raw.charAt(0) - '0';
            } else {
                throw new IOException(DIMENSIONS.get(i) + "应为 0～5 的整数或空白");
            }
        }
        int m = levels[0], n = levels[1], s = levels[2], g = levels[3];
        int l = levels[4], e = levels[5], r = levels[6], f = levels[7];
        boolean veto = frozen || n == 0 || f == 0;
        if (missing) return new TopicRating(null, null, null, veto ? "X" : "待补");
        int value = 3 * m + 4 * n + 4 * s + 3 * g;
        int evidence = 2 * l + 2 * e + r + f;
        int total = value + evidence;
        String grade;
        if (veto) grade = "X";
        else if (total >= 85 && value >= 56 && m >= 3 && l >= 3 && e >= 3 && r >= 3 && f >= 3
                && n >= 4 && s >= 4) grade = "A";
        else if (total >= 70 && value >= 50 && m >= 3 && n >= 3 && s >= 3 && l >= 3 && r >= 3
                && e >= 2 && f >= 2) grade = "B";
        else grade = total >= 55 && value >= 40 ? "C" : "D";
        return new TopicRating(value, evidence, total, grade);
    }

    private static boolean frozen(String reason) {
        return !reason.isEmpty() && !reason.equals("—");
    }

    static String bands(Path folder) throws IOException {
        var bands = new StringBuilder();
        for (var row : TopicRatingTable.read(folder.resolve("proposals.tsv"), REVIEWS).values()) {
            var rating = rate(DIMENSIONS.stream().map(row::get).toList(), frozen(row.get("冻结理由")));
            bands.append(row.get("编号")).append('\t').append(rating.grade()).append(System.lineSeparator());
        }
        return bands.toString();
    }

    static boolean accepts(String decision, String grade) {
        return decision.equals("未入选") || (decision.equals("优先审议") && grade.equals("A"))
                || (decision.equals("条件预研") && (grade.equals("A") || grade.equals("B")));
    }

    private String section(String decision) throws IOException {
        if (!accepts(decision, grade)) throw new IOException("处置与档位不符");
        if (decision.equals("优先审议")) return PRIORITY;
        if (decision.equals("条件预研")) return CONDITIONAL;
        return switch (grade) {
            case "D" -> LOW;
            case "C" -> PILOT;
            default -> OTHER;
        };
    }

    private String conservative(List<String> points, boolean frozen) throws IOException {
        if (total == null) return "—";
        var lower = new ArrayList<>(points);
        lower.set(1, Integer.toString(Math.max(0, Integer.parseInt(points.get(1)) - 1)));
        var revised = rate(lower, frozen);
        return revised.total() + " " + revised.grade();
    }

    static String render(Path folder) throws IOException {
        var candidates = TopicRatingTable.read(folder.resolve("candidates.tsv"), CANDIDATES);
        var reviews = TopicRatingTable.read(folder.resolve("reviews.tsv"), REVIEWS);
        if (candidates.isEmpty()) throw new IOException("候选登记为空");
        if (!candidates.keySet().equals(reviews.keySet())) throw new IOException("登记与审核不一致");
        var counts = new HashMap<String, Integer>();
        var groups = new LinkedHashMap<String, List<String>>();
        for (String name : List.of(PRIORITY, CONDITIONAL, LOW, PILOT, OTHER)) groups.put(name, new ArrayList<>());
        var details = new ArrayList<String>();
        for (var candidate : candidates.values()) {
            String key = candidate.get("编号");
            var row = reviews.get(key);
            var points = DIMENSIONS.stream().map(row::get).toList();
            String confidence = row.get("把握度"), reason = row.get("冻结理由");
            if (!List.of("高", "中", "低").contains(confidence)) throw new IOException("缺少有效把握度");
            boolean frozen = frozen(reason);
            var rating = rate(points, frozen);
            if (rating.grade().equals("X") && !frozen) throw new IOException("零分冻结须提供理由");
            var group = groups.get(rating.section(row.get("处置")));
            counts.merge(rating.grade(), 1, Integer::sum);
            String why = (frozen ? reason + "。 " : "") + row.get("取舍依据");
            group.add(tableRow(key, candidate.get("题目"), rating.total(), rating.grade(),
                    rating.conservative(points, frozen), why, row.get("复评条件")));
            details.add(tableRow(key, points, rating.value(), rating.evidence(), confidence,
                    candidate.get("来源"), row.get("证据")));
        }
        var summary = new StringJoiner("、");
        for (String g : GRADES) summary.add(g + " " + counts.getOrDefault(g, 0));
        int priority = groups.get(PRIORITY).size(), conditional = groups.get(CONDITIONAL).size();
        int rejected = candidates.size() - priority - conditional;
        var lines = new ArrayList<>(List.of("# " + folder.getFileName() + " · 开题审核 v1.0", "",
                "[全量登记](candidates.tsv) · [原始分与判断](reviews.tsv)", "",
                "登记和审核各 " + candidates.size() + " 题。" + summary + "。",
                "优先审议 " + priority + "，条件预研 " + conditional + "，未入选 " + rejected + "。保守复算将新增内容降低一级。", ""));
        groups.forEach((name, rows) -> {
            lines.addAll(List.of("## " + name + "（" + rows.size() + "）", ""));
            if (!rows.isEmpty()) {
                lines.add("| 编号 | 题目 | 总分 /100 | 档位 | 保守分及档位 | 取舍依据 | 复评条件 |");
                lines.add("|---|---|---:|---|---|---|---|");
                lines.addAll(rows);
                lines.add("");
            }
        });
        lines.addAll(List.of("## 全量评分与证据", "", "各项 0～5 分，缺项不折算总分。", "",
                tableRow("编号", DIMENSIONS, "数学价值 /70", "研究证据 /30", "把握度", "来源", "证据"),
                "|" + "---|".repeat(DIMENSIONS.size() + 6)));
        lines.addAll(details);
        lines.add("");
        return String.join("\n", lines);
    }

    private static String tableRow(Object... cells) {
        var line = new StringJoiner(" | ", "| ", " |");
        for (Object cell : cells) {
            if (cell instanceof List<?> dimensions) {
                for (Object point : dimensions) line.add(point.equals("") ? "—" : point.toString());
            } else {
                line.add(cell == null ? "—" : cell.toString().replace("|", "&#124;").replace("\r", "").replace("\n", "<br>"));
            }
        }
        return line.toString();
    }
}
