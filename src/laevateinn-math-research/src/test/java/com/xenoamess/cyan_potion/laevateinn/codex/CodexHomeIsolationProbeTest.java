package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

/** The fork provides a synthetic desktop environment even if the caller has a real Codex installation. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexHomeIsolationProbeTest {
    private static final String MARKER = "synthetic-other-codex-installation";
    private static final String EXECUTABLE = "laevateinn.codex.executable";

    @Test void localRoundsLeaveTheExternalHomeAndCachesUntouched(@TempDir Path root) throws Exception {
        var profile = Files.createDirectory(root.resolve("personal"));
        var home = Files.createDirectory(profile.resolve(".codex"));
        var cache = Files.createDirectory(profile.resolve("cache"));
        var sentinels = Map.of(home.resolve("config.toml"), "model = '" + MARKER + "'\nweb_search = 'live'\n",
                home.resolve("AGENTS.md"), MARKER, home.resolve("models_cache.json"), "{\"marker\":\"" + MARKER + "\"}",
                cache.resolve("entry"), MARKER);
        var timestamps = new TreeMap<Path, FileTime>();
        for (var entry : sentinels.entrySet()) {
            Files.writeString(entry.getKey(), entry.getValue());
            timestamps.put(entry.getKey(), Files.getLastModifiedTime(entry.getKey()));
        }
        var tmp = Files.createDirectory(root.resolve("tmp"));
        var requests = Files.createDirectory(root.resolve("requests"));
        var classPath = new StringBuilder(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
        // The standalone JUnit console can load test dependencies outside the launcher's own class path.
        if (CodexHomeIsolationProbeTest.class.getClassLoader() instanceof URLClassLoader loader) {
            for (var url : loader.getURLs()) {
                if (url.getProtocol().equals("file")) classPath.append(File.pathSeparator).append(Path.of(url.toURI()));
            }
        }
        var probe = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + profile, "-D" + EXECUTABLE + "=" + System.getProperty(EXECUTABLE),
                "-cp", classPath.toString(), CodexHomeIsolationProbeTest.class.getName(), requests.toString()).inheritIO();
        var env = probe.environment();
        String systemRoot = env.get("SystemRoot");
        env.clear();
        if (systemRoot != null) env.put("SystemRoot", systemRoot);
        for (var key : List.of("HOME", "USERPROFILE", "LOCALAPPDATA", "APPDATA", "XDG_CONFIG_HOME")) {
            env.put(key, profile.toString());
        }
        env.put("CODEX_HOME", home.toString());
        env.put("XDG_CACHE_HOME", cache.toString());
        for (var key : List.of("TEMP", "TMP", "TMPDIR")) env.put(key, tmp.toString());
        var child = probe.start();
        try {
            assertTrue(child.waitFor(Duration.ofSeconds(90)), "Local Codex probe timed out");
            assertEquals(0, child.exitValue());
        } finally {
            if (child.isAlive()) CodexProcess.stop(child, null);
        }
        try (var paths = Files.walk(profile)) {
            assertEquals(sentinels.size(), paths.filter(Files::isRegularFile).count());
        }
        for (var entry : sentinels.entrySet()) {
            assertEquals(entry.getValue(), Files.readString(entry.getKey()));
            assertEquals(timestamps.get(entry.getKey()), Files.getLastModifiedTime(entry.getKey()));
        }
    }

    public static void main(String[] args) throws Exception {
        var requests = Path.of(args[0]);
        long retained = 0;
        for (int i = 1; i <= 3; i++) {
            var root = requests.resolve("request-" + i);
            var processes = new ArrayList<ProcessHandle>();
            var messages = new ConcurrentLinkedQueue<JsonNode>();
            String instructions = "Check the synthetic statement.";
            String input = "Synthetic statement " + i;
            CodexRoundProbeTest.runLocal(root, exchange -> {
                try (exchange) {
                    messages.add(new ObjectMapper().readTree(exchange.getRequestBody()));
                    CodexRoundProbeTest.stream(exchange, """
                            data: {"type":"response.created","response":{"id":"resp_local","status":"in_progress"}}

                            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"m","role":"assistant","phase":"final_answer","content":[]}}

                            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"m","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"Local result"}]}}

                            data: {"type":"response.completed","response":{"id":"resp_local","status":"completed","output":[]}}

                            """);
                }
            }, server -> {
                server.startRoundThread("gpt-5.4", instructions);
                server.startTurn(input, "high");
                var answer = server.awaitCompletion(Duration.ofSeconds(15), ignored -> {});
                assertTrue(answer.successful());
                assertEquals("Local result", answer.text());
                // The fork may also own a Windows console host which lives as long as this JVM.
                var executable = Path.of(System.getProperty(EXECUTABLE)).toRealPath();
                try (var children = ProcessHandle.current().children()) {
                    for (var child : children.toList()) {
                        var command = child.info().command();
                        if (command.isPresent() && Files.isSameFile(executable, Path.of(command.get()))) {
                            processes.add(child);
                            try (var descendants = child.descendants()) {
                                descendants.forEach(processes::add);
                            }
                        }
                    }
                }
                assertFalse(processes.isEmpty(), "The designated native executable must still be running");
                measure(root, "active");
            });
            assertFalse(processes.stream().anyMatch(ProcessHandle::isAlive), "Native process survived close");
            assertEquals(1, messages.size());
            var request = messages.remove();
            assertFalse(request.toString().contains(MARKER));
            CodexRoundProbeTest.checkRequest(root, request, instructions, input);
            retained += measure(root, "closed");
        }
        assertEquals(retained, measure(requests, "total"));
    }

    /** Logical sizes change between releases and machines. Report them without fixing a byte threshold. */
    private static long measure(Path root, String phase) throws IOException {
        var sizes = new TreeMap<String, Long>();
        int files = 0;
        try (var paths = Files.walk(root)) {
            for (var file : paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                String name = file.getFileName().toString();
                String category = name.contains(".sqlite") ? name.substring(name.indexOf(".sqlite"))
                        : root.relativize(file).toString().replace(File.separatorChar, '/').contains("codex-home/skills/") ? "skills"
                        : name.contains(".") ? name.substring(name.lastIndexOf('.')) : "other";
                sizes.merge(category, Files.size(file), Long::sum);
                files++;
            }
        }
        long bytes = sizes.values().stream().mapToLong(Long::longValue).sum();
        System.out.printf("%s %s files=%d bytes=%d %s%n", root.getFileName(), phase, files, bytes, sizes);
        return bytes;
    }
}
