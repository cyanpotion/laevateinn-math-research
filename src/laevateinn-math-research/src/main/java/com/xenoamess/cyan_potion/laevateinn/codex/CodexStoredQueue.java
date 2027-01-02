package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Check;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Snapshot;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexCheckpoint.directory;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexCheckpoint.require;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * The original app-server drains its durable queue both on cold resume and after queue/start.
 * Manage the real queue on an unloaded, token-free copy only. Taking a single checked entry
 * returns text to the game's draft/approval flow. No queued ID is ever sent as a turn ID.
 */
final class CodexStoredQueue {
    private final Path root, executable;
    private final Binding binding;
    private final Check check;
    private final Predicate<String> safe;

    CodexStoredQueue(Path root, Path executable, Binding binding, Check check, Predicate<String> safe) {
        this.root = root;
        this.executable = executable;
        this.binding = binding;
        this.check = check;
        this.safe = safe;
    }

    @FunctionalInterface interface Action { Snapshot apply(Snapshot current) throws IOException; }
    @FunctionalInterface private interface Change {
        List<Entry> apply(CodexStdio rpc, String thread, List<Entry> current) throws IOException;
    }

    Snapshot read() throws IOException { return withSnapshot(snapshot -> snapshot); }
    Snapshot withSnapshot(Action action) throws IOException { return run(null, action); }

    private Snapshot edit(Change change) throws IOException { return run(change, current -> current); }

    private Snapshot run(Change change, Action action) throws IOException {
        check.verify();
        var checkpoint = CodexCheckpoint.read(root, binding);
        checkpoint.verify(root, binding);
        Path folder = directory(root.resolve("queues"));
        // Separate two branches with the same native ID. The registration and project are
        // already selected by root. No player-provided name is used as a path component.
        String key = UUID.nameUUIDFromBytes(binding.settings().getBytes(UTF_8)).toString();
        try (var channel = FileChannel.open(folder.resolve(key + ".lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            require(lock != null);
            check.verify();
            Path state = directory(folder.resolve(key));
            UUID origin = CodexCheckpoint.queueThread(root, binding, state);
            String thread = origin.toString();
            List<Entry> rows;
            try (var server = CodexAppServer.open(executable, state, "unused-queue-probe", CodexNetwork.DIRECT)) {
                var rpc = server.historyRpc();
                CodexConversation.read(rpc, origin, "notLoaded");
                rows = list(rpc, thread);
                if (change != null) {
                    check.verify();
                    var expected = change.apply(rpc, thread, rows);
                    rows = list(rpc, thread);
                    require(expected.equals(rows));
                }
            }
            check.verify();
            return action.apply(new Snapshot(binding, checkpoint.turns(), rows));
        } catch (OverlappingFileLockException busy) {
            throw new IOException("Another operation owns the native queue");
        }
    }

    private List<Entry> list(CodexStdio rpc, String thread) throws IOException {
        var params = new HashMap<String, Object>(Map.of("threadId", thread, "limit", 100));
        var result = new ArrayList<Entry>();
        var cursors = new HashSet<String>();
        var ids = new HashSet<String>();
        var clients = new HashSet<String>();
        while (true) {
            var page = rpc.request("thread/queue/list", params);
            var data = page.path("data");
            require(data.isArray());
            for (var item : data) {
                Entry entry = item(item);
                require(ids.add(entry.id()) && clients.add(item.path("clientUserMessageId").textValue()));
                result.add(entry);
            }
            var next = page.path("nextCursor");
            if (next.isNull()) return result;
            require(!data.isEmpty() && next.isTextual() && !next.textValue().isBlank() && cursors.add(next.textValue()));
            params.put("cursor", next.textValue());
        }
    }

    private Entry item(JsonNode row) throws IOException {
        var input = row.path("input");
        var spans = input.at("/0/text_elements");
        String id = row.path("id").textValue();
        String text = input.at("/0/text").textValue();
        require(id != null && !id.isBlank() && !row.hasNonNull("responsesapiClientMetadata")
                && input.isArray() && input.size() == 1 && "text".equals(input.at("/0/type").textValue())
                && (spans.isMissingNode() || spans.isArray() && spans.isEmpty())
                && text != null && !text.isBlank() && safe.test(text));
        CodexCheckpoint.id(row.path("clientUserMessageId").textValue());
        return new Entry(id, text);
    }

    private List<Map<String, String>> input(String text) throws IOException {
        require(text != null && !text.isBlank() && safe.test(text));
        return List.of(Map.of("type", "text", "text", text));
    }

    Snapshot add(String text) throws IOException {
        var request = UUID.randomUUID().toString();
        var input = input(text);
        return edit((rpc, thread, rows) -> {
            var reply = rpc.request("thread/queue/add", Map.of("threadId", thread,
                    "clientUserMessageId", request, "input", input)).path("queuedSubmission");
            Entry entry = item(reply);
            require(request.equals(reply.path("clientUserMessageId").textValue()) && entry.text().equals(text));
            rows.add(entry);
            return rows;
        });
    }

    private static int locate(List<Entry> rows, String id) throws IOException {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).id().equals(id)) return i;
        throw new IOException("The queued item has changed");
    }

    Snapshot update(Entry expected, String text) throws IOException {
        var input = input(text);
        return edit((rpc, thread, rows) -> {
            String id = expected.id();
            int index = locate(rows, id);
            require(expected.equals(rows.get(index)));
            var reply = rpc.request("thread/queue/update", Map.of("threadId", thread,
                    "queuedSubmissionId", id, "input", input)).path("queuedSubmission");
            Entry next = item(reply);
            require(next.equals(new Entry(id, text)));
            rows.set(index, next);
            return rows;
        });
    }

    Snapshot delete(Entry expected) throws IOException {
        return edit((rpc, thread, rows) -> {
            String id = expected.id();
            require(expected.equals(rows.remove(locate(rows, id))));
            var deleted = rpc.request("thread/queue/delete", Map.of("threadId", thread,
                    "queuedSubmissionId", id)).path("deleted");
            require(deleted.isBoolean() && deleted.booleanValue());
            return rows;
        });
    }

    Snapshot reorder(List<String> ids) throws IOException {
        return edit((rpc, thread, rows) -> {
            require(ids.size() == rows.size() && new HashSet<>(ids).size() == ids.size());
            var ordered = new ArrayList<Entry>();
            for (String id : ids) ordered.add(rows.get(locate(rows, id)));
            var result = rpc.request("thread/queue/reorder",
                    Map.of("threadId", thread, "queuedSubmissionIds", ids));
            require(result.isObject() && result.isEmpty());
            return ordered;
        });
    }
}
