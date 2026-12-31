package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Private, in-memory draft. Only IdentityBook validates and writes a card under the profile lock. */
final class StudioIdentityFields {
    private static final String ALIAS = "别名";
    private static final String REVISION = "# 请保留卡片版本 ";
    private final IdentityBook book;
    private final LinkedHashMap<String, String> draft = new LinkedHashMap<>();
    private Map<String, String> original;
    private List<String> aliases;
    private String revision;

    StudioIdentityFields(IdentityBook book) throws IOException {
        this.book = book;
        reload();
    }

    boolean independent() { return IdentityBook.independent(draft); }
    boolean enabled(String key) { return !independent() || !IdentityBook.AFFILIATION_FIELDS.contains(key); }

    // Keep the uncommitted text in the draft for a change of mind. A successful save
    // reloads the effective fields and discards the hidden text.
    Map<String, String> values() {
        var visible = new LinkedHashMap<>(draft);
        visible.replaceAll((key, value) -> get(key));
        return Collections.unmodifiableMap(visible);
    }
    Map<String, String> preview() { return IdentityBook.previewCard(original, draft); }
    String get(String key) { return enabled(key) ? draft.get(key) : ""; }
    boolean dirty() { return !original.equals(draft); }
    List<String> aliases() { return aliases; }

    /** A pending alias edit must never redirect deletion to another saved card. */
    String alias() { return original.get(ALIAS); }

    void set(String key, String value) {
        if (!draft.containsKey(key)) throw new IllegalArgumentException("请核对身份卡字段");
        if (!enabled(key)) throw new IllegalArgumentException("独立研究者不能填写机构资料");
        if (value == null || value.codePoints().anyMatch(c -> switch (Character.getType(c)) {
            case Character.CONTROL, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            case Character.FORMAT -> c != 0x200c && c != 0x200d;
            default -> false;
        })) {
            throw new IllegalArgumentException("每个身份卡字段只能填写一行纯文本");
        }
        draft.put(key, value);
    }

    void blank() {
        draft.replaceAll((key, value) -> "");
        original = Map.copyOf(draft);
        // A blank editor needs its own revision. A two-step create and edit could leave a partial card.
        revision = IdentityBook.blankTemplate().lines().toList().getLast();
    }

    void save() throws IOException {
        String target = get(ALIAS).strip();
        if (target.isEmpty()) target = "默认";
        if (!target.equals(alias()) && aliases.contains(target)) {
            throw new IOException("该别名已使用，请切换到对应的身份卡再编辑");
        }
        var form = new StringBuilder();
        values().forEach((key, value) -> form.append(key).append('=').append(value).append('\n'));
        book.save(form.append(revision).toString());
        reload();
    }

    void select(String alias) throws IOException {
        if (alias == null || !aliases.contains(alias)) throw new IOException("找不到所选身份卡");
        book.save("切换=" + alias);
        reload();
    }

    void delete(String fallbackAlias) throws IOException {
        if (alias().isEmpty()) throw new IOException("当前没有已保存的身份卡");
        if (fallbackAlias == null || !fallbackAlias.isEmpty() && !aliases.contains(fallbackAlias)) {
            throw new IOException("请核对删除后要切换的身份卡");
        }
        book.save("确认删除=" + alias() + "\n删除后切换=" + fallbackAlias + "\n" + revision);
        reload();
    }

    private void reload() throws IOException {
        var rows = book.template().lines().toList();
        if (rows.isEmpty() || !rows.getLast().startsWith(REVISION)) {
            throw new IOException("身份卡缺少版本行，请重新打开后核对");
        }
        var fields = new LinkedHashMap<String, String>();
        for (var row : rows) {
            if (row.startsWith("#") || row.isBlank()) continue;
            int split = row.indexOf('=');
            if (split < 1 || fields.putIfAbsent(row.substring(0, split), row.substring(split + 1)) != null) {
                throw new IOException("请核对身份卡模板中的字段");
            }
        }
        var names = book.aliases();
        String current = fields.get(ALIAS);
        if (current == null || (names.isEmpty() ? !current.isEmpty() : !names.contains(current))) {
            throw new IOException("身份卡已变更，请重新打开后核对");
        }
        aliases = names;
        revision = rows.getLast();
        original = fields;
        draft.clear();
        draft.putAll(fields);
    }
}
