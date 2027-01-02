package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;

/** Native collaboration is bound to one dedicated app-server. Only that server can introduce a child. */
final class CodexCollaboration {
    private final Set<String> children = new HashSet<>();

    boolean observe(String thread, JsonNode item) {
        if (!item.path("id").isTextual() || item.path("id").textValue().isBlank()) return false;
        if ("subAgentActivity".equals(item.path("type").textValue())) {
            String child = item.path("agentThreadId").textValue();
            if (child == null || child.isBlank() || child.equals(thread)) return false;
            return switch (item.path("kind").asText("")) {
                case "started" -> {
                    children.add(child);
                    yield true;
                }
                case "interacted", "interrupted", "completed" -> children.contains(child);
                default -> false;
            };
        }

        // v1 reports the successful spawn in a tool item. v2 can report a subAgentActivity
        // instead. An answer or a question addressed to a child never enters this method.
        if (!thread.equals(item.path("senderThreadId").textValue())) return false;
        var receivers = item.path("receiverThreadIds");
        var states = item.path("agentsStates");
        if (!receivers.isArray() || !states.isObject()) return false;
        String status = item.path("status").asText("");
        if (!Set.of("inProgress", "failed", "interrupted", "completed").contains(status)) return false;
        String added = null;
        switch (item.path("tool").asText("")) {
            case "spawnAgent" -> {
                if ("completed".equals(status)) {
                    added = receivers.path(0).textValue();
                    if (receivers.size() != 1 || added == null || added.isBlank() || added.equals(thread)) return false;
                } else if (!receivers.isEmpty()) return false;
            }
            case "wait", "listAgents" -> {
                if (item.hasNonNull("prompt")) return false;
            }
            case "resumeAgent", "closeAgent", "sendInput", "followupTask", "sendMessage", "interruptAgent" -> {
                if (receivers.size() != 1) return false;
            }
            default -> { return false; }
        }
        for (var receiver : receivers) {
            if (!receiver.isTextual() || !receiver.textValue().equals(added) && !children.contains(receiver.textValue()))
                return false;
        }
        for (var entry : states.properties()) {
            String id = entry.getKey();
            if (!id.equals(added) && !children.contains(id)) return false;
        }
        if (added != null) children.add(added);
        return true;
    }
}
