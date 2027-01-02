package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexCheckpoint.require;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Explicit controls on a single game-owned conversation. No operation in this class sends a model request. */
public final class CodexConversation {
    public record Binding(UUID request, UUID thread, String digest, String settings) {
        public Binding {
            Objects.requireNonNull(request);
            Objects.requireNonNull(thread);
            if (digest == null || !digest.matches("[a-f0-9]{64}")
                    || settings == null || !settings.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid conversation binding");
        }
        @Override public String toString() { return "Binding[native conversation]"; }
    }

    public record Entry(String id, String text) {
        @Override public String toString() { return "Entry[native queue]"; }
    }

    /** Oldest native turn first. Pairs previously imported as text do not acquire native turn IDs. */
    public record Snapshot(Binding binding, List<String> turnIds, List<Entry> queue) {
        public Snapshot {
            turnIds = List.copyOf(turnIds);
            queue = List.copyOf(queue);
        }
        @Override public String toString() { return "Snapshot[native conversation]"; }
    }

    @FunctionalInterface
    public interface Check {
        void verify() throws IOException;
    }

    private final Path root;
    private final Path executable;
    private final Binding binding;
    private final Check check;
    private final CodexStoredQueue queue;

    public CodexConversation(Path root, Path executable, Binding binding, Check check, Predicate<String> safe) {
        this.root = root.toAbsolutePath().normalize();
        this.executable = executable;
        this.binding = binding;
        this.check = check;
        this.queue = new CodexStoredQueue(this.root, executable, binding, check, safe);
    }

    public Snapshot inspect() throws IOException { return queue.read(); }
    public Snapshot add(String text) throws IOException { return queue.add(text); }
    public Snapshot update(Entry entry, String text) throws IOException { return queue.update(entry, text); }
    public Snapshot reorder(List<String> ids) throws IOException { return queue.reorder(List.copyOf(ids)); }
    public Snapshot delete(Entry expected) throws IOException { return queue.delete(expected); }
    public Snapshot take(Entry expected) throws IOException { return queue.delete(expected); }

    static Binding save(Path home, CodexStdio rpc, String thread, String settings, Set<String> ids)
            throws IOException {
        return save(home, rpc, thread, settings, ids, List.of());
    }

    static Binding save(Path home, CodexStdio rpc, String thread, String settings, Set<String> ids,
                        List<?> definitions) throws IOException {
        var id = CodexCheckpoint.id(thread);
        var info = read(rpc, id, "idle");
        List<String> actual = turns(rpc, id);
        require(ids.size() == actual.size() && ids.containsAll(actual) && !actual.isEmpty());
        var result = CodexCheckpoint.save(home, id, info.path("path").textValue(), info.path("model").textValue(),
                settings, actual, definitions);
        require(rpc.history.canSubmit());
        return result;
    }

    static JsonNode read(CodexStdio rpc, UUID id, String status) throws IOException {
        var info = rpc.request("thread/read", Map.of("threadId", id.toString(), "includeTurns", false)).path("thread");
        require(id.toString().equals(info.path("id").textValue())
                && id.toString().equals(info.path("sessionId").textValue())
                && !info.hasNonNull("parentThreadId") && !info.hasNonNull("forkedFromId")
                && !info.hasNonNull("attachedToThreadId") && !info.hasNonNull("projectId")
                && info.path("ephemeral").isBoolean() && !info.path("ephemeral").booleanValue()
                && "paginated".equals(info.path("historyMode").textValue())
                && status.equals(info.at("/status/type").textValue())
                && CodexProcess.PROVIDER.equals(info.path("modelProvider").textValue()));
        return info;
    }

    private static List<String> turns(CodexStdio rpc, UUID id) throws IOException {
        var params = new HashMap<String, Object>(Map.of("threadId", id.toString(), "limit", 100,
                "sortDirection", "asc", "itemsView", "notLoaded"));
        Set<String> cursors = new HashSet<>(), seen = new HashSet<>();
        var ids = new ArrayList<String>();
        while (true) {
            var page = rpc.request("thread/turns/list", params);
            var data = page.path("data");
            require(data.isArray());
            for (var turn : data) {
                String value = turn.path("id").textValue();
                require("completed".equals(turn.path("status").textValue()) && !turn.hasNonNull("error")
                        && seen.add(CodexCheckpoint.id(value).toString()));
                ids.add(value);
            }
            var next = page.path("nextCursor");
            if (next.isNull()) return List.copyOf(ids);
            require(!data.isEmpty() && next.isTextual() && !next.textValue().isBlank() && cursors.add(next.textValue()));
            params.put("cursor", next.textValue());
        }
    }

    static void verifyTurns(CodexStdio rpc, UUID id, List<String> expected) throws IOException {
        require(expected.equals(turns(rpc, id)));
    }

    static List<String> restore(Path home, CodexStdio rpc, Binding binding, String instructions) throws IOException {
        return restore(home, rpc, binding, instructions, List.of());
    }

    static List<String> restore(Path home, CodexStdio rpc, Binding binding, String instructions,
                                List<?> definitions) throws IOException {
        Path request = home.getParent(), root = request.getParent();
        require(!request.getFileName().toString().equals(binding.request().toString()));
        var checkpoint = CodexCheckpoint.read(root, binding);
        Files.writeString(request.resolve("resumed-from"),
                binding.request() + " " + binding.thread() + " " + binding.digest(), CREATE_NEW, NOFOLLOW_LINKS);
        var file = checkpoint.install(root, binding, home);
        checkpoint.verifyRole(file, binding.thread(), instructions, definitions);
        verifyCold(rpc, binding.thread(), file);
        return checkpoint.turns();
    }

    private static void verifyCold(CodexStdio rpc, UUID id, Path file) throws IOException {
        var info = read(rpc, id, "notLoaded");
        try {
            require(info.path("path").isTextual() && Path.of(info.path("path").textValue()).equals(file));
        } catch (java.nio.file.InvalidPathException invalid) {
            throw new IOException("Invalid conversation path");
        }
        // Cold resume itself can dispatch stored queue items. This process is always new.
        var page = rpc.request("thread/queue/list", Map.of("threadId", id.toString(), "limit", 1));
        require(page.path("data").isArray() && page.path("data").isEmpty() && page.path("nextCursor").isNull());
    }

    public Snapshot revert(String beforeTurnId) throws IOException {
        return queue.withSnapshot(snapshot -> {
            int at = snapshot.turnIds().indexOf(beforeTurnId);
            require(snapshot.queue().isEmpty() && at >= 0);
            var kept = snapshot.turnIds().subList(0, at);
            var saved = CodexCheckpoint.read(root, binding);
            check.verify();
            // A separate, token-free process owns the replacement. It never has the player's
            // working directory, tools, attachments or active approval/turn.
            Path scratch = Files.createTempDirectory(root, "revert-");
            var owned = RecoveryFiles.fileKey(scratch);
            try (var server = CodexAppServer.open(executable, scratch, "unused-history-probe", CodexNetwork.DIRECT)) {
                var rpc = server.historyRpc();
                UUID id = binding.thread();
                var file = saved.install(root, binding, scratch.resolve("codex-home"));
                verifyCold(rpc, id, file);
                // An unloaded thread can report a null model while its local index is being built.
                server.resumeThread(id.toString(), saved.model());
                verifyTurns(rpc, id, snapshot.turnIds());
                check.verify();
                var response = rpc.request("thread/revert",
                        Map.of("threadId", id.toString(), "beforeTurnId", beforeTurnId));
                require(id.toString().equals(response.at("/thread/id").textValue()));
                verifyTurns(rpc, id, kept);
                check.verify();
                var next = saved.retained(root, binding, scratch, response.at("/thread/path").textValue(), kept);
                return new Snapshot(next, kept, List.of());
            } finally {
                discard(scratch, owned);
            }
        });
    }

    private static void discard(Path path, Object owned) throws IOException {
        var entry = RecoveryFiles.inspect(path);
        require(owned.equals(entry.key()));
        if (entry.attributes().isDirectory()) {
            try (var files = Files.list(path)) {
                for (var child : files.toList()) discard(child, RecoveryFiles.fileKey(child));
            }
        }
        require(owned.equals(RecoveryFiles.fileKey(path)));
        Files.delete(path);
    }
}
