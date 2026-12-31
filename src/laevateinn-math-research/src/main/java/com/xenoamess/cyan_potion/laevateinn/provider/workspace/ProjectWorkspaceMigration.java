package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ProjectFiles;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Make a verified private working copy while the caller holds the legacy paper lock. */
final class ProjectWorkspaceMigration implements AutoCloseable {
    private static final String STATE = PaperDirectory.STATE + "/";
    private static final Pattern PATCH_TEMP = Pattern.compile("patch-[0-9]+/[0-9]+\\.(new|old)");
    private static final Pattern HISTORY_TEMP = Pattern.compile(
            "(submissions|preprints)/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.tmp");

    private final Path parent;
    private final Object parentKey;
    private final LinkedHashMap<Path, Object> created = new LinkedHashMap<>();

    private ProjectWorkspaceMigration(Path parent, Object parentKey) {
        this.parent = parent;
        this.parentKey = parentKey;
    }

    static void importLegacy(Path legacy, Path destination, String id) throws IOException {
        Path target = destination.toAbsolutePath();
        Path parent = target.getParent();
        if (parent == null || !target.normalize().equals(target)) throw new IOException();
        Object parentKey = directory(parent);
        if (!Files.notExists(target, NOFOLLOW_LINKS)) {
            directory(target);
            return;
        }
        Path original = legacy.toAbsolutePath();
        if (target.startsWith(original) || original.startsWith(target)) throw new IOException();
        Object originalKey = directory(original);
        var files = ProjectFiles.scan(original, ProjectWorkspaceMigration::include);
        try (var copy = new ProjectWorkspaceMigration(parent, parentKey)) {
            copy.check(parent);
            Path stage = Files.createTempDirectory(parent, ".workspace-import-");
            copy.created.put(stage, directory(stage));
            for (var entry : files.entrySet()) copy.write(stage, entry.getKey(), entry.getValue());
            compare(files, ProjectFiles.scan(original, ProjectWorkspaceMigration::include));
            compare(files, ProjectFiles.scan(stage, name -> true));
            copy.check(stage);
            copy.rebind(stage.resolve(PaperDirectory.STATE), original.getFileName().toString(), id);
            if (Thread.currentThread().isInterrupted() || !originalKey.equals(directory(original))) throw new IOException();
            copy.check(stage);
            // Same parent, no replacement. ATOMIC_MOVE alone can overwrite an existing destination.
            Files.move(stage, target);
            copy.created.clear();
        }
    }

    private static boolean include(String name) {
        if (name.startsWith(STATE)) {
            String local = name.substring(STATE.length());
            return ProjectWorkspace.include(local) && !HISTORY_TEMP.matcher(local).matches();
        }
        return ProjectWorkspace.include(name) && !PATCH_TEMP.matcher(name).matches();
    }

    private static Object directory(Path path) throws IOException {
        var info = RecoveryFiles.inspect(path);
        if (!info.attributes().isDirectory()) throw new IOException();
        return info.key();
    }

    private void check(Path path) throws IOException {
        for (Path item = path; ; item = item.getParent()) {
            Object key = item.equals(parent) ? parentKey : created.get(item);
            if (key == null || !key.equals(RecoveryFiles.fileKey(item))) throw new IOException();
            if (item.equals(parent)) return;
        }
    }

    private void write(Path stage, String name, ProjectFiles.Source source) throws IOException {
        Path relative = Path.of(name);
        Path folder = stage;
        check(folder);
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            folder = folder.resolve(relative.getName(i));
            if (!created.containsKey(folder)) created.put(folder, directory(Files.createDirectory(folder)));
            else check(folder);
        }
        Path file = folder.resolve(relative.getFileName());
        try (var channel = FileChannel.open(file, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
            created.put(file, RecoveryFiles.fileKey(file));
            source.write(Channels.newOutputStream(channel));
            channel.force(true);
        }
        check(file);
    }

    private static void compare(Map<String, ProjectFiles.Source> expected, Map<String, ProjectFiles.Source> actual)
            throws IOException {
        if (!expected.keySet().equals(actual.keySet())) throw new IOException("工作目录的文件清单发生变化。");
        for (var entry : expected.entrySet()) {
            var copy = actual.get(entry.getKey());
            var source = entry.getValue();
            if (copy.size() != source.size() || !copy.sha256().equals(source.sha256())) {
                throw new IOException("工作目录的文件内容发生变化。");
            }
        }
    }

    private void rebind(Path state, String legacyName, String id) throws IOException {
        if (!created.containsKey(state)) return;
        check(state);
        try {
            SubmissionHistory.rebind(state, legacyName, id);
        } finally {
            // Each validated history may be replaced independently, even if saving the next one fails.
            for (String channel : List.of("submissions", "preprints")) {
                Path history = state.resolve(channel).resolve("history.json");
                if (created.containsKey(history)) {
                    check(history.getParent());
                    var info = RecoveryFiles.inspect(history);
                    if (!info.attributes().isRegularFile()) throw new IOException();
                    created.put(history, info.key());
                }
            }
        }
    }

    @Override public void close() throws IOException {
        IOException failure = null;
        for (Path path : created.reversed().keySet()) {
            try {
                check(path);
                Files.delete(path);
            } catch (IOException problem) {
                if (failure == null) failure = problem;
                else failure.addSuppressed(problem);
            }
        }
        if (failure != null) throw failure;
    }
}
