package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Invalid;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Located;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Work;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Pasted RIS only. Ignore accession IDs, notes, links, attachments and other non-bibliographic tags. */
final class RisText {
    private static final Pattern TAG = Pattern.compile("([A-Z][A-Z0-9])[ \\t]+-[ \\t]*(.*)");
    private static final Pattern OTHER_INPUT = Pattern.compile("^(?:@|(?:查看|引用|查找|目录)\\s*=)");
    private final int line;
    private final String type;
    private final TreeMap<String, String> fields = new TreeMap<>();
    private String secondary;
    private String endPage;
    private int doiLine;

    static boolean startsRecord(String first) {
        if (first.startsWith("\ufeff")) first = first.substring(1).stripLeading();
        return first.startsWith("TY") && TAG.matcher(first).matches();
    }

    static List<Located> entries(String paste) {
        var entries = new ArrayList<Located>();
        RisText current = null;
        String pending = null;
        var content = new StringBuilder();
        int fieldLine = 0;
        int fieldIndent = 0;
        int number = 0;
        for (var lines = paste.lines().iterator(); lines.hasNext();) {
            number++;
            String raw = lines.next();
            String unpadded = raw.stripLeading();
            int indent = raw.length() - unpadded.length();
            String row = unpadded.stripTrailing();
            if (row.isEmpty() || row.startsWith("%")) continue;
            if (current == null && row.startsWith("\ufeff")) row = row.substring(1).stripLeading();
            var match = TAG.matcher(row);
            // A wrapped line starts under the value column of "TI  - ". Never turn a fragment
            // of a private note into another field just because it resembles a tag.
            boolean tagged = match.matches();
            if (pending != null && indent >= fieldIndent + 6) {
                if (tagged || OTHER_INPUT.matcher(row).find())
                    throw invalid(number, "续行疑似标签或指令，请对齐各行标签并移除其他格式。");
                content.append(' ').append(row);
                continue;
            }
            if (!tagged) throw invalid(number, "请逐行填写 RIS 标签及内容，勿混入指令或其他格式。");
            if (pending != null) {
                String joined = content.toString().strip().replaceAll("\\s+", " ");
                if (!joined.isEmpty()) current.add(pending, joined, fieldLine);
                pending = null;
                content.setLength(0);
            }
            String tag = match.group(1);
            String value = match.group(2).strip();
            if (tag.equals("TY")) {
                if (current != null) throw invalid(number, "前一条缺少 ER 结束行。");
                if (entries.size() == 10_000) throw invalid(number, "最多可收录 10000 条书目。");
                current = new RisText(number, value);
            } else if (current == null) {
                throw invalid(number, "每条记录必须从 TY 开始。");
            } else if (tag.equals("ER")) {
                if (!value.isEmpty()) throw invalid(number, "ER 结束行不能附加内容。");
                entries.add(current.finish());
                current = null;
            } else {
                pending = tag;
                fieldLine = number;
                fieldIndent = indent;
                content.append(value);
            }
        }
        if (current != null) throw invalid(current.line, "本条缺少 ER 结束行。");
        return entries;
    }

    private RisText(int line, String kind) {
        this.line = line;
        type = switch (kind) {
            case "JOUR", "JFULL", "EJOUR" -> "article";
            case "BOOK", "EBOOK", "EDBOOK" -> "book";
            case "CHAP", "ECHAP" -> "incollection";
            case "CPAPER" -> "inproceedings";
            case "CONF" -> "proceedings";
            case "RPRT" -> "techreport";
            case "UNPB" -> "unpublished";
            case "GEN", "THES", "ELEC" -> "misc";
            default -> throw invalid(line, "暂不支持此 RIS 类型，请改用 BibTeX。");
        };
    }

    private void add(String tag, String value, int number) {
        switch (tag) {
            case "TI", "T1" -> put("title", value, number);
            case "AU", "A1" -> person("author", value, number);
            case "ED" -> person("editor", value, number);
            case "PY", "Y1" -> {
                if (!value.matches("[0-9]{4}([/-].*)?")) throw invalid(number, "年份须以四位数字开始。");
                put("year", value.substring(0, 4), number);
            }
            case "DO" -> {
                put("doi", value, number);
                if (doiLine == 0) doiLine = number;
            }
            case "JO", "JF" -> put("journal", value, number);
            case "T2" -> secondary = single(secondary, value, number);
            case "PB" -> put("publisher", value, number);
            case "VL" -> put("volume", value, number);
            case "IS" -> put("number", value, number);
            case "SP" -> put("pages", value, number);
            case "EP" -> endPage = single(endPage, value, number);
            default -> { }
        }
    }

    private void person(String field, String name, int number) {
        String previous = fields.remove(field);
        put(field, previous == null ? name : previous + " and " + name, number);
    }

    private void put(String field, String value, int number) {
        String checked;
        try {
            checked = BibText.checked(field, value);
        } catch (Invalid invalid) {
            throw invalid(number, invalid.getMessage());
        }
        fields.put(field, single(fields.get(field), checked, number));
    }

    private static String single(String previous, String next, int number) {
        if (previous != null && !previous.equals(next)) throw invalid(number, "同一书目字段存在不同值，请核对。");
        return next;
    }

    private Located finish() {
        if (!fields.containsKey("title")) throw invalid(line, "请提供 TI 或 T1 题名。");
        if (secondary != null) {
            if (type.equals("article") && !fields.containsKey("journal")) put("journal", secondary, line);
            if (type.equals("incollection") || type.equals("inproceedings")) put("booktitle", secondary, line);
        }
        if (endPage != null) {
            String start = fields.remove("pages");
            if (start == null) throw invalid(line, "请核对 SP 起始页。");
            put("pages", start.equals(endPage) ? start : start + "--" + endPage, line);
        }
        // Round-trip a single item before it can enter duplicate detection. A literal brace in
        // a plain-text export must never turn into a second field or an extra BibTeX entry.
        var data = Collections.unmodifiableMap(fields);
        var work = new Work(type, key(new Work(type, "ris", data).bib()), data);
        try {
            if (new BibText(work.bib()).parse().equals(List.of(work))) return new Located(work, line, doiLine);
        } catch (Invalid malformed) {
            // Report the position in the pasted RIS instead of the internal BibTeX conversion.
        }
        throw invalid(line, "书目含不成对的括号、转义或不可用字符，请核对。");
    }

    private static String key(String metadata) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(metadata.getBytes(UTF_8));
            return "ris" + HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    private static Invalid invalid(int line, String reason) {
        return new Invalid("RIS 第 " + line + " 行，" + reason);
    }
}
