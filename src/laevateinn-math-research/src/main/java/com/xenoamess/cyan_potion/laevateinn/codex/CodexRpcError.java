package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.regex.Pattern;

/** Local descriptions only. A JSON-RPC error does not always establish non-execution. */
public enum CodexRpcError {
    NONE(""),
    INVALID_REQUEST("Codex 拒绝了当前请求，请核对会话状态。"),
    METHOD_NOT_FOUND("Codex 不支持此操作，请核对版本。"),
    INVALID_PARAMS("Codex 拒绝了请求参数，请核对模型和输入。"),
    INPUT_TOO_LONG("输入超过 Codex 能接收的长度，请调整后再发。"),
    NO_ACTIVE_TURN("当前无可插话的轮次，未发送。"),
    EXPECTED_TURN_MISMATCH("当前轮次已改变，插话未发送。"),
    REVIEW("审阅期间无法插话，请等审阅结束。"),
    COMPACT("正在压缩上下文，请稍后再插话。"),
    SERVER_SHUTTING_DOWN("Codex 正在退出，请重新连接后核对本轮。"),
    OVERLOADED("Codex 请求队列已满，请稍后再试。"),
    INTERNAL_ERROR("Codex 内部错误，请核对送达情况。"),
    TURN_TRANSITION("轮次切换时请求已取消，请核对送达情况。"),
    UNKNOWN("Codex 返回未知错误，请核对送达情况。");

    private static final Pattern MISMATCH = Pattern.compile(
            "expected active turn id `[^`\\r\\n]+` but found `[^`\\r\\n]+`");
    private final String notice;

    CodexRpcError(String notice) { this.notice = notice; }

    public String notice() { return notice; }

    /** Only a matching refusal before dispatch can leave the original turn open for another steer. */
    public boolean refused() {
        return switch (this) {
            case INTERNAL_ERROR, TURN_TRANSITION, UNKNOWN, NONE -> false;
            default -> true;
        };
    }

    static CodexRpcError classify(String method, JsonNode error) {
        var data = error.path("data");
        String reason = data.path("reason").textValue();
        // This reason belongs to cancellation of a pending request. It has no dedicated error code.
        if ("turnTransition".equals(reason)) return TURN_TRANSITION;
        var code = error.path("code");
        if (!code.isIntegralNumber() || !code.canConvertToInt()) return UNKNOWN;
        int value = code.intValue();
        if (value == -32600 && "serverShuttingDown".equals(reason)) return SERVER_SHUTTING_DOWN;
        String message = error.path("message").textValue();
        boolean steer = "turn/steer".equals(method);
        if (value == -32602 && (steer || "turn/start".equals(method))
                && ("input_too_large".equals(data.path("input_error_code").textValue())
                || !data.has("input_error_code")
                && "Input exceeds the maximum length of 1048576 characters.".equals(message))) {
            return INPUT_TOO_LONG;
        }
        // 0.180.0's NotSubmitted path uses invalid_request. Also handle invalid_params.
        if (steer && (value == -32600 || value == -32602)) {
            var info = data.path("codexErrorInfo");
            if (info.size() == 1) {
                String kind = info.at("/activeTurnNotSteerable/turnKind").textValue();
                if ("review".equals(kind)) return REVIEW;
                if ("compact".equals(kind)) return COMPACT;
            }
            if ("no active turn to steer".equals(message)) return NO_ACTIVE_TURN;
            if (MISMATCH.matcher(message).matches()) return EXPECTED_TURN_MISMATCH;
            if (info.isMissingNode()) {
                if ("cannot steer a review turn".equals(message)) return REVIEW;
                if ("cannot steer a compact turn".equals(message)) return COMPACT;
            }
        }
        return switch (value) {
            case -32600 -> INVALID_REQUEST;
            case -32601 -> METHOD_NOT_FOUND;
            case -32602 -> INVALID_PARAMS;
            case -32603 -> INTERNAL_ERROR;
            case -32001 -> OVERLOADED;
            default -> UNKNOWN;
        };
    }
}
