package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Attribute local patch receipts to explicit turn grants. Codex can apply a covered
 * patch without issuing a second approval callback. No paths are opened here.
 */
final class CodexTurnPermissions {
    private final Set<Path> writable = new HashSet<>();

    void granted(JsonNode params, JsonNode permissions) {
        if (!"local".equals(params.path("environmentId").asText("local"))) return;
        var files = permissions.path("fileSystem");
        if (!files.isObject()) return;
        var roots = new HashSet<Path>();
        try {
            Path cwd = Path.of(params.path("cwd").asText(""));
            if (files.hasNonNull("entries")) {
                // Codex projects path entries into the legacy write array. Prefer the actual policy,
                // including read-only exceptions, when the native client supplies both forms.
                for (var entry : files.path("entries")) {
                    if (!"write".equals(entry.path("access").textValue())) return;
                    var path = entry.path("path");
                    switch (path.path("type").asText("")) {
                        case "path" -> roots.add(Path.of(path.path("path").asText()));
                        case "special" -> {
                            var value = path.path("value");
                            if (!"project_roots".equals(value.path("kind").textValue()) || !cwd.isAbsolute()) return;
                            var root = cwd.resolve(value.path("subpath").asText("")).normalize();
                            if (!root.startsWith(cwd.normalize())) return;
                            roots.add(root);
                        }
                        default -> { return; }
                    }
                }
            } else {
                for (var root : files.path("write")) roots.add(Path.of(root.asText()));
            }
            for (var root : roots) if (root.isAbsolute()) writable.add(root.normalize());
        } catch (InvalidPathException malformed) {
            // A non-local or malformed path cannot establish local execution provenance.
        }
    }

    boolean covers(JsonNode changes) {
        if (writable.isEmpty() || changes == null || !changes.isArray() || changes.isEmpty()) return false;
        for (var change : changes) {
            if (!coversPath(change.path("path")) || !change.path("diff").isTextual()) return false;
            var kind = change.path("kind");
            if (!Set.of("add", "delete", "update").contains(kind.path("type").asText(""))) return false;
            if (kind.hasNonNull("move_path") && !coversPath(kind.path("move_path"))) return false;
        }
        return true;
    }

    private boolean coversPath(JsonNode value) {
        if (!value.isTextual()) return false;
        try {
            var path = Path.of(value.textValue()).normalize();
            return path.isAbsolute() && writable.stream().anyMatch(path::startsWith);
        } catch (InvalidPathException malformed) {
            return false;
        }
    }
}
