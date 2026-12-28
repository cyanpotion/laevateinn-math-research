package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class CodexModelCatalogTest {
    @Test void catalogContainsOnlyTheSelectedModelAndRequiredMetadata(@TempDir Path home) throws IOException {
        Path path;
        String model = "gpt-6.3-astra";
        try (var catalog = CodexModelCatalog.create(home, model)) {
            path = catalog.path();
            assertEquals(home, path.getParent());
            var models = new ObjectMapper().readTree(Files.readString(path)).required("models");
            assertEquals(1, models.size());
            var entry = models.required(0);
            assertEquals(model, entry.required("slug").textValue());
            assertEquals(model, entry.required("display_name").textValue());
            assertFalse(entry.required("use_responses_lite").asBoolean(true));
            assertEquals("direct", entry.required("tool_mode").textValue());
            assertEquals("disabled", entry.required("shell_type").textValue());
            assertEquals("", entry.requiredAt("/model_messages/instructions_template").textValue());
            assertTrue(entry.required("experimental_supported_tools").isEmpty());
            assertTrue(entry.required("supported_reasoning_levels").isEmpty());
            assertEquals("tokens", entry.requiredAt("/truncation_policy/mode").textValue());
            assertEquals(10_000, entry.requiredAt("/truncation_policy/limit").intValue());
        }
        assertFalse(Files.exists(path));
    }

    @Test void refusesMissingOrAliasedHomesAndNeverOverwritesExistingFiles(@TempDir Path root) throws IOException {
        Path home = root.resolve("codex-home");
        assertThrows(IOException.class, () -> CodexModelCatalog.create(home, "chosen"));
        Files.createDirectory(home);
        assertThrows(IOException.class, () -> CodexModelCatalog.create(home, " "));
        assertThrows(IOException.class, () -> CodexModelCatalog.create(home.resolve(".."), "chosen"));
        Path occupied = Files.writeString(home.resolve("research-model.json"), "keep");
        assertThrows(IOException.class, () -> CodexModelCatalog.create(home, "chosen"));
        assertEquals("keep", Files.readString(occupied));
    }

    @Test void cleanupRejectsAReplacedFile(@TempDir Path home) throws IOException {
        var catalog = CodexModelCatalog.create(home, "chosen");
        Files.move(catalog.path(), home.resolve("old"));
        Files.writeString(catalog.path(), "keep");
        assertThrows(IOException.class, catalog::close);
        assertEquals("keep", Files.readString(catalog.path()));
    }

    @Test void failedThreadStartCleansUpOnlyTheApprovedCatalog(@TempDir Path root) throws IOException {
        Path work = Files.createDirectory(root.resolve("work"));
        Path home = Files.createDirectory(root.resolve("codex-home"));
        var process = new ProcessBuilder().directory(work.toFile());
        process.environment().put("CODEX_HOME", home.toString());
        for (boolean search : new boolean[]{false, true}) {
            try (var pipe = new SyntheticCodexPipe();
                 var server = new CodexAppServer(new CodexStdio(pipe), process, search)) {
                pipe.send("{\"id\":1,\"result\":{}}\n");
                assertThrows(IOException.class, () -> server.startRoundThread("chosen", "Approved."));
                var config = pipe.sent(0).at("/params/config");
                var path = config.required("model_catalog_json");
                assertEquals(home.resolve("research-model.json"), Path.of(path.textValue()));
                assertEquals(search, pipe.sent(0).at("/params/experimentalRawEvents").asBoolean());
                assertFalse(config.required("include_permissions_instructions").asBoolean(true));
            }
            assertFalse(Files.exists(home.resolve("research-model.json")));
            try (var files = Files.list(work)) {
                assertTrue(files.findAny().isEmpty());
            }
        }
    }
}
