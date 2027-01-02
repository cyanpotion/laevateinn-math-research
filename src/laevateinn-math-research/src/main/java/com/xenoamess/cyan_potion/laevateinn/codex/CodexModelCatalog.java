package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Per-round native metadata keeps tool selection explicit and permits approved hosted searches. */
record CodexModelCatalog(Path path, Object key) implements AutoCloseable {
    static final int TOOL_TOKENS = 10_000;

    static CodexModelCatalog create(Path home, String model) throws IOException {
        return create(home, model, false);
    }

    static CodexModelCatalog create(Path home, String model, boolean interactive) throws IOException {
        return create(home, model, interactive, false);
    }

    static CodexModelCatalog create(Path home, String model, boolean interactive, boolean nativeTools) throws IOException {
        if (model == null || model.isBlank() || !RecoveryFiles.attributes(home).isDirectory()) {
            throw new IOException("Expected a model and an isolated Codex home");
        }
        var catalog = JsonNodeFactory.instance.objectNode();
        var entry = catalog.putArray("models").addObject();
        entry.put("slug", model).put("display_name", model)
                .put("use_responses_lite", false).put("tool_mode", "direct")
                .put("shell_type", nativeTools ? "unified_exec" : "disabled")
                .put("visibility", "list").put("supported_in_api", true).put("priority", 0)
                .put("support_verbosity", false);
        // Required catalog fields. Actual instructions and effort come from thread/start and turn/start.
        entry.putObject("model_messages").put("instructions_template", "");
        entry.putArray("supported_reasoning_levels");
        var tools = entry.putArray("experimental_supported_tools");
        if (nativeTools) entry.put("apply_patch_tool_type", "freeform");
        if (interactive) tools.add("request_user_input_async").add("send_message_to_user_async");
        // Match the bundled 0.180.0 catalog. A byte limit silently cut off longer tool pages.
        entry.putObject("truncation_policy").put("mode", "tokens").put("limit", TOOL_TOKENS);

        Path path = home.resolve("research-model.json");
        Files.writeString(path, catalog.toString(), CREATE_NEW, WRITE, NOFOLLOW_LINKS);
        return new CodexModelCatalog(path, RecoveryFiles.fileKey(path));
    }

    @Override public void close() throws IOException {
        if (!key.equals(RecoveryFiles.fileKey(path))) throw new IOException("Codex model catalog was replaced");
        Files.delete(path);
    }
}
