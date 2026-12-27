package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The public rubric uses strict, tab-delimited CSV with quoted multiline fields. */
final class TopicRatingTable {
    static final List<String> DIMENSIONS = List.of(
            "问题动机", "新增内容", "数学后果", "适用范围", "文献排查", "先导证据", "证明路线", "形式化可行性");
    static final List<String> CANDIDATES = List.of("编号", "题目", "来源");
    static final List<String> REVIEWS = Stream.of(List.of("编号"), DIMENSIONS,
            List.of("把握度", "冻结理由", "处置", "取舍依据", "复评条件", "证据")).flatMap(List::stream).toList();

    private final String text;
    private int index;

    private TopicRatingTable(Path file) throws IOException {
        // A batch can contain 1,000 reviews, each with four free-text fields of up to 8,192 UTF-16 units.
        var bytes = RecoveryFiles.read(file.toAbsolutePath().normalize(), 128 * 1024 * 1024);
        text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if (text.startsWith("\ufeff")) index++;
    }

    static String header(List<String> fields) {
        return String.join("\t", fields) + System.lineSeparator();
    }

    static Map<String, Map<String, String>> read(Path file, List<String> fields) throws IOException {
        var table = new TopicRatingTable(file);
        if (!table.next(fields.size()).equals(fields)) throw new IOException("选题表头不符");
        var rows = new LinkedHashMap<String, Map<String, String>>();
        while (table.index < table.text.length()) {
            var values = table.next(fields.size());
            if (values.isEmpty()) continue;
            if (values.size() != fields.size()) throw new IOException("选题表列数不符");
            var row = new LinkedHashMap<String, String>();
            for (int i = 0; i < fields.size(); i++) {
                String field = fields.get(i), value = strip(values.get(i));
                if (!DIMENSIONS.contains(field) && !field.equals("冻结理由")
                        && (value.isEmpty() || value.equals("—") || value.equals("待填"))) {
                    throw new IOException("选题表缺少" + field);
                }
                row.put(field, value);
            }
            if (rows.put(row.get("编号"), row) != null) throw new IOException("选题表编号重复");
            if (rows.size() > 1000) throw new IOException("单次最多登记 1000 题");
        }
        return rows;
    }

    private List<String> next(int columns) throws IOException {
        if (index == text.length() || newline()) return List.of();
        var values = new ArrayList<String>(columns);
        do {
            if (values.size() == columns) throw new IOException("选题表列数不符");
            var value = new StringBuilder();
            boolean quoted = take('"');
            while (index < text.length()) {
                char c = text.charAt(index);
                if (quoted && take('"')) {
                    if (!take('"')) {
                        quoted = false;
                        break;
                    }
                } else {
                    if (!quoted && (c == '\r' || c == '\n' || c == '\t')) break;
                    index++;
                }
                value.append(c);
                if (value.length() > 2 * 131072) throw new IOException("选题表字段过长");
            }
            if (quoted) throw new IOException("选题表引号未闭合");
            if (value.codePointCount(0, value.length()) > 131072) throw new IOException("选题表字段过长");
            values.add(value.toString());
        } while (take('\t'));
        if (index < text.length() && !newline()) throw new IOException("选题表引号后有多余内容");
        return values;
    }

    private boolean newline() {
        if (!take('\r')) return take('\n');
        take('\n');
        return true;
    }

    private boolean take(char c) {
        if (index >= text.length() || text.charAt(index) != c) return false;
        index++;
        return true;
    }

    // Match str.strip() on both sides of the TSV round trip, including no-break spaces and NEL.
    static String strip(String value) {
        int start = 0, end = value.length();
        while (start < end && space(value.charAt(start))) start++;
        while (end > start && space(value.charAt(end - 1))) end--;
        return value.substring(start, end);
    }

    private static boolean space(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085';
    }
}
