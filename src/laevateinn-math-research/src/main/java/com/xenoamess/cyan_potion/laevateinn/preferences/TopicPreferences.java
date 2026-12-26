package com.xenoamess.cyan_potion.laevateinn.preferences;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;

import java.io.IOException;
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

/** Local field preferences. Keep a single returned snapshot for both requesting and accepting a draw. */
public final class TopicPreferences {
    private static final String GUIDE = """
            # 每行一个领域。只写名称时权重为 1，删掉所有领域后恢复全数学领域。
            # 示例（去掉行首的 # 即可选用）
            # 图论=5
            # 概率论=3
            # 组合数学=2
            # 权重填非负整数，或每行都填整数百分比并凑足 100%。
            # 小数余量相同时按行序分配。权重不影响学术评分。
            """;
    private final Path file;

    /** A profile has its own selection, independent of the research collection. */
    public TopicPreferences(Path profile) {
        file = profile.toAbsolutePath().resolve("topic-weights.txt");
    }

    /** Return the saved weights and a read-only, whole-batch estimate as comments. */
    public String template() throws IOException {
        Map<String, Integer> weights = weights();
        if (weights.isEmpty()) return GUIDE + "# 当前为全数学领域\n\n";
        var result = new StringBuilder(GUIDE).append('\n').append(entries(weights));
        result.append("\n# 上次保存的目标分配，实际收录可能有缺额\n");
        var ten = TopicPool.allocate(10, weights);
        var thirty = TopicPool.allocate(30, weights);
        var hundred = TopicPool.allocate(100, weights);
        long total = weights.values().stream().mapToLong(Integer::longValue).sum();
        weights.forEach((field, value) -> result.append("# ").append(field).append("  约 ")
                .append(String.format(Locale.ROOT, "%.1f", value * 100.0 / total))
                .append("%    十连 ").append(ten.get(field))
                .append(" 张    三十连 ").append(thirty.get(field))
                .append(" 张    一百连 ").append(hundred.get(field)).append(" 张\n"));
        return result.toString();
    }

    /** Validate the entire edit before atomically replacing the previous preference. */
    public void save(String form) throws IOException {
        String data = entries(parse(form));
        Path folder = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(folder, "topic-weights-", ".tmp");
        try {
            Files.writeString(temporary, data);
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Empty means no field quotas. Missing profiles do not create any files. */
    public Map<String, Integer> weights() throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return Map.of();
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("无法读取本机领域偏好");
        return parse(Files.readString(file));
    }

    /** Parse a one-off override without persisting it. Ties follow the entered order. */
    public static Map<String, Integer> parse(String form) throws IOException {
        if (form == null) throw new IOException("缺少领域偏好表单");
        var weights = new LinkedHashMap<String, Integer>();
        var seen = new HashSet<String>();
        int row = 0;
        int percentages = 0;
        for (String raw : form.split("\\R")) {
            row++;
            String line = raw.strip().replace('＝', '=');
            if (line.isBlank() || line.startsWith("#")) continue;
            int separator = line.indexOf('=');
            String field = separator < 0 ? line : line.substring(0, separator).strip();
            String value = separator < 0 ? "" : line.substring(separator + 1).strip();
            if (field.isBlank() || field.length() > 8192 || field.equals("待填") || field.equals("—")
                    || field.codePoints().anyMatch(Character::isISOControl)) {
                throw new IOException("第 " + row + " 行需填写有效领域");
            }
            String key = Normalizer.normalize(field, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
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
