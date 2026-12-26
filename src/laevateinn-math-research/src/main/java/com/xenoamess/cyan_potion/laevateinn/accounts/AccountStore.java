package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Only the roster and ChatGptAuth registration metadata belong on disk. */
final class AccountStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FILE = "chatgpt-registration.json";

    // Mirrors ChatGptAuth's on-disk registration. All workspaces on this host use the same host ID.
    private record Binding(String host, String client, String subjectHash) {}
    private record Roster(String host, List<Entry> entries) {}
    record Entry(UUID id, String alias, String client, long verifiedAt, boolean limited) {}

    private final Path root;
    private final Path index;
    private final String host;
    private List<Entry> entries = List.of();

    AccountStore(Path directory) throws IOException {
        root = directory.toAbsolutePath().resolve("accounts");
        index = root.resolve("roster.json");
        if (Files.notExists(index)) {
            Path original = directory.resolve(FILE);
            Binding first = Files.notExists(original)
                    ? new Binding("urn:uuid:" + UUID.randomUUID(), null, null) : readBinding(original);
            host = first.host();
            Files.createDirectories(root);
            if (first.client() != null) {
                add("已有 ChatGPT 账号", first);
            } else {
                save(List.of());
            }
            return;
        }
        Roster roster = JSON.readValue(index.toFile(), Roster.class);
        if (roster == null || roster.entries() == null || roster.host() == null || !roster.host().startsWith("urn:uuid:")) {
            throw new IOException("ChatGPT 账号列表损坏。");
        }
        host = roster.host();
        var ids = new HashSet<UUID>();
        var clients = new HashSet<String>();
        for (Entry entry : roster.entries()) {
            if (entry == null || entry.id() == null || !ids.add(entry.id()) || entry.alias() == null
                    || entry.alias().isBlank() || (entry.client() != null && !clients.add(entry.client()))) {
                throw new IOException("ChatGPT 账号列表包含无效或重复的注册。");
            }
        }
        entries = List.copyOf(roster.entries());
    }

    List<Entry> entries() {
        return entries;
    }

    Path directory(UUID id) {
        return root.resolve(id.toString());
    }

    Entry entry(UUID id) {
        return entries.stream().filter(e -> e.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("找不到该 ChatGPT 注册。"));
    }

    UUID add(String alias) throws IOException {
        return add(alias, new Binding(host, null, null));
    }

    private UUID add(String alias, Binding binding) throws IOException {
        var entry = new Entry(UUID.randomUUID(), checkedAlias(alias, null), binding.client(), 0, false);
        Path directory = Files.createDirectory(directory(entry.id()));
        JSON.writeValue(directory.resolve(FILE).toFile(), binding);
        var updated = new ArrayList<>(entries);
        updated.add(entry);
        save(updated);
        return entry.id();
    }

    void rename(UUID id, String alias) throws IOException {
        Entry e = entry(id);
        replace(new Entry(id, checkedAlias(alias, id), e.client(), e.verifiedAt(), e.limited()));
    }

    private String checkedAlias(String value, UUID except) {
        String alias = value == null ? "" : value.strip();
        if (alias.isEmpty() || alias.chars().anyMatch(Character::isISOControl)
                || entries.stream().anyMatch(e -> !e.id().equals(except) && e.alias().equalsIgnoreCase(alias))) {
            throw new IllegalArgumentException("请使用非空且不重复的单行账号别名。");
        }
        return alias;
    }

    void move(UUID id, int position) throws IOException {
        Entry e = entry(id);
        var updated = new ArrayList<>(entries);
        updated.remove(e);
        updated.add(position, e);
        save(updated);
    }

    void verified(UUID id) throws IOException {
        Entry e = entry(id);
        Binding binding = binding(e);
        if (binding.client() == null || entries.stream()
                .anyMatch(row -> !row.id().equals(id) && binding.client().equals(row.client()))) {
            throw new IOException("请使用独立的 ChatGPT 注册。");
        }
        replace(new Entry(id, e.alias(), binding.client(), System.currentTimeMillis(), e.limited()));
    }

    void limit(UUID id, boolean value) throws IOException {
        Entry e = entry(id);
        replace(new Entry(id, e.alias(), e.client(), e.verifiedAt(), value));
    }

    // Defer each binding check to login so a damaged registration cannot block other accounts.
    void check(UUID id) throws IOException {
        binding(entry(id));
    }

    private Binding binding(Entry entry) throws IOException {
        Binding binding = readBinding(directory(entry.id()).resolve(FILE));
        if (!host.equals(binding.host()) || (entry.client() != null && !entry.client().equals(binding.client()))) {
            throw new IOException("ChatGPT 本机注册不匹配，请检查账号目录。");
        }
        return binding;
    }

    private static Binding readBinding(Path path) throws IOException {
        Binding b = JSON.readValue(path.toFile(), Binding.class);
        if (b == null || b.host() == null || !b.host().startsWith("urn:uuid:")
                || (b.client() == null) != (b.subjectHash() == null)
                || (b.client() != null && (b.client().isBlank() || "dynamic_agent_client".equals(b.client())
                    || b.subjectHash().isBlank()))) {
            throw new IOException("ChatGPT 注册记录不完整。");
        }
        return b;
    }

    private void replace(Entry replacement) throws IOException {
        var updated = new ArrayList<>(entries);
        updated.set(entries.indexOf(entry(replacement.id())), replacement);
        save(updated);
    }

    private void save(List<Entry> updated) throws IOException {
        Path temp = Files.createTempFile(root, "roster-", ".tmp");
        try {
            JSON.writeValue(temp.toFile(), new Roster(host, updated));
            Files.move(temp, index, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            entries = List.copyOf(updated);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
