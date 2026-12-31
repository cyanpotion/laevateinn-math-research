package com.xenoamess.cyan_potion.laevateinn.identity;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

final class IdentityForm {
    // Keep the stored field and the bytes used by pre-existing editor revisions stable.
    private static final String PRIVATE_KEY = "博士专用称呼";
    private static final String PRIVATE_LABEL = "莱雯婷专用称呼";
    private static final List<String> FIELDS = List.of(
            "别名", "英文署名", "机构", "邮箱", "ORCID", "Title", "地址", "名", "姓", "原文姓名", "署名顺序",
            "院系", "实验室", "其他机构", "机构地址", "职务", "独立研究者", "通信作者",
            "城市", "州省", "邮编", "国家或地区", "昵称", PRIVATE_KEY, "英文称呼");
    private static final List<String> DISCLOSABLE = List.of(
            "机构", "院系", "实验室", "其他机构", "机构地址", "独立研究者", "通信作者", "ORCID",
            "邮箱", "地址", "城市", "州省", "邮编", "国家或地区");
    private static final Map<String, String> ROLE_LABELS = Map.of(
            "独立研究者", "Independent researcher", "通信作者", "Corresponding author");
    private static final List<String> DECLARATIONS = List.of(
            "贡献", "资金和项目号", "外部支持", "专利", "利益冲突", "致谢", "AI使用说明");
    private static final List<String> HEADINGS = List.of(
            "Contributions", "Funding", "External support", "Patents", "Conflicts of interest",
            "Acknowledgments", "AI use");
    private static final Pattern MAILBOX = Pattern.compile(
            "[A-Za-z0-9.!#$%&'*+/=?^_{}|~-]{1,64}@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");

    private IdentityForm() {}

    static String template(Map<String, String> values) {
        return template(values, PRIVATE_LABEL);
    }

    static String revisionTemplate(Map<String, String> values) {
        return template(values, PRIVATE_KEY);
    }

    private static String template(Map<String, String> values, String privateLabel) {
        var form = new StringBuilder("# 仅保存在本机。别名留空用默认卡，新别名另存一张。\n"
                + "# ORCID 自行填写，只核对格式。独立研究者和通信作者可填是、否或留空。\n");
        for (String key : FIELDS) {
            form.append(key.equals(PRIVATE_KEY) ? privateLabel : key)
                    .append('=').append(values.getOrDefault(key, "")).append('\n');
        }
        return form.toString();
    }

    static Map<String, String> card(String form) throws IOException {
        Map<String, String> values = parse(form, FIELDS, null);
        String alias = values.getOrDefault("别名", "");
        if (!alias.isEmpty() && blank(alias)) throw new IOException("请填写可见的别名或完全留空");
        values.replaceAll((key, value) -> blank(value) ? "" : value);
        return currentCard(validateCard(values));
    }

    // Old profiles can contain both answers. Keep the raw card for validation and revision
    // checks, and only project fields that can be used for a new edit, export or byline.
    static Map<String, String> currentCard(Map<String, String> card) {
        var fields = new LinkedHashMap<>(card);
        if (IdentityBook.independent(card)) {
            IdentityBook.AFFILIATION_FIELDS.forEach(key -> fields.put(key, ""));
        }
        return fields;
    }

    // Older cards could store non-breaking spaces or joiners alone. Normalize on edit only.
    static boolean validStoredCard(Map<String, String> card) throws IOException {
        return card.equals(validateCard(parse(template(card), FIELDS, null)));
    }

    private static Map<String, String> validateCard(Map<String, String> values) throws IOException {
        String alias = values.getOrDefault("别名", "");
        if (alias.contains("|") || alias.length() > 80) {
            throw new IOException("请使用不含竖线的简短本地别名");
        }
        values.put("别名", alias.isEmpty() ? "默认" : alias);
        for (String field : List.of("独立研究者", "通信作者")) {
            if (!List.of("", "是", "否").contains(values.getOrDefault(field, ""))) {
                throw new IOException("独立研究者和通信作者限填是、否或留空");
            }
        }
        String mail = values.getOrDefault("邮箱", "");
        if (!mail.isEmpty()) checkMailbox(mail);
        if (!values.getOrDefault("ORCID", "").isEmpty()) {
            values.put("ORCID", orcid(values.get("ORCID")));
        }
        FIELDS.forEach(key -> values.putIfAbsent(key, ""));
        return values;
    }

    // Only the private editor pre-fills an old card. Explicitly re-entered new values take precedence.
    static void clearInherited(Map<String, String> source, Map<String, String> edited) {
        // The editor also serves as "save as". A different byline on a new alias must
        // not claim the original person's ORCID, mailbox or other prefilled details.
        if (!source.get("别名").equals(edited.get("别名"))
                && !source.get("英文署名").equals(edited.get("英文署名"))) {
            edited.replaceAll((field, value) -> value.equals(source.get(field)) ? "" : value);
            return;
        }
        // Older editors could leave a cleared name as invisible text with stale contacts.
        // A genuinely empty card may have been filled out before its first name was entered.
        String previousName = source.get("英文署名");
        boolean clearedName = !previousName.isEmpty() && (blank(previousName) || edited.get("英文署名").isEmpty());
        boolean moved = !source.get("机构").isEmpty() && !source.get("机构").equals(edited.get("机构"));
        if (!clearedName && !moved) return;
        for (var field : FIELDS) {
            boolean clear = clearedName ? !List.of("别名", "昵称", PRIVATE_KEY, "英文称呼").contains(field)
                    : List.of("院系", "实验室", "职务", "机构地址").contains(field);
            if (clear && source.get(field).equals(edited.get(field))) edited.put(field, "");
        }
    }

    private static void checkMailbox(String mail) throws IOException {
        if (mail.length() > 254 || !MAILBOX.matcher(mail).matches()
                || mail.startsWith(".") || mail.contains(".@") || mail.contains("..")) {
            throw new IOException("请核对邮箱格式");
        }
        for (String label : mail.substring(mail.indexOf('@') + 1).split("\\.")) {
            if (label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                throw new IOException("请核对邮箱域名");
            }
        }
    }

    // ISO 7064 MOD 11-2. Only the syntax and check digit are verified locally.
    static String orcid(String text) throws IOException {
        String id = text.replaceFirst("(?i)^https://orcid\\.org/", "");
        if (!id.matches("(?:[0-9]{4}-){3}[0-9]{3}[0-9X]")) {
            throw new IOException("请填写带连字符的 ORCID 或其完整 HTTPS 链接");
        }
        String digits = id.replace("-", "");
        int total = 0;
        for (int i = 0; i < 15; i++) {
            total = 2 * (total + digits.charAt(i) - '0') % 11;
        }
        if ("0123456789X".charAt((12 - total) % 11) != digits.charAt(15)) {
            throw new IOException("ORCID 末位校验字符不符");
        }
        return "https://orcid.org/" + id;
    }

    static String disclosureTemplate() {
        var form = new StringBuilder("# 留空匿名。每位作者一行，按署名顺序填写本地别名。\n"
                + "# 仅印英文署名。额外披露字段写在别名后的竖线右侧，多个用逗号分隔。\n"
                + "# 可选 " + String.join("、", DISCLOSABLE) + "\n"
                + "# 声明留空不印。仅在本篇确认后填写英文原文。\n作者=\n");
        DECLARATIONS.forEach(key -> form.append(key).append("=\n"));
        return form.toString();
    }

    static IdentityBook.Snapshot select(Map<String, Map<String, String>> cards, String form) throws IOException {
        var choices = new ArrayList<String>();
        var declarations = parse(form, DECLARATIONS, choices);
        declarations.values().removeIf(IdentityForm::blank);
        var authors = new ArrayList<Map<String, String>>();
        var used = new HashSet<String>();
        boolean corresponding = false;
        for (String choice : choices) {
            String[] parts = choice.split("\\|", 2);
            String alias = parts[0].strip();
            var card = cards.get(alias);
            if (card == null || blank(alias) || blank(card.get("英文署名")) || !used.add(alias)) {
                throw new IOException("请核对作者别名和英文署名，每张卡只选一次");
            }
            card = currentCard(card);
            var author = new LinkedHashMap<String, String>();
            author.put("英文署名", card.get("英文署名"));
            if (parts.length == 2) {
                for (String key : parts[1].split("[,，]", -1)) {
                    key = key.strip();
                    String value = card.getOrDefault(key, "");
                    if (!DISCLOSABLE.contains(key) || blank(value) || author.containsKey(key)) {
                        throw new IOException("披露字段为空、重复或不在可选范围内");
                    }
                    if (ROLE_LABELS.containsKey(key)) {
                        if (!value.equals("是") || key.equals("通信作者") && corresponding) {
                            throw new IOException("请核对身份选择和唯一通信作者");
                        }
                        corresponding |= key.equals("通信作者");
                        value = ROLE_LABELS.get(key);
                    }
                    author.put(key, value);
                }
            }
            authors.add(author);
        }
        if (authors.isEmpty() && !declarations.isEmpty()) {
            throw new IOException("请先选择本篇作者，再填写署名版声明");
        }
        return new IdentityBook.Snapshot(authors, declarations);
    }

    private static Map<String, String> parse(String form, List<String> keys, List<String> authors) throws IOException {
        var values = new LinkedHashMap<String, String>();
        for (String line : form.lines().toList()) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            int split = line.indexOf('=');
            // Count the stable key length so a previously valid full-length value remains editable.
            String key = split > 0 ? line.substring(0, split).strip() : "";
            boolean renamed = authors == null && key.equals(PRIVATE_LABEL);
            int extra = renamed ? PRIVATE_LABEL.length() - PRIVATE_KEY.length() : 0;
            if (split <= 0 || line.length() > 4096 + extra || line.codePoints().anyMatch(IdentityForm::unsafeCharacter)) {
                throw new IOException("每行请填写字段名、等号和纯文本内容");
            }
            if (renamed) key = PRIVATE_KEY;
            String value = line.substring(split + 1).strip();
            if (authors != null && key.equals("作者")) {
                if (!blank(value)) authors.add(value);
            } else if (!keys.contains(key) || values.putIfAbsent(key, value) != null) {
                throw new IOException("请核对字段名，避免重复填写");
            }
        }
        return values;
    }

    static void verifySelection(List<Map<String, String>> authors, Map<String, String> declarations) {
        if (!DECLARATIONS.containsAll(declarations.keySet()) || authors.isEmpty() && !declarations.isEmpty()
                || declarations.values().stream().anyMatch(IdentityForm::invalidValue)) {
            throw new IllegalArgumentException("请核对本篇声明");
        }
        boolean corresponding = false;
        for (var author : authors) {
            if (author.values().stream().anyMatch(IdentityForm::invalidValue) || blank(author.get("英文署名"))
                    || !author.keySet().iterator().next().equals("英文署名")
                    || author.keySet().stream().skip(1).anyMatch(key -> !DISCLOSABLE.contains(key))) {
                throw new IllegalArgumentException("请核对本篇署名");
            }
            // A restored snapshot bypasses the card editor. Roles are fixed labels, never free text.
            for (var role : ROLE_LABELS.entrySet()) {
                if (author.containsKey(role.getKey()) && !role.getValue().equals(author.get(role.getKey()))) {
                    throw new IllegalArgumentException("请核对本篇作者身份");
                }
            }
            if (author.containsKey("通信作者")) {
                if (corresponding) throw new IllegalArgumentException("请核对唯一通信作者");
                corresponding = true;
            }
            try {
                if (author.containsKey("ORCID") && !orcid(author.get("ORCID")).equals(author.get("ORCID"))) {
                    throw new IllegalArgumentException("署名标识格式有误");
                }
                if (author.containsKey("邮箱")) checkMailbox(author.get("邮箱"));
            } catch (IOException invalid) {
                throw new IllegalArgumentException("请核对本篇署名");
            }
        }
    }

    // Preserve joiners inside names. Joiners and non-breaking spaces alone leave a field empty.
    static boolean blank(String value) {
        return value == null || value.codePoints().allMatch(c -> Character.isWhitespace(c)
                || Character.isSpaceChar(c) || c == 0x200c || c == 0x200d);
    }

    private static boolean invalidValue(String value) {
        return value == null || value.isBlank() || value.length() > 4096
                || value.codePoints().anyMatch(IdentityForm::unsafeCharacter);
    }

    // Keep joiners used in names, but prevent hidden rows or direction overrides in the preview.
    private static boolean unsafeCharacter(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            case Character.FORMAT -> codePoint != 0x200c && codePoint != 0x200d;
            default -> false;
        };
    }

    static String heading(String key) {
        return HEADINGS.get(DECLARATIONS.indexOf(key));
    }
}
