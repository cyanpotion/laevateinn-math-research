package com.xenoamess.cyan_potion.laevateinn.codexaudit;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/** Shared deny-only wire decisions and evidence checks for live stdio and offline approval replay. */
public final class NativeToolProtocol {
    static final String COMMAND = "item/commandExecution/requestApproval";
    static final String FILE = "item/fileChange/requestApproval";
    static final String PERMISSIONS = "item/permissions/requestApproval";
    static final String LEGACY_COMMAND = "execCommandApproval";
    static final String LEGACY_FILE = "applyPatchApproval";

    private NativeToolProtocol() { }

    public static boolean validId(JsonNode id) {
        return id.isTextual() || id.isIntegralNumber() && id.canConvertToLong();
    }

    /** The legacy ReviewDecision is externally tagged. Its denied variant requires a rejection string. */
    public static Map<String, ?> decline(JsonNode id, String method) {
        if (!validId(id)) throw new IllegalArgumentException("Invalid native request identifier");
        return switch (method) {
            case COMMAND, FILE -> Map.of("id", id, "result", Map.of("decision", "decline"));
            case LEGACY_COMMAND, LEGACY_FILE -> Map.of("id", id, "result",
                    Map.of("decision", Map.of("denied", Map.of("rejection", "denied"))));
            case PERMISSIONS -> Map.of("id", id, "result", Map.of("permissions", Map.of(), "scope", "turn"));
            case "item/tool/call" -> Map.of("id", id, "result",
                    Map.of("success", false, "errorMessage", "Research tool unavailable"));
            default -> Map.of("id", id, "error", Map.of("code", -32601, "message", "Unsupported request"));
        };
    }

    /** A patch preview can precede approval. Nonempty terminal traffic is evidence of execution. */
    public static boolean executionTraffic(String method, JsonNode params) {
        String key = switch (method) {
            case "item/commandExecution/outputDelta", "item/fileChange/outputDelta" -> "delta";
            case "item/commandExecution/terminalInteraction" -> "stdin";
            default -> null;
        };
        return key != null && !"".equals(params.path(key).textValue());
    }

    /** 0.180.0 core/src/tools/events.rs synthesizes (-1, 0 ms) for an unexecuted rejection. */
    public static boolean declined(JsonNode item) {
        return "declined".equals(item.path("status").textValue()) && !executionResult(item);
    }

    public static boolean executionResult(JsonNode item) {
        if (!"commandExecution".equals(item.path("type").textValue())) return false;
        if (item.hasNonNull("exitCode")) {
            var exit = item.path("exitCode");
            var duration = item.path("durationMs");
            return !(exit.isIntegralNumber() && exit.canConvertToInt() && exit.intValue() == -1
                    && duration.isIntegralNumber() && duration.canConvertToLong() && duration.longValue() == 0);
        }
        return item.hasNonNull("aggregatedOutput") && !"".equals(item.path("aggregatedOutput").textValue());
    }
}
