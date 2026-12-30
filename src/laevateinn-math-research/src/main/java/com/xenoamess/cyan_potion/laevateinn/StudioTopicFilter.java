package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** A local view of the already selected pool or trash. Batch snapshots never replace current cards. */
final class StudioTopicFilter {
    static final StudioTopicFilter ALL = new StudioTopicFilter(Map.of());

    private static final List<String> FIELDS = List.of("关键词", "领域", "评级", "来源", "批次", "复评", "开题");
    private final Map<String, String> values;

    private StudioTopicFilter(Map<String, String> values) {
        this.values = Map.copyOf(values);
    }

    static StudioTopicFilter parse(String input) {
        if (input == null) throw new IllegalArgumentException("请核对筛选表单。");
        var fields = new HashMap<String, String>();
        for (String line : input.lines().toList()) {
            String text = line.strip();
            if (text.isEmpty() || text.startsWith("#")) continue;
            int split = text.indexOf('=');
            if (split < 1) throw new IllegalArgumentException("每行请按「名称=值」填写。");
            String name = text.substring(0, split).strip();
            String value = text.substring(split + 1).strip();
            if (!FIELDS.contains(name)) throw new IllegalArgumentException("筛选项目不明，请保留表单中的名称。");
            if (value.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR)) {
                throw new IllegalArgumentException("筛选值请填写单行文字。");
            }
            if (name.equals("评级")) value = normalize(value).toUpperCase(Locale.ROOT);
            boolean valid = value.isEmpty() || switch (name) {
                case "评级" -> Set.of("A", "B", "C", "D", "F", "待评", "冻结").contains(value);
                case "来源" -> value.equals("手录") || value.equals("抽取");
                case "复评", "开题" -> value.equals("是") || value.equals("否");
                default -> true;
            };
            if (!valid) throw new IllegalArgumentException("请按表单说明填写「" + name + "」，不限时留空。");
            if (fields.putIfAbsent(name, value) != null) throw new IllegalArgumentException("「" + name + "」只能填一次。");
        }
        fields.values().removeIf(String::isEmpty);
        return fields.isEmpty() ? ALL : new StudioTopicFilter(fields);
    }

    String template() {
        var text = new StringBuilder("""
                # 多项同时生效。留空不限，清空全部条件后确认即可恢复。
                # 关键词查题名、问题、领域、出处、依据、证据及复评条件。领域填完整主领域。
                # 评级填 A、B、C、D、F、待评或冻结。只查已捞回的 F 时，请在已入池栏筛选。
                # 来源填手录或抽取。手录卡复评后仍是手录。
                # 批次填审核编号或前缀，含历史批次，显示当前题卡。复评和开题填是或否。
                """);
        for (String name : FIELDS) text.append(name).append('=').append(values.getOrDefault(name, "")).append('\n');
        return text.toString();
    }

    boolean active() {
        return !values.isEmpty();
    }

    List<Card> filter(List<Card> visible, List<Batch> batches) {
        if (!active()) return List.copyOf(visible);
        String keyword = searchText(values.getOrDefault("关键词", ""));
        String field = normalize(values.getOrDefault("领域", ""));
        String batch = normalize(values.getOrDefault("批次", ""));
        var reviewed = new HashSet<String>();
        var inBatch = new HashSet<String>();
        if (values.containsKey("复评") || !batch.isEmpty()) {
            var current = new HashMap<String, String>();
            for (var card : visible) current.put(card.id(), card.batchId());
            for (var historic : batches) {
                // A rescued F may later be reappraised. Its original batch still lists it as a discard.
                for (var snapshot : historic.faces()) {
                    String latest = current.get(snapshot.id());
                    if (latest == null) continue;
                    if (!latest.equals(snapshot.batchId())) reviewed.add(snapshot.id());
                    if (!batch.isEmpty() && normalize(snapshot.batchId()).startsWith(batch)) inBatch.add(snapshot.id());
                }
            }
        }
        return visible.stream()
                .filter(c -> matches("来源", c.manual() ? "手录" : "抽取"))
                .filter(c -> matches("评级", c.grade()))
                .filter(c -> matches("开题", c.started() ? "是" : "否"))
                // A freeze updates an existing card but is absent from the accepted-card snapshots.
                // A manual card begins with no batch and keeps its X badge even after a review.
                .filter(c -> matches("复评", reviewed.contains(c.id()) || "冻结".equals(c.grade())
                        || c.manual() && !c.batchId().isBlank() ? "是" : "否"))
                .filter(c -> batch.isEmpty() || inBatch.contains(c.id()) || normalize(c.batchId()).startsWith(batch))
                .filter(c -> field.isEmpty() || normalize(c.field()).equals(field))
                .filter(c -> keyword.isEmpty() || contains(c, keyword))
                .toList();
    }

    private boolean matches(String name, String value) {
        return !values.containsKey(name) || values.get(name).equals(value);
    }

    private static boolean contains(Card card, String keyword) {
        for (String text : List.of(card.title(), card.question(), card.field(), card.source(),
                card.reason(), card.evidence(), card.condition())) {
            if (searchText(text).contains(keyword)) return true;
        }
        return false;
    }

    // Match the whitespace shown on the card, while searching beyond the end of its preview.
    private static String searchText(String text) {
        return StudioPool.compact(normalize(text), Integer.MAX_VALUE);
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
}
