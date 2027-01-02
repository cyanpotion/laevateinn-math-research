package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Decision;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Kind;
import com.xenoamess.cyan_potion.laevateinn.codexaudit.NativeToolProtocol;

import java.text.Normalizer;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A single immutable proposal. The UI reads the exact operation locally, never from a model summary. */
record CodexApprovalRequest(String method, String item, Kind kind, String details, JsonNode permissions) {
    static final String EXEC = "item/commandExecution/requestApproval";
    static final String FILE = "item/fileChange/requestApproval";
    static final String PERMISSIONS = "item/permissions/requestApproval";
    static final String OLD_EXEC = "execCommandApproval";
    static final String OLD_FILE = "applyPatchApproval";
    private static final Set<String> METHODS = Set.of(EXEC, FILE, PERMISSIONS, OLD_EXEC, OLD_FILE);
    private static final Pattern SECRET = Pattern.compile("(?i)\\p{Cf}|\\bbearer\\s+|\\b(?:sk-[a-z0-9_-]{10,}|ghp_|github_pat_)"
            + "|-----BEGIN [A-Z ]*PRIVATE KEY|(?:password|passwd|secret|token|credential|cookie|authorization|api[_ -]?key"
            + "|密码|密钥|令牌|口令)[\"'\\\\]*\\s*[:=]|(?:https?|socks5|ssh|ftp)://[^\\s/]+@"
            + "|--?(?:password|passwd|secret|token|credential|cookie|authorization|api[_-]?key)[\"'\\\\]*(?:\\s|,)"
            + "|\\beyJ[a-z0-9_-]+\\.[a-z0-9_-]+\\.[a-z0-9_-]+");

    static boolean handles(String method) { return METHODS.contains(method); }

    static boolean matches(String method, JsonNode params, String thread, String turn) {
        if (OLD_EXEC.equals(method) || OLD_FILE.equals(method)) {
            return thread.equals(params.path("conversationId").textValue())
                    && (!params.has("threadId") || thread.equals(params.path("threadId").textValue()))
                    && (!params.has("turnId") || turn.equals(params.path("turnId").textValue()));
        }
        return thread.equals(params.path("threadId").textValue()) && turn.equals(params.path("turnId").textValue());
    }

    static String item(String method, JsonNode params) {
        return params.path(OLD_EXEC.equals(method) || OLD_FILE.equals(method) ? "callId" : "itemId").textValue();
    }

    static CodexApprovalRequest parse(String method, JsonNode params, JsonNode changes) {
        var item = item(method, params);
        if (item == null || item.isBlank()) return null;
        var summary = JsonNodeFactory.instance.objectNode();
        for (String key : new String[]{"environmentId", "cwd", "reason", "grantRoot"}) {
            if (!params.hasNonNull(key)) continue;
            if (!text(params.path(key))) return null;
            summary.set(key, params.get(key));
        }
        Kind kind;
        JsonNode permissions = null;
        boolean complete;
        switch (method) {
            case EXEC -> {
                kind = switch (params.has("kind") ? params.path("kind").asText("") : "command") {
                    case "command" -> Kind.COMMAND;
                    case "humanCommand" -> Kind.HUMAN_COMMAND;
                    case "writeStdin" -> Kind.WRITE_STDIN;
                    default -> null;
                };
                if (kind == null || params.hasNonNull("approvalId") && !text(params.path("approvalId"))
                        || kind == Kind.WRITE_STDIN && !text(params.path("approvalId"))) return null;
                if (params.hasNonNull("networkApprovalContext")) {
                    if (kind != Kind.COMMAND || params.hasNonNull("command")) return null;
                    kind = Kind.NETWORK;
                    var network = params.get("networkApprovalContext");
                    complete = text(network.path("host")) && switch (network.path("protocol").asText("")) {
                        case "http", "https", "socks5Tcp", "socks5Udp" -> true;
                        default -> false;
                    };
                    summary.set("networkApprovalContext", network);
                } else {
                    complete = text(params.path("command")) && text(params.path("cwd"));
                    summary.set("command", params.path("command"));
                }
                if (params.hasNonNull("additionalPermissions")) {
                    var extra = params.get("additionalPermissions");
                    complete &= validPermissions(extra);
                    summary.set("additionalPermissions", extra);
                }
                if (params.hasNonNull("availableDecisions")) {
                    var allowed = params.get("availableDecisions");
                    complete &= allowed.isArray() && allowed.valueStream().anyMatch(v -> "accept".equals(v.textValue()));
                }
            }
            case OLD_EXEC -> {
                kind = Kind.COMMAND;
                var argv = params.path("command");
                complete = (!params.hasNonNull("approvalId") || text(params.path("approvalId")))
                        && argv.isArray() && !argv.isEmpty() && text(argv.get(0))
                        && argv.valueStream().allMatch(JsonNode::isTextual) && text(params.path("cwd"));
                summary.set("argv", argv);
            }
            case FILE -> {
                kind = Kind.FILE_CHANGE;
                // v2 sends the actual patch on item/started or patchUpdated, never on this callback.
                complete = changes != null && changes.isArray() && !changes.isEmpty()
                        && changes.valueStream().allMatch(change -> text(change.path("path"))
                        && change.path("diff").isTextual() && validChange(change.path("kind"), false));
                if (complete) summary.set("changes", changes);
            }
            case OLD_FILE -> {
                kind = Kind.FILE_CHANGE;
                var files = params.path("fileChanges");
                complete = files.isObject() && !files.isEmpty()
                        && files.properties().stream().allMatch(e -> !e.getKey().isBlank() && validChange(e.getValue(), true));
                summary.set("fileChanges", files);
            }
            case PERMISSIONS -> {
                kind = Kind.PERMISSIONS;
                var profile = params.path("permissions");
                complete = validPermissions(profile) && text(params.path("cwd"));
                if (complete) {
                    // GrantedPermissionProfile omits absent fields. Never add a right or persist a grant.
                    var grant = summary.putObject("permissions");
                    for (String key : new String[]{"fileSystem", "network"})
                        if (profile.hasNonNull(key)) grant.set(key, profile.get(key).deepCopy());
                    permissions = grant;
                }
            }
            default -> { return null; }
        }
        String details = complete ? summary.toPrettyString() : "";
        if (SECRET.matcher(Normalizer.normalize(details, Normalizer.Form.NFKC)).find()) details = "";
        return new CodexApprovalRequest(method, item, kind, details, permissions);
    }

    private static boolean validChange(JsonNode change, boolean legacy) {
        return switch (change.path("type").asText("")) {
            case "add", "delete" -> !legacy || change.path("content").isTextual();
            case "update" -> (!legacy || change.path("unified_diff").isTextual())
                    && (!change.hasNonNull("move_path") || text(change.path("move_path")));
            default -> false;
        };
    }

    private static boolean text(JsonNode node) {
        return node.isTextual() && !node.textValue().isBlank();
    }

    private static boolean validPermissions(JsonNode profile) {
        if (!profile.isObject() || !Set.of("fileSystem", "network").containsAll(profile.propertyStream()
                .map(Map.Entry::getKey).toList())) return false;
        boolean any = false;
        if (profile.hasNonNull("network")) {
            var network = profile.path("network");
            if (!network.isObject() || network.size() != 1 || !network.path("enabled").isBoolean()) return false;
            any = network.path("enabled").booleanValue();
        }
        if (profile.hasNonNull("fileSystem")) {
            var fs = profile.path("fileSystem");
            if (!fs.isObject() || !Set.of("read", "write", "entries", "globScanMaxDepth")
                    .containsAll(fs.propertyStream().map(Map.Entry::getKey).toList())) return false;
            if (fs.hasNonNull("globScanMaxDepth") && (!fs.path("globScanMaxDepth").isIntegralNumber()
                    || !fs.path("globScanMaxDepth").canConvertToInt() || fs.path("globScanMaxDepth").intValue() < 0))
                return false;
            for (String key : new String[]{"read", "write", "entries"}) {
                if (!fs.hasNonNull(key)) continue;
                var entries = fs.get(key);
                if (!entries.isArray()) return false;
                for (var entry : entries) {
                    if ("entries".equals(key)) {
                        var path = entry.path("path");
                        if (!Set.of("read", "write", "deny").contains(entry.path("access").asText(""))
                                || !switch (path.path("type").asText("")) {
                            case "path" -> text(path.path("path"));
                            case "glob_pattern" -> text(path.path("pattern"));
                            case "special" -> Set.of("root", "minimal", "project_roots", "tmpdir", "slash_tmp")
                                    .contains(path.at("/value/kind").asText(""));
                            default -> false;
                        }) return false;
                    } else if (!text(entry)) return false;
                    any = true;
                }
            }
        }
        return any;
    }

    Map<String, ?> reply(JsonNode id, Decision decision) {
        if (decision == null || decision == Decision.DECLINE || decision == Decision.APPROVE_ONCE && details.isEmpty())
            return NativeToolProtocol.decline(id, method);
        boolean approve = decision == Decision.APPROVE_ONCE;
        if (kind == Kind.PERMISSIONS) {
            // 0.180.0 has no cancel variant for this method. Both negative choices return an empty turn grant.
            return Map.of("id", id, "result", Map.of("scope", "turn", "permissions", approve ? permissions : Map.of()));
        }
        boolean legacy = OLD_EXEC.equals(method) || OLD_FILE.equals(method);
        String value = legacy ? (approve ? "approved" : "abort") : (approve ? "accept" : "cancel");
        return Map.of("id", id, "result", Map.of("decision", value));
    }

    @Override public String toString() { return "Codex approval request " + kind; }
}
