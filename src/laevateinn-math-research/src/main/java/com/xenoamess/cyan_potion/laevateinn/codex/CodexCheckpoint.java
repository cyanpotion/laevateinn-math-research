package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/**
 * A completed boundary in one original, append-only 0.180.0 rollout. The descriptor contains no
 * questions, answers, credentials or absolute paths. Later turns (even in the same process)
 * cannot expand a checkpoint. In particular, an interrupted subsequent turn cannot be replayed.
 */
record CodexCheckpoint(String stamp, long length, String hash, String model, String tools, List<String> turns) {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final Pattern STAMP = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}-[0-9]{2}-[0-9]{2}");
    private static final int MAX_DESCRIPTOR = 16 * 1024 * 1024;
    private static final String INDEX = "checkpoints";

    @Override public String toString() { return "CodexCheckpoint"; }

    static void require(boolean condition) throws IOException {
        if (!condition) throw new IOException("Cannot verify the native conversation");
    }

    static UUID id(String value) throws IOException {
        try {
            if (value != null && value.length() == 36) {
                var id = UUID.fromString(value);
                if (id.toString().equals(value)) return id;
            }
        } catch (IllegalArgumentException invalid) {
            // Do not echo a server value.
        }
        throw new IOException("Invalid conversation identifier");
    }

    static Path directory(Path dir) throws IOException {
        try {
            Files.createDirectory(dir);
        } catch (FileAlreadyExistsException exists) {
            require(RecoveryFiles.attributes(dir).isDirectory());
        }
        require(RecoveryFiles.attributes(dir).isDirectory());
        return dir;
    }

    private static Path rollout(Path home, UUID thread, String stamp) throws IOException {
        require(stamp != null && STAMP.matcher(stamp).matches());
        return home.resolve("sessions").resolve(stamp.substring(0, 4)).resolve(stamp.substring(5, 7))
                .resolve(stamp.substring(8, 10)).resolve("rollout-" + stamp + "-" + thread + ".jsonl");
    }

    private static Path reported(String text) throws IOException {
        try {
            require(text != null);
            return Path.of(text);
        } catch (java.nio.file.InvalidPathException invalid) {
            throw new IOException("Invalid conversation path");
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String hash(byte[] bytes) {
        return HexFormat.of().formatHex(digest().digest(bytes));
    }

    private static String definitions(List<?> tools) throws IOException {
        return hash(JSON.writeValueAsBytes(tools));
    }

    static Binding save(Path home, UUID thread, String path, String model, String settings, List<String> ids,
                        List<?> tools) throws IOException {
        require(model != null && !model.isBlank());
        var file = reported(path);
        require(file.getFileName() != null);
        var name = file.getFileName().toString();
        require(name.length() > 27);
        String stamp = name.substring(8, 27);
        require(rollout(home, thread, stamp).equals(file));
        long size = RecoveryFiles.inspect(file).attributes().size();
        String digest = prefix(file, size, OutputStream.nullOutputStream());
        return new CodexCheckpoint(stamp, size, digest, model, definitions(tools), ids)
                .record(home.getParent(), thread, settings);
    }

    private Binding record(Path request, UUID thread, String settings) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(this);
        require(bytes.length <= MAX_DESCRIPTOR);
        String digest = hash(bytes);
        Path index = directory(request.resolve(INDEX)).resolve(digest + ".json");
        try {
            Files.write(index, bytes, CREATE_NEW, NOFOLLOW_LINKS);
        } catch (FileAlreadyExistsException duplicate) {
            require(RecoveryFiles.matches(index, bytes));
        }
        return new Binding(id(request.getFileName().toString()), thread, digest, settings);
    }

    static CodexCheckpoint read(Path root, Binding binding) throws IOException {
        Path request = root.resolve(binding.request().toString());
        byte[] bytes = RecoveryFiles.read(request.resolve(INDEX).resolve(binding.digest() + ".json"), MAX_DESCRIPTOR);
        require(hash(bytes).equals(binding.digest()));
        CodexCheckpoint value = JSON.readValue(bytes, CodexCheckpoint.class);
        require(value != null && value.turns != null && value.length > 0 && value.tools != null
                && value.model != null && !value.model.isBlank());
        for (String turn : value.turns) id(turn);
        return value;
    }

    private Path source(Path root, Binding binding) throws IOException {
        return rollout(root.resolve(binding.request().toString()).resolve("codex-home"), binding.thread(), stamp);
    }

    void verify(Path root, Binding binding) throws IOException {
        require(prefix(source(root, binding), length, OutputStream.nullOutputStream()).equals(hash));
    }

    /**
     * A fresh model thread may be selected for a conversation after the game restarts.
     * Keep using the first unloaded queue for this exact game conversation and grant.
     * No state from that home is copied back into an active inference process.
     */
    static UUID queueThread(Path root, Binding selected, Path state) throws IOException {
        Path pointer = state.resolve("queue.json");
        if (Files.notExists(pointer, NOFOLLOW_LINKS))
            Files.write(pointer, JSON.writeValueAsBytes(selected), CREATE_NEW, NOFOLLOW_LINKS);
        var origin = JSON.readValue(RecoveryFiles.read(pointer, 1024), Binding.class);
        require(origin != null && selected.settings().equals(origin.settings()));
        var first = read(root, origin);
        Path home = directory(state.resolve("codex-home"));
        Path file = rollout(home, origin.thread(), first.stamp);
        if (Files.notExists(file, NOFOLLOW_LINKS)) first.install(root, origin, home);
        require(first.hash.equals(RecoveryFiles.digest(file)));
        return origin.thread();
    }

    /** Copy just the pinned prefix. No auth, SQLite state, native queue, login, config or plugin is imported. */
    Path install(Path root, Binding binding, Path home) throws IOException {
        Path file = rollout(home, binding.thread(), stamp);
        Path dir = home;
        for (var part : home.relativize(file.getParent())) dir = directory(dir.resolve(part));
        // A failed copy must never look like an archivable paper transcript.
        var staging = Files.createTempFile(home, "restore-", ".partial");
        try {
            try (var out = Files.newOutputStream(staging, NOFOLLOW_LINKS)) {
                require(prefix(source(root, binding), length, out).equals(hash));
            }
            require(RecoveryFiles.digest(staging).equals(hash));
            Files.move(staging, file);
        } finally {
            Files.deleteIfExists(staging);
        }
        require(RecoveryFiles.digest(file).equals(hash));
        return file;
    }

    private static String prefix(Path source, long size, OutputStream out) throws IOException {
        var before = RecoveryFiles.inspect(source);
        require(before.attributes().isRegularFile() && size > 0 && size <= before.attributes().size());
        var sha = digest();
        try (var in = Files.newInputStream(source, NOFOLLOW_LINKS)) {
            byte[] bytes = new byte[64 * 1024];
            for (long left = size; left > 0;) {
                int count = in.read(bytes, 0, (int) Math.min(left, bytes.length));
                require(count > 0);
                sha.update(bytes, 0, count);
                out.write(bytes, 0, count);
                left -= count;
                if (left == 0) require(bytes[count - 1] == '\n');
            }
        }
        RecoveryFiles.verifyPath(source, List.of(before));
        return HexFormat.of().formatHex(sha.digest());
    }

    private static JsonNode metadata(Path file, UUID thread) throws IOException {
        var before = RecoveryFiles.inspect(file);
        JsonNode event;
        try (var input = Files.newBufferedReader(file)) {
            var line = input.readLine();
            require(line != null);
            event = JSON.readTree(line);
        }
        RecoveryFiles.verifyPath(file, List.of(before));
        var meta = event.path("payload");
        require("session_meta".equals(event.path("type").textValue())
                && thread.toString().equals(meta.path("id").textValue())
                && thread.toString().equals(meta.path("session_id").textValue())
                && CodexProcess.PROVIDER.equals(meta.path("model_provider").textValue())
                && "paginated".equals(meta.path("history_mode").textValue())
                && CodexAppServer.REQUIRED_VERSION.equals(meta.path("cli_version").textValue()));
        return meta;
    }

    void verifyRole(Path file, UUID thread, String instructions, List<?> expected) throws IOException {
        var meta = metadata(file, thread);
        require(!meta.hasNonNull("history_base") && tools.equals(definitions(expected))
                && instructions.equals(meta.at("/base_instructions/text").textValue()));
    }

    /**
     * thread/revert persists a replacement segment whose history_base points into the prior
     * file. Its SQLite index belongs to the disposable process. Retain that exact prefix in the
     * original, never the private replacement home and never a manually reconstructed message.
     */
    Binding retained(Path root, Binding binding, Path scratch, String path, List<String> ids) throws IOException {
        var replacement = reported(path);
        UUID thread = binding.thread();
        require(replacement.startsWith(scratch.resolve("codex-home/sessions")));
        var boundary = metadata(replacement, thread).path("history_base");
        var offset = boundary.path("end_byte_offset");
        require(thread.toString().equals(boundary.path("thread_id").textValue())
                && offset.isIntegralNumber() && offset.canConvertToLong()
                && offset.longValue() > 0 && offset.longValue() < length);
        long end = offset.longValue();
        verify(root, binding);
        String digest = prefix(source(root, binding), end, OutputStream.nullOutputStream());
        return new CodexCheckpoint(stamp, end, digest, model, tools, ids)
                .record(root.resolve(binding.request().toString()), thread, binding.settings());
    }
}
