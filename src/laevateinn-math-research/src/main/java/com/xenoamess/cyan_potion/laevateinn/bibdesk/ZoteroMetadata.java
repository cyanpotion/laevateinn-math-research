package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Invalid;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Work;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.ZoteroBridge.Notice;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Projects top-level Zotero items onto the same literal fields as pasted bibliography entries. */
final class ZoteroMetadata {
    private static final Map<String, String> BIB_TYPES = Map.of(
            "journalArticle", "article", "conferencePaper", "inproceedings", "book", "book",
            "bookSection", "incollection", "preprint", "misc", "thesis", "misc", "report", "techreport");
    static final String TYPES = String.join(" || ", BIB_TYPES.keySet().stream().sorted().toList());
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)(?:1[0-9]|20|21)[0-9]{2}(?!\\d)");
    private static final Pattern NON_METADATA = Pattern.compile(
            "[\\\\{}@\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]|(?:^|\\s)(?:/|~/|\\.\\.?/)\\S");

    private ZoteroMetadata() {}

    static String render(JsonNode items, String group, String collection, String server, int page) throws Notice {
        var entries = new ArrayList<Work>();
        var seen = new HashSet<String>();
        var preview = new StringBuilder();
        String previousLibrary = null;
        for (var item : items) {
            JsonNode data = item.path("data");
            String type = BIB_TYPES.getOrDefault(data.path("itemType").asText(""), "");
            if (type.isEmpty() || data.hasNonNull("parentItem") || data.path("deleted").asBoolean()) continue;
            JsonNode library = item.path("library");
            String libraryId = library.path("id").asText("");
            boolean selected = group.isEmpty() ? "user".equals(library.path("type").textValue())
                    : "group".equals(library.path("type").textValue()) && group.equals(libraryId);
            if (!selected || !libraryId.matches("[0-9]{1,15}") || previousLibrary != null && !previousLibrary.equals(libraryId)
                    || !data.path("collections").isArray()
                    || data.path("collections").valueStream().noneMatch(key -> collection.equals(key.textValue()))) {
                throw new Notice("返回的条目与所选 Zotero 库或分类不符。请重新核对范围。");
            }
            previousLibrary = libraryId;
            String key = item.path("key").asText("");
            if (!key.matches("[A-Z0-9]{8}") || !key.equals(data.path("key").textValue())
                    || !seen.add(key) || !item.path("version").isIntegralNumber()
                    || !item.path("version").canConvertToLong() || item.path("version").longValue() < 0
                    || !item.path("version").equals(data.path("version"))) {
                throw new Notice("Zotero 条目键或版本无法核对。请刷新后重试。");
            }
            // The same object can belong to several selected collections. Do not persist the
            // database, library or item identifiers as a public citation key.
            String citation = citationKey(server + "/" + library.path("type").asText() + "/" + libraryId + "/" + key);
            try {
                Work work = work(data, type, citation);
                if (!new BibText(work.bib()).parse().equals(List.of(work))) continue;
                entries.add(work);
                preview.append("\n% 第 ").append(entries.size()).append(" 条 · 本机条目版本 ")
                        .append(item.path("version").longValue()).append('\n').append(work.bib()).append('\n');
            } catch (Invalid malformed) {
                // Do not surface a private path or a pasted command, even on a partial import.
            }
        }
        if (entries.isEmpty()) throw new Notice("本页没有可安全导入的书目。请核对题名、作者、DOI，或改用手工导入。");
        String result = "% Zotero 第 " + page + " 页 · 可选 " + entries.size() + " 条 · 跳过 "
                + (items.size() - entries.size()) + " 条（非书目、字段不完整或格式不支持）。\n"
                + "% 请核对作者、年份、版本和 DOI，删除不需要的整条 @...{...}。确认后只导入余下书目到游戏本机文献库。\n"
                + "% 取消不保存。未读取原文，未写入 Zotero。若有更多结果，请重新检索并增加页码。\n" + preview;
        if (result.length() > 512 * 1024 || !new BibText(result).parse().equals(entries))
            throw new Notice("书目过长或格式无法核对，请缩小检索范围。");
        return result;
    }

    private static Work work(JsonNode data, String type, String key) {
        var fields = new TreeMap<String, String>();
        String title = data.path("title").textValue();
        if (title == null || title.isBlank())
            throw new Invalid("缺少题名");
        put(fields, "title", title);
        for (String field : List.of("volume", "pages", "edition", "series", "publisher", "institution"))
            put(fields, field, data.path(field).asText(""));
        // Dropping a malformed DOI would silently change how the library identifies this edition.
        if (data.hasNonNull("DOI") && !data.path("DOI").isTextual()) throw new Invalid("DOI 格式异常");
        put(fields, "doi", data.path("DOI").asText(""));
        put(fields, "isbn", data.path("ISBN").asText(""));
        put(fields, "issn", data.path("ISSN").asText(""));
        put(fields, "number", data.path("issue").asText(""));
        put(fields, "journal", data.path("publicationTitle").asText(""));
        put(fields, "booktitle", data.path("bookTitle").asText(""));
        put(fields, "booktitle", data.path("proceedingsTitle").asText(""));
        put(fields, "school", data.path("university").asText(""));
        var year = YEAR.matcher(data.path("date").asText(""));
        if (year.find()) put(fields, "year", year.group());
        if (data.hasNonNull("creators") && !data.path("creators").isArray()) throw new Invalid("作者列表格式异常");
        for (var creator : data.path("creators")) {
            String role = creator.path("creatorType").textValue();
            if (role == null || role.isBlank()) throw new Invalid("作者或编辑类型不完整");
            if (!"author".equals(role) && !"editor".equals(role)) continue;
            String name = namePart(creator, "name");
            if (name.isEmpty()) {
                String family = namePart(creator, "lastName");
                String given = namePart(creator, "firstName");
                name = family.isEmpty() ? given : given.isEmpty() ? family : family + ", " + given;
            }
            if (name.isEmpty()) throw new Invalid("作者或编辑信息不完整");
            put(fields, role, fields.containsKey(role) ? fields.get(role) + " and " + name : name);
        }
        return new Work(type, key, fields);
    }

    private static String namePart(JsonNode creator, String field) {
        if (!creator.hasNonNull(field)) return "";
        String text = creator.path(field).textValue();
        if (text == null) throw new Invalid("作者或编辑姓名格式异常");
        return text.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)) ? "" : text.strip();
    }

    private static void put(Map<String, String> fields, String name, String value) {
        if (value.isBlank()) return;
        if (NON_METADATA.matcher(value).find()) throw new Invalid("不支持该字段");
        fields.put(name, BibText.checked(name, value.strip().replaceAll("\\s+", " ")));
    }

    private static String citationKey(String identity) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(UTF_8));
            return "zotero-" + HexFormat.of().formatHex(digest, 0, 10);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
