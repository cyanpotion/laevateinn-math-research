package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.codexaudit.NativeToolProtocol;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** Thread-wide definitions, with a separate workspace grant for each authorized coordinator turn. */
final class CodexResearchTools {
    static final String CALL = "item/tool/call";
    private static final String NAMESPACE = "research_tools";
    private static final Pattern EXIT = Pattern.compile("exit=(-?[0-9]{1,10})( timeout)?(?: truncated)?\\n");
    private final List<ResearchTools.Definition> definitions;
    private final boolean proofInventory;
    private final boolean chatAttachments;
    private static final long CHECKPOINT_AFTER = TimeUnit.MINUTES.toNanos(40);
    private static final String CHECKPOINT = """
            本轮交接提醒。请先结束当前小段，核对试编结果，保存并同步 lean/Challenge.lean、lean/Solution.lean 和
            lean/claims.json。不要再开大段推导。若还有未证结论，按本轮格式交 INCOMPLETE，data 用 {"claims":[]}，
            写清具体缺口和下一轮续写位置。仅在全文证明和清单都已完成时交 COMPLETE。""";
    private final LongSupplier nanoTime;
    private long turnStart;
    private boolean reminded;
    private ResearchTools grant;
    private volatile boolean cancelled;
    private FutureTask<ResearchTools.Output> running;
    // Per-grant correlation only. No returned text or images are kept for replay.
    private final Map<JsonNode, String> requests = new HashMap<>();
    private final Map<String, Proposal> proposals = new HashMap<>();
    private final Map<String, Boolean> results = new HashMap<>();
    private final Set<String> refusedRepeats = new HashSet<>();

    private record Proposal(String tool, JsonNode arguments) {
        Proposal(JsonNode call) { this(call.path("tool").textValue(), call.path("arguments")); }
        @Override public String toString() { return "Research tool proposal"; }
    }

    CodexResearchTools(ResearchTools grant) {
        this(grant, System::nanoTime);
    }

    CodexResearchTools(ResearchTools grant, LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.grant = Objects.requireNonNull(grant);
        definitions = grant.definitions();
        proofInventory = grant.proofInventory();
        chatAttachments = grant.chatAttachments();
        turnStart = nanoTime.getAsLong();
    }

    boolean proofInventory() { return proofInventory; }
    boolean chatAttachments() { return chatAttachments; }

    synchronized boolean ownsAttachments(ResearchTools tools) {
        return chatAttachments && grant != null && grant == tools;
    }

    static String inlineImage(String value) throws IOException {
        if (!value.startsWith("data:image/png;base64,")) throw new IOException("Expected an inline chat image");
        return value;
    }

    synchronized void bind(ResearchTools next) throws IOException {
        if (cancelled || grant != null || running != null || chatAttachments || next.chatAttachments()
                || proofInventory != next.proofInventory()
                || !definitions.equals(next.definitions())) throw new IOException("Workspace grant changed");
        grant = next;
        turnStart = nanoTime.getAsLong();
        reminded = false;
    }

    synchronized void release() {
        grant = null;
        requests.clear();
        proposals.clear();
        results.clear();
        refusedRepeats.clear();
    }

    List<Map<String, Object>> definitions() {
        var functions = definitions.stream().map(tool -> Map.<String, Object>of("type", "function",
                "name", tool.name(), "description", tool.description(), "inputSchema", tool.inputSchema())).toList();
        return List.of(Map.of("type", "namespace", "name", NAMESPACE,
                "description", "Research functions approved for this turn.", "tools", functions));
    }

    synchronized boolean allows(JsonNode item, boolean started) {
        if (!registered(item, "id")) return false;
        String id = item.path("id").textValue();
        var proposal = new Proposal(item);
        if (!proposal.equals(proposals.computeIfAbsent(id, _ -> proposal))) return false;
        String status = item.path("status").textValue();
        if (started) return "inProgress".equals(status) && !item.hasNonNull("success");
        // A name in the catalog cannot attest that this turn ran the call. A cancelled
        // call can legitimately finish as failed before a result reaches the server.
        boolean completed = "completed".equals(status);
        if (!(completed || "failed".equals(status)) || item.hasNonNull("success")
                && (!item.path("success").isBoolean() || item.path("success").booleanValue() != completed)) return false;
        if (completed) return Boolean.TRUE.equals(results.get(id));
        // A failed completion can retire a call before a late RPC reaches the collector.
        return cancelled || !results.computeIfAbsent(id, _ -> false) || refusedRepeats.contains(id);
    }

    private boolean registered(JsonNode call, String key) {
        return NAMESPACE.equals(call.path("namespace").textValue())
                && call.path(key).isTextual() && !call.path(key).textValue().isBlank()
                && call.path("arguments").isObject()
                && definitions.stream().anyMatch(d -> d.name().equals(call.path("tool").textValue()));
    }

    void cancel() {
        FutureTask<ResearchTools.Output> current;
        synchronized (this) {
            cancelled = true;
            grant = null;
            current = running;
        }
        if (current != null) current.cancel(true);
    }

    // 0.180.0 clips the middle above 4 bytes per token plus its 20% tool allowance.
    // Only page an already approved read. Never rerun commands, reinterpret file contents as
    // cursors, or let a clipped response retain a cursor beyond text the model actually saw.
    static String page(String tool, JsonNode args, String text) {
        if (!tool.equals("read_file") && !tool.equals("read_evidence") && !tool.equals("read_files"))
            return text;
        if (!tool.equals("read_files")) return CodexReadPage.preview(text, args.path("offset").asLong(0));
        // The workspace already budgets each raw range before JSON encoding. Unknown handlers must
        // never supply cursors derived from their returned JSON or from a partially clipped batch.
        int bytes = CodexToolBudget.TEXT_BYTES;
        if (text.length() <= bytes / 3 || text.length() <= bytes
                && text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= bytes)
            return text;
        return "The requested ranges exceed one Codex tool response. Use read_file separately for each "
                + "range from its original offset and follow each [next offset=N].";
    }

    enum Reply { HANDLED, INVALID, PAUSED, DUPLICATE }

    // Even relative paths and command arguments can identify the author. Show only fixed
    // workspace names, operation types and sizes. Never echo arbitrary inputs or tool output.
    private static String toolAction(JsonNode params) {
        String tool = params.path("tool").textValue();
        var args = params.path("arguments");
        String action = switch (tool) {
            case "read_file" -> "读取文件";
            case "read_files" -> "批量读取文件";
            case "read_evidence" -> "查阅核验材料";
            case "reply_to_player" -> "回复玩家";
            case "read_research_attachment" -> "读取研究附件";
            case "list_files" -> "列出文件";
            case "search_files" -> "查找文件内容";
            case "write_file" -> "写入文件";
            case "apply_patch" -> "应用补丁";
            case "apply_patch_and_check" -> "修改并试编 Lean";
            case "run_shell", "exec_command" -> "运行命令";
            case "list_commands" -> "查看命令状态";
            case "write_stdin" -> "与进程交互";
            case "stop_command" -> "停止命令";
            case "run_experiment" -> "运行实验";
            case "publication_updates" -> "查阅出版更正记录";
            default -> "调用工具";
        };
        if ("read_file".equals(tool) || "write_file".equals(tool)) {
            String path = args.path("path").asText("");
            switch (path) {
                case "request.txt", "manuscript/main.tex", "lean/Challenge.lean", "lean/Solution.lean",
                        "lean/claims.json" -> action += " " + path;
                default -> action += "（自定义路径已隐藏）";
            }
        }
        if ("read_files".equals(tool) && args.path("reads").isArray())
            action += " · " + args.path("reads").size() + " 个区间";
        if ("exec_command".equals(tool)) {
            var outputs = args.path("outputs");
            action += !outputs.isArray() ? " · 独占目录" : outputs.isEmpty() ? " · 只读"
                    : " · 声明 " + outputs.size() + " 个输出路径";
        }
        String input = switch (tool) {
            case "write_file" -> "content";
            case "apply_patch", "apply_patch_and_check" -> "patch";
            case "run_experiment", "run_shell" -> "command";
            case "exec_command" -> "cmd";
            case "write_stdin" -> "chars";
            case "search_files" -> "literal";
            case "publication_updates" -> "doi";
            default -> null;
        };
        if (input != null && args.path(input).isTextual()) {
            String text = args.path(input).textValue();
            action += text.isEmpty() && tool.equals("write_stdin") ? " · 轮询"
                    : " · 输入 " + text.codePointCount(0, text.length()) + " 字符（工作内容已隐藏）";
        }
        return action;
    }

    // A returned result is not proof that an edit, command or verification succeeded.
    private static String toolStatus(String tool, String output) {
        if (output == null) return "工具不可用";
        return switch (tool) {
            case "write_file" -> output.equals("saved") ? "已保存" : "未确认保存";
            case "apply_patch" -> output.equals("patched") ? "已应用" : "未确认修改";
            case "stop_command" -> output.equals("stopped") ? "已停止" : "未确认停止";
            case "run_shell", "exec_command", "write_stdin", "run_experiment", "apply_patch_and_check" -> {
                int start = output.startsWith("patched\n") ? "patched\n".length() : 0;
                if (output.startsWith("session_id=", start)) {
                    int next = output.indexOf('\n', start) + 1;
                    if (output.startsWith("queued\n输出路径占用", next)) yield "等待输出路径空闲";
                    if (output.startsWith("命令占用工作目录", next)) yield "工作目录忙";
                    yield "进程仍在运行";
                }
                var exit = EXIT.matcher(output).region(start, output.length());
                if (!exit.lookingAt()) yield "未确认执行结果";
                yield (exit.group(2) == null ? "" : "超时 · ") + "退出码 " + exit.group(1);
            }
            default -> "已返回 " + output.codePointCount(0, output.length()) + " 字符";
        };
    }

    private static boolean mayContinue(BooleanSupplier continuation) {
        try {
            return continuation.getAsBoolean();
        } catch (RuntimeException unavailable) {
            // A failed permission check must not become a tool error sent to the model.
            return false;
        }
    }

    Reply reply(CodexStdio rpc, JsonNode request, long deadline, BooleanSupplier continuation) throws IOException {
        return reply(rpc, request, deadline, continuation, null);
    }

    // The server's RPC id is unrelated to the model's callId, which the grant uses for deduplication.
    Reply reply(CodexStdio rpc, JsonNode request, long deadline, BooleanSupplier continuation,
                BiConsumer<String, String> activity) throws IOException {
        JsonNode id = request.path("id");
        JsonNode params = request.path("params");
        if (!NativeToolProtocol.validId(id) || id.isTextual() && id.textValue().isBlank()
                || !registered(params, "callId")) return Reply.INVALID;
        String callId = params.path("callId").textValue();
        FutureTask<ResearchTools.Output> job;
        boolean proofSubmission;
        boolean attachment;
        synchronized (this) {
            rpc.requireConnected();
            if (cancelled) return Reply.HANDLED;
            if (deadline - System.nanoTime() <= 0) throw new CodexExchangeException(Stage.COMPLETION, Reason.DEADLINE);
            var current = grant;
            if (current == null) return Reply.INVALID;
            var proposal = new Proposal(params);
            var original = proposals.computeIfAbsent(callId, _ -> proposal);
            String previous = requests.putIfAbsent(id, callId);
            if (previous != null) return previous.equals(callId) && proposal.equals(original)
                    ? Reply.DUPLICATE : Reply.INVALID;
            // A new RPC ID still needs an answer. It cannot resurrect a cancelled call,
            // replay private output or count as fresh work after a reconnect.
            proofSubmission = current.proofSubmission();
            attachment = current.supportsImages(params.path("tool").textValue());
            if (results.containsKey(callId)) {
                refusedRepeats.add(callId);
                job = null;
            } else {
                if (!proposal.equals(original)) return Reply.INVALID;
                job = new FutureTask<>(() -> mayContinue(continuation)
                        ? current.invoke(callId, proposal.tool(), proposal.arguments()) : null);
                running = job;
                Thread.startVirtualThread(job);
            }
        }
        if (job == null) {
            if (!mayContinue(continuation)) return Reply.PAUSED;
            if (!cancelled) rpc.send(NativeToolProtocol.decline(id, CALL), deadline);
            return Reply.DUPLICATE;
        }
        Map<String, ?> result;
        String returned = null;
        boolean checkpoint = false;
        long started = System.nanoTime();
        String action = !cancelled && activity != null && !chatAttachments ? toolAction(params) : null;
        try {
            if (action != null) activity.accept("工作区", action + " · 等待结果");
            var output = job.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (output == null) return Reply.PAUSED;
            returned = output.text();
            var parts = new ArrayList<Map<String, String>>();
            parts.add(Map.of("type", "inputText", "text",
                    page(params.path("tool").textValue(), params.path("arguments"), output.text())));
            for (String image : output.images()) {
                if (!attachment) throw new IOException("Unexpected research image");
                parts.add(Map.of("type", "inputImage", "imageUrl", inlineImage(image)));
            }
            // Keep file ranges, JSON and command receipts verbatim. No extra request or hard deadline.
            checkpoint = proofSubmission && !reminded && nanoTime.getAsLong() - turnStart >= CHECKPOINT_AFTER;
            if (checkpoint) parts.add(Map.of("type", "inputText", "text", CHECKPOINT));
            result = Map.of("success", true, "contentItems", parts);
        } catch (CancellationException stopped) {
            // A live turn/interrupt still needs its terminal event. A lost pipe cannot confirm this call.
            rpc.requireConnected();
            return Reply.HANDLED;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Research tool wait interrupted");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof InterruptedException)
                throw new InterruptedIOException("Research tool interrupted");
            if (failure.getCause() instanceof Error) throw new IOException("Research tool failed");
            // A cancelled attachment check must close the turn. Even an error result would start a new request.
            if (attachment && failure.getCause() instanceof RuntimeException)
                throw new IOException("Attachment authorization unavailable");
            // No local diagnostics, paths or arguments may be echoed to the model.
            result = Map.of("success", false, "errorMessage", "Research tool unavailable");
        } catch (TimeoutException timeout) {
            throw new CodexExchangeException(Stage.COMPLETION, Reason.DEADLINE);
        } finally {
            job.cancel(true);
            synchronized (this) {
                running = null;
            }
        }
        if (!cancelled && action != null) {
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            activity.accept("工作区", action + " · " + toolStatus(params.path("tool").textValue(), returned)
                    + " · 耗时 " + millis + " 毫秒");
        }
        // The tool may already have saved a command receipt. Either RPC result would start more work.
        if (!cancelled && !mayContinue(continuation)) return Reply.PAUSED;
        try {
            if (cancelled) {
                rpc.requireConnected();
                return Reply.HANDLED;
            }
            rpc.send(Map.of("id", id, "result", result), deadline);
        } catch (CodexExchangeException failure) {
            // A broken reply pipe cannot undo work that already returned locally.
            throw returned == null ? failure : failure.afterCompletedTool();
        }
        synchronized (this) {
            results.putIfAbsent(callId, Boolean.TRUE.equals(result.get("success")));
        }
        if (checkpoint) {
            reminded = true;
            if (activity != null) activity.accept("工作区", "已提醒主笔同步证明和清单，写明下一处续写位置");
        }
        return Reply.HANDLED;
    }
}
