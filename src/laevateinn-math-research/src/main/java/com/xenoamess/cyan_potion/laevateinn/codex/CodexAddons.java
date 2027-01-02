package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One registration's private extension catalog. Installation and a live turn grant are separate. */
public final class CodexAddons {
    public enum Kind { SKILL, PLUGIN, APP }

    public record Entry(Kind kind, String id, String name, String description, boolean installed, boolean enabled,
                        boolean selected, boolean available, boolean canAuthorize) {
        @Override public String toString() { return "Codex " + kind; }
    }

    record Key(Kind kind, String id) {}

    // Neither a path nor an install URL supplied by a UI caller may become a native command.
    record Item(Key key, String name, String description, boolean installed, boolean enabled, boolean available,
                Path path, String plugin, String marketplace, String version, URI authorization) {
        Entry show(boolean selected) {
            return new Entry(key.kind(), key.id(), name, description, installed, enabled, selected, available,
                    authorization != null);
        }
        @Override public String toString() { return "Catalog item"; }
    }

    public static final class Selection extends CodexAddonTurn {
        public static final Selection NONE = new Selection(List.of(), null, () -> true);

        private final BooleanSupplier current;

        private Selection(List<Item> items, CodexAddonCatalog catalog, BooleanSupplier current) {
            super(items, catalog);
            this.current = current;
        }

        public boolean valid() { return current.getAsBoolean(); }
    }

    private final BooleanSupplier authorized;
    private final CodexAddonCatalog catalog;
    private final Map<Key, Item> known = new HashMap<>();
    private final Map<Key, Item> selected = new LinkedHashMap<>();
    private volatile Selection active = Selection.NONE;

    public CodexAddons(UUID registration, Path executable, Path profile, NetworkProxy network,
                       BooleanSupplier authorized) {
        this(registration, executable, profile, network, authorized, "");
    }

    public CodexAddons(UUID registration, Path executable, Path profile, NetworkProxy network,
                       BooleanSupplier authorized, String identity) {
        this.catalog = new CodexAddonCatalog(registration, executable, profile, network, authorized, identity);
        this.authorized = Objects.requireNonNull(authorized);
    }

    /** No disk, login or remote work on the rendering thread. */
    public Selection selection() { return active; }

    public synchronized void clear() {
        known.clear();
        selected.clear();
        active = Selection.NONE;
    }

    private void publish() {
        if (selected.isEmpty()) {
            active = Selection.NONE;
            return;
        }
        var snapshot = List.copyOf(selected.values());
        active = new Selection(snapshot, catalog, () -> authorized.getAsBoolean() && active.items == snapshot);
    }

    private void check() throws IOException {
        if (!authorized.getAsBoolean()) {
            clear();
            throw new IOException("Codex extension authorization expired");
        }
    }

    public void setLogin(CodexDeviceLogin login) { catalog.setLogin(login); }

    public synchronized List<Entry> list(Kind kind) throws IOException {
        return list(kind, kind == Kind.APP);
    }

    public synchronized List<Entry> listRemotePlugins() throws IOException {
        return list(Kind.PLUGIN, true);
    }

    private List<Entry> list(Kind kind, boolean online) throws IOException {
        check();
        var result = catalog.list(kind, online);
        check();
        var incoming = new LinkedHashMap<Key, Item>();
        for (var item : result) {
            if (item.key().kind() != kind || incoming.putIfAbsent(item.key(), item) != null)
                throw new IOException("Ambiguous Codex extension");
        }
        known.values().removeIf(item -> item.key().kind() == kind
                && (kind != Kind.PLUGIN || online || item.path() != null));
        known.putAll(incoming);
        if (selected.entrySet().removeIf(e -> e.getKey().kind() == kind && !e.getValue().equals(known.get(e.getKey())))
                || !active.currentSkillPolicy()) publish();
        return incoming.values().stream().map(item -> item.show(selected.containsKey(item.key()))).toList();
    }

    private Item lookup(Entry entry) throws IOException {
        check();
        var key = new Key(entry.kind(), entry.id());
        var item = known.get(key);
        if (item == null || !item.show(selected.containsKey(key)).equals(entry))
            throw new IOException("Refresh the Codex extension list");
        return item;
    }

    public synchronized void select(Entry entry, boolean use) throws IOException {
        var item = lookup(entry);
        if (use && (!item.available() || !item.enabled() || !item.installed()))
            throw new IOException("Codex extension is unavailable");
        if (use) selected.put(item.key(), item);
        else selected.remove(item.key());
        publish();
    }

    private void invalidate(Item item) {
        known.remove(item.key());
        boolean changed = selected.remove(item.key()) != null;
        if (item.key().kind() == Kind.PLUGIN) {
            known.values().removeIf(i -> item.key().id().equals(i.plugin()));
            changed |= selected.values().removeIf(i -> item.key().id().equals(i.plugin()));
        }
        if (changed) publish();
    }

    public synchronized void enable(Entry entry, boolean enabled) throws IOException {
        var item = lookup(entry);
        if (!item.installed() || enabled && !item.available()) throw new IOException("Unavailable Codex extension");
        invalidate(item);
        catalog.enable(item, enabled);
        check();
        if (!active.currentSkillPolicy()) publish();
    }

    /** Return the names of apps for which Codex requested a separate connection. */
    public synchronized List<String> install(Entry entry) throws IOException {
        var item = lookup(entry);
        if (entry.kind() != Kind.PLUGIN || item.installed() || !item.available())
            throw new IOException("Unavailable Codex plugin");
        invalidate(item);
        var names = catalog.install(item);
        check();
        return names;
    }

    public synchronized void uninstall(Entry entry) throws IOException {
        var item = lookup(entry);
        if (entry.kind() != Kind.PLUGIN || !item.installed()) throw new IOException("Unknown Codex plugin");
        invalidate(item);
        catalog.uninstall(item);
        check();
    }

    public synchronized URI authorization(Entry entry) throws IOException {
        var item = lookup(entry);
        if (entry.kind() != Kind.APP || item.authorization() == null) throw new IOException("No app connection URL");
        return item.authorization();
    }

    public synchronized void addMarketplace(String source) throws IOException {
        check();
        catalog.addMarketplace(source);
        check();
    }

    public synchronized void addSkillRoot(Path root) throws IOException {
        check();
        catalog.addSkillRoot(root);
        check();
    }
}
