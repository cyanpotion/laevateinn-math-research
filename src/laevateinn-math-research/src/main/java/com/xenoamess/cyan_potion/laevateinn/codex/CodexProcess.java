package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectSessions;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/** Launches the native app-server directly. Never source a login shell or a user's Codex profile. */
final class CodexProcess {
    static final String PROVIDER = "openai_chatgpt_plan";
    private static final String API = "https://api.openai.com/v1";
    private static final String CODEX_API = "https://chatgpt.com/backend-api/codex";
    // Match unmodified Codex 0.180.0. Transport recovery stays inside the authorized turn.
    private static final int REQUEST_RETRIES = 4;
    private static final int STREAM_RETRIES = 5;
    private static final List<String> DISABLED = List.of(
            "shell_tool", "unified_exec", "shell_snapshot", "shell_snapshot_v2", "code_mode",
            "js_repl", "apply_patch_freeform", "view_image", "apps", "plugins", "hooks",
            "multi_agent", "multi_agent_v2", "browser_use", "computer_use", "memories", "image_generation",
            "remote_control", "remote_plugin", "skill_mcp_dependency_install", "goals", "system_proxy_fallback");
    // The native release otherwise injects its bundled skill catalogue, including the absolute home path.
    static final List<String> BUNDLED_SKILLS = List.of("imagegen", "openai-docs", "skill-creator", "skill-installer");

    private CodexProcess() {
    }

    // Per-thread overrides follow CLI defaults in the bundled app-server. Keep the child itself
    // deny-only for diagnostics, background reviews and every thread without a live player opt-in.
    static void nativeApprovalTools(Map<String, Object> config) {
        config.put("features.shell_tool", true);
        config.put("features.unified_exec", true);
        config.put("features.request_permissions_tool", true);
        // Windows PowerShell needs the system directory even in a clean shell environment.
        String systemRoot = System.getenv("SystemRoot");
        if (java.io.File.separatorChar == '\\' && systemRoot != null && !systemRoot.isBlank())
            config.put("shell_environment_policy.set", Map.of("SystemRoot", systemRoot));
    }

    static ProcessBuilder prepare(Path executable, Path root, String token) throws IOException {
        return prepare(executable, root, token, CodexNetwork.DIRECT);
    }

    static ProcessBuilder prepare(Path executable, Path root, String token, CodexNetwork network) throws IOException {
        return prepare(executable, root, token, network, false);
    }

    static ProcessBuilder prepare(Path executable, Path root, String token, CodexNetwork network, boolean webSearch)
            throws IOException {
        return prepare(executable, root, token, network, webSearch, CodexCapabilities.NONE);
    }

    static ProcessBuilder prepare(Path executable, Path root, String token, CodexNetwork network, boolean webSearch,
                                  CodexCapabilities capabilities) throws IOException {
        capabilities.requireValid();
        var media = capabilities.media();
        if (media != null && (webSearch || capabilities.multiAgent() || capabilities.addons() != CodexAddons.Selection.NONE))
            throw new IOException("Expected isolated media capabilities");
        if (!executable.isAbsolute() || !Files.isRegularFile(executable) || !Files.isExecutable(executable)
                || !executable.getFileName().toString().matches("(?i)codex(\\.exe)?")) {
            throw new IOException("An absolute path to the native Codex executable is required");
        }
        if (token == null || token.isBlank() || token.chars().anyMatch(c -> c <= 32 || c >= 127)) {
            throw new IllegalArgumentException("Invalid Codex access token");
        }
        // A desktop probe may be the first call to create this request under a restored profile.
        // Check existing ancestors before any writes, including when the request itself is absent.
        Path state = root.toAbsolutePath().normalize();
        try {
            RecoveryFiles.attributes(state);
        } catch (NoSuchFileException missing) {
            Files.createDirectories(state);
        }
        if (!RecoveryFiles.attributes(state).isDirectory()) throw new IOException("Invalid Codex state directory");
        Path home = directory(state, "codex-home");
        for (String entry : List.of("config.toml", "auth.json", "AGENTS.md", "AGENTS.override.md", "hooks.json")) {
            if (Files.exists(home.resolve(entry), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Refusing a preconfigured Codex home");
            }
        }
        Path work = directory(state, "work");
        try (var files = Files.list(work)) {
            if (files.findAny().isPresent()) {
                throw new IOException("Codex working directory must be empty");
            }
        }
        var command = new ArrayList<>(List.of(executable.toString(), "app-server", "--listen", "stdio://",
                "--strict-config"));
        String provider = "model_providers." + PROVIDER + ".";
        // Single-quoted TOML strings survive ProcessBuilder's Windows argument quoting.
        for (String setting : List.of("model_provider='" + PROVIDER + "'",
                provider + "name='ChatGPT plan'", provider + "base_url='" + API + "'",
                provider + "env_key='ACCESS_TOKEN'", provider + "wire_api='responses'",
                provider + "requires_openai_auth=false", provider + "supports_websockets=false",
                provider + "request_max_retries=" + REQUEST_RETRIES, provider + "stream_max_retries=" + STREAM_RETRIES,
                "cli_auth_credentials_store='ephemeral'", "mcp_oauth_credentials_store='file'",
                "shell_environment_policy.inherit='none'", "shell_environment_policy.exclude=['*']",
                media == null ? "sandbox_mode='read-only'" : "default_permissions='media'", "approval_policy='never'",
                "web_search='" + searchMode(webSearch) + "'",
                "allow_login_shell=false", "include_environment_context=false", "project_doc_max_bytes=0",
                "check_for_update_on_startup=false", "feedback.enabled=false", "analytics.enabled=false",
                "features.respect_system_proxy=" + network.system, "mcp_servers={}")) {
            command.addAll(List.of("-c", setting));
        }
        if (media != null) {
            media.prepare(work);
            command.addAll(List.of("-c", "permissions.media.filesystem={':workspace_roots'='read'}"));
        }
        for (String feature : DISABLED) {
            command.addAll(List.of("-c", "features." + feature + "=" + enabled(capabilities, feature)));
        }
        if (capabilities.multiAgent()) command.addAll(List.of("-c", "features.multi_agent_v2_dynamic_tools=false"));
        command.addAll(List.of("-c", BUNDLED_SKILLS.stream().map(name -> "{name='" + name + "',enabled=false}")
                .collect(Collectors.joining(",", "skills.config=[", "]"))));
        capabilities.addons().configure(command, home);
        var builder = new ProcessBuilder(command).directory(work.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        Map<String, String> env = builder.environment();
        String systemRoot = env.get("SystemRoot");
        env.clear();
        network.configure(env);
        if (systemRoot != null) {
            env.put("SystemRoot", systemRoot);
        }
        env.put("CODEX_HOME", home.toString());
        if (requiresLogin(capabilities)) deviceLogin(builder);
        else env.put("ACCESS_TOKEN", token);
        String profile = directory(state, "profile").toString();
        Path scratch = state;
        // Windows SQLite creates journals and temp files via legacy MAX_PATH APIs. Keep the
        // process-specific databases under this paper, but outside the two nested UUIDs.
        if (java.io.File.separatorChar == '\\') {
            Path owner = state.getParent();
            Path threads = owner == null ? null : owner.getParent();
            if (owner != null && owner.endsWith(ProjectSessions.RUNTIME)) threads = owner;
            if (threads != null && threads.endsWith(ProjectSessions.RUNTIME)) {
                String key = threads.relativize(state).toString();
                var uuid = java.util.UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
                var bytes = java.nio.ByteBuffer.allocate(16)
                        .putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
                String slot = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.array());
                scratch = directory(directory(threads, "db"), slot);
                env.put("CODEX_SQLITE_HOME", scratch.toString());
            }
        }
        String tmp = directory(scratch, "tmp").toString();
        for (String key : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "XDG_CONFIG_HOME")) {
            env.put(key, profile);
        }
        for (String key : List.of("TEMP", "TMP", "TMPDIR")) {
            env.put(key, tmp);
        }
        return builder;
    }

    static boolean requiresLogin(CodexCapabilities capabilities) {
        return capabilities.media() != null && capabilities.media().generation() || capabilities.addons().requiresLogin();
    }

    /** A separate, ephemeral device login must never inherit the subscription credential. */
    static void deviceLogin(ProcessBuilder builder) throws IOException {
        builder.environment().remove("ACCESS_TOKEN");
        String provider = "model_providers." + PROVIDER + ".";
        var command = builder.command();
        int env = command.indexOf(provider + "env_key='ACCESS_TOKEN'");
        if (env < 1 || !"-c".equals(command.get(env - 1))) throw new IOException("Invalid native provider");
        command.subList(env - 1, env + 1).clear();
        command.replaceAll(setting -> {
            if (setting.startsWith(provider + "name=")) return provider + "name='OpenAI'";
            if (setting.startsWith(provider + "base_url=")) return provider + "base_url='" + CODEX_API + "'";
            if (setting.startsWith(provider + "requires_openai_auth=")) return provider + "requires_openai_auth=true";
            return setting;
        });
    }

    static void verifyDeviceLogin(JsonNode config) throws IOException {
        JsonNode provider = config.path("model_providers").path(PROVIDER);
        if (!PROVIDER.equals(config.path("model_provider").textValue())
                || !"ephemeral".equals(config.path("cli_auth_credentials_store").textValue())
                || !"OpenAI".equals(provider.path("name").textValue())
                || !CODEX_API.equals(provider.path("base_url").textValue()) || provider.hasNonNull("env_key")
                || provider.hasNonNull("experimental_bearer_token") || provider.hasNonNull("auth")
                || provider.hasNonNull("http_headers") || provider.hasNonNull("env_http_headers")
                || !provider.path("requires_openai_auth").booleanValue())
            throw new IOException("Codex did not confirm the isolated device login");
    }

    /** Probe the CLI in the same isolated directories before exposing the app token to any process. */
    static void checkVersion(ProcessBuilder server) throws IOException {
        requireActiveCheck();
        checkVersion(diagnosticCommand(server, "--version").start());
    }

    static void checkVersion(Process probe) throws IOException {
        // Scanning a new Windows installation can delay even --version. Only this token-free
        // diagnostic gets the packaging probe's allowance. RPC and turn deadlines stay separate.
        checkVersion(probe, Duration.ofSeconds(90));
        // The process may have exited just as cancellation arrived, including during cleanup.
        requireActiveCheck();
    }

    private static void requireActiveCheck() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Codex version check interrupted");
        }
    }

    static void checkVersion(Process probe, Duration timeout) throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var reader = new FutureTask<>(() -> {
            try (var input = probe.getInputStream()) {
                return input.readNBytes(129);
            }
        });
        try {
            Thread.startVirtualThread(reader);
            if (!probe.waitFor(timeout) || probe.exitValue() != 0) {
                throw new IOException("Unable to verify Codex CLI version");
            }
            // A descendant may still hold the output pipe after the parent exits.
            byte[] bytes = reader.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (bytes.length > 128) throw new IOException("Unexpected Codex CLI version output");
            verifyVersion(new String(bytes, StandardCharsets.UTF_8));
        } catch (ExecutionException | TimeoutException failure) {
            throw new IOException("Unable to read Codex CLI version");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Codex version check interrupted");
        } finally {
            stop(probe, null);
        }
    }

    /** Reap the owned tree even when the parent exited before its descendants closed their pipes. */
    static void stop(Process process, Runnable signalEof) {
        boolean interrupted = Thread.interrupted();
        try {
            var children = new HashSet<ProcessHandle>();
            collectChildren(process, children);
            if (signalEof != null && process.isAlive()) {
                // Graceful EOF lets app-server release its SQLite files. Never block on a busy writer.
                Thread.startVirtualThread(signalEof);
                try {
                    process.waitFor(Duration.ofSeconds(1));
                } catch (InterruptedException stop) {
                    interrupted = true;
                }
                collectChildren(process, children);
            }
            if (process.isAlive()) process.destroyForcibly();
            children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
            // Windows destruction is asynchronous. Do not hand back the session directory too early.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (process.isAlive() || children.stream().anyMatch(ProcessHandle::isAlive)) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new IllegalStateException("Codex shutdown timed out");
                try {
                    if (process.isAlive()) process.waitFor(remaining, TimeUnit.NANOSECONDS);
                    else Thread.sleep(10);
                } catch (InterruptedException stop) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void collectChildren(Process process, Set<ProcessHandle> children) {
        try {
            // Windows retains parent IDs after exit. Never follow a PID reassigned to another process.
            ProcessHandle owner = process.toHandle();
            if (!owner.isAlive() && ProcessHandle.of(owner.pid()).filter(h -> !h.equals(owner)).isPresent()) return;
            try (var owned = owner.descendants()) {
                owned.forEach(children::add);
            }
        } catch (UnsupportedOperationException ignored) {
            // In-memory transports have no native handle.
        }
    }

    static ProcessBuilder diagnosticCommand(ProcessBuilder server, String... arguments) {
        var probe = new ProcessBuilder(server.command().getFirst())
                .directory(server.directory()).redirectError(ProcessBuilder.Redirect.DISCARD);
        probe.command().addAll(List.of(arguments));
        probe.environment().clear();
        probe.environment().putAll(server.environment());
        probe.environment().remove("ACCESS_TOKEN");
        probe.environment().remove("HTTPS_PROXY");
        return probe;
    }

    static void verifyVersion(String output) throws IOException {
        if (!("codex-cli " + CodexAppServer.REQUIRED_VERSION).equals(output.stripTrailing())) {
            throw new IOException("Expected Codex CLI " + CodexAppServer.REQUIRED_VERSION);
        }
    }

    private static Path directory(Path root, String name) throws IOException {
        Path path = Files.createDirectories(root.resolve(name));
        if (!path.toRealPath().equals(path)) {
            throw new IOException("Refusing redirected Codex directory");
        }
        return path;
    }

    /** Check the effective configuration before permitting a thread, including after a CLI upgrade. */
    static void verify(JsonNode config) throws IOException {
        verify(config, CodexNetwork.DIRECT);
    }

    static void verify(JsonNode config, CodexNetwork network) throws IOException {
        verify(config, network, false);
    }

    private static String searchMode(boolean webSearch) {
        return webSearch ? "live" : "disabled";
    }

    private static boolean enabled(CodexCapabilities capabilities, String key) {
        return capabilities.multiAgent() && ("multi_agent".equals(key) || "multi_agent_v2".equals(key))
                || capabilities.media() != null && capabilities.media().enables(key);
    }

    static void verify(JsonNode config, CodexNetwork network, boolean webSearch) throws IOException {
        verify(config, network, webSearch, CodexCapabilities.NONE);
    }

    static void verify(JsonNode config, CodexNetwork network, boolean webSearch, CodexCapabilities capabilities)
            throws IOException {
        capabilities.requireValid();
        var media = capabilities.media();
        JsonNode provider = config.path("model_providers").path(PROVIDER);
        verifyRetryPolicy(provider);
        if (requiresLogin(capabilities)) verifyDeviceLogin(config);
        else if (!API.equals(provider.path("base_url").textValue())
                || !"ACCESS_TOKEN".equals(provider.path("env_key").textValue())
                || !isFalse(provider.path("requires_openai_auth")))
            throw new IOException("Codex did not confirm the subscription provider");
        JsonNode shell = config.path("shell_environment_policy");
        JsonNode system = config.at("/features/respect_system_proxy");
        // 0.180.0 uses the explicit top-level mode. Reject legacy overrides, even on an opted-in turn.
        JsonNode features = config.path("features");
        if (!system.isBoolean() || system.booleanValue() != network.system
                || features.has("web_search") || features.has("web_search_request") || features.has("web_search_cached")
                || !PROVIDER.equals(config.path("model_provider").textValue())
                || !"responses".equals(provider.path("wire_api").textValue())
                || !isFalse(provider.path("supports_websockets"))
                || !"ephemeral".equals(config.path("cli_auth_credentials_store").textValue())
                || !"none".equals(shell.path("inherit").textValue()) || !shell.path("set").isEmpty()
                || !"*".equals(shell.path("exclude").path(0).textValue())
                || (media == null ? !"read-only".equals(config.path("sandbox_mode").textValue()) : !media.verified(config))
                || !"never".equals(config.path("approval_policy").textValue())
                || !searchMode(webSearch).equals(config.path("web_search").textValue())
                || !isFalse(config.path("allow_login_shell")) || !isFalse(config.path("include_environment_context"))
                || !capabilities.addons().verify(config) || !config.path("mcp_servers").isObject()
                || !config.path("mcp_servers").isEmpty()
                || !config.path("hooks").isEmpty() || !config.path("notify").isEmpty()
                || capabilities.multiAgent() && !isFalse(features.path("multi_agent_v2_dynamic_tools"))
                || DISABLED.stream().filter(key -> !capabilities.addons().feature(key))
                        .anyMatch(key -> !features.path(key).isBoolean()
                                || features.path(key).booleanValue() != enabled(capabilities, key))) {
            throw new IOException("Codex did not confirm the required isolated configuration");
        }
    }

    static void verifyRetryPolicy(JsonNode provider) throws IOException {
        verifyRetryLimit(provider, "request_max_retries", REQUEST_RETRIES);
        verifyRetryLimit(provider, "stream_max_retries", STREAM_RETRIES);
    }

    private static void verifyRetryLimit(JsonNode provider, String field, int expected) throws IOException {
        JsonNode limit = provider.path(field);
        if (!limit.isIntegralNumber() || !limit.canConvertToInt() || limit.intValue() != expected) {
            throw new IOException("Codex did not confirm the bundled retry limit for " + field);
        }
    }

    private static boolean isFalse(JsonNode node) {
        return node.isBoolean() && !node.booleanValue();
    }

    static boolean bundledSkillsDisabled(JsonNode entries) {
        if (!entries.isArray() || entries.size() != BUNDLED_SKILLS.size()) return false;
        var remaining = new HashSet<>(BUNDLED_SKILLS);
        for (var entry : entries) {
            if (!remaining.remove(entry.path("name").textValue()) || !isFalse(entry.path("enabled"))) return false;
        }
        return remaining.isEmpty();
    }
}
