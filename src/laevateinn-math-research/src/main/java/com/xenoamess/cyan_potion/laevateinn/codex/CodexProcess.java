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
    // Match unmodified Codex 0.180.0. Transport recovery stays inside the authorized turn.
    private static final int REQUEST_RETRIES = 4;
    private static final int STREAM_RETRIES = 5;
    private static final List<String> DISABLED = List.of(
            "shell_tool", "unified_exec", "shell_snapshot", "shell_snapshot_v2", "code_mode",
            "js_repl", "apply_patch_freeform", "view_image", "apps", "plugins", "hooks",
            "multi_agent", "multi_agent_v2", "browser_use", "computer_use", "memories", "image_generation",
            "remote_control", "remote_plugin", "skill_mcp_dependency_install", "goals", "system_proxy_fallback");
    // The native release otherwise injects its bundled skill catalogue, including the absolute home path.
    private static final List<String> BUNDLED_SKILLS = List.of("imagegen", "openai-docs", "skill-creator", "skill-installer");

    private CodexProcess() {
    }

    static ProcessBuilder prepare(Path executable, Path root, String token) throws IOException {
        return prepare(executable, root, token, CodexNetwork.DIRECT);
    }

    static ProcessBuilder prepare(Path executable, Path root, String token, CodexNetwork network) throws IOException {
        return prepare(executable, root, token, network, false);
    }

    static ProcessBuilder prepare(Path executable, Path root, String token, CodexNetwork network, boolean webSearch)
            throws IOException {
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
                "sandbox_mode='read-only'", "approval_policy='never'",
                "web_search='" + searchMode(webSearch) + "'",
                "allow_login_shell=false", "include_environment_context=false", "project_doc_max_bytes=0",
                "check_for_update_on_startup=false", "feedback.enabled=false", "analytics.enabled=false",
                "features.respect_system_proxy=" + network.system, "mcp_servers={}")) {
            command.addAll(List.of("-c", setting));
        }
        for (String feature : DISABLED) {
            command.addAll(List.of("-c", "features." + feature + "=false"));
        }
        command.addAll(List.of("-c", BUNDLED_SKILLS.stream().map(name -> "{name='" + name + "',enabled=false}")
                .collect(Collectors.joining(",", "skills.config=[", "]"))));
        var builder = new ProcessBuilder(command).directory(work.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        Map<String, String> env = builder.environment();
        String systemRoot = env.get("SystemRoot");
        env.clear();
        network.configure(env);
        if (systemRoot != null) {
            env.put("SystemRoot", systemRoot);
        }
        env.put("CODEX_HOME", home.toString());
        env.put("ACCESS_TOKEN", token);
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

    static void verify(JsonNode config, CodexNetwork network, boolean webSearch) throws IOException {
        JsonNode provider = config.path("model_providers").path(PROVIDER);
        verifyRetryPolicy(provider);
        JsonNode shell = config.path("shell_environment_policy");
        JsonNode system = config.at("/features/respect_system_proxy");
        // 0.180.0 uses the explicit top-level mode. Reject legacy overrides, even on an opted-in turn.
        JsonNode features = config.path("features");
        if (!system.isBoolean() || system.booleanValue() != network.system
                || features.has("web_search") || features.has("web_search_request") || features.has("web_search_cached")
                || !PROVIDER.equals(config.path("model_provider").textValue())
                || !API.equals(provider.path("base_url").textValue())
                || !"ACCESS_TOKEN".equals(provider.path("env_key").textValue())
                || !"responses".equals(provider.path("wire_api").textValue())
                || !isFalse(provider.path("requires_openai_auth")) || !isFalse(provider.path("supports_websockets"))
                || !"ephemeral".equals(config.path("cli_auth_credentials_store").textValue())
                || !"none".equals(shell.path("inherit").textValue()) || !shell.path("set").isEmpty()
                || !"*".equals(shell.path("exclude").path(0).textValue())
                || !"read-only".equals(config.path("sandbox_mode").textValue())
                || !"never".equals(config.path("approval_policy").textValue())
                || !searchMode(webSearch).equals(config.path("web_search").textValue())
                || !isFalse(config.path("allow_login_shell")) || !isFalse(config.path("include_environment_context"))
                || !bundledSkillsDisabled(config.at("/skills/config")) || !config.path("mcp_servers").isObject()
                || !config.path("mcp_servers").isEmpty() || !config.path("plugins").isEmpty()
                || !config.path("hooks").isEmpty() || !config.path("notify").isEmpty()
                || DISABLED.stream().anyMatch(key -> !isFalse(config.path("features").path(key)))) {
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

    private static boolean bundledSkillsDisabled(JsonNode entries) {
        if (!entries.isArray() || entries.size() != BUNDLED_SKILLS.size()) return false;
        var remaining = new HashSet<>(BUNDLED_SKILLS);
        for (var entry : entries) {
            if (!remaining.remove(entry.path("name").textValue()) || !isFalse(entry.path("enabled"))) return false;
        }
        return remaining.isEmpty();
    }
}
