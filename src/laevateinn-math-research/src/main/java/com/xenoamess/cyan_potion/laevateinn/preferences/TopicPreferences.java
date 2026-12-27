package com.xenoamess.cyan_potion.laevateinn.preferences;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Local field preferences. Keep a single returned snapshot for both requesting and accepting a draw. */
public final class TopicPreferences {
    private static final String GUIDE = """
            # 每行一个领域。只写名称时权重为 1，清空表单会删除全部方案并恢复全数学领域。
            # 示例（去掉行首的 # 即可选用）
            # 图论=5
            # 概率论=3
            # 组合数学=2
            # 权重填非负整数，或每行都填整数百分比并凑足 100%。
            # 权重为 0 表示禁用。正权重领域的分配数仅供检索参考，实际张数可多可少。
            # 小数余量相同时按行序分配。权重不影响学术评分。
            # 保存多套配比时，在第一行写 选用==甲，再分组填写。只改选用行即可切换。
            # 选用==全领域 可保留备用方案。方案名和备用领域不随抽取发送。
            # 选用==甲
            # 方案==甲
            # 图论=2
            # 概率论=1
            # 方案==乙
            # 组合数学
            """;
    private final Path file;
    // Each native editor owns one instance. The line order breaks ties and is part of the snapshot.
    private String opened;

    /** A profile has its own selection, independent of the research collection. */
    public TopicPreferences(Path profile) {
        file = profile.toAbsolutePath().resolve("topic-weights.txt");
    }

    /** Return the saved weights and a read-only, whole-batch estimate as comments. */
    public synchronized String template() throws IOException {
        var selection = read();
        Map<String, Integer> weights = selection.active();
        opened = selection.text();
        var result = new StringBuilder(GUIDE).append('\n').append(opened);
        if (weights.isEmpty()) return result.append("# 当前为全数学领域\n\n").toString();
        result.append("\n# 上次保存的目标分配，实际收录可能多于或少于目标\n");
        TopicPool.allocate(1, weights).forEach((field, count) -> {
            if (count == 1) result.append("# 单抽目标领域  ").append(field).append('\n');
        });
        var ten = TopicPool.allocate(10, weights);
        var thirty = TopicPool.allocate(30, weights);
        var hundred = TopicPool.allocate(100, weights);
        long total = weights.values().stream().mapToLong(Integer::longValue).sum();
        weights.forEach((field, value) -> result.append("# ").append(field).append("  ")
                .append(percentage(value, total)).append("    十连 ").append(ten.get(field))
                .append(" 张    三十连 ").append(thirty.get(field))
                .append(" 张    一百连 ").append(hundred.get(field)).append(" 张\n"));
        return result.toString();
    }

    private static String percentage(int weight, long total) {
        // Round once to tenths of a percent. Tiny positive weights must stay distinct from disabled fields.
        long tenths = (weight * 1000L + total / 2) / total;
        if (tenths == 0 && weight > 0) return "不足 0.1%";
        if (tenths == 1000 && weight < total) return "超过 99.9%";
        return "约 " + tenths / 10 + "." + tenths % 10 + "%";
    }

    /** Validate and atomically save an edit, refusing changes made since the template was opened. */
    public synchronized void save(String form) throws IOException {
        String data = selection(form).text();
        Path folder = Files.createDirectories(file.getParent());
        if (!Files.notExists(file, NOFOLLOW_LINKS) && !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw new IOException("无法更新本机领域偏好");
        }
        // A stable lock covers both the comparison and the atomic replacement across processes.
        try (var channel = FileChannel.open(folder.resolve("topic-weights.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null || opened != null && !opened.equals(read().text())) {
                throw new IOException("领域配比正在更新或已变化，请重新打开核对");
            }
            Path temporary = Files.createTempFile(folder, "topic-weights-", ".tmp");
            try {
                Files.writeString(temporary, data);
                Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
                if (opened != null) opened = data;
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (OverlappingFileLockException busy) {
            throw new IOException("领域配比正在更新，请重新打开核对");
        }
    }

    /** Empty means no field quotas. Missing profiles do not create any files. */
    public Map<String, Integer> weights() throws IOException {
        return read().active();
    }

    private Selection read() throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new Selection("", Map.of());
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("无法读取本机领域偏好");
        return selection(Files.readString(file));
    }

    /** Parse a one-off override without persisting it. Ties follow the entered order. */
    public static Map<String, Integer> parse(String form) throws IOException {
        return selection(form).active();
    }

    // The native editor can edit all presets. Draw requests receive only the chosen weights.
    private record Selection(String text, Map<String, Integer> active) {}

    private static Selection selection(String form) throws IOException {
        if (form == null) throw new IOException("缺少领域偏好表单");
        // A double separator was never valid weight syntax. Keep old one-list files intact.
        var presets = new LinkedHashMap<String, StringBuilder>();
        var names = new HashSet<String>();
        String selected = null;
        StringBuilder section = null;
        for (String raw : form.split("\\R")) {
            String line = raw.strip().replace('＝', '=');
            if (line.isBlank() || line.startsWith("#")) continue;
            if (line.startsWith("选用==")) {
                if (selected != null) throw new IOException("只在首行选用一个方案");
                selected = name(line);
            } else if (selected == null) {
                break;
            } else if (line.startsWith("方案==")) {
                String name = name(line);
                String key = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
                if (key.equals("全领域") || !names.add(key)) throw new IOException("方案名称重复或已保留");
                section = new StringBuilder();
                presets.put(name, section);
            } else {
                if (section == null) throw new IOException("请先填写方案名，再填写各行领域");
                section.append(line).append('\n');
            }
        }
        if (selected == null) {
            var active = fields(form);
            return new Selection(entries(active), active);
        }
        var data = new StringBuilder("选用==").append(selected).append('\n');
        Map<String, Integer> active = selected.equals("全领域") ? Map.of() : null;
        for (var entry : presets.entrySet()) {
            var weights = fields(entry.getValue().toString());
            if (weights.isEmpty()) throw new IOException("每套方案至少需要一个领域");
            if (entry.getKey().equals(selected)) active = weights;
            data.append("方案==").append(entry.getKey()).append('\n').append(entries(weights));
        }
        if (active == null) throw new IOException("选用的方案不存在，请核对名称");
        return new Selection(data.toString(), active);
    }

    private static String name(String line) throws IOException {
        String name = line.substring(line.indexOf("==") + 2).strip();
        if (name.isBlank() || name.length() > 64 || name.contains("=") || name.codePoints()
                .anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.SURROGATE)) {
            throw new IOException("请填写简短有效的方案名");
        }
        return name;
    }

    // TopicReview strips non-breaking padding too. Keep interior spacing for exact field quotas.
    private static String fieldName(String text) {
        int start = 0, end = text.length();
        while (start < end && padding(text.charAt(start))) start++;
        while (end > start && padding(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    private static boolean padding(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static Map<String, Integer> fields(String form) throws IOException {
        var weights = new LinkedHashMap<String, Integer>();
        var seen = new HashSet<String>();
        int row = 0;
        int percentages = 0;
        for (String raw : form.split("\\R")) {
            row++;
            String line = raw.strip().replace('＝', '=');
            if (line.isBlank() || line.startsWith("#")) continue;
            int separator = line.indexOf('=');
            String field = fieldName(separator < 0 ? line : line.substring(0, separator));
            String value = separator < 0 ? "" : line.substring(separator + 1).strip();
            if (field.startsWith("#") || field.length() > 8192 || field.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE)) {
                throw new IOException("第 " + row + " 行需填写有效领域");
            }
            // A pasted non-breaking space or different word spacing must not turn a
            // disabled field into a second eligible field. Keep the original label for requests.
            String key = Normalizer.normalize(field, Normalizer.Form.NFKC).strip()
                    .replaceAll(" +", " ").toLowerCase(Locale.ROOT);
            if (key.isEmpty() || key.equals("待填") || key.equals("—")) {
                throw new IOException("第 " + row + " 行需填写有效领域");
            }
            if (!seen.add(key)) throw new IOException("第 " + row + " 行的领域重复");
            if (value.endsWith("%") || value.endsWith("％")) {
                percentages++;
                value = value.substring(0, value.length() - 1).strip();
                if (value.isEmpty()) throw new IOException("第 " + row + " 行缺少百分比");
            }
            try {
                int weight = value.isEmpty() ? 1 : Integer.parseInt(value);
                if (weight < 0) throw new NumberFormatException();
                weights.put(field, weight);
            } catch (NumberFormatException invalid) {
                throw new IOException("第 " + row + " 行的权重须为非负整数");
            }
        }
        long total = weights.values().stream().mapToLong(Integer::longValue).sum();
        if (percentages > 0 && (percentages != weights.size() || total != 100)) {
            throw new IOException("使用百分比时，每行都需填写百分比，合计 100%");
        }
        if (!weights.isEmpty() && total == 0) {
            throw new IOException("至少一个领域的权重须大于零，或清空表单恢复全领域");
        }
        return Collections.unmodifiableMap(weights);
    }

    private static String entries(Map<String, Integer> weights) {
        var result = new StringBuilder();
        weights.forEach((name, value) -> result.append(name).append('=').append(value).append('\n'));
        return result.toString();
    }
}
