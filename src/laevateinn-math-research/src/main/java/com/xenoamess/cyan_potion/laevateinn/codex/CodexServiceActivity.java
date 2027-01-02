package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;

import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/** Public status only. Native account updates cannot change the game's subscription grant. */
public final class CodexServiceActivity {
    private CodexServiceActivity() { }

    private static final String REFRESH = "account/chatgptAuthTokens/refresh";
    private static final String ATTESTATION = "attestation/generate";
    private static final String SAMPLE = "thread/sample/textDelta";
    private static final String ACCOUNT = "account/updated";
    private static final String LOGIN = "account/login/completed";
    private static final String GATEWAY = "account/gatewayOAuth/changed";
    private static final Set<String> TURN = Set.of("model/rerouted", "model/verification",
            "model/safetyBuffering/updated", "modelProvider/authRecoveryStarted", "modelProvider/authRecoveryCompleted");
    private static final Set<String> PROCESS = Set.of(ACCOUNT, LOGIN, GATEWAY);
    // Display only recognizable public model names. A backend alias may contain private information.
    private static final Pattern PUBLIC_MODEL = Pattern.compile(
            "(?:gpt-[0-9](?:\\.[0-9]{1,2})?o?|o[0-9])(?:-(?:astra|codex|mini|nano|pro|max|spark)){0,2}");

    static boolean handles(String method, boolean request) {
        return request ? REFRESH.equals(method) || ATTESTATION.equals(method)
                : TURN.contains(method) || PROCESS.contains(method) || SAMPLE.equals(method);
    }

    // Neither the subscription provider's env_key nor a local login is an external-auth bridge.
    // Respond on the reader immediately, including during startup, independently of turn collection.
    static Map<String, ?> unavailable(String method, JsonNode id) {
        if (!id.isTextual() && !(id.isIntegralNumber() && id.canConvertToLong())) {
            return Map.of("id", NullNode.instance, "error", Map.of("code", -32600, "message", "Invalid request ID"));
        }
        String message = ATTESTATION.equals(method)
                ? "Client attestation unavailable" : "External credential refresh unavailable for this connection";
        return Map.of("id", id, "error", Map.of("code", -32601, "message", message));
    }

    static boolean identityChanged(String method, JsonNode params) {
        return switch (method) {
            case ACCOUNT -> !"workspaceRoutingReady".equals(params.path("reason").textValue());
            case LOGIN -> params.path("success").booleanValue();
            case GATEWAY -> "succeeded".equals(params.path("status").textValue());
            default -> false;
        };
    }

    /** Discard diagnostic text, URLs, IDs of login attempts and request payloads before queueing. */
    static JsonNode project(String method, JsonNode params) {
        // Only the originating thread/sample RPC can verify a provisional sample. This client never sends it.
        if (SAMPLE.equals(method)) return null;
        boolean scoped = TURN.contains(method);
        if (scoped && (!present(params, "threadId") || !present(params, "turnId"))) return null;
        if (!scoped && (params.has("threadId") || params.has("turnId") || params.has("accountId"))) return null;
        String label = switch (method) {
            case REFRESH -> "本连接不托管外部令牌，请在游戏中核对账号";
            case ATTESTATION -> "本环境无法提供客户端证明，部分服务可能受限";
            case ACCOUNT -> {
                if ("workspaceRoutingReady".equals(params.path("reason").textValue())) yield "原生工作区路由已就绪";
                if (params.path("authMode").isNull()) yield "原生账号已退出，游戏授权保持不变";
                yield present(params, "authMode") ? "原生账号状态已变化，游戏授权保持不变" : null;
            }
            case LOGIN -> flag(params, "success", "原生登录已完成，游戏账号保持不变", "原生登录未成功，请核对账号");
            case GATEWAY -> switch (params.path("status").asText("")) {
                case "notReady" -> "网关授权尚未就绪";
                case "started" -> "网关已开始授权，游戏不会打开登录链接";
                case "succeeded" -> "网关授权已完成";
                case "failed" -> "网关授权未成功";
                default -> null;
            };
            case "model/rerouted" -> rerouted(params);
            case "model/verification" -> verification(params.path("verifications"));
            case "model/safetyBuffering/updated" -> flag(params, "showBufferingUi", "服务正在缓冲回复以完成安全检查", "服务已结束安全缓冲");
            case "modelProvider/authRecoveryStarted" -> "模型服务正在恢复授权";
            case "modelProvider/authRecoveryCompleted" -> "模型服务已结束授权恢复流程";
            default -> null;
        };
        if (label == null) return null;
        var event = JsonNodeFactory.instance.objectNode().put("method", method);
        var fields = event.putObject("params").put("notice", label);
        if (scoped) fields.put("threadId", params.get("threadId").textValue()).put("turnId", params.get("turnId").textValue());
        return event;
    }

    private static boolean present(JsonNode params, String key) {
        return params.path(key).isTextual() && !params.get(key).textValue().isBlank();
    }

    private static String flag(JsonNode params, String key, String yes, String no) {
        return params.path(key).isBoolean() ? (params.get(key).booleanValue() ? yes : no) : null;
    }

    private static String rerouted(JsonNode params) {
        if (!present(params, "fromModel") || !present(params, "toModel")) return null;
        String from = params.get("fromModel").textValue(), to = params.get("toModel").textValue();
        String label = "highRiskCyberActivity".equals(params.path("reason").textValue()) ? "安全检查已将本轮转到其他模型" : "服务已改用其他模型";
        if (!PUBLIC_MODEL.matcher(to).matches()) return label;
        return label + " · " + (PUBLIC_MODEL.matcher(from).matches() ? from + " → " : "") + to;
    }

    private static String verification(JsonNode list) {
        if (!list.isArray() || list.isEmpty()) return null;
        for (var value : list) {
            if ("trustedAccessForCyber".equals(value.textValue())) return "服务提示需进行网络安全访问验证";
        }
        return "服务发来了模型访问验证提示";
    }

    static boolean display(String method, JsonNode params, String thread, String turn, BiConsumer<String, String> chat) {
        boolean scoped = TURN.contains(method);
        if (!scoped && !PROCESS.contains(method) && !REFRESH.equals(method) && !ATTESTATION.equals(method)) return false;
        if (chat != null && (!scoped || thread.equals(params.path("threadId").textValue())
                && turn.equals(params.path("turnId").textValue()))) chat.accept("Codex", params.path("notice").asText());
        return true;
    }

    static void context(BiConsumer<String, String> chat, long tokens, long window) {
        if (chat != null && tokens > 0 && window > 0) chat.accept("Codex", "最近一次请求用量 / 模型上下文窗口 · " + tokens + " / " + window);
    }

    /** The account card consumes only measured windows. Exclude names, credit balances and arbitrary metadata. */
    static JsonNode windows(JsonNode meter) {
        if (!"codex".equals(meter.path("limitId").textValue())) return null;
        var params = JsonNodeFactory.instance.objectNode();
        var safe = params.putObject("rateLimits").put("limitId", "codex");
        for (String name : new String[]{"primary", "secondary"}) {
            var window = meter.path(name);
            if (!window.path("usedPercent").isNumber() || !window.path("windowDurationMins").isIntegralNumber()
                    || window.hasNonNull("resetsAt") && !window.get("resetsAt").isIntegralNumber()) continue;
            var visible = safe.putObject(name);
            visible.set("usedPercent", window.get("usedPercent"));
            visible.set("windowDurationMins", window.get("windowDurationMins"));
            if (window.hasNonNull("resetsAt")) visible.set("resetsAt", window.get("resetsAt"));
        }
        return safe.size() > 1 ? params : null;
    }

    static void limits(BiConsumer<String, String> chat, JsonNode meter) {
        if (chat == null || !"codex".equals(meter.path("limitId").textValue())) return;
        if (meter.path("spendControlReached").booleanValue()) chat.accept("Codex", "服务提示已触发消费控制");
        String reached = switch (meter.path("rateLimitReachedType").asText("")) {
            case "rate_limit_reached" -> "服务报告已达到请求速率上限";
            case "workspace_owner_credits_depleted" -> "工作区所有者的点数已用尽";
            case "workspace_member_credits_depleted" -> "工作区成员的点数已用尽";
            case "workspace_owner_usage_limit_reached" -> "工作区所有者已达到用量上限";
            case "workspace_member_usage_limit_reached" -> "工作区成员已达到用量上限";
            default -> null;
        };
        if (reached != null) chat.accept("Codex", reached);
    }

    /** Canonical labels for the activity log and the chat failure hint. No retry or billing decisions. */
    public static String failureNotice(FailureKind kind, int status) {
        if (status >= 100 && status <= 599) {
            String label = switch (status) {
                case 401 -> "Codex 授权失效，请在账号管理中核对授权。";
                case 403 -> "服务拒绝访问，请核对权限。";
                case 429 -> "Codex 请求频繁，请稍后再试。";
                default -> switch (status / 100) {
                    case 1 -> "服务仅返回了临时状态。";
                    case 2 -> "服务返回成功状态，但本轮未完成。";
                    case 3 -> "服务返回重定向状态。";
                    case 4 -> "服务拒绝了本次请求。";
                    default -> "模型服务暂时不可用。";
                };
            };
            return label + " · HTTP " + status;
        }
        return switch (kind) {
            case SESSION_BUDGET -> "本次会话的预算已用尽。";
            case API_KEY_SPEND_LIMIT -> "API 密钥已达到支出上限。";
            case PROJECT_SPEND_LIMIT -> "当前项目已达到支出上限。";
            case ORGANIZATION_SPEND_LIMIT -> "当前组织已达到支出上限。";
            case GATEWAY_SPEND_LIMIT -> "当前网关已达到支出上限。";
            case USAGE_LIMIT -> "用量已受限，请在账号管理中核对。";
            case RATE_LIMIT -> "Codex 请求频繁，请稍后再试。";
            case AUTHORIZATION -> "Codex 授权失效，请在账号管理中核对授权。";
            case MODEL -> "Codex 找不到所选模型，请核对模型设置。";
            default -> "";
        };
    }
}
