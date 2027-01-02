package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;

/** One turn's display-only Codex 0.180.0 events. Payloads never become commands, questions or evidence. */
public final class CodexExtensions {
    static final Set<String> NOTIFICATIONS = Set.of("skills/changed", "hook/started", "hook/completed",
            "app/list/updated", "externalAgentConfig/import/progress", "externalAgentConfig/import/completed");

    static boolean subscribed(String method, JsonNode frame) {
        return NOTIFICATIONS.contains(method) && frame.path("params").isObject()
                && (frame.size() == 2 || frame.size() == 3 && frame.path("emittedAtMs").isIntegralNumber());
    }

    private enum Notice {
        SLEEPING("正在等待新输入或计时结束"),
        AWAKE("等待已结束"),
        SKILLS("技能列表有变动，游戏未加载这些技能"),
        APPS("应用列表已更新，游戏未启用应用"),
        PLUGINS("检测到插件信息，游戏未启用插件"),
        CONFIG_PROGRESS("收到外部配置导入进度，游戏未应用配置"),
        CONFIG_END("外部配置导入已结束，游戏未应用配置"),
        CONFIG_FAILED("外部配置导入有失败项，游戏未应用配置"),
        HOOK_START("收到钩子启动通知，游戏未启用钩子"),
        HOOK_END("收到钩子结束通知，游戏未启用钩子"),
        HOOK_FAILED("钩子运行失败，游戏未启用钩子"),
        HOOK_STOPPED("钩子已停止或被拦截，游戏未启用钩子"),
        HOOK_PROMPT("已忽略钩子提示，游戏未启用钩子"),
        AGENT_START("收到子代理启动通知，游戏未启用协作"),
        AGENT_MESSAGE("收到子代理交互通知，游戏未转发内容"),
        AGENT_INTERRUPT("收到子代理中断通知，游戏未启用协作"),
        AGENT_END("收到子代理结束通知，游戏未接收其结果"),
        COLLAB_WAIT("正在等待子代理，游戏未启用协作"),
        COLLAB_DONE("子代理等待已结束，游戏未接收其结果"),
        COLLAB_LIST("收到代理列表状态，游戏未启用协作"),
        COLLAB_FAILURE("协作请求失败，游戏未启用协作"),
        COLLAB_INTERRUPT("协作请求已中断，游戏未启用协作"),
        COLLAB_DENIED("检测到未授权的代理操作，已停止本轮"),
        IMAGE_VIEW("收到看图通知，游戏未打开图片"),
        IMAGE_START("收到生图进度，游戏未启用生图"),
        IMAGE_DONE("收到生图结束通知，游戏未导入图片"),
        IMAGE_FAILURE("生图失败，游戏未启用生图"),
        IMAGE_DENIED("检测到未授权的图片写入，已停止本轮");

        final String label;
        Notice(String label) { this.label = label; }

        boolean allowed() { return this != COLLAB_DENIED && this != IMAGE_DENIED; }
    }

    private final String thread;
    private final String turn;
    private final BiConsumer<String, String> display;
    private record Update(String id, Notice notice) { }
    private final Set<Update> shown = new HashSet<>();

    CodexExtensions(String thread, String turn, BiConsumer<String, String> display) {
        this.thread = thread;
        this.turn = turn;
        this.display = display;
    }

    private void show(String id, Notice notice) {
        if (display != null && notice != null && shown.add(new Update(id, notice))) {
            display.accept("Codex", notice.label);
        }
    }

    // Global invalidations have only the dedicated child process for provenance. Hook runs also
    // carry a threadId and optionally a turnId. No notification starts a list refresh or an import.
    void notification(String method, JsonNode params) {
        if (display == null || !params.isObject()) return;
        switch (method) {
            case "skills/changed" -> {
                if (params.isEmpty()) show("", Notice.SKILLS);
            }
            case "app/list/updated" -> {
                if (params.size() != 1 || !params.path("data").isArray()) return;
                show("", Notice.APPS);
                for (var app : params.path("data")) {
                    var plugins = app.path("pluginDisplayNames");
                    if (plugins.isArray() && !plugins.isEmpty()) show("", Notice.PLUGINS);
                }
            }
            case "externalAgentConfig/import/progress", "externalAgentConfig/import/completed" -> {
                if (params.size() != 2 || !present(params, "importId") || !params.path("itemTypeResults").isArray())
                    return;
                boolean failed = false;
                for (var result : params.path("itemTypeResults")) {
                    if ("PLUGINS".equals(result.path("itemType").textValue())) show("", Notice.PLUGINS);
                    var failures = result.path("failures");
                    failed |= failures.isArray() && !failures.isEmpty();
                }
                show(params.path("importId").textValue(), method.endsWith("/progress")
                        ? Notice.CONFIG_PROGRESS : failed ? Notice.CONFIG_FAILED : Notice.CONFIG_END);
            }
            case "hook/started", "hook/completed" -> {
                var run = params.path("run");
                if (params.size() != (params.has("turnId") ? 3 : 2) || !present(run, "id")
                        || !thread.equals(params.path("threadId").textValue())
                        || params.hasNonNull("turnId") && !turn.equals(params.path("turnId").textValue())) return;
                String status = run.path("status").asText("");
                if (method.equals("hook/started") != status.equals("running")) return;
                Notice notice = switch (status) {
                    case "running" -> Notice.HOOK_START;
                    case "completed" -> Notice.HOOK_END;
                    case "failed" -> Notice.HOOK_FAILED;
                    case "blocked", "stopped" -> Notice.HOOK_STOPPED;
                    default -> null;
                };
                if (notice == null) return;
                if ("plugin".equals(run.path("source").textValue())) show("", Notice.PLUGINS);
                show(run.path("id").textValue(), notice);
            }
        }
    }

    /** Deny-only audit and live collection apply the same policy to extension items. */
    public static boolean readOnly(JsonNode item, String thread) {
        var notice = classify(item, thread, false);
        return notice != null && notice.allowed();
    }

    boolean item(JsonNode item, String method, boolean visible) {
        var notice = classify(item, thread, "item/started".equals(method));
        if (notice == null) return false;
        if (visible) show(item.path("id").textValue(), notice);
        return notice.allowed();
    }

    private static boolean present(JsonNode node, String field) {
        return node.path(field).isTextual() && !node.path(field).textValue().isBlank();
    }

    // core/src/tools/handlers/sleep.rs uses 1 ms through 12 h, including for interrupted waits.
    static long sleepMillis(JsonNode item) {
        var ms = item.path("durationMs");
        return "sleep".equals(item.path("type").textValue()) && present(item, "id")
                && ms.isIntegralNumber() && ms.canConvertToInt() && ms.intValue() >= 1 && ms.intValue() <= 43_200_000
                ? ms.intValue() : 0;
    }

    private static Notice classify(JsonNode item, String thread, boolean started) {
        if (!present(item, "id")) return null;
        return switch (item.path("type").asText("")) {
            case "sleep" -> sleepMillis(item) == 0 ? null : started ? Notice.SLEEPING : Notice.AWAKE;
            case "hookPrompt" -> item.path("fragments").isArray() ? Notice.HOOK_PROMPT : null;
            case "imageView" -> present(item, "path") ? Notice.IMAGE_VIEW : null;
            case "imageGeneration" -> {
                // Never resolve a path, fetch a fileId or decode inline output. A reported local
                // write would contradict the read-only sandbox even on a failed generation.
                if (item.hasNonNull("savedPath")) yield Notice.IMAGE_DENIED;
                if (!item.path("status").isTextual()) yield null;
                if (item.hasNonNull("failure") || "failed".equals(item.path("status").textValue()))
                    yield Notice.IMAGE_FAILURE;
                yield started ? Notice.IMAGE_START : Notice.IMAGE_DONE;
            }
            case "subAgentActivity" -> {
                if (!present(item, "agentThreadId") || thread.equals(item.path("agentThreadId").textValue()))
                    yield null;
                yield switch (item.path("kind").asText("")) {
                    case "started" -> Notice.AGENT_START;
                    case "interacted" -> Notice.AGENT_MESSAGE;
                    case "interrupted" -> Notice.AGENT_INTERRUPT;
                    case "completed" -> Notice.AGENT_END;
                    default -> null;
                };
            }
            case "collabAgentToolCall" -> collaboration(item, thread);
            default -> null;
        };
    }

    private static Notice collaboration(JsonNode item, String thread) {
        if (!thread.equals(item.path("senderThreadId").textValue())) return Notice.COLLAB_DENIED;
        String tool = item.path("tool").asText("");
        String status = item.path("status").asText("");
        switch (tool) {
            case "wait", "listAgents" -> {
                if (item.hasNonNull("prompt")) return Notice.COLLAB_DENIED;
            }
            case "spawnAgent", "sendInput", "resumeAgent", "closeAgent", "sendMessage", "followupTask",
                    "interruptAgent" -> {
                // The game has no grant for dispatching material or controlling another thread.
                if (!status.equals("failed") && !status.equals("interrupted")) return Notice.COLLAB_DENIED;
            }
            default -> { return Notice.COLLAB_DENIED; }
        }
        return switch (status) {
            case "failed" -> Notice.COLLAB_FAILURE;
            case "interrupted" -> Notice.COLLAB_INTERRUPT;
            case "inProgress", "completed" -> tool.equals("listAgents") ? Notice.COLLAB_LIST
                    : status.equals("inProgress") ? Notice.COLLAB_WAIT : Notice.COLLAB_DONE;
            default -> null;
        };
    }
}
