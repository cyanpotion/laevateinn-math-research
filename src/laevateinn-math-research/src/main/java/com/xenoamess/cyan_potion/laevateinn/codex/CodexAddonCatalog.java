package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Item;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Key;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Kind;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Catalog RPCs run outside all conversation homes. No turn or model is launched to manage installed packages. */
final class CodexAddonCatalog {
    @FunctionalInterface
    interface Rpc {
        JsonNode request(String method, Map<String, ?> params) throws IOException;
    }

    @FunctionalInterface
    private interface Operation<T> {
        T run(Rpc rpc) throws IOException;
    }

    private volatile CodexDeviceLogin device;
    private final Path executable;
    private final Path root;
    private final NetworkProxy network;
    private final BooleanSupplier authorized;
    private final String identity;
    private final Set<Path> roots = new LinkedHashSet<>();
    private final Map<String, Set<String>> disabled = new HashMap<>();

    CodexAddonCatalog(UUID owner, Path executable, Path profile, NetworkProxy network,
                      BooleanSupplier authorized, String identity) {
        this.executable = executable;
        root = profile.toAbsolutePath().normalize().resolve("codex-addons").resolve(owner.toString());
        this.network = network;
        this.authorized = authorized;
        this.identity = identity;
    }

    Path home() { return root.resolve("catalog"); }

    Set<String> disabledSkills(String plugin) { return Set.copyOf(disabled.getOrDefault(plugin, Set.of())); }

    private void updateDisabled(List<JsonNode> skills) throws IOException {
        var policy = new HashMap<String, Set<String>>();
        for (var skill : skills) {
            if (skill.hasNonNull("pluginId") && !skill.path("enabled").booleanValue())
                policy.computeIfAbsent(text(skill, "pluginId"), ignored -> new HashSet<>()).add(text(skill, "name"));
        }
        disabled.clear();
        disabled.putAll(policy);
    }

    private void check() throws IOException {
        if (!authorized.getAsBoolean()) throw new IOException("Codex catalog authorization expired");
    }

    void setLogin(CodexDeviceLogin login) { device = login; }

    void login(CodexStdio rpc, BooleanSupplier valid) throws IOException {
        check();
        var interaction = device;
        if (interaction == null) throw new IOException("This Codex catalog requires an interactive sign-in");
        interaction.login(rpc, valid, identity);
        check();
    }

    private <T> T session(boolean online, Operation<T> operation) throws IOException {
        check();
        var builder = CodexProcess.prepare(executable, root, "unused-catalog", CodexNetwork.snapshot(network));
        CodexProcess.checkVersion(builder);
        Files.createDirectories(home());
        RecoveryFiles.fileKey(home());
        // Catalog writes are deliberately confined to the registration's catalog. Keep the process's
        // clean HOME, work and ephemeral auth store. This process never receives the plan token.
        for (String name : List.of("config.toml", "auth.json", "hooks.json")) {
            var file = home().resolve(name);
            if (Files.exists(file, NOFOLLOW_LINKS)) {
                RecoveryFiles.fileKey(file);
                if (!name.equals("config.toml")) throw new IOException("Unexpected Codex catalog credentials or hooks");
            }
        }
        builder.environment().put("CODEX_HOME", home().toString());
        builder.environment().remove("ACCESS_TOKEN");
        var command = builder.command();
        for (int index = 1; index < command.size(); index++) {
            var arg = command.get(index);
            if (arg.startsWith("skills.config=[")) {
                command.subList(index - 1, index + 1).clear();
                break;
            }
        }
        if (online) CodexProcess.deviceLogin(builder);
        command.replaceAll(arg -> switch (arg) {
            case "features.apps=false" -> "features.apps=" + online;
            case "features.remote_plugin=false" -> "features.remote_plugin=" + online;
            case "features.plugins=false" -> "features.plugins=true";
            default -> arg;
        });
        try (var rpc = new CodexStdio(builder.start())) {
            var init = rpc.request("initialize", Map.of("clientInfo", Map.of("name", "laevateinn_catalog", "version", "1"),
                    "capabilities", Map.of("experimentalApi", true)));
            CodexAppServer.verifyUserAgent(init.path("userAgent").asText(), "laevateinn_catalog");
            if (!home().equals(path(init.path("codexHome")))) throw new IOException("Unexpected Codex catalog path");
            rpc.send(Map.of("method", "initialized"));
            if (online) {
                var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
                CodexProcess.verifyDeviceLogin(config);
                login(rpc, authorized);
            }
            check();
            return operation.run((method, params) -> {
                check();
                return rpc.request(method, params);
            });
        }
    }

    List<Item> list(Kind kind, boolean online) throws IOException {
        return session(online, rpc -> switch (kind) {
            case SKILL -> {
                if (!roots.isEmpty()) setRoots(rpc, roots);
                var result = new ArrayList<Item>();
                var skills = skills(rpc, root.resolve("work"));
                updateDisabled(skills);
                for (var skill : skills) {
                    var file = path(skill.get("path"));
                    if (!file.endsWith("SKILL.md") || !(file.startsWith(home().resolve("skills"))
                            || file.startsWith(home().resolve("plugins/cache")) || roots.stream().anyMatch(file::startsWith)))
                        continue;
                    RecoveryFiles.fileKey(file);
                    var id = UUID.nameUUIDFromBytes(file.toString().getBytes(StandardCharsets.UTF_8)).toString();
                    result.add(new Item(new Key(kind, id), text(skill, "name"), description(skill), true,
                            skill.path("enabled").booleanValue(), true, file, skill.path("pluginId").textValue(),
                            null, null, null));
                }
                yield result;
            }
            case PLUGIN -> {
                var plugins = plugins(rpc.request("plugin/list", !online
                        ? Map.of("marketplaceKinds", List.of("local")) : Map.of("forceRefetch", true)));
                if (plugins.stream().anyMatch(Item::installed)) updateDisabled(skills(rpc, root.resolve("work")));
                yield plugins;
            }
            case APP -> apps(pages(rpc, "app/list", Map.of("forceRefetch", true)));
        });
    }

    static List<JsonNode> skills(Rpc rpc, Path work) throws IOException {
        var reply = rpc.request("skills/list", Map.of("cwds", List.of(work.toString()), "forceReload", true));
        var data = reply.path("data");
        if (!data.isArray() || data.size() != 1 || !work.equals(path(data.path(0).path("cwd"))))
            throw new IOException("Unexpected Codex skill workspace");
        return array(data.path(0), "skills");
    }

    static List<JsonNode> pages(Rpc rpc, String method, Map<String, ?> inputs) throws IOException {
        var params = new HashMap<String, Object>(inputs);
        var cursors = new HashSet<String>();
        var result = new ArrayList<JsonNode>();
        while (true) {
            var page = rpc.request(method, params);
            result.addAll(array(page, "data"));
            if (!page.hasNonNull("nextCursor")) return result;
            var cursor = text(page, "nextCursor");
            if (!cursors.add(cursor)) throw new IOException("Repeated Codex catalog cursor");
            params.put("cursor", cursor);
        }
    }

    static List<Item> apps(List<JsonNode> data) throws IOException {
        var result = new ArrayList<Item>();
        for (var app : data) {
            var id = component(app, "id");
            var url = connection(app.path("installUrl").textValue());
            var installed = app.path("isAccessible").booleanValue();
            result.add(new Item(new Key(Kind.APP, id), text(app, "name"), description(app), installed,
                    app.path("isEnabled").booleanValue(), installed || url != null, null, null, null, null, url));
        }
        return result;
    }

    static List<Item> plugins(JsonNode data) throws IOException {
        var result = new ArrayList<Item>();
        for (var market : array(data, "marketplaces")) {
            var source = component(market, "name");
            var file = market.hasNonNull("path") ? path(market.get("path")) : null;
            for (var plugin : array(market, "plugins")) {
                String name = component(plugin, "name");
                String id = text(plugin, "id");
                if (!id.equals(name + "@" + source)) throw new IOException("Ambiguous Codex plugin source");
                var installed = plugin.path("installed").booleanValue();
                var available = "AVAILABLE".equals(plugin.path("availability").textValue()) && (installed
                        || Set.of("AVAILABLE", "INSTALLED_BY_DEFAULT").contains(plugin.path("installPolicy").asText("")));
                String version = plugin.hasNonNull("localVersion") ? component(plugin, "localVersion") : null;
                result.add(new Item(new Key(Kind.PLUGIN, id), name, description(plugin), installed,
                        plugin.path("enabled").booleanValue(), available, file, null, source, version, null));
            }
        }
        return result;
    }

    void enable(Item item, boolean enabled) throws IOException {
        session(false, rpc -> {
            if (item.key().kind() == Kind.SKILL) {
                var result = rpc.request("skills/config/write", Map.of("path", item.path().toString(), "enabled", enabled));
                if (!result.path("effectiveEnabled").isBoolean() || result.get("effectiveEnabled").booleanValue() != enabled)
                    throw new IOException("Skill policy overrode the requested setting");
                if (item.plugin() != null) {
                    var names = disabled.computeIfAbsent(item.plugin(), ignored -> new HashSet<>());
                    if (enabled) names.remove(item.name());
                    else names.add(item.name());
                }
            } else {
                String group = item.key().kind() == Kind.PLUGIN ? "plugins" : "apps";
                String id = item.key().id();
                var result = rpc.request("config/value/write", Map.of("keyPath", group + "." + id + ".enabled",
                        "value", enabled, "mergeStrategy", "replace"));
                if (!"ok".equals(result.path("status").textValue())
                        || !home().resolve("config.toml").equals(path(result.path("filePath"))))
                    throw new IOException("Codex configuration was overridden");
                var value = rpc.request("config/read", Map.of("includeLayers", false))
                        .path("config").path(group).path(id).path("enabled");
                if (!value.isBoolean() || value.booleanValue() != enabled)
                    throw new IOException("Codex did not apply the requested setting");
            }
            return null;
        });
    }

    List<String> install(Item item) throws IOException {
        return session(item.path() == null, rpc -> {
            var params = new HashMap<String, Object>();
            params.put("pluginName", item.name());
            params.put("installAttemptId", UUID.randomUUID().toString());
            if (item.path() == null) params.put("remoteMarketplaceName", item.marketplace());
            else params.put("marketplacePath", item.path().toString());
            var result = rpc.request("plugin/install", params);
            var names = new ArrayList<String>();
            for (var app : array(result, "appsNeedingAuth")) names.add(text(app, "name"));
            return List.copyOf(names);
        });
    }

    void uninstall(Item item) throws IOException {
        session(item.path() == null, rpc -> rpc.request("plugin/uninstall", Map.of("pluginId", item.key().id())));
    }

    void addMarketplace(String source) throws IOException {
        try {
            if (source.startsWith("https://")) {
                var uri = URI.create(source).parseServerAuthority();
                if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                        || uri.getFragment() != null) throw new IOException("Invalid Codex marketplace");
            } else if (!RecoveryFiles.attributes(Path.of(source)).isDirectory()) {
                throw new IOException("Expected a local marketplace directory");
            }
        } catch (IllegalArgumentException | java.net.URISyntaxException invalid) {
            throw new IOException("Invalid Codex marketplace");
        }
        session(false, rpc -> text(rpc.request("marketplace/add", Map.of("source", source)), "marketplaceName"));
    }

    void addSkillRoot(Path root) throws IOException {
        if (!RecoveryFiles.attributes(root).isDirectory()) throw new IOException("Expected a skill directory");
        var updated = new LinkedHashSet<>(roots);
        updated.add(root);
        session(false, rpc -> setRoots(rpc, updated));
        roots.add(root);
    }

    private static JsonNode setRoots(Rpc rpc, Set<Path> roots) throws IOException {
        return rpc.request("skills/extraRoots/set", Map.of("extraRoots", roots.stream().map(Path::toString).toList()));
    }

    private static List<JsonNode> array(JsonNode parent, String name) throws IOException {
        var field = parent.path(name);
        if (!field.isArray()) throw new IOException("Missing Codex catalog entries");
        return field.valueStream().toList();
    }

    private static String text(JsonNode value, String name) throws IOException {
        var s = value.path(name).textValue();
        if (s == null || s.isBlank() || s.chars().anyMatch(Character::isISOControl))
            throw new IOException("Invalid Codex catalog entry");
        return s;
    }

    private static String description(JsonNode value) {
        return value.at("/interface/shortDescription").asText(value.path("description").asText(""))
                .replaceAll("[\\p{Cntrl}]+", " ").strip();
    }

    private static String component(JsonNode value, String name) throws IOException {
        var s = text(value, name);
        if (!s.matches("[a-zA-Z0-9_-][a-zA-Z0-9._+-]*") || "_default".equals(s)
                || (!"localVersion".equals(name) && s.contains(".")))
            throw new IOException("Invalid Codex extension identifier");
        return s;
    }

    private static Path path(JsonNode value) throws IOException {
        try {
            var file = value == null || !value.isTextual() ? null : Path.of(value.textValue());
            if (file != null && file.isAbsolute() && file.normalize().equals(file)) return file;
        } catch (InvalidPathException invalid) {
            // Native path diagnostics may include user names.
        }
        throw new IOException("Invalid Codex catalog path");
    }

    static URI connection(String value) {
        if (value == null) return null;
        try {
            var uri = URI.create(value).parseServerAuthority();
            if ("https".equalsIgnoreCase(uri.getScheme()) && "chatgpt.com".equalsIgnoreCase(uri.getHost())
                    && uri.getUserInfo() == null && (uri.getPort() < 0 || uri.getPort() == 443)) return uri;
        } catch (IllegalArgumentException | java.net.URISyntaxException invalid) {
            // A malformed URL is never an action.
        }
        return null;
    }
}
