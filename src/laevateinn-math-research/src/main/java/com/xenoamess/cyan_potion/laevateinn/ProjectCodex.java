package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectSessions;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.SYNC;
import static java.nio.file.StandardOpenOption.WRITE;

/** Keep the native process state local to this paper. Only rollouts and request indexes travel with it. */
final class ProjectCodex {
    private static final String CHANGED = "论文或 Codex 会话在保存期间发生变化，请核对原件。";
    private static final String CONFLICT = "本篇已有不同的 Codex 会话或请求记录，未覆盖原件。";
    private static final int TURN_RECEIPT_BYTES = 36 + 1 + 36; // Two canonical UUIDs separated by one space.
    private final Path paper;
    private final Object paperKey;

    private ProjectCodex(Path paper) throws IOException {
        this.paper = paper;
        paperKey = directory(paper).key();
    }

    /** The selected project owns the process home, even after moving the collection or changing profiles. */
    static Path state(Path paperRoot) throws IOException {
        return new ProjectCodex(paperRoot).folder(paperRoot.resolve(ProjectSessions.RUNTIME));
    }

    // A claimed request directory alone does not prove a turn started. Record only the
    // acknowledgement, under the process that owns the rollout, before waiting for its reply.
    static void followUp(Path paper, UUID owner, UUID first, UUID request, UUID thread, UUID turn) throws IOException {
        if (first.equals(request)) throw new IOException(CONFLICT);
        var project = new ProjectCodex(paper);
        Path state = paper.resolve(ProjectSessions.RUNTIME);
        Path root = owner == null ? state : state.resolve(owner.toString());
        Path process = root.resolve(first.toString());
        directory(process);
        directory(root.resolve(request.toString()));
        Path receipt = project.folder(process.resolve("paper-turns")).resolve(request.toString());
        byte[] ids = (thread + " " + turn).getBytes(UTF_8);
        try {
            if (!RecoveryFiles.matches(receipt, ids)) throw new IOException(CONFLICT);
        } catch (NoSuchFileException absent) {
            publish(receipt, ids);
        }
    }

    /** Reconcile every registration, including runs made before a previous shutdown. */
    static void sync(Path paperRoot) throws IOException {
        var project = new ProjectCodex(paperRoot);
        Path state = paperRoot.resolve(ProjectSessions.RUNTIME);
        if (!presentDirectory(state)) return;
        for (var owner : children(state)) {
            if (!uuid(owner)) continue;
            project.copyRequest(owner); // Single-login layout, without the owner level.
            for (var request : children(owner)) {
                if (uuid(request)) project.copyRequest(request);
            }
        }
    }

    /** A live coordinator can serve several turns from the first request's process. */
    static void sync(Path paperRoot, UUID owner, UUID firstRequest) throws IOException {
        var project = new ProjectCodex(paperRoot);
        Path state = paperRoot.resolve(ProjectSessions.RUNTIME);
        if (owner != null) project.copyRequest(state.resolve(owner.toString()).resolve(firstRequest.toString()));
        project.copyRequest(state.resolve(firstRequest.toString()));
    }

    private static boolean uuid(Path path) {
        return canonicalId(path.getFileName().toString());
    }

    private static boolean canonicalId(String name) {
        try {
            return UUID.fromString(name).toString().equals(name);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static RecoveryFiles.Entry directory(Path path) throws IOException {
        var entry = RecoveryFiles.inspect(path);
        if (!entry.attributes().isDirectory()) throw new IOException(CHANGED);
        return entry;
    }

    private static boolean presentDirectory(Path path) throws IOException {
        try {
            directory(path);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    private static List<Path> children(Path folder) throws IOException {
        var before = directory(folder);
        try (var paths = Files.list(folder)) {
            var result = paths.toList();
            RecoveryFiles.verifyPath(folder, List.of(before));
            return result;
        } catch (UncheckedIOException failed) {
            throw failed.getCause();
        }
    }

    // Each app-server owns exactly one thread. Never guess which file an ambiguous index should name.
    private static Path rollout(Path folder, String relative) throws IOException {
        Path found = null;
        for (var child : children(folder)) {
            String name = relative + "/" + child.getFileName();
            Path candidate;
            if (ProjectSessions.include(name, true)) candidate = rollout(child, name);
            else if (ProjectSessions.include(name, false)) candidate = child;
            else continue;
            if (candidate == null) continue;
            if (found != null) throw new IOException(CONFLICT);
            found = candidate;
        }
        return found;
    }

    private void copyRequest(Path request) throws IOException {
        Path sessions = request.resolve("codex-home/sessions");
        // A follow-up turn can reserve a request ID without opening a new process.
        Path source = presentDirectory(sessions) ? rollout(sessions, ProjectSessions.SESSIONS) : null;
        String relative = source == null ? null : ProjectSessions.SESSIONS + "/"
                + sessions.relativize(source).toString().replace('\\', '/');
        // 0.180.0 moves the file to a flat directory without renaming it. Keep
        // the original dated destination so archive/unarchive are idempotent.
        Path archive = request.resolve("codex-home/archived_sessions");
        if (presentDirectory(archive)) {
            for (var candidate : children(archive)) {
                String name = candidate.getFileName().toString();
                if (!name.startsWith("rollout-") || name.length() < "rollout-YYYY-MM-DD".length()) continue;
                String path = ProjectSessions.SESSIONS + "/" + name.substring(8, 18).replace('-', '/') + "/" + name;
                if (!ProjectSessions.include(path, false)) continue;
                if (source != null) throw new IOException(CONFLICT);
                source = candidate;
                relative = path;
            }
        }
        if (source == null) return;
        var original = RecoveryFiles.inspect(source);
        if (!original.attributes().isRegularFile()) throw new IOException(CHANGED);
        String name = source.getFileName().toString();
        String thread = name.substring("rollout-YYYY-MM-DDTHH-mm-ss-".length(), name.length() - ".jsonl".length());
        String id = request.getFileName().toString();
        // A cold resume retains the original native ID and filename. It may branch after a revert,
        // so never append it to the previous process's archive or rewrite that process's index.
        if (resumed(request, thread)) {
            relative = relative.substring(0, relative.lastIndexOf('/') + 1) + "resumed-" + id + "/" + name;
        }
        // All three values are canonical UUIDs or an allowlisted ASCII path.
        byte[] index = """
                {"requestId":"%s","threadId":"%s","session":"%s"}
                """.formatted(id, thread, relative).getBytes(UTF_8);
        var indexes = new ArrayList<Index>();
        indexes.add(prepareIndex(id, index));
        Path turns = request.resolve("paper-turns");
        if (presentDirectory(turns)) {
            for (var receipt : children(turns)) {
                if (!uuid(receipt)) continue;
                String next = receipt.getFileName().toString();
                if (next.equals(id)) throw new IOException(CONFLICT);
                directory(request.resolveSibling(next));
                String[] ids = new String(RecoveryFiles.read(receipt, TURN_RECEIPT_BYTES), UTF_8).split(" ", -1);
                if (ids.length != 2 || !ids[0].equals(thread) || !canonicalId(ids[1])) throw new IOException(CONFLICT);
                String turn = ids[1];
                indexes.add(prepareIndex(next, """
                        {"requestId":"%s","threadId":"%s","session":"%s","firstRequestId":"%s","turnId":"%s"}
                        """.formatted(next, thread, relative, id, turn).getBytes(UTF_8)));
            }
        }
        append(source, original, destination(relative));
        for (var item : indexes) {
            if (!item.existing()) publish(item.path(), item.content());
            if (!RecoveryFiles.matches(item.path(), item.content())) throw new IOException(CHANGED);
        }
        if (!paperKey.equals(directory(paper).key())) throw new IOException(CHANGED);
    }

    private record Index(Path path, byte[] content, boolean existing) { }

    private static boolean resumed(Path request, String thread) throws IOException {
        byte[] bytes;
        try {
            bytes = RecoveryFiles.read(request.resolve("resumed-from"), TURN_RECEIPT_BYTES + 1 + 64);
        } catch (NoSuchFileException absent) {
            return false;
        }
        String[] fields = new String(bytes, UTF_8).split(" ", -1);
        if (fields.length != 3 || !canonicalId(fields[0]) || !thread.equals(fields[1])
                || request.getFileName().toString().equals(fields[0]) || !fields[2].matches("[a-f0-9]{64}"))
            throw new IOException(CONFLICT);
        var descriptor = request.resolveSibling(fields[0]).resolve("checkpoints").resolve(fields[2] + ".json");
        if (!fields[2].equals(RecoveryFiles.digest(descriptor))) throw new IOException(CONFLICT);
        return true;
    }

    private Index prepareIndex(String id, byte[] bytes) throws IOException {
        Path metadata = destination(ProjectSessions.REQUESTS + "/" + id + ".json");
        try {
            if (!RecoveryFiles.matches(metadata, bytes)) throw new IOException(CONFLICT);
            return new Index(metadata, bytes, true);
        } catch (NoSuchFileException absent) {
            return new Index(metadata, bytes, false);
        }
    }

    private Path destination(String relative) throws IOException {
        if (!ProjectSessions.include(relative, false)) throw new IOException(CHANGED);
        Path path = paper.resolve(relative);
        folder(path.getParent());
        return path;
    }

    private Path folder(Path path) throws IOException {
        if (!paperKey.equals(directory(paper).key())) throw new IOException(CHANGED);
        if (presentDirectory(path)) return path;
        Path parent = paper;
        for (var part : paper.relativize(path)) {
            parent = parent.resolve(part);
            if (presentDirectory(parent)) continue;
            try {
                Files.createDirectory(parent);
                ProjectConversation.restrict(parent, true);
            } catch (FileAlreadyExistsException concurrent) {
                // Two independent requests can both need the same day directory.
            }
            directory(parent);
        }
        if (!paperKey.equals(directory(paper).key())) throw new IOException(CHANGED);
        return parent;
    }

    /** Verify the complete prefix in bounded memory and write only the new tail, even for long threads. */
    private static void append(Path source, RecoveryFiles.Entry original, Path target) throws IOException {
        RecoveryFiles.Entry saved;
        try {
            saved = RecoveryFiles.inspect(target);
        } catch (NoSuchFileException absent) {
            Files.createFile(target);
            ProjectConversation.restrict(target, false);
            saved = RecoveryFiles.inspect(target);
        }
        long offset = saved.attributes().size(), size = original.attributes().size();
        if (!saved.attributes().isRegularFile() || offset > size)
            throw new IOException(CONFLICT);
        try (var input = FileChannel.open(source, READ, NOFOLLOW_LINKS)) {
            if (offset > 0) {
                try (var prefix = Files.newInputStream(target, NOFOLLOW_LINKS)) {
                    compare(Channels.newInputStream(input), prefix, offset);
                }
            }
            RecoveryFiles.verifyPath(source, List.of(original));
            RecoveryFiles.verifyPath(target, List.of(saved));
            if (offset == size) return;
            try (var output = FileChannel.open(target, WRITE, NOFOLLOW_LINKS);
                 var lock = RecoveryFiles.awaitLock(output)) {
                if (!lock.isValid()) throw new IOException(CHANGED);
                RecoveryFiles.verifyPath(target, List.of(saved));
                // A live recorder may grow while copying. Stop at the inspected size and recheck below.
                while (offset < size) {
                    long added = output.transferFrom(input, offset, size - offset);
                    if (added <= 0) throw new IOException(CHANGED);
                    offset += added;
                }
                output.force(true);
            }
            RecoveryFiles.verifyPath(source, List.of(original));
        } catch (OverlappingFileLockException busy) {
            throw new IOException(CHANGED);
        }
        var after = RecoveryFiles.inspect(target);
        if (!saved.key().equals(after.key()) || after.attributes().size() != size)
            throw new IOException(CHANGED);
    }

    private static void compare(InputStream source, InputStream target, long length) throws IOException {
        byte[] a = new byte[64 * 1024], b = new byte[a.length];
        while (length > 0) {
            int size = (int) Math.min(a.length, length);
            if (source.readNBytes(a, 0, size) != size || target.readNBytes(b, 0, size) != size
                    || !Arrays.equals(a, 0, size, b, 0, size)) throw new IOException(CONFLICT);
            length -= size;
        }
    }

    /** Publish an immutable index only after the data exists. Never replace another writer's index. */
    private static void publish(Path target, byte[] index) throws IOException {
        Path folder = target.getParent();
        Object key = directory(folder).key();
        Path temp = Files.createTempFile(folder, ".request-", ".tmp");
        var owned = RecoveryFiles.inspect(temp);
        boolean linked = false, moved = false;
        try {
            ProjectConversation.restrict(temp, false);
            if (!owned.key().equals(RecoveryFiles.fileKey(temp)) || !key.equals(directory(folder).key()))
                throw new IOException(CHANGED);
            Files.write(temp, index, WRITE, SYNC, NOFOLLOW_LINKS);
            if (!owned.key().equals(RecoveryFiles.fileKey(temp)) || !key.equals(directory(folder).key()))
                throw new IOException(CHANGED);
            if (File.separatorChar == '\\') {
                Files.move(temp, target);
                moved = true;
            } else {
                Files.createLink(target, temp);
                linked = true;
            }
        } finally {
            if (!moved && key.equals(directory(folder).key())
                    && (linked ? owned.attributes().fileKey().equals(RecoveryFiles.attributes(temp).fileKey())
                    : owned.key().equals(RecoveryFiles.fileKey(temp)))) Files.delete(temp);
        }
    }
}
