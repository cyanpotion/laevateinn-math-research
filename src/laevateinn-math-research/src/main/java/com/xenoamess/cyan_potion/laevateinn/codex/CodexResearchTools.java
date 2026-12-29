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

/** Thread-wide definitions, with a separate workspace grant for each authorized coordinator turn. */
final class CodexResearchTools {
    static final String CALL = "item/tool/call";
    private static final String NAMESPACE = "research_tools";
    private final List<ResearchTools.Definition> definitions;
    private final boolean proofInventory;
    private ResearchTools grant;
    private volatile boolean cancelled;
    private FutureTask<String> running;

    CodexResearchTools(ResearchTools grant) {
        this.grant = Objects.requireNonNull(grant);
        definitions = grant.definitions();
        proofInventory = grant.proofInventory();
    }

    boolean proofInventory() { return proofInventory; }

    synchronized void bind(ResearchTools next) throws IOException {
        if (cancelled || grant != null || running != null || proofInventory != next.proofInventory()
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
        FutureTask<String> current;
        synchronized (this) {
            cancelled = true;
            grant = null;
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
        FutureTask<String> job;
        synchronized (this) {
            rpc.requireConnected();
            if (cancelled) return true;
            if (deadline - System.nanoTime() <= 0) throw new CodexExchangeException(Stage.COMPLETION, Reason.DEADLINE);
            var current = grant;
            if (current == null) return false;
            job = new FutureTask<>(() -> current.call(params.path("callId").textValue(),
                    params.path("tool").textValue(), params.get("arguments")));
            running = job;
            Thread.startVirtualThread(job);
        }
        Map<String, ?> result;
        try {
            String text = job.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            result = Map.of("success", true, "contentItems", List.of(Map.of("type", "inputText", "text", text)));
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
