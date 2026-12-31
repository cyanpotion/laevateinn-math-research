package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.SYNC;
import static java.nio.file.StandardOpenOption.WRITE;

/** Adopt old, profile-bound history once. A copy carried by the paper takes precedence on every machine. */
final class ProjectLegacy {
    private static final String CHANGED = "论文或研究记录已变化，请重新打开本篇。";

    private ProjectLegacy() {}

    private record Snapshot(Paper paper, Optional<ResearchRun> run) {}
    private record FileStamp(Object key, long size, FileTime modified) {}

    private static Snapshot snapshot(Notebook book, String id) throws IOException {
        return book.readPaper(id, (source, kind, run, origin) -> new Snapshot(source.paper(), run));
    }

    static void adopt(Notebook book, Path profile, String id) throws IOException {
        var before = snapshot(book, id);
        if (before.run().isEmpty()) return;
        var paper = before.paper();
        Path root = paper.directory();
        Object rootKey = directoryKey(root);
        Path target = root.resolve("private/handoff/stages.md");
        if (present(target)) return;

        var files = conversations(paper);
        var captured = new HashMap<ProjectStageHistory.Channel, Set<UUID>>();
        for (Path file : files.keySet()) {
            var turn = ProjectConversation.read(paper, file);
            if (turn.answer() != null) {
                var channel = new ProjectStageHistory.Channel(turn.step(), turn.mode());
                captured.computeIfAbsent(channel, _ -> new HashSet<>()).add(UUID.fromString(turn.requestId()));
            }
        }
        var supplement = ProjectStageHistory.render(profile, id, before.run().orElseThrow(), captured);
        if (!supplement.hasHistory()) return;
        byte[] bytes = supplement.markdown().getBytes(UTF_8);
        if (!before.equals(snapshot(book, id)) || !files.equals(conversations(paper))
                || !rootKey.equals(directoryKey(root))) throw new IOException(CHANGED);
        if (!present(target)) publish(target, bytes, rootKey);
    }

    private static Map<Path, FileStamp> conversations(Paper paper) throws IOException {
        var files = new LinkedHashMap<Path, FileStamp>();
        for (Path file : ProjectConversation.files(paper)) {
            var entry = RecoveryFiles.inspect(file);
            var attrs = entry.attributes();
            if (!attrs.isRegularFile()) throw new IOException(CHANGED);
            files.put(file, new FileStamp(entry.key(), attrs.size(), attrs.lastModifiedTime()));
        }
        return files;
    }

    private static boolean present(Path target) throws IOException {
        try {
            if (!RecoveryFiles.inspect(target).attributes().isRegularFile()) throw new IOException(CHANGED);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    private static Object directoryKey(Path directory) throws IOException {
        var entry = RecoveryFiles.inspect(directory);
        if (!entry.attributes().isDirectory()) throw new IOException(CHANGED);
        return entry.key();
    }

    private static Object prepare(Path path, Map<Path, Object> created) throws IOException {
        try {
            Files.createDirectory(path);
        } catch (FileAlreadyExistsException existing) {
            return directoryKey(path);
        }
        Object key = directoryKey(path);
        created.put(path, key);
        ProjectConversation.restrict(path, true);
        if (!key.equals(directoryKey(path))) throw new IOException(CHANGED);
        return key;
    }

    private static void publish(Path target, byte[] bytes, Object rootKey) throws IOException {
        Path folder = target.getParent(), parent = folder.getParent(), root = parent.getParent();
        var created = new LinkedHashMap<Path, Object>();
        boolean published = false;
        try {
            if (!rootKey.equals(directoryKey(root))) throw new IOException(CHANGED);
            Object parentKey = prepare(parent, created);
            if (!rootKey.equals(directoryKey(root))) throw new IOException(CHANGED);
            Object folderKey = prepare(folder, created);
            if (!parentKey.equals(directoryKey(parent))) throw new IOException(CHANGED);
            Path staged = Files.createTempFile(folder, ".stages-", ".tmp");
            var owned = RecoveryFiles.inspect(staged);
            boolean linked = false;
            try {
                ProjectConversation.restrict(staged, false);
                if (!rootKey.equals(directoryKey(root)) || !parentKey.equals(directoryKey(parent))
                        || !folderKey.equals(directoryKey(folder)) || !owned.key().equals(RecoveryFiles.fileKey(staged)))
                    throw new IOException(CHANGED);
                Files.write(staged, bytes, WRITE, SYNC, NOFOLLOW_LINKS);
                if (!RecoveryFiles.matches(staged, bytes) || !rootKey.equals(directoryKey(root))
                        || !parentKey.equals(directoryKey(parent)) || !folderKey.equals(directoryKey(folder))
                        || !owned.key().equals(RecoveryFiles.fileKey(staged))) throw new IOException(CHANGED);
                try {
                    // A plain Windows rename or a new POSIX link must fail if another opener published first.
                    if (File.separatorChar == '\\') Files.move(staged, target);
                    else {
                        Files.createLink(target, staged);
                        linked = true;
                    }
                } catch (FileAlreadyExistsException concurrent) {
                    if (!present(target)) throw new IOException(CHANGED);
                }
                published = true;
            } finally {
                if (folderKey.equals(directoryKey(folder)) && Files.exists(staged, NOFOLLOW_LINKS)
                        && (linked ? owned.attributes().fileKey().equals(RecoveryFiles.attributes(staged).fileKey())
                        : owned.key().equals(RecoveryFiles.fileKey(staged)))) Files.delete(staged);
            }
        } finally {
            if (!published) {
                for (var dir : created.reversed().entrySet()) {
                    if (!dir.getValue().equals(directoryKey(dir.getKey()))) continue;
                    try {
                        Files.delete(dir.getKey());
                    } catch (DirectoryNotEmptyException occupied) {
                        // Never remove another writer's data.
                    }
                }
            }
        }
    }
}
