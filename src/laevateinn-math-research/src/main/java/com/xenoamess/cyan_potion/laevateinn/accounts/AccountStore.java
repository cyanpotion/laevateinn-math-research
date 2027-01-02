package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** Only the roster and ChatGptAuth registration metadata belong on disk. */
final class AccountStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FILE = "chatgpt-registration.json";
    private static final String DIRECTORY = "accounts";
    private static final String INDEX = "roster.json";
    private static final int MAX_ROSTER = 16 * 1024 * 1024;
    private static final Pattern PRIVATE_ALIAS = Pattern.compile(
            "(?i)[\\p{L}\\p{N}._%+-]@[\\p{L}\\p{N}-]+\\.[\\p{L}\\p{N}-]+"
                    + "|(?<![a-z0-9_])(?:bearer\\h+[a-z0-9._~+/=-]+|sk-[a-z0-9_-]{12,})"
                    + "|(?:password|passwd|api[ _-]?key|access[ _-]?token|密码|令牌|密钥)\\h*[:=]\\h*\\S");

    // Mirrors ChatGptAuth's on-disk registration. All workspaces on this host use the same host ID.
    private record Binding(String host, String client, String subjectHash) {}
    private record Roster(String host, List<Entry> entries) {}
    // Older rosters have a null lastStop. Keep the marker across resume so an in-flight
    // token refresh in a different window can detect a pause followed by a resume.
    // stoppedAt is the local receipt time only. Older rosters deserialize it as zero (unknown).
    record Entry(UUID id, String alias, String client, String subjectHash, long verifiedAt, boolean limited,
                 UUID lastStop, long stoppedAt, Boolean enabled, boolean automaticName) {
        Entry {
            // Rosters written before the switch was added allowed every registration.
            if (enabled == null) enabled = true;
        }

        Entry withEnabled(boolean value) {
            return new Entry(id, alias, client, subjectHash, verifiedAt, limited, lastStop, stoppedAt, value, automaticName);
        }

        Entry withLimit(boolean value, UUID stop, long receivedAt) {
            return new Entry(id, alias, client, subjectHash, verifiedAt, value, stop, receivedAt, enabled, automaticName);
        }
    }

    private final Path profile;
    private final String host;
    private List<Entry> entries;

    AccountStore(Path directory) throws IOException {
        profile = directory.toAbsolutePath().normalize();
        var stored = read();
        if (stored.isEmpty()) {
            ProfileFiles.update(profile, DIRECTORY, INDEX, current -> {
                if (current.isPresent()) return current.get();
                Path original = profile.resolve(FILE);
                Binding first = Files.notExists(original)
                        ? new Binding("urn:uuid:" + UUID.randomUUID(), null, null) : readBinding(original);
                List<Entry> initial = List.of();
                if (first.client() != null) {
                    var id = UUID.randomUUID();
                    register(id, first);
                    initial = List.of(new Entry(id, "已有 ChatGPT 账号", first.client(), first.subjectHash(),
                            0, false, null, 0, true, false));
                }
                return JSON.writeValueAsBytes(new Roster(first.host(), initial));
            });
            stored = read();
        }
        Roster roster = decode(stored);
        host = roster.host();
        entries = List.copyOf(roster.entries());
    }

    private Optional<byte[]> read() throws IOException {
        return ProfileFiles.read(profile, DIRECTORY, INDEX, MAX_ROSTER);
    }

    private static Roster decode(Optional<byte[]> stored) throws IOException {
        Roster roster = JSON.readValue(stored.orElseThrow(AccountStore::changed), Roster.class);
        if (roster == null || roster.entries() == null || roster.host() == null || !roster.host().startsWith("urn:uuid:")) {
            throw new IOException("ChatGPT 账号列表损坏。");
        }
        var ids = new HashSet<UUID>();
        var clients = new HashSet<String>();
        for (Entry entry : roster.entries()) {
            if (entry == null || entry.id() == null || !ids.add(entry.id()) || entry.alias() == null
                    || entry.alias().isBlank() || (entry.client() != null && !clients.add(entry.client()))) {
                throw new IOException("ChatGPT 账号列表包含无效或重复的注册。");
            }
        }
        return roster;
    }

    List<Entry> entries() {
        return entries;
    }

    Path directory(UUID id) {
        return profile.resolve(DIRECTORY).resolve(id.toString());
    }

    Entry entry(UUID id) {
        return entries.stream().filter(e -> e.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("找不到该 ChatGPT 注册。"));
    }

    UUID add(String alias) throws IOException {
        var entry = new Entry(UUID.randomUUID(), checkedAlias(alias, null), null, null, 0, false, null, 0, true, false);
        var updated = new ArrayList<>(entries);
        updated.add(entry);
        ProfileFiles.update(profile, DIRECTORY, INDEX, current -> {
            requireCurrent(current);
            register(entry.id(), new Binding(host, null, null));
            return JSON.writeValueAsBytes(new Roster(host, updated));
        });
        entries = List.copyOf(updated);
        return entry.id();
    }

    private void register(UUID id, Binding binding) throws IOException {
        Path directory = Files.createDirectory(directory(id));
        Files.write(directory.resolve(FILE), JSON.writeValueAsBytes(binding), StandardOpenOption.CREATE_NEW);
    }

    // A pending login needs the shared host ID, but does not yet belong to the roster.
    UUID prepareLogin() throws IOException {
        requireCurrent(read());
        UUID id = UUID.randomUUID();
        register(id, new Binding(host, null, null));
        return id;
    }

    void addVerified(UUID id) throws IOException {
        var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        entries.forEach(e -> names.add(displayName(e.alias())));
        String alias = uniqueName(names, "ChatGPT " + id.toString().substring(0, 8));
        var pending = new Entry(id, alias, null, null, 0, false, null, 0, true, true);
        var updated = new ArrayList<>(entries);
        updated.add(verified(pending));
        save(updated);
    }

    // Called under the session vault lock, after the saved renewal is gone. Keep every unrelated file.
    void delete(UUID id) throws IOException {
        Entry owner = entry(id);
        var updated = new ArrayList<>(entries);
        updated.remove(owner);
        Path registration = directory(id).resolve(FILE);
        var removed = new AtomicReference<Binding>();
        try {
            ProfileFiles.update(profile, DIRECTORY, INDEX, current -> {
                requireCurrent(current);
                Binding original = binding(owner);
                byte[] next = JSON.writeValueAsBytes(new Roster(host, updated));
                Files.delete(registration);
                removed.set(original);
                return next;
            });
        } catch (IOException failure) {
            // A failed atomic replacement must leave a signed-out registration that can be retried.
            if (removed.get() != null) {
                try {
                    RecoveryFiles.attributes(directory(id));
                    Files.write(registration, JSON.writeValueAsBytes(removed.get()), StandardOpenOption.CREATE_NEW);
                } catch (IOException restore) {
                    failure.addSuppressed(restore);
                }
            }
            throw failure;
        }
        entries = List.copyOf(updated);
    }

    void discardLogin(UUID id) throws IOException {
        Path registration = directory(id).resolve(FILE);
        if (host.equals(readBinding(registration).host())) Files.delete(registration);
    }

    // The vault has closed. Remove only empty lock/renewal files and empty directories.
    void removeEmptyDirectory(UUID id) {
        Path root = directory(id);
        Path session = root.resolve("session");
        try {
            if (!RecoveryFiles.attributes(root).isDirectory() || !Files.notExists(root.resolve(FILE))) return;
            for (Path file : List.of(root.resolve(".renewal.lock"), session.resolve("renewal.bin"),
                    session.resolve(".profile.lock"))) {
                try {
                    RecoveryFiles.read(file, 0);
                    Files.delete(file);
                } catch (NoSuchFileException absent) {
                    // A login without a saved renewal may never have created any of these files.
                }
            }
            if (!Files.notExists(session) && RecoveryFiles.attributes(session).isDirectory()) Files.delete(session);
            Files.delete(root);
        } catch (IOException | SecurityException ignored) {
            // Never recurse or discard an unknown file just to clean up a retired directory.
        }
    }

    void rename(UUID id, String alias) throws IOException {
        Entry e = entry(id);
        replace(new Entry(id, checkedAlias(alias, id), e.client(), e.subjectHash(), e.verifiedAt(),
                e.limited(), e.lastStop(), e.stoppedAt(), e.enabled(), false));
    }

    void setEnabled(UUID id, boolean enabled) throws IOException {
        replace(entry(id).withEnabled(enabled));
    }

    private String checkedAlias(String value, UUID except) {
        String alias = value == null ? "" : value.strip();
        // Check only newly entered aliases. A player must still be able to rename an old entry.
        if (hasPrivateAlias(alias)) {
            throw new IllegalArgumentException("账号别名请勿填写邮箱、密码或令牌。");
        }
        String visible = displayName(alias);
        if (visible.isEmpty() || alias.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT || c == '\u2028' || c == '\u2029')
                || entries.stream().anyMatch(e -> !e.id().equals(except)
                        && displayName(e.alias()).equalsIgnoreCase(visible))) {
            throw new IllegalArgumentException("请使用非空且不重复的单行账号别名。");
        }
        return alias;
    }

    // The account card normalizes before stripping spaces. Keep the player's spelling on disk.
    static String displayName(String alias) {
        return Normalizer.normalize(alias, Normalizer.Form.NFKC).strip();
    }

    static String uniqueName(Set<String> names, String base) {
        String name = base;
        for (int suffix = 2; !names.add(displayName(name)); suffix++) name = base + " (" + suffix + ")";
        return name;
    }

    static boolean hasPrivateAlias(String alias) {
        return alias != null && PRIVATE_ALIAS.matcher(displayName(alias).replaceAll("\\p{Cf}", "")).find();
    }

    void move(UUID id, int position) throws IOException {
        Entry e = entry(id);
        var updated = new ArrayList<>(entries);
        updated.remove(e);
        updated.add(position, e);
        save(updated);
    }

    void verified(UUID id) throws IOException {
        replace(verified(entry(id)));
    }

    private Entry verified(Entry e) throws IOException {
        Binding binding = binding(e);
        if (binding.client() == null) {
            throw new IOException("请使用独立的 ChatGPT 注册。");
        }
        return new Entry(e.id(), e.alias(), binding.client(), binding.subjectHash(), System.currentTimeMillis(),
                e.limited(), e.lastStop(), e.stoppedAt(), true, e.automaticName());
    }

    void limit(UUID id, boolean value) throws IOException {
        Entry e = entry(id);
        if (!value) {
            resume(e);
            return;
        }
        // A late usage stop must survive another window's edits, without reverting those edits.
        UUID stop = UUID.randomUUID();
        long receivedAt = System.currentTimeMillis();
        ProfileFiles.update(profile, DIRECTORY, INDEX, current -> {
            Roster roster = decode(current);
            Entry owner = matching(roster, e);
            var updated = new ArrayList<>(roster.entries());
            updated.set(updated.indexOf(owner), owner.withLimit(true, stop, receivedAt));
            return JSON.writeValueAsBytes(new Roster(host, updated));
        });
        observeStatus(e, e.withLimit(true, stop, receivedAt));
    }

    private void resume(Entry expected) throws IOException {
        // Confirmation names the registration, not its row. Preserve another window's priority
        // change only if every registration and stop marker still matches the reviewed snapshot.
        var updated = new ArrayList<Entry>();
        ProfileFiles.update(profile, DIRECTORY, INDEX, current -> {
            Roster roster = decode(current);
            if (!host.equals(roster.host()) || !new HashSet<>(entries).equals(new HashSet<>(roster.entries()))) {
                throw changed();
            }
            updated.addAll(roster.entries());
            updated.set(updated.indexOf(expected), expected.withLimit(false, expected.lastStop(), 0));
            return JSON.writeValueAsBytes(new Roster(host, updated));
        });
        entries = List.copyOf(updated);
    }

    // Read against an immutable registration outside the picker lock. Never mutate entries here.
    Entry statusOnDisk(Entry expected) throws IOException {
        Entry current = matching(decode(read()), expected);
        if (!current.limited() && !Objects.equals(current.lastStop(), expected.lastStop())) throw changed();
        return current;
    }

    // Apply a checked stop to the latest local row without undoing a concurrent rename or toggle.
    void observeStatus(Entry expected, Entry current) {
        Entry local = entry(expected.id());
        Entry next = local;
        if (local == expected && local.enabled() && !current.enabled()) next = local.withEnabled(false);
        if (current.limited()) next = next.withLimit(true, current.lastStop(), current.stoppedAt());
        if (next == local) return;
        var updated = new ArrayList<>(entries);
        updated.set(entries.indexOf(local), next);
        entries = List.copyOf(updated);
    }

    private Entry matching(Roster roster, Entry expected) throws IOException {
        if (!host.equals(roster.host())) throw changed();
        return roster.entries().stream().filter(e -> e.id().equals(expected.id())
                && Objects.equals(e.client(), expected.client()) && Objects.equals(e.subjectHash(), expected.subjectHash()))
                .findFirst().orElseThrow(AccountStore::changed);
    }

    // Defer each binding check to login so a damaged registration cannot block other accounts.
    void check(UUID id) throws IOException {
        requireCurrent(read());
        binding(entry(id));
    }

    private Binding binding(Entry entry) throws IOException {
        Binding binding = readBinding(directory(entry.id()).resolve(FILE));
        if (!host.equals(binding.host()) || (entry.client() != null && !entry.client().equals(binding.client()))
                || (entry.subjectHash() != null && !entry.subjectHash().equals(binding.subjectHash()))
                || (binding.client() != null && entries.stream().anyMatch(row ->
                    !row.id().equals(entry.id()) && binding.client().equals(row.client())))) {
            throw new IOException("ChatGPT 本机注册不匹配，请检查账号目录。");
        }
        return binding;
    }

    private static Binding readBinding(Path path) throws IOException {
        Binding b = JSON.readValue(RecoveryFiles.read(path, 1024 * 1024), Binding.class);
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
        ProfileFiles.update(profile, DIRECTORY, INDEX, current -> {
            requireCurrent(current);
            return JSON.writeValueAsBytes(new Roster(host, updated));
        });
        entries = List.copyOf(updated);
    }

    private void requireCurrent(Optional<byte[]> current) throws IOException {
        if (!new Roster(host, entries).equals(decode(current))) throw changed();
    }

    private static IOException changed() {
        return new IOException("ChatGPT 账号档案已在其他窗口变更，请重新打开研究室核对。");
    }
}
