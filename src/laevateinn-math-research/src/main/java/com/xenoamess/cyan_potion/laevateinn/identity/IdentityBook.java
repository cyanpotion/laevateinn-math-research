package com.xenoamess.cyan_potion.laevateinn.identity;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

import static java.util.stream.Collectors.joining;

/** Profile-only identity cards. No access to paper repositories, rules, accounts or external services. */
public final class IdentityBook {
    /** Institution-specific fields, distinct from the author's own contact address. */
    public static final Set<String> AFFILIATION_FIELDS = Set.of("机构", "院系", "实验室", "职务", "其他机构", "机构地址");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .withCoercionConfig(LogicalType.Textual, c -> c
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();
    private static final String REVISION = "# 请保留卡片版本 ";
    private static final String CREATE = "新建空卡=";
    private static final String DELETE = "确认删除=";
    private static final String NEXT = "删除后切换=";
    private static final String EDITOR_HINT = "# 更换或清空机构会移除未改动的旧院系、实验室、职务及机构地址。";
    private static final Snapshot ANONYMOUS = new Snapshot(List.of(), Map.of());
    private final PrivateFile file;

    private record Book(String current, Map<String, Map<String, String>> cards, Map<String, Snapshot> bindings) {
        @Override public String toString() {
            return "Private identity book";
        }
    }

    /** The profile is the only source and destination. Opening a blank card creates no files. */
    public IdentityBook(Path profile) {
        file = new PrivateFile(profile);
    }

    /** Current local form. Display only in a private editor. */
    public String template() throws IOException {
        Book book = decode(file.read());
        String hint = book.cards.size() < 2 ? "" : "# 已存别名　" + String.join("、", book.cards.keySet())
                + "\n# 切换卡片请清空表单，只填 切换=别名 并确认，然后重新打开。\n";
        return hint + editable(book.cards.getOrDefault(book.current, Map.of()));
    }

    /** Unsaved draft with a blank revision, so saving cannot replace an existing card. */
    public static String blankTemplate() {
        return editable(Map.of());
    }

    /** A blank or negative answer allows institutional details. */
    public static boolean independent(Map<String, String> card) {
        return "是".equals(card.getOrDefault("独立研究者", "").strip());
    }

    /** Local card artwork uses the same inherited-field rules as save, even while contacts are incomplete. */
    public static Map<String, String> previewCard(Map<String, String> source, Map<String, String> draft) {
        var edited = IdentityForm.currentCard(draft);
        edited.replaceAll((key, value) -> IdentityForm.blank(value) ? "" : value.strip());
        if (draft.get("别名").strip().isEmpty()) edited.put("别名", "默认");
        String id = edited.get("ORCID");
        if (!id.isEmpty() && !id.equals(source.get("ORCID"))) {
            try {
                // The short spelling of an old identifier is still inherited.
                edited.put("ORCID", IdentityForm.orcid(id));
            } catch (IOException incomplete) {
                // Show the partial draft. Saving still requires a valid check digit.
            }
        }
        if (!source.get("别名").isEmpty()) IdentityForm.clearInherited(IdentityForm.currentCard(source), edited);
        // Normalization is for comparison only. Do not publish a fallback alias or rewrite the player's text.
        edited.replaceAll((key, value) -> value.isEmpty() || IdentityForm.blank(draft.get(key)) ? "" : draft.get(key));
        return Collections.unmodifiableMap(edited);
    }

    /** Retrieve another saved card by local alias. */
    public String template(String alias) throws IOException {
        var card = decode(file.read()).cards.get(alias);
        if (card == null) throw new IOException("找不到所选身份卡");
        return editable(card);
    }

    private static String editable(Map<String, String> card) {
        String management = card.isEmpty() ? "" :
                "# 若要从空白开始，清空表单，只填「新建空卡=新别名」，确认后重新打开。\n"
                + "# 删除本卡仅保留末尾版本行，在它上面依次写两行「确认删除=当前别名」和「删除后切换=其他别名」。\n"
                + "# 最后一张卡的第二行填「删除后切换=」。已导出、已署名的文件和已冻结的旧版署名仍会保留。\n";
        return management + EDITOR_HINT + "\n"
                + "# 独立研究者选「是」时，保存会移除机构、院系、实验室、职务、其他机构和机构地址。\n"
                + "# 清空本卡英文署名会移除未改动的作者与联系资料。昵称和已冻结的署名不变。\n"
                + "# 同时更换别名和英文署名时按另一位作者另存，只保留改过的字段。\n"
                + IdentityForm.template(IdentityForm.currentCard(card)) + revision(card) + "\n";
    }

    private static String revision(Map<String, String> card) {
        String form = IdentityForm.revisionTemplate(card);
        return REVISION + UUID.nameUUIDFromBytes(form.getBytes(StandardCharsets.UTF_8));
    }

    /** Saved local display names, in creation order. */
    public List<String> aliases() throws IOException {
        return List.copyOf(decode(file.read()).cards.keySet());
    }

    /** Save an edited form or perform one explicit card operation described in the private editor. */
    public void save(String form) throws IOException {
        String input = form.strip();
        if (input.lines().allMatch(row -> row.isBlank() || row.stripLeading().startsWith("#"))) {
            throw new IOException("请填写表单，或取消编辑以保留原卡");
        }
        if (input.startsWith(DELETE)) {
            remove(input.lines().toList());
            return;
        }
        boolean create = input.startsWith(CREATE);
        if (create) {
            String name = input.substring(CREATE.length()).strip();
            if (name.isEmpty() || input.lines().count() != 1) throw new IOException("请单独填写新卡别名");
            input = "别名=" + name;
        }
        boolean select = input.startsWith("切换=");
        var values = select ? Map.<String, String>of() : IdentityForm.card(input);
        String alias = select ? input.substring("切换=".length()).strip() : values.get("别名");
        var stamps = input.lines().map(String::strip).filter(row -> row.startsWith(REVISION)).toList();
        // Handwritten field lists are still accepted. A truncated prefilled sheet must not
        // bypass the revision check and silently recreate a card deleted in another window.
        if (stamps.isEmpty() && input.lines().anyMatch(row -> row.strip().equals(EDITOR_HINT))) {
            throw new IOException("身份卡缺少版本行，请重新打开后核对");
        }
        file.update(bytes -> {
            var book = decode(bytes);
            if (select) {
                if (!book.cards.containsKey(alias)) throw new IOException("找不到要切换的身份卡");
            } else {
                var previous = book.cards.get(alias);
                if (create && previous != null) throw new IOException("该别名已使用，请为新卡选择其他别名");
                if (previous != null && !previous.equals(values) && !alias.equals(book.current)) {
                    throw new IOException("别名已使用，请先切换到这张卡再编辑");
                }
                // Validate the source of prefilled fields even when the player saves under a new alias.
                if (!stamps.isEmpty()) {
                    var source = previous != null ? previous : book.cards.getOrDefault(book.current, Map.of());
                    String stamp = stamps.getFirst();
                    boolean newBlank = previous == null && stamp.equals(revision(Map.of()));
                    if (stamps.size() != 1 || !newBlank && !stamp.equals(revision(source))) {
                        throw new IOException("这张身份卡已变更，请重新打开后核对");
                    }
                    if (!newBlank) IdentityForm.clearInherited(IdentityForm.currentCard(source), values);
                }
                book.cards.put(alias, values);
            }
            return JSON.writeValueAsBytes(new Book(alias, book.cards, book.bindings));
        });
    }

    private void remove(List<String> rows) throws IOException {
        if (rows.size() != 3 || !rows.get(1).startsWith(NEXT)) {
            throw new IOException("请填两行删除确认，并保留版本行");
        }
        String alias = rows.getFirst().substring(DELETE.length()).strip();
        String next = rows.get(1).substring(NEXT.length()).strip();
        file.update(bytes -> {
            var book = decode(bytes);
            var card = book.cards.get(alias);
            if (card == null || !alias.equals(book.current)
                    || !rows.getLast().equals(revision(card))) {
                throw new IOException("请重新打开当前卡片并核对版本");
            }
            if (book.cards.size() == 1 ? !next.isEmpty() : alias.equals(next) || !book.cards.containsKey(next)) {
                throw new IOException("请选择其余卡片之一，删除最后一张时留空");
            }
            book.cards.remove(alias);
            return JSON.writeValueAsBytes(new Book(next, book.cards, book.bindings));
        });
    }

    /** Every new edition begins with an unselected, anonymous form. */
    public String disclosureTemplate() {
        return IdentityForm.disclosureTemplate();
    }

    /** Show exactly which fields would be used, without creating a binding. */
    public Snapshot preview(String choices) throws IOException {
        return IdentityForm.select(decode(file.read()).cards, choices);
    }

    /** Explicitly freeze selected fields for one edition. Conflicting changes need a new edition. */
    public Snapshot bind(String paperId, int edition, String choices) throws IOException {
        freeze(key(paperId, edition), choices, null);
        return snapshot(paperId, edition);
    }

    /**
     * Confirm a non-anonymous local preview. Re-select and freeze under the same profile lock.
     *
     * @param paperId local paper identifier
     * @param edition manuscript edition
     * @param choices original disclosure form
     * @param expected exact preview the player confirmed
     * @return the confirmed byline, including when retrying an identical confirmation
     * @throws IOException if the preview is missing, anonymous, stale, conflicts with this edition,
     *                     or the profile cannot be updated
     */
    public Snapshot bind(String paperId, int edition, String choices, Snapshot expected) throws IOException {
        if (expected == null || expected.anonymous() || choices == null) {
            throw new IOException("请先预览并确认非匿名署名");
        }
        freeze(key(paperId, edition), choices, expected);
        return expected;
    }

    private void freeze(String key, String choices, Snapshot expected) throws IOException {
        file.update(bytes -> {
            Book book = decode(bytes);
            Snapshot selected = IdentityForm.select(book.cards, choices);
            if (expected != null && !selected.samePreview(expected)) {
                throw new IOException("署名内容已变化，请重新预览后确认");
            }
            Snapshot old = book.bindings.putIfAbsent(key, selected);
            if (old != null && !old.samePreview(selected)) {
                throw new IOException("本版已有署名选择，请在新稿核对后应用");
            }
            return JSON.writeValueAsBytes(book);
        });
    }

    /** Read a frozen edition. A missing binding never falls back to the current card. */
    public Snapshot snapshot(String paperId, int edition) throws IOException {
        return decode(file.read()).bindings.getOrDefault(key(paperId, edition), ANONYMOUS);
    }

    private static String key(String paperId, int edition) throws IOException {
        if (paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}") || edition < 0) {
            throw new IOException("请核对论文及稿件版本");
        }
        return paperId + "/" + edition;
    }

    private static Book decode(byte[] bytes) throws IOException {
        if (bytes == null) {
            return new Book("", new LinkedHashMap<>(), new LinkedHashMap<>());
        }
        try {
            Book book = JSON.readValue(bytes, Book.class);
            if (book == null || book.bindings == null || book.cards == null || book.current == null
                    || (book.cards.isEmpty() ? !book.current.isEmpty() : !book.cards.containsKey(book.current))
                    || book.bindings.containsValue(null)) {
                throw new IOException();
            }
            for (var entry : book.cards.entrySet()) {
                var card = entry.getValue();
                if (!entry.getKey().equals(card.get("别名")) || !IdentityForm.validStoredCard(card)) {
                    throw new IOException();
                }
            }
            return book;
        } catch (IOException | RuntimeException invalid) {
            // Parser diagnostics can contain names or contact details.
            throw new IOException("身份卡档案无法读取，已保留原件");
        }
    }

    /** Only explicitly selected fields. The submission title, aliases and game nicknames stay private. */
    public record Snapshot(List<Map<String, String>> authors, Map<String, String> declarations) {
        public Snapshot {
            IdentityForm.verifySelection(authors, declarations);
            authors = authors.stream().map(Snapshot::freeze).toList();
            declarations = freeze(declarations);
        }

        private static Map<String, String> freeze(Map<String, String> fields) {
            return Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }

        /** Whether the author block must be empty. */
        public boolean anonymous() {
            return authors.isEmpty();
        }

        private boolean samePreview(Snapshot other) {
            // Map equality alone ignores the order of disclosed fields and declarations.
            return equals(other) && preview().equals(other.preview());
        }

        /** Local preview for the player. Never include in telemetry or assistant context. */
        public String preview() {
            if (anonymous()) return "匿名稿";
            var lines = new StringJoiner("\n");
            for (var author : authors) {
                author.forEach((field, value) -> lines.add(field + "　" + value));
            }
            declarations.forEach((field, value) -> lines.add(field + "　" + value));
            return lines.toString();
        }

        /** Self-contained author block for a local signed copy. Does not execute or compile TeX. */
        public String latex() {
            if (anonymous()) return "\\author{}";
            var byline = authors.stream().map(author -> author.values().stream().map(Snapshot::escape)
                    .collect(joining(" \\\\{} "))).collect(joining(" \\and "));
            var output = new StringBuilder("\\author{").append(byline);
            declarations.forEach((field, value) -> output.append("\\thanks{\\textbf{")
                    .append(IdentityForm.heading(field)).append("} ").append(escape(value)).append("}"));
            return output.append('}').toString();
        }

        private static String escape(String text) {
            var output = new StringBuilder();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '\\' -> output.append("\\textbackslash{}");
                    case '^' -> output.append("\\textasciicircum{}");
                    case '~' -> output.append("\\textasciitilde{}");
                    case '{', '}', '%', '#', '$', '&', '_' -> output.append('\\').append(c);
                    default -> output.append(c);
                }
            }
            return output.toString();
        }

        @Override public String toString() {
            return anonymous() ? "Anonymous" : "Private byline";
        }
    }
}
