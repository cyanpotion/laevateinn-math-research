package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Thread-wide definitions, with a separate workspace grant for each authorized coordinator turn. */
final class CodexResearchTools {
    static final String CALL = "item/tool/call";
    private static final String NAMESPACE = "research_tools";
    private final List<ResearchTools.Definition> definitions;
    private final boolean proofInventory;
    private final boolean chatAttachments;
    private ResearchTools grant;
    private volatile boolean cancelled;
    private FutureTask<ResearchTools.Output> running;

    CodexResearchTools(ResearchTools grant) {
        this.grant = Objects.requireNonNull(grant);
        definitions = grant.definitions();
        proofInventory = grant.proofInventory();
        chatAttachments = grant.chatAttachments();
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
    }

    synchronized void release() { grant = null; }

    List<Map<String, Object>> definitions() {
        var functions = definitions.stream().map(tool -> Map.<String, Object>of("type", "function",
                "name", tool.name(), "description", tool.description(), "inputSchema", tool.inputSchema())).toList();
        return List.of(Map.of("type", "namespace", "name", NAMESPACE,
                "description", "Research functions approved for this turn.", "tools", functions));
    }

    boolean allows(JsonNode item) {
        return registered(item, "id");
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
        int points = CodexModelCatalog.TOOL_TOKENS;
        int bytes = points * 4 * 6 / 5;
        if (text.length() <= bytes / 3 || text.length() <= bytes
                && text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= bytes)
            return text;
        if (tool.equals("read_files"))
            return "The requested ranges exceed one Codex tool response. Use read_file separately for each "
                    + "range from its original offset and follow each [next offset=N].";
        // At most four bytes per point. Even the longest continuation fits in the remaining space.
        long offset = args.path("offset").asLong(0);
        return text.substring(0, text.offsetByCodePoints(0, points)) + "\n[next offset=" + (offset + points) + "]";
    }

    // The server's RPC id is unrelated to the model's callId, which the grant uses for deduplication.
    boolean reply(CodexStdio rpc, JsonNode request, long deadline) throws IOException {
        JsonNode id = request.path("id");
        JsonNode params = request.path("params");
        if (!(id.isIntegralNumber() || id.isTextual() && !id.textValue().isBlank())
                || !registered(params, "callId")) return false;
        FutureTask<ResearchTools.Output> job;
        synchronized (this) {
            rpc.requireConnected();
            if (cancelled) return true;
            if (deadline - System.nanoTime() <= 0) throw new CodexExchangeException(Stage.COMPLETION, Reason.DEADLINE);
            var current = grant;
            if (current == null) return false;
            job = new FutureTask<>(() -> current.invoke(params.path("callId").textValue(),
                    params.path("tool").textValue(), params.get("arguments")));
            running = job;
            Thread.startVirtualThread(job);
        }
        Map<String, ?> result;
        try {
            var output = job.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            var parts = new ArrayList<Map<String, String>>();
            parts.add(Map.of("type", "inputText", "text",
                    page(params.path("tool").textValue(), params.path("arguments"), output.text())));
            for (String image : output.images()) {
                if (!chatAttachments) throw new IOException("Unexpected research image");
                parts.add(Map.of("type", "inputImage", "imageUrl", inlineImage(image)));
            }
            result = Map.of("success", true, "contentItems", parts);
        } catch (CancellationException stopped) {
            // A live turn/interrupt still needs its terminal event. A lost pipe cannot confirm this call.
            rpc.requireConnected();
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Research tool wait interrupted");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof InterruptedException)
                throw new InterruptedIOException("Research tool interrupted");
            if (failure.getCause() instanceof Error) throw new IOException("Research tool failed");
            // A cancelled attachment check must close the turn. Even an error result would start a new request.
            if (chatAttachments && failure.getCause() instanceof RuntimeException)
                throw new IOException("Chat attachment authorization unavailable");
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
        if (cancelled) rpc.requireConnected();
        else rpc.send(Map.of("id", id, "result", result), deadline);
        return true;
    }
}
