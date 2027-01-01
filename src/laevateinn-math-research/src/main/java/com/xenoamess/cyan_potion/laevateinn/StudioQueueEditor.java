package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue.Entry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** A local edit of one ordered queue snapshot. Only that snapshot supplies card IDs and fingerprints. */
final class StudioQueueEditor {
    private static final int INHERIT = -1;
    private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]*");
    private static final Pattern GOAL = Pattern.compile("0|[1-9][0-9]?|100");

    private StudioQueueEditor() { }

    static String template(List<Entry> entries, Map<String, Card> cards) {
        return template(entries, cards, new StudioLanguage());
    }

    static String template(List<Entry> entries, Map<String, Card> cards, StudioLanguage language) {
        var out = new StringBuilder("""
                # 移动整行可排序，保留原编号。删行只移出队列，不删除题卡或论文。
                # 在等号后填 0 至 100 的整数，可带 %。例如 2=85% 表示第 2 号改为 85%。
                # 单项留空时用统一目标，两处都空则保留当前目标。已开题的目标锁定。
                # 清空队列请全选后只填「确认清空」。保存不会启动研究。
                统一目标=
                """);
        int number = 0;
        for (var entry : entries) {
            Card card = cards.get(entry.cardId());
            out.append(++number).append(language.english() ? "=  # Current " : "=  # 当前 ").append(entry.goal()).append("% · ");
            String blocked = blocked(entry, card);
            if (blocked != null) out.append(language.caption(blocked)).append(" · ");
            else if (card.started()) out.append(language.english() ? "Started · Goal locked · " : "已开题 · 目标锁定 · ");
            if (card != null) {
                out.append(language.english() ? (card.manual() ? "Manual X" : "Drawn") : (card.manual() ? "手录 X" : "抽取")).append(" · ").append(label(card.grade(), 4))
                        .append(" · ").append(label(card.title(), 36));
                if (!card.source().isBlank() && !card.source().equals("手录")) {
                    out.append(language.english() ? " · Source " : " · 出处 ").append(label(card.source(), 18));
                }
            }
            out.append('\n');
        }
        return out.toString();
    }

    // A title or attribution can come from a model. Keep it on one comment line even after pasting.
    private static String label(String text, int limit) {
        var result = new StringBuilder();
        int length = 0;
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            if (length++ == limit) return result.append('…').toString();
            i += Character.charCount(c);
            result.appendCodePoint(unsafe(c) ? ' ' : c == '=' ? '＝' : c == '#' ? '＃' : c);
        }
        return result.toString();
    }

    private static boolean unsafe(int c) {
        return switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE,
                    Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            default -> false;
        };
    }

    private static String blocked(Entry entry, Card card) {
        if (card == null) return "题卡缺失，请移出";
        if (!entry.matches(card)) return "题卡已复评或变更，请移出后重新加入";
        if (card.trashed()) return "题卡在垃圾桶，请移出或先还原";
        return null;
    }

    static List<Entry> parse(List<Entry> entries, Map<String, Card> cards, String input) {
        // Keep the old editing allowance for short selections. Scale it for longer generated forms,
        // including supplementary characters in labels, comments and Windows line endings.
        if (input == null || input.length() > Math.max(512 * 1024L, 512L * entries.size())) {
            throw new IllegalArgumentException("请核对队列表单长度。");
        }
        // A bare CR stays inside a line in the editor, but String.lines() would end a comment there.
        input = input.replace("\r\n", "\n");
        if (input.codePoints().anyMatch(c -> c != '\n' && c != '\t' && unsafe(c))) {
            throw new IllegalArgumentException("请移除隐藏控制字符，并用回车分行。");
        }
        if (input.strip().equals("确认清空")) return List.of();
        var rows = new LinkedHashMap<Integer, Integer>();
        int digits = Integer.toString(entries.size()).length();
        Integer common = null;
        for (var lines = input.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            int comment = line.indexOf('#');
            String row = (comment < 0 ? line : line.substring(0, comment)).strip();
            if (row.isEmpty()) continue;
            int separator = row.indexOf('=');
            if (separator <= 0) throw new IllegalArgumentException("每行请按「原编号=目标」填写。清空时只填「确认清空」。");
            String key = row.substring(0, separator).strip();
            int goal = goal(row.substring(separator + 1).strip());
            if (key.equals("统一目标")) {
                if (common != null) throw new IllegalArgumentException("统一目标只能填一次。");
                common = goal;
            } else {
                int number = key.length() <= digits && NUMBER.matcher(key).matches() ? Integer.parseInt(key) : 0;
                if (number == 0 || number > entries.size()) {
                    throw new IllegalArgumentException("请使用本次队列的原编号，新增题卡请从思维池加入。");
                }
                if (rows.putIfAbsent(number, goal) != null) {
                    throw new IllegalArgumentException("同一编号只能出现一次，请移动整行排序。");
                }
            }
        }
        if (rows.isEmpty() && !entries.isEmpty()) {
            throw new IllegalArgumentException("未保留任何题卡。要清空队列，请全选后只填「确认清空」。");
        }
        var result = new ArrayList<Entry>(rows.size());
        for (var row : rows.entrySet()) {
            Entry original = entries.get(row.getKey() - 1);
            Card card = cards.get(original.cardId());
            String blocked = blocked(original, card);
            if (blocked != null) throw new IllegalArgumentException("第 " + row.getKey() + " 号" + blocked + "。");
            int goal = row.getValue();
            if (goal == INHERIT && common != null && !card.started()) goal = common;
            if (goal == INHERIT || goal == original.goal()) {
                result.add(original);
            } else {
                if (card.started()) throw new IllegalArgumentException("第 " + row.getKey() + " 号已开题，不能更改目标。");
                result.add(new Entry(original.cardId(), original.fingerprint(), goal));
            }
        }
        return List.copyOf(result);
    }

    private static int goal(String text) {
        if (text.isEmpty()) return INHERIT;
        if (text.endsWith("%") || text.endsWith("％")) text = text.substring(0, text.length() - 1).stripTrailing();
        if (!GOAL.matcher(text).matches()) throw new IllegalArgumentException("目标请留空或填 0 至 100 的整数，可带 %。");
        return Integer.parseInt(text);
    }
}
