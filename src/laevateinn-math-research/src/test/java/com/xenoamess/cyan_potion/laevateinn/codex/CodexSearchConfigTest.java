package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CodexSearchConfigTest {
    @Test void onlyWebSearchChangesForTheApprovedProcess(@TempDir Path root) throws IOException {
        var executable = Files.createFile(root.resolve("codex.exe"));
        assertTrue(executable.toFile().setExecutable(true));
        var route = CodexNetwork.parse("127.0.0.1:3128");
        var plain = CodexProcess.prepare(executable, root, "placeholder", route);
        var live = CodexProcess.prepare(executable, root, "placeholder", route, true);
        var expected = new ArrayList<>(plain.command());
        assertTrue(Collections.replaceAll(expected, "web_search='disabled'", "web_search='live'"));
        assertTrue(expected.stream().noneMatch(arg -> arg.startsWith("features.web_search")));
        assertEquals(expected, live.command());
        assertEquals(plain.environment().keySet(), live.environment().keySet());
        assertTrue(live.command().containsAll(List.of("sandbox_mode='read-only'", "approval_policy='never'",
                "features.shell_tool=false", "features.unified_exec=false", "features.apply_patch_freeform=false",
                "features.browser_use=false", "features.computer_use=false", "mcp_servers={}")));
        assertEquals(plain.command(), CodexProcess.prepare(executable, root, "placeholder", route).command());
        assertTrue(CodexProcess.prepare(executable, root, "placeholder").command().contains("web_search='disabled'"));
    }

    /** Handshake and config/read only. No thread, model request or actual search. */
    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeConfigurationConfirmsOnlyTheRequestedMode(@TempDir Path root) throws IOException {
        var executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        var route = CodexNetwork.DIRECT;
        for (boolean live : List.of(false, true)) {
            var process = CodexProcess.prepare(executable, root.resolve("request-" + live), "placeholder", route, live);
            CodexProcess.checkVersion(process);
            try (var rpc = new CodexStdio(process.start())) {
                var name = "Mathematical Days with Dr. Lævateinn";
                var init = rpc.request("initialize", Map.of("clientInfo", Map.of("name", name, "version", "1")));
                CodexAppServer.verifyUserAgent(init.path("userAgent").asText());
                rpc.send(Map.of("method", "initialized"));
                var config = (ObjectNode) rpc.request("config/read", Map.of("includeLayers", false)).path("config");
                assertEquals(live ? "live" : "disabled", config.path("web_search").textValue());
                CodexProcess.verify(config, route, live);
                assertThrows(IOException.class, () -> CodexProcess.verify(config, route, !live));
                if (live) assertThrows(IOException.class, () -> CodexProcess.verify(config));
                for (String drift : List.of("cached", live ? "disabled" : "live", "")) {
                    var changed = config.deepCopy().put("web_search", drift);
                    assertThrows(IOException.class, () -> CodexProcess.verify(changed, route, live));
                }
                for (String legacy : List.of("web_search", "web_search_request", "web_search_cached")) {
                    assertFalse(config.path("features").has(legacy));
                    var changed = config.deepCopy();
                    var features = (ObjectNode) changed.path("features");
                    for (boolean value : List.of(false, true)) {
                        features.put(legacy, value);
                        assertThrows(IOException.class, () -> CodexProcess.verify(changed, route, live));
                    }
                }
                for (String feature : List.of("shell_tool", "unified_exec", "browser_use")) {
                    var changed = config.deepCopy();
                    var features = (ObjectNode) changed.path("features");
                    features.put(feature, !features.path(feature).asBoolean());
                    assertThrows(IOException.class, () -> CodexProcess.verify(changed, route, live));
                    features.remove(feature);
                    assertThrows(IOException.class, () -> CodexProcess.verify(changed, route, live));
                }
                var missing = config.deepCopy();
                missing.remove("web_search");
                assertThrows(IOException.class, () -> CodexProcess.verify(missing, route, live));
                var writable = config.deepCopy().put("sandbox_mode", "workspace-write");
                assertThrows(IOException.class, () -> CodexProcess.verify(writable, route, live));
            }
        }
    }
}
