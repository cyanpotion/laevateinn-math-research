package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Drive one isolated ResearchAgent round through the real stdio reader without starting Codex. */
public final class SyntheticCodexPipe extends CodexAppServerTest.FakeProcess implements AutoCloseable {
    private final CountDownLatch requests = new CountDownLatch(3);
    @FunctionalInterface public interface ToolReply {
        String next(JsonNode result) throws IOException;
    }
    private volatile ToolReply toolReply;

    /** Resume the synthetic server only after the client has supplied a dynamic tool result. */
    public void afterTool(ToolReply reply) { toolReply = reply; }

    public SyntheticCodexPipe() throws IOException { }

    public CodexAppServer open(Path directory) throws IOException {
        return open(directory, """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"ready"}}
                """);
    }

    public CodexAppServer open(Path directory, String events) throws IOException {
        return open(directory, events, false);
    }

    public CodexAppServer open(Path directory, String events, boolean webSearch) throws IOException {
        return open(directory, events, webSearch, "T", "A");
    }

    public CodexAppServer open(Path directory, String events, boolean webSearch, String threadId, String turnId)
            throws IOException {
        return open(directory, events, webSearch, threadId, turnId, null);
    }

    public CodexAppServer open(Path directory, String events, boolean webSearch, String threadId, String turnId,
                               String historyReply) throws IOException {
        return open(directory, events, webSearch, threadId, turnId, historyReply, false);
    }

    public CodexAppServer open(Path directory, String events, boolean webSearch, String threadId, String turnId,
                               String historyReply, boolean approvals) throws IOException {
        var json = new ObjectMapper();
        ObjectNode thread = json.valueToTree(Map.of(
                "thread", Map.of("id", threadId, "ephemeral", false), "model", "chosen",
                "modelProvider", CodexProcess.PROVIDER, "cwd", directory.toString(),
                "approvalPolicy", "never", "sandbox", Map.of("type", "readOnly")));
        if (approvals) thread.put("approvalPolicy", "untrusted").put("approvalsReviewer", "user");
        send(json.writeValueAsString(Map.of("id", 1, "result", thread)) + "\n"
                + (historyReply == null ? "" : historyReply + "\n")
                + json.writeValueAsString(Map.of("id", historyReply == null ? 2 : 3,
                        "result", Map.of("turn", Map.of("id", turnId))))
                + "\n" + events);
        return new CodexAppServer(new CodexStdio(this), directory, webSearch);
    }

    @Override public OutputStream getOutputStream() {
        return new FilterOutputStream(super.getOutputStream()) {
            private int index;

            @Override public void write(int value) throws IOException {
                super.write(value);
                if (value == '\n') {
                    requests.countDown();
                    int current = index++;
                    var handler = toolReply;
                    if (handler != null) {
                        var frame = sent(current);
                        if (frame.has("id") && !frame.has("method")) send(handler.next(frame));
                    }
                }
            }
        };
    }

    /** The first two messages open the thread and turn. Hold the third reply until the test releases it. */
    public JsonNode pendingControl() throws IOException, InterruptedException {
        if (!requests.await(10, TimeUnit.SECONDS)) throw new AssertionError("Missing turn control request");
        return sent(2);
    }

    @Override public JsonNode sent(int index) throws IOException { return super.sent(index); }
    @Override public void send(String frames) throws IOException { super.send(frames); }
    @Override public void close() { destroy(); }
}
