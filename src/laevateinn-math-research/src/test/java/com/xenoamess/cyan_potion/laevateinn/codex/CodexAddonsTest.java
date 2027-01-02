package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Kind;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CodexAddonsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String URL = "https://chatgpt.com/apps/library";
    private static final String APP = """
            {"id":"connector_library","name":"Library","description":"Reference materials",
             "isAccessible":true,"isEnabled":true,"installUrl":"https://chatgpt.com/apps/library"}
            """;

    @TempDir Path root;

    @Test void appDiscoveryAndConnectionNeverUseAFrameAsAnAction() throws IOException {
        var calls = new AtomicInteger();
        var apps = CodexAddonCatalog.apps(CodexAddonCatalog.pages((method, params) -> {
            assertEquals("app/list", method);
            if (calls.incrementAndGet() == 1) {
                assertEquals(Map.of("forceRefetch", true), params);
                return JSON.readTree("{\"nextCursor\":\"opaque\",\"data\":[" + APP + "]}");
            }
            assertEquals("opaque", params.get("cursor"));
            return JSON.readTree("""
                    {"data":[{"id":"connector_notes","name":"Notes","isAccessible":false,"isEnabled":false,
                              "installUrl":"https://chatgpt.com.example.org/notes"}],"nextCursor":null}
                    """);
        }, "app/list", Map.of("forceRefetch", true)));
        assertEquals(2, calls.get());
        assertEquals(2, apps.size());
        var app = apps.getFirst();
        assertEquals(URI.create(URL), app.authorization());
        assertTrue(app.show(false).canAuthorize());
        assertTrue(app.installed() && app.enabled());
        assertFalse(app.show(false).selected());
        assertFalse(apps.getLast().available());
        assertNull(apps.getLast().authorization());
        assertFalse(app.toString().contains("Library"));
        for (var unsafe : List.of("https://chatgpt.com@evil.test/", "https://evil.test@chatgpt.com/",
                "https://chatgpt.com:8080/apps", "javascript:alert(1)", "file:///SKILL.md", "http://chatgpt.com/"))
            assertNull(CodexAddonCatalog.connection(unsafe));
        assertThrows(IOException.class, () -> CodexAddonCatalog.pages((method, params) ->
                JSON.readTree("{\"nextCursor\":\"same\",\"data\":[]}"), "app/list", Map.of()));
    }

    @Test void selectedAppUsesOnlyMatchingLiveToolsAndStopsWhenRevoked() throws IOException {
        var apps = CodexAddonCatalog.apps(List.of(JSON.readTree(APP)));
        var active = new AtomicBoolean(true);
        var selection = new CodexAddonTurn(apps, null) {
            public boolean valid() { return active.get(); }
        };
        assertTrue(selection.requiresLogin());
        var command = new ArrayList<>(List.of("-c", "features.apps=false", "-c", "features.plugins=false"));
        selection.configure(command, root);
        assertTrue(command.containsAll(List.of("features.apps=true", "features.plugins=false",
                "apps._default.enabled=false", "apps.connector_library.enabled=true")));
        var original = List.of(Map.of("type", "text", "text", "Please look this up."));
        var input = selection.input(null, root, root, original);
        assertEquals(original.getFirst(), input.getFirst());
        assertEquals(Map.of("type", "mention", "name", "Library", "path", "app://connector_library"), input.get(1));
        var services = selection.servers((method, params) -> {
            assertEquals("mcpServerStatus/list", method);
            assertEquals(Map.of("threadId", "approved"), params);
            return JSON.readTree("""
                    {"data":[{"name":"codex_apps","environmentId":"local","pluginId":null,"tools":{
                     "lookup":{"_meta":{"connector_id":"connector_library"}},
                     "read":{"_meta":{"connectorId":"connector_library"}},
                     "other":{"_meta":{"connector_id":"connector_other"}},"unknown":{},
                     "conflicting":{"_meta":{"connector_id":"connector_library","connectorId":"connector_other"}}}},
                     {"name":"unrelated","tools":{"spoof":{"_meta":{"connector_id":"connector_library"}}}},
                     {"name":"elsewhere","pluginId":"not@selected","tools":{"hidden":{}}}],"nextCursor":null}
                    """);
        }, "approved");
        assertEquals(Set.of(new CodexMcp.Server("codex_apps", "local", Set.of("lookup", "read"),
                Set.of(), Set.of(), Set.of())), services);
        assertThrows(IOException.class, () -> selection.servers((method, params) ->
                JSON.readTree("{\"data\":[]}"), "missing"));
        active.set(false);
        assertThrows(IOException.class, () -> selection.input(null, root, root, original));
        assertThrows(IOException.class, () -> selection.configure(command, root));
        assertThrows(IOException.class, () -> selection.servers((method, params) -> fail(), "expired"));
        assertSame(original, CodexAddons.Selection.NONE.input(null, null, root, original));
    }

    @Test void remotePluginPolicyAndIdentifiersComeOnlyFromTheCatalog() throws IOException {
        JsonNode data = JSON.readTree("""
                {"marketplaces":[{"name":"curated","path":null,"plugins":[
                  {"id":"math@curated","name":"math","installed":false,"enabled":false,
                   "availability":"DISABLED_BY_ADMIN","installPolicy":"AVAILABLE"}]}]}
                """);
        var plugin = CodexAddonCatalog.plugins(data).getFirst();
        assertFalse(plugin.available());
        assertEquals("curated", plugin.marketplace());
        assertEquals(Kind.PLUGIN, plugin.key().kind());
        assertThrows(IOException.class, () -> CodexAddonCatalog.plugins(JSON.readTree(
                data.toString().replace("math@curated", "math@someone-else"))));
        assertThrows(IOException.class, () -> CodexAddonCatalog.apps(List.of(JSON.readTree(
                APP.replace("connector_library", "_default")))));
        var service = new CodexAddons(UUID.randomUUID(), root.resolve("codex"), root, new NetworkProxy(root), () -> true);
        var forged = new CodexAddons.Entry(Kind.APP, "connector_library", "Library", "", true, true, false, true, true);
        assertThrows(IOException.class, () -> service.select(forged, true));
        assertThrows(IOException.class, () -> service.authorization(forged));
        assertThrows(IOException.class, () -> service.install(plugin.show(false)));
        assertSame(CodexAddons.Selection.NONE, service.selection());
    }
}
