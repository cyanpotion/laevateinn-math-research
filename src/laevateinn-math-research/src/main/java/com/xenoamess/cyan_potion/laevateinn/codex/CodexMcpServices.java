package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auth.McpSessionVault;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Player-managed MCP registrations. Only the local settings screen creates or changes a grant. */
public final class CodexMcpServices {
    static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);
    private static final int MAX = 1024 * 1024;
    private static final Set<Access> ACTIVE = ConcurrentHashMap.newKeySet();
    private final Path profile;
    private final UUID owner;
    private final String file;
    private final Entry expectedEntry;

    public CodexMcpServices(Path profile, UUID owner) {
        this(profile, owner, null);
    }

    private CodexMcpServices(Path profile, UUID owner, Entry expectedEntry) {
        this.profile = profile.toAbsolutePath().normalize();
        this.owner = Objects.requireNonNull(owner);
        this.expectedEntry = expectedEntry;
        file = owner + ".json";
    }

    /** Bind a confirmation to the exact destination displayed by the settings screen. */
    public CodexMcpServices expecting(Entry entry) {
        return new CodexMcpServices(profile, owner, entry);
    }

    /** HTTP endpoints have an empty command. Each stdio argument is one literal string. */
    public record Entry(String name, String url, boolean enabled, Set<String> tools, Set<String> urlHosts,
                        String command, List<String> args) {
        public Entry(String name, String url, boolean enabled, Set<String> tools, Set<String> urlHosts) {
            this(name, url, enabled, tools, urlHosts, "", List.of());
        }

        public Entry {
            Objects.requireNonNull(name);
            Objects.requireNonNull(url);
            Objects.requireNonNull(command);
            tools = Set.copyOf(tools);
            urlHosts = Set.copyOf(urlHosts);
            args = List.copyOf(args);
        }

        private Entry with(boolean active, Set<String> allowed) {
            return new Entry(name, url, active, allowed, urlHosts, command, args);
        }

        private boolean sameEndpoint(Entry other) {
            return name.equals(other.name) && url.equals(other.url)
                    && command.equals(other.command) && args.equals(other.args);
        }

        void validate() throws IOException {
            require(name.matches("[A-Za-z0-9_-]+") && !name.equalsIgnoreCase("codex_apps"));
            for (String tool : tools) require(tool.matches("[A-Za-z0-9_.-]+"));
            for (String host : urlHosts) {
                require(host.equals(host.toLowerCase(Locale.ROOT)) && host.contains(".")
                        && !host.matches("[0-9.]+") && host.equals(URI.create("https://" + host).getHost()));
            }
            if (command.isEmpty()) {
                var endpoint = URI.create(url);
                require(args.isEmpty() && safe(url) && endpoint.getRawQuery() == null
                        && endpoint.getRawFragment() == null && allowed(endpoint, true));
            } else {
                require(url.isEmpty() && safe(command) && Path.of(command).isAbsolute()
                        && !command.startsWith("\\\\") && !command.startsWith("//"));
                if (java.io.File.separatorChar == '\\') require(command.toLowerCase(Locale.ROOT).endsWith(".exe"));
                for (String arg : args) {
                    require(safe(arg) && !arg.matches("(?i).*(?:bearer\\s|authorization:|sk-[a-z0-9_-]{12,}"
                            + "|(?:^|[-_ ])(?:api[-_]?key|password|token|secret)(?:$|[ =:])).*"));
                }
            }
        }

        // Single-quoted TOML strings are passed straight to the pinned process, never to a shell.
        private static boolean safe(String value) {
            return value.indexOf('\'') < 0 && value.indexOf('"') < 0
                    && value.chars().noneMatch(Character::isISOControl);
        }

        @Override public String toString() { return "MCP registration"; }
    }

    public record Status(String runtimeStatus, String authStatus, List<String> tools) {
        public Status { tools = List.copyOf(tools); }
    }

    record Registration(UUID id, Entry entry) {}
    private record Catalog(UUID revision, List<Registration> records) {
        Registration get(String name) throws IOException {
            return records.stream().filter(item -> item.entry.name.equals(name)).findFirst()
                    .orElseThrow(CodexMcpServices::invalid);
        }
    }

    static IOException invalid() { return new IOException("Invalid or expired MCP registration"); }
    static void require(boolean condition) throws IOException { if (!condition) throw invalid(); }

    static boolean loopback(URI uri) {
        return Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost().toLowerCase(Locale.ROOT));
    }

    static boolean allowed(URI address, boolean local) {
        return address.getHost() != null && address.getRawUserInfo() == null
                && address.getPort() != 0 && address.getPort() <= 65535 && !address.getRawAuthority().endsWith(":")
                && ("https".equalsIgnoreCase(address.getScheme())
                || local && "http".equalsIgnoreCase(address.getScheme()) && loopback(address));
    }

    private Catalog decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return new Catalog(new UUID(0, 0), List.of());
        try {
            Catalog data = JSON.readValue(bytes.get(), Catalog.class);
            var names = new HashSet<String>();
            var ids = new HashSet<UUID>();
            require(data.revision != null);
            for (var item : data.records) {
                item.entry.validate();
                require(item.id != null && ids.add(item.id) && names.add(item.entry.name));
            }
            return data;
        } catch (IOException | RuntimeException corrupt) {
            throw invalid(); // Never surface a JSON excerpt containing endpoint data.
        }
    }

    private Catalog read() throws IOException {
        return decode(ProfileFiles.read(profile, "mcp", file, MAX));
    }

    public List<Entry> list() throws IOException {
        return read().records.stream().map(Registration::entry).toList();
    }

    public boolean enabled() throws IOException { return list().stream().anyMatch(Entry::enabled); }

    /** Empty when no external tool grant is active, otherwise opaque and stable across restarts. */
    public String revision() throws IOException {
        var catalog = read();
        return catalog.records.stream().anyMatch(item -> item.entry.enabled && !item.entry.tools.isEmpty())
                ? catalog.revision.toString() : "";
    }

    private McpSessionVault vault(Registration registration) {
        return new McpSessionVault(profile, owner, registration.id, registration.entry.name, registration.entry.url);
    }

    @FunctionalInterface private interface Change {
        Registration apply(Registration previous) throws IOException;
    }

    private void change(String oldName, Change edit) throws IOException {
        var revision = UUID.randomUUID();
        ProfileFiles.update(profile, "mcp", file, bytes -> {
            var catalog = decode(bytes);
            var records = new ArrayList<>(catalog.records);
            var old = oldName == null ? null : catalog.get(oldName);
            require(expectedEntry == null || old != null && expectedEntry.equals(old.entry));
            var next = edit.apply(old);
            if (old != null) records.remove(old);
            if (next != null) {
                require(records.stream().noneMatch(item -> item.entry.name.equals(next.entry.name)));
                records.add(next);
            }
            var data = JSON.writeValueAsBytes(new Catalog(revision, records));
            require(data.length <= MAX);
            if (old != null && (next == null || !old.id.equals(next.id))) vault(old).clear();
            return data;
        });
        disconnectExpired();
    }

    private void disconnectExpired() {
        // A running native process may already hold a bearer and a tool catalog.
        for (var access : ACTIVE) {
            if (access.belongsTo(this) && !access.valid()) access.close();
        }
    }

    public void save(String oldName, Entry entry) throws IOException {
        try {
            entry.validate();
        } catch (RuntimeException invalidInput) {
            throw invalid();
        }
        change(oldName, old -> {
            if (old == null) return new Registration(UUID.randomUUID(), entry);
            if (!old.entry.sameEndpoint(entry)) return new Registration(UUID.randomUUID(), entry.with(false, Set.of()));
            return new Registration(old.id, entry);
        });
    }

    public void enable(String name, boolean enabled) throws IOException {
        change(Objects.requireNonNull(name), old -> new Registration(old.id, old.entry.with(enabled, old.entry.tools)));
    }

    public void remove(String name) throws IOException {
        change(Objects.requireNonNull(name), old -> null);
    }

    /** Revoke the local session even when the provider is offline. */
    public void logout(String name) throws IOException {
        change(Objects.requireNonNull(name), old -> new Registration(UUID.randomUUID(), old.entry.with(false, Set.of())));
    }

    private Access manage(String name, boolean discovery) throws IOException {
        var catalog = read();
        var registration = catalog.get(name);
        require(expectedEntry == null || expectedEntry.equals(registration.entry));
        require(registration.entry.enabled);
        return new Access(catalog.revision, List.of(registration), true, discovery);
    }

    public Status status(String name, Path executable, CodexNetwork network) throws IOException {
        return CodexMcpManagement.status(manage(name, true), executable, network, null);
    }

    public Status login(String name, Path executable, CodexNetwork network, Consumer<URI> showUrl) throws IOException {
        return CodexMcpManagement.status(manage(name, true), executable, network, Objects.requireNonNull(showUrl));
    }

    public String call(String name, String tool, String arguments, Path executable, CodexNetwork network)
            throws IOException {
        return CodexMcpManagement.call(manage(name, false), tool, arguments, executable, network);
    }

    public Access access() throws IOException {
        var catalog = read();
        var approved = catalog.records.stream().filter(item -> item.entry.enabled && !item.entry.tools.isEmpty()).toList();
        return new Access(catalog.revision, approved, false, false);
    }

    public CodexAppServer open(Path executable, Path root, String token, CodexNetwork network, boolean webSearch)
            throws IOException {
        return open(executable, root, token, network, webSearch, CodexCapabilities.NONE);
    }

    public CodexAppServer open(Path executable, Path root, String token, CodexNetwork network, boolean webSearch,
                               CodexCapabilities capabilities) throws IOException {
        return CodexAppServer.open(executable, root, token, network, webSearch, capabilities, access());
    }

    /** A single process receives an immutable grant, checked again at each turn boundary. */
    public final class Access implements AutoCloseable {
        private final UUID revision;
        private final List<Registration> registrations;
        private final boolean management;
        private final boolean discovery;
        private final ObjectNode expected = JSON.createObjectNode();
        private volatile CodexStdio rpc;
        private volatile boolean closed;
        private Path credentials;

        private Access(UUID revision, List<Registration> registrations, boolean management, boolean discovery) {
            this.revision = revision;
            this.registrations = registrations;
            this.management = management;
            this.discovery = discovery;
        }

        private boolean belongsTo(CodexMcpServices services) {
            return profile.equals(services.profile) && owner.equals(services.owner);
        }

        public boolean valid() {
            try {
                check();
                return true;
            } catch (IOException | RuntimeException expired) {
                return false;
            }
        }

        public void check() throws IOException {
            require(!closed && read().revision.equals(revision));
        }

        Set<CodexMcp.Server> servers() {
            var approved = new HashSet<CodexMcp.Server>();
            for (var registration : registrations) {
                var entry = registration.entry;
                // Native local registrations are thread-wide. Their wire environmentId is null,
                // even though config/read reports the local execution environment.
                approved.add(new CodexMcp.Server(entry.name, null, entry.tools, entry.urlHosts, Set.of(), Set.of()));
            }
            return Set.copyOf(approved);
        }

        Entry entry() { return registrations.getFirst().entry; }
        CodexStdio rpc() { return rpc; }

        private static String array(List<String> strings) {
            return strings.stream().map(value -> "'" + value + "'").collect(Collectors.joining(",", "[", "]"));
        }

        void prepare(ProcessBuilder builder) throws IOException {
            check();
            require(rpc == null && expected.isEmpty());
            var home = Path.of(builder.environment().get("CODEX_HOME"));
            credentials = home.resolve(".credentials.json");
            require(Files.notExists(credentials, java.nio.file.LinkOption.NOFOLLOW_LINKS));
            int index = builder.command().indexOf("mcp_servers={}");
            require(index >= 0);
            var settings = new ArrayList<String>();
            for (var item : registrations) {
                Entry entry = item.entry;
                var definition = expected.putObject(entry.name);
                var config = new ArrayList<String>();
                if (!entry.command.isEmpty()) {
                    Path program = Path.of(entry.command);
                    require(Files.isRegularFile(program) && Files.isExecutable(program));
                    config.add("command='" + entry.command + "'");
                    definition.put("command", entry.command);
                    config.add("args=" + array(entry.args));
                    definition.set("args", JSON.valueToTree(entry.args));
                } else {
                    config.add("url='" + entry.url + "'");
                    definition.put("url", entry.url);
                    var saved = vault(item).load();
                    if (saved.isPresent()) {
                        byte[] bytes = saved.get();
                        try {
                            var token = CodexMcpManagement.validate(bytes, entry);
                            if (management) Files.write(credentials, bytes, StandardOpenOption.CREATE_NEW);
                            else {
                                // Refresh credentials never enter conversation directories or command lines.
                                String key = "LM_MCP_BEARER_" + settings.size();
                                builder.environment().put(key, token);
                                config.add("bearer_token_env_var='" + key + "'");
                                definition.put("bearer_token_env_var", key);
                            }
                        } finally {
                            Arrays.fill(bytes, (byte) 0);
                        }
                    }
                }
                if (!discovery) {
                    var tools = entry.tools.stream().sorted().toList();
                    require(!tools.isEmpty());
                    config.add("enabled_tools=" + array(tools));
                    definition.set("enabled_tools", JSON.valueToTree(tools));
                    // A grant is a local, explicit per-tool confirmation. The native default rejects
                    // write-capable tools under approval_policy=never. Never grant the entire server.
                    var approvals = definition.putObject("tools");
                    for (String tool : tools) approvals.putObject(tool).put("approval_mode", "approve");
                    config.add(tools.stream().map(tool -> "'" + tool + "'={approval_mode='approve'}")
                            .collect(Collectors.joining(",", "tools={", "}")));
                }
                settings.add(entry.name + "={" + String.join(",", config) + "}");
            }
            builder.command().set(index, "mcp_servers={" + String.join(",", settings) + "}");
        }

        void verify(JsonNode config) throws IOException {
            var actual = config.path("mcp_servers");
            require(actual.isObject() && actual.size() == expected.size()
                    && "file".equals(config.path("mcp_oauth_credentials_store").textValue()));
            for (var registration : registrations) {
                String name = registration.entry.name;
                JsonNode value = actual.path(name);
                require(value.isObject() && value.path("enabled").booleanValue()
                        && "local".equals(value.path("environment_id").textValue())
                        && !value.hasNonNull("tool_timeout_sec"));
                var copy = (ObjectNode) value.deepCopy();
                copy.remove(List.of("enabled", "environment_id", "tool_timeout_sec"));
                require(copy.equals(expected.path(name)));
            }
            // The shared verifier continues to reject any other unexpected capabilities.
            ((ObjectNode) actual).removeAll();
        }

        void attach(CodexStdio transport) throws IOException {
            rpc = transport;
            ACTIVE.add(this);
            try {
                check();
            } catch (IOException failure) {
                close();
                throw failure;
            }
        }

        void persist(boolean login) throws IOException {
            require(management);
            check();
            if (!login && Files.notExists(credentials, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
            byte[] bytes = RecoveryFiles.read(credentials, 65536);
            var item = registrations.getFirst();
            try {
                CodexMcpManagement.validate(bytes, item.entry);
                // Compare and save under the same category lock as logout and endpoint replacement.
                ProfileFiles.update(profile, "mcp", file, original -> {
                    var catalog = decode(original);
                    require(!closed && catalog.revision.equals(revision));
                    vault(item).save(bytes);
                    // A fresh login can switch provider accounts, including on an unchanged URL.
                    return login ? JSON.writeValueAsBytes(new Catalog(UUID.randomUUID(), catalog.records))
                            : original.orElseThrow();
                });
                if (login) disconnectExpired();
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

        @Override public void close() {
            closed = true;
            ACTIVE.remove(this);
            var current = rpc;
            if (current != null) current.close();
        }
    }
}
