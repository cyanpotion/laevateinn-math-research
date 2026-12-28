package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One ephemeral turn. Only application-provided functions have handlers. */
final class CodexResearchTools {
    static final String CALL = "item/tool/call";
    private static final String NAMESPACE = "research_tools";
    private final ResearchTools grant;
    private volatile boolean cancelled;
    private FutureTask<String> running;

    CodexResearchTools(ResearchTools grant) {
        this.grant = Objects.requireNonNull(grant);
    }

    boolean proofInventory() { return grant.proofInventory(); }

    List<Map<String, Object>> definitions() {
        var functions = grant.definitions().stream().map(tool -> Map.<String, Object>of("type", "function",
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
                && grant.definitions().stream().anyMatch(d -> d.name().equals(call.path("tool").textValue()));
    }

    void cancel() {
        FutureTask<String> current;
        synchronized (this) {
            cancelled = true;
            current = running;
        }
        if (current != null) current.cancel(true);
    }

    // The server's RPC id is unrelated to the model's callId, which the grant uses for deduplication.
    boolean reply(CodexStdio rpc, JsonNode request, long deadline) throws IOException {
        JsonNode id = request.path("id");
        JsonNode params = request.path("params");
        if (!(id.isIntegralNumber() || id.isTextual() && !id.textValue().isBlank())
                || !registered(params, "callId")) return false;
        var job = new FutureTask<>(() -> grant.call(params.path("callId").textValue(),
                params.path("tool").textValue(), params.get("arguments")));
        synchronized (this) {
            if (!rpc.connected()) throw new CodexExchangeException(Stage.COMPLETION, Reason.DISCONNECTED);
            if (cancelled) return true;
            if (deadline - System.nanoTime() <= 0) throw new CodexExchangeException(Stage.COMPLETION, Reason.DEADLINE);
            running = job;
            Thread.startVirtualThread(job);
        }
        Map<String, ?> result;
        try {
            String text = job.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            result = Map.of("success", true, "contentItems", List.of(Map.of("type", "inputText", "text", text)));
        } catch (CancellationException stopped) {
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Research tool wait interrupted");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof InterruptedException)
                throw new InterruptedIOException("Research tool interrupted");
            if (failure.getCause() instanceof Error) throw new IOException("Research tool failed");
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
        if (!cancelled) rpc.send(Map.of("id", id, "result", result));
        return true;
    }
}
