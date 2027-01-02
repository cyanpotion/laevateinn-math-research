package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codexaudit.NativeToolProtocol;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;

/** Passive activity for one turn. No notification runs a tool, grants access or confirms billable work. */
final class CodexToolActivity {
    private static final Set<String> CONNECTION = Set.of("command/exec/outputDelta", "process/outputDelta",
            "process/exited", "fs/changed", "windows/worldWritableWarning", "windowsSandbox/setupCompleted");
    private static final Set<String> TURN = Set.of("item/autoApprovalReview/started",
            "item/autoApprovalReview/completed", "autoApprovalReview/strictReviewRequired",
            "item/commandExecution/outputDelta", "item/commandExecution/terminalInteraction",
            "item/fileChange/outputDelta", "item/fileChange/patchUpdated");

    private final BiConsumer<String, String> display;
    private final CodexApprovals approvals;
    private final Set<String> shown = new HashSet<>();

    CodexToolActivity(BiConsumer<String, String> display, CodexApprovals approvals) {
        this.display = display;
        this.approvals = approvals;
    }

    static boolean subscribed(String method) {
        return TURN.contains(method) || CONNECTION.contains(method) || "guardianWarning".equals(method);
    }

    boolean observe(String method, JsonNode params, String thread, String turn, boolean acknowledged) {
        // No turn is implied by process IDs, watch IDs or Windows configuration messages.
        if (!params.isObject()
                || (!CONNECTION.contains(method) || params.has("threadId"))
                && !thread.equals(params.path("threadId").textValue())
                || (TURN.contains(method) || params.has("turnId"))
                && !turn.equals(params.path("turnId").textValue())) return true;
        if (NativeToolProtocol.executionTraffic(method, params)) {
            String type = method.startsWith("item/fileChange/") ? "fileChange" : "commandExecution";
            return acknowledged && approvals.permits(type, params.path("itemId").textValue()) || conflict();
        }
        if (acknowledged && "item/fileChange/patchUpdated".equals(method)) {
            approvals.preview(params.path("itemId").textValue(),
                    CodexAppServer.visibleProgress(params) ? params.path("changes") : null);
        }
        if (display == null || !acknowledged) return true;
        String caption = switch (method) {
            case "item/autoApprovalReview/started" -> "正在自动复核请求";
            case "item/autoApprovalReview/completed" -> switch (params.at("/review/status").asText("")) {
                case "approved" -> "自动复核已通过。游戏未授予执行权限。";
                case "denied" -> "自动复核拒绝了请求";
                case "timedOut" -> "自动复核超时";
                case "aborted" -> "自动复核已中止";
                default -> null;
            };
            case "autoApprovalReview/strictReviewRequired" -> "本轮要求严格复核";
            case "guardianWarning" -> "收到安全复核警告，详情已隐藏";
            case "windows/worldWritableWarning" -> params.path("failedScan").booleanValue()
                    ? "Windows 目录权限检查未完成" : "Windows 检测到其他用户可写的目录";
            case "windowsSandbox/setupCompleted" -> params.path("success").booleanValue()
                    ? "Windows 沙箱报告设置完成" : "Windows 沙箱设置失败";
            case "process/outputDelta", "command/exec/outputDelta" -> params.path("capReached").booleanValue()
                    ? "独立进程的输出不完整" : "process/outputDelta".equals(method)
                    ? "独立进程有输出，内容已隐藏" : "独立命令有输出，内容已隐藏";
            case "process/exited" -> {
                if (params.path("outputDrainTimedOut").booleanValue() || params.path("stdoutCapReached").booleanValue()
                        || params.path("stderrCapReached").booleanValue()) show("独立进程的输出不完整");
                var code = params.path("exitCode");
                yield !code.isIntegralNumber() || !code.canConvertToInt() ? null
                        : code.intValue() == 0 ? "独立进程已退出，退出码为 0" : "独立进程已退出，退出码非零";
            }
            case "fs/changed" -> "文件监视器报告了变动，路径已隐藏";
            case "item/commandExecution/terminalInteraction" -> "收到终端轮询通知";
            case "item/fileChange/patchUpdated" -> "收到补丁预览，内容已隐藏";
            default -> null;
        };
        show(caption);
        return true;
    }

    boolean item(JsonNode item, boolean started) {
        if ("functionCallOutput".equals(item.path("type").textValue())) {
            // Includes delegated and automated messages. Never treat sender output as an answer or tool call.
            if (!started) show("收到函数回执，内容已隐藏");
            return true;
        }
        boolean command = "commandExecution".equals(item.path("type").textValue());
        if (!item.path("id").isTextual() || item.path("id").textValue().isBlank()) return conflict();
        boolean ran = NativeToolProtocol.executionResult(item);
        if (ran && (started || "declined".equals(item.path("status").textValue())
                || !approvals.permits(item))) return conflict();
        if (NativeToolProtocol.declined(item)) {
            show(command ? "原生命令已被拒绝" : "原生文件修改已被拒绝");
        } else if (started && "inProgress".equals(item.path("status").textValue())) {
            // The app-server can synthesize a start before asking permission.
            if (CodexAppServer.visibleProgress(item)) approvals.start(item);
            show(command ? "收到原生命令提案" : "收到原生文件修改提案");
        } else if (!started && "completed".equals(item.path("status").textValue())
                && approvals.permits(item)) {
            show(command ? "原生命令已完成" : "原生文件修改已完成");
        } else if (!started && "failed".equals(item.path("status").textValue())) {
            // A review timeout may synthesize a failure without executing the command.
            show("原生工具报告失败");
        } else {
            return conflict();
        }
        return true;
    }

    private boolean conflict() {
        show("检测到未经授权的工具活动，已停止本轮");
        return false;
    }

    // Keep at most one copy of each fixed public status per turn. No watch IDs, arguments or output retained.
    private void show(String caption) {
        if (display != null && caption != null && shown.add(caption)) display.accept("Codex", caption);
    }
}
