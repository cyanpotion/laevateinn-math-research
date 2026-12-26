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
import java.util.StringJoiner;
import java.util.UUID;

import static java.util.stream.Collectors.joining;

/** Profile-only identity cards. No access to paper repositories, rules, accounts or external services. */
public final class IdentityBook {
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

    /** Retrieve another saved card by local alias. */
    public String template(String alias) throws IOException {
        var card = decode(file.read()).cards.get(alias);
        if (card == null) throw new IOException("找不到所选身份卡");
        return editable(card);
    }

    private static String editable(Map<String, String> card) {
        String form = IdentityForm.template(card);
        return form + revision(form) + "\n";
    }

    private static String revision(String form) {
        return REVISION + UUID.nameUUIDFromBytes(form.getBytes(StandardCharsets.UTF_8));
    }

    /** Saved local display names, in creation order. */
    public List<String> aliases() throws IOException {
        return List.copyOf(decode(file.read()).cards.keySet());
    }

    /** Save the current card or a new alias. A single 切换=alias line selects an existing card. */
    public void save(String form) throws IOException {
        String input = form.strip();
        boolean select = input.startsWith("切换=");
        var values = select ? Map.<String, String>of() : IdentityForm.card(input);
        String alias = select ? input.substring("切换=".length()).strip() : values.get("别名");
        file.update(bytes -> {
            var book = decode(bytes);
            if (select) {
                if (!book.cards.containsKey(alias)) throw new IOException("找不到要切换的身份卡");
            } else {
                var previous = book.cards.get(alias);
                if (previous != null && !previous.equals(values)) {
                    if (!alias.equals(book.current)) throw new IOException("别名已使用，请先切换到这张卡再编辑");
                    // A concurrently added, different alias must still be saved.
                    String expected = revision(IdentityForm.template(previous));
                    if (input.lines().map(String::strip).filter(row -> row.startsWith(REVISION))
                            .anyMatch(row -> !row.equals(expected))) {
                        throw new IOException("这张身份卡已变更，请重新打开后核对");
                    }
                }
                book.cards.put(alias, values);
            }
            return JSON.writeValueAsBytes(new Book(alias, book.cards, book.bindings));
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
        String key = key(paperId, edition);
        file.update(bytes -> {
            Book book = decode(bytes);
            Snapshot selected = IdentityForm.select(book.cards, choices);
            Snapshot old = book.bindings.putIfAbsent(key, selected);
            if (old != null && !old.equals(selected)) {
                throw new IOException("本版已有署名选择，请在新稿核对后应用");
            }
            return JSON.writeValueAsBytes(book);
        });
        return snapshot(paperId, edition);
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
                if (!entry.getKey().equals(card.get("别名"))
                        || !card.equals(IdentityForm.card(IdentityForm.template(card)))) {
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
