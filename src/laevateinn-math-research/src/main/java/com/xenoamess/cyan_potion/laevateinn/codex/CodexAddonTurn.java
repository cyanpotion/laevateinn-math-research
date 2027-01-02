package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Item;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Kind;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Project the immutable player selection onto one isolated Codex home, thread and turn. */
abstract class CodexAddonTurn {
    final List<Item> items;
    private final Path source;
    private final CodexAddonCatalog catalog;
    private final Set<String> disabled;

    CodexAddonTurn(List<Item> items, CodexAddonCatalog catalog) {
        this.items = items;
        this.catalog = catalog;
        this.source = catalog == null ? null : catalog.home();
        this.disabled = disabledSkills();
    }

    private Set<String> disabledSkills() {
        var policy = new HashSet<String>();
        for (var item : of(Kind.PLUGIN)) policy.addAll(catalog.disabledSkills(item.key().id()));
        return Set.copyOf(policy);
    }

    boolean currentSkillPolicy() { return disabled.equals(disabledSkills()); }

    public abstract boolean valid();

    private void check() throws IOException {
        if (!valid()) throw new IOException("Codex extension grant changed");
    }

    private List<Item> of(Kind kind) {
        return items.stream().filter(i -> i.key().kind() == kind).toList();
    }

    boolean feature(String key) {
        return switch (key) {
            case "plugins" -> items.stream().anyMatch(i -> i.key().kind() == Kind.PLUGIN);
            case "apps" -> items.stream().anyMatch(i -> i.key().kind() == Kind.APP);
            default -> false;
        };
    }

    private boolean bundled(String name) {
        return of(Kind.SKILL).stream().anyMatch(i -> i.name().equals(name)
                && i.path().startsWith(source.resolve("skills/.system")));
    }

    /** Only materialize selected packages. Never inherit the catalog's config, credentials or other plugins. */
    void configure(List<String> command, Path home) throws IOException {
        if (items.isEmpty()) return;
        check();
        for (var name : List.of("apps", "plugins")) {
            if (feature(name)) {
                int index = command.indexOf("features." + name + "=false");
                if (index < 0) throw new IOException("Missing Codex feature policy");
                command.set(index, "features." + name + "=true");
            }
        }
        if (feature("apps")) {
            command.addAll(List.of("-c", "apps._default.enabled=false"));
            for (var app : of(Kind.APP))
                command.addAll(List.of("-c", "apps." + app.key().id() + ".enabled=true"));
        }
        for (var item : of(Kind.PLUGIN)) {
            String id = item.key().id();
            Path cache = Path.of("plugins", "cache", item.marketplace(), item.name());
            Path packageRoot = source.resolve(cache);
            if (!RecoveryFiles.attributes(packageRoot).isDirectory()) throw new IOException("Missing plugin cache");
            if (item.version() != null && Files.exists(packageRoot.resolve(item.version()), NOFOLLOW_LINKS))
                cache = cache.resolve(item.version());
            copy(source.resolve(cache), home.resolve(cache));
            command.addAll(List.of("-c", "plugins." + id + ".enabled=true"));
        }
        for (var skill : of(Kind.SKILL)) {
            if (!bundled(skill.name()) && !withPlugin(skill))
                copy(skill.path().getParent(), copiedSkill(home, skill).getParent());
        }
        var settings = new ArrayList<String>();
        for (String name : skillPolicy()) {
            if (name.contains("'") || name.contains("\"") || name.chars().anyMatch(Character::isISOControl))
                throw new IOException("Invalid Codex skill selector");
            settings.add("{name='" + name + "',enabled=" + bundled(name) + "}");
        }
        command.replaceAll(arg -> arg.startsWith("skills.config=[")
                ? "skills.config=[" + String.join(",", settings) + "]" : arg);
        check();
    }

    private Set<String> skillPolicy() {
        var names = new java.util.TreeSet<>(CodexProcess.BUNDLED_SKILLS);
        // The native skills/list includes two opt-in-only bundled entries in addition to the default four.
        names.add("create-statusline");
        names.add("review-agent");
        names.addAll(disabled);
        return names;
    }

    private boolean withPlugin(Item skill) {
        return skill.plugin() != null && of(Kind.PLUGIN).stream().anyMatch(i -> i.key().id().equals(skill.plugin()));
    }

    private static Path copiedSkill(Path home, Item item) {
        return home.resolve("skills").resolve(item.key().id()).resolve("SKILL.md");
    }

    private static void copy(Path from, Path to) throws IOException {
        if (to.startsWith(from)) throw new IOException("Codex extension contains its destination");
        var original = RecoveryFiles.inspect(from);
        if (!original.attributes().isDirectory()) throw new IOException("Missing Codex extension");
        Files.createDirectories(to.getParent());
        RecoveryFiles.fileKey(to.getParent());
        Files.createDirectory(to);
        try (var files = Files.walk(from)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                if (file.equals(from)) continue;
                var info = RecoveryFiles.inspect(file);
                var dest = to.resolve(from.relativize(file));
                if (info.attributes().isDirectory()) {
                    Files.createDirectory(dest);
                } else {
                    Files.copy(file, dest, NOFOLLOW_LINKS);
                    RecoveryFiles.fileKey(dest);
                    RecoveryFiles.verifyPath(file, List.of(info));
                }
            }
        }
        RecoveryFiles.verifyPath(from, List.of(original));
    }

    boolean verify(JsonNode config) {
        if (!valid()) return false;
        var skills = config.at("/skills/config");
        if (items.isEmpty()) return config.path("plugins").isEmpty() && config.path("apps").isEmpty()
                && CodexProcess.bundledSkillsDisabled(skills);
        var pending = skillPolicy();
        if (!skills.isArray()) return false;
        for (var entry : skills) {
            var name = entry.path("name").textValue();
            if (name == null || !pending.remove(name) || !entry.path("enabled").isBoolean()
                    || entry.path("enabled").booleanValue() != bundled(name)) return false;
        }
        if (!pending.isEmpty()) return false;
        for (String key : List.of("plugins", "apps")) {
            boolean enabled = feature(key);
            var feature = config.path("features").path(key);
            if (!feature.isBoolean() || feature.booleanValue() != enabled) return false;
            var values = config.path(key);
            var selected = of(key.equals("plugins") ? Kind.PLUGIN : Kind.APP);
            if (!enabled && !values.isEmpty()) return false;
            if (!enabled) continue;
            boolean apps = key.equals("apps");
            if (values.size() != selected.size() + (apps ? 1 : 0)
                    || apps && !values.at("/_default/enabled").isBoolean()
                    || apps && values.at("/_default/enabled").booleanValue()) return false;
            for (var item : selected)
                if (!values.path(item.key().id()).path("enabled").booleanValue()) return false;
        }
        return true;
    }

    boolean requiresLogin() {
        return feature("apps") || of(Kind.PLUGIN).stream().anyMatch(item -> item.path() == null);
    }

    void authorize(CodexStdio rpc) throws IOException {
        check();
        if (requiresLogin()) catalog.login(rpc, this::valid);
        check();
    }

    /** The approved connector ID or plugin ID must also be present in the live thread's MCP catalog. */
    Set<CodexMcp.Server> servers(CodexStdio rpc, String thread) throws IOException {
        return servers(rpc::request, thread);
    }

    Set<CodexMcp.Server> servers(CodexAddonCatalog.Rpc rpc, String thread) throws IOException {
        if (!feature("apps") && !feature("plugins")) return Set.of();
        check();
        var plugins = new HashSet<String>();
        var apps = new HashSet<String>();
        of(Kind.PLUGIN).forEach(i -> plugins.add(i.key().id()));
        of(Kind.APP).forEach(i -> apps.add(i.key().id()));
        var found = new HashSet<String>();
        record Key(String name, String environment) {}
        var servers = new HashMap<Key, Set<String>>();
        for (var server : CodexAddonCatalog.pages(rpc, "mcpServerStatus/list", Map.of("threadId", thread))) {
            var plugin = server.path("pluginId").textValue();
            var name = server.path("name").textValue();
            var tools = server.path("tools");
            if (name == null || name.isBlank() || !tools.isObject() || server.hasNonNull("toolsError")) continue;
            // Connector metadata on a separately configured MCP server cannot grant it app access.
            boolean selectedPlugin = plugins.contains(plugin);
            if (!selectedPlugin && (plugin != null || !"codex_apps".equals(name))) continue;
            for (var tool : tools.properties()) {
                var meta = tool.getValue().path("_meta");
                var connector = meta.path("connector_id").asText(meta.path("connectorId").textValue());
                if (connector != null) {
                    if (!apps.contains(connector) || meta.hasNonNull("connectorId")
                            && !connector.equals(meta.path("connectorId").textValue())) continue;
                    found.add(connector);
                } else if (!selectedPlugin) continue;
                var key = new Key(name, server.path("environmentId").textValue());
                servers.computeIfAbsent(key, ignored -> new HashSet<>()).add(tool.getKey());
            }
        }
        if (!found.containsAll(apps)) throw new IOException("Codex app has no connected tools");
        var result = new HashSet<CodexMcp.Server>();
        servers.forEach((key, tools) -> result.add(new CodexMcp.Server(key.name(), key.environment(), tools,
                Set.of(), Set.of(), Set.of())));
        check();
        return Set.copyOf(result);
    }

    List<Map<String, String>> input(CodexStdio rpc, Path home, Path work, List<Map<String, String>> input)
            throws IOException {
        if (items.isEmpty()) return input;
        check();
        var result = new ArrayList<>(input);
        var skills = of(Kind.SKILL).isEmpty() ? List.<JsonNode>of() : CodexAddonCatalog.skills(rpc::request, work);
        for (var item : items) {
            if (item.key().kind() == Kind.SKILL) {
                var path = bundled(item.name()) || withPlugin(item) ? home.resolve(source.relativize(item.path()))
                        : copiedSkill(home, item);
                var skill = skills.stream().filter(s -> path.toString().equals(s.path("path").textValue())
                        && s.path("enabled").booleanValue() && s.path("name").isTextual()).findFirst()
                        .orElseThrow(() -> new IOException("Codex could not load the selected skill"));
                result.add(Map.of("type", "skill", "name", skill.get("name").textValue(), "path", path.toString()));
            } else {
                String scheme = item.key().kind() == Kind.PLUGIN ? "plugin://" : "app://";
                result.add(Map.of("type", "mention", "name", item.name(), "path", scheme + item.key().id()));
            }
        }
        check();
        return result;
    }
}
