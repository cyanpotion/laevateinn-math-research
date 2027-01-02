package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** One turn of an already configured transport. Observing an event never registers a server or grants access. */
public final class CodexMcp {
    static final String REQUEST = "mcpServer/elicitation/request";
    static final String STARTUP = "mcpServer/startupStatus/updated";
    static final String OAUTH = "mcpServer/oauthLogin/completed";
    static final String STREAM = "mcpServer/event/stream/notification";
    static final String PROGRESS = "item/mcpToolCall/progress";
    static final String ITEM = "mcpToolCall";
    private static final Set<String> NOTIFICATIONS = Set.of(STARTUP, OAUTH, STREAM, PROGRESS);

    /** The host binds trusted registration data for the current account, thread and turn only. */
    public record Server(String name, String environmentId, Set<String> tools, Set<String> urlHosts,
                         Set<String> loginIds, Set<String> subscriptions) {
        public Server {
            if (name.isBlank() || environmentId != null && environmentId.isBlank()) throw new IllegalArgumentException();
            tools = Set.copyOf(tools);
            urlHosts = Set.copyOf(urlHosts);
            loginIds = Set.copyOf(loginIds);
            subscriptions = Set.copyOf(subscriptions);
        }
        @Override public String toString() { return "MCP server"; }
    }

    private record Call(Server server, String tool, String status) {}
    private final Map<String, Call> calls = new HashMap<>();
    private final Set<String> completedLogins = new HashSet<>();
    private final Set<Server> servers;
    private final CodexQuestions questions;
    private final BiConsumer<String, String> chat;
    private final BooleanSupplier live;
    private boolean unavailable;
    private long lastCompleted;

    CodexMcp(Set<Server> servers, CodexQuestions questions, BiConsumer<String, String> chat, BooleanSupplier live) {
        this.servers = servers;
        this.questions = questions;
        this.chat = chat;
        this.live = live;
    }

    static void cancel(CodexStdio rpc, JsonNode id) throws IOException {
        reply(rpc, id, CodexMcpForm.Action.CANCEL, null);
    }

    static void reply(CodexStdio rpc, JsonNode id, CodexMcpForm.Action action, JsonNode content) throws IOException {
        if (!id.isIntegralNumber() && !id.isTextual()) throw new IOException("Invalid MCP request ID");
        var result = JsonNodeFactory.instance.objectNode().put("action", action.name().toLowerCase(java.util.Locale.ROOT));
        result.set("content", content);
        result.putNull("_meta");
        rpc.send(Map.of("id", id, "result", result));
    }

    private Server lookup(JsonNode params, String field) {
        var environment = params.path("environmentId");
        if (params.hasNonNull("environmentId") && !environment.isTextual()) return null;
        for (Server server : servers) {
            if (server.name().equals(params.path(field).textValue())
                    && Objects.equals(server.environmentId(), environment.textValue())) return server;
        }
        return null;
    }

    private void status(String text) {
        if (chat != null) chat.accept("Codex", text);
    }

    private void unavailable() {
        if (unavailable) return;
        unavailable = true;
        String text = "当前会话未配置此 MCP 服务";
        if (chat != null) status(text);
        else questions.mcpNotice(text);
    }

    void request(JsonNode id, JsonNode params, boolean active) throws IOException {
        if (!id.isIntegralNumber() && !id.isTextual()) throw new IOException("Invalid MCP request ID");
        if (!questions.reserveMcp(id)) return;
        if (active && live.getAsBoolean()) {
            var server = lookup(params, "serverName");
            if (server == null) unavailable();
            else if (questions.canAsk()) {
                CodexMcpForm form = null;
                try {
                    form = new CodexMcpForm(params, server);
                } catch (IllegalArgumentException invalid) {
                    // Never echo the schema, URL or server error to the transcript.
                }
                if (form != null) {
                    questions.mcp(id, form, live);
                    return;
                }
            }
            if (server != null) {
                String text = "当前会话不支持此 MCP 请求，已取消";
                if (chat != null) status(text);
                else questions.mcpNotice(text);
            }
        }
        questions.cancelMcp(id);
    }

    /** No login, stream or progress payload is evidence of execution, a search result or a granted permission. */
    boolean notification(String method, JsonNode params, String thread, String turn, boolean inTurn) {
        if (!NOTIFICATIONS.contains(method)) return false;
        boolean same = thread.equals(params.path("threadId").textValue());
        if (params.hasNonNull("threadId") && !same) return true;
        if (params.hasNonNull("turnId") && !turn.equals(params.path("turnId").textValue())) return true;
        if (!inTurn && !STARTUP.equals(method)) return true;
        switch (method) {
            case STARTUP -> {
                if (lookup(params, "name") == null) { unavailable(); break; }
                String state = switch (params.path("status").asText("")) {
                    case "starting" -> "MCP 服务正在启动";
                    case "ready" -> "MCP 服务已就绪";
                    case "cancelled" -> "MCP 服务启动已取消";
                    case "failed" -> "reauthenticationRequired".equals(params.path("failureReason").textValue())
                            ? "MCP 服务需要重新登录" : "MCP 服务启动失败";
                    default -> null;
                };
                if (state != null) status(state);
            }
            case OAUTH -> {
                // The native completion omits environmentId. Require the original login ID and name.
                String id = params.path("loginId").textValue();
                if (id != null && !id.isBlank() && params.path("success").isBoolean()
                        && servers.stream().anyMatch(s -> s.name().equals(params.path("name").textValue())
                        && s.loginIds().contains(id)) && completedLogins.add(id)) {
                    status(params.get("success").booleanValue() && !params.hasNonNull("error")
                            ? "MCP 授权已完成" : "MCP 授权失败");
                }
            }
            case STREAM -> {
                String id = params.path("subscriptionId").textValue();
                if (id != null && !id.isBlank() && params.at("/notification/method").isTextual()
                        && servers.stream().anyMatch(s -> s.subscriptions().contains(id))) status("MCP 服务收到更新");
            }
            case PROGRESS -> {
                if (!same || !turn.equals(params.path("turnId").textValue())) break;
                var call = calls.get(params.path("itemId").textValue());
                if (call != null && "inProgress".equals(call.status()) && params.path("message").isTextual())
                    status("MCP 工具正在处理");
                else if (servers.isEmpty()) unavailable();
            }
        }
        return true;
    }

    long lastCompleted() { return lastCompleted; }

    boolean item(JsonNode item, String method, long sequence) {
        Server server = lookup(item, "server");
        String id = item.path("id").textValue();
        String tool = item.path("tool").textValue();
        String state = item.path("status").asText("");
        if (server == null || tool == null || !server.tools().contains(tool)) {
            if (server == null) unavailable();
            else status("当前会话未授权此 MCP 工具");
            return false;
        }
        if (id == null || id.isBlank() || !Set.of("inProgress", "completed", "failed").contains(state)) return false;
        if ("completed".equals(state) && item.hasNonNull("error")
                || "item/started".equals(method) && !"inProgress".equals(state)
                || "item/completed".equals(method) && "inProgress".equals(state)) return false;
        var previous = calls.get(id);
        if (previous != null) {
            if (!server.equals(previous.server()) || !tool.equals(previous.tool())) return false;
            if (state.equals(previous.status())) return true;
            if (!"inProgress".equals(previous.status())) return false;
        }
        calls.put(id, new Call(server, tool, state));
        // Only an acknowledged start followed by a successful, structured result can settle work.
        if (previous != null && "item/completed".equals(method) && "completed".equals(state)
                && item.at("/result/content").isArray()) lastCompleted = sequence;
        status(switch (state) {
            case "completed" -> "MCP 工具已完成";
            case "failed" -> "MCP 工具调用失败";
            default -> "MCP 工具已开始";
        });
        return true;
    }

    void retry() {
        questions.expireMcp();
        calls.clear();
    }
}
