package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Candidate;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * A single reviewed paper from LegacyPreview. No old Git operations, script execution, source writes,
 * notebook state changes or absolute source paths in the new paper's history.
 */
public final class LegacyCopy {
    private static final String INVALID = "旧稿有冲突、缺件、敏感信息或不安全的文件，请先核对预检清单。";
    private static final String CHANGED = "旧稿、依赖或所在目录已变化，请重新预检。";
    private static final String HISTORY = "历史材料与导入清单不一致，已保留现场，请核对原件和本机副本。";

    private LegacyCopy() {}

    /** The title shown during selection and used for the new shelf entry. */
    public static String title(Candidate candidate) {
        return candidate.title().isBlank() ? candidate.directory() : candidate.title().strip();
    }

    /** Stable relative mapping and content digest. A candidate alone never authorizes a copy. */
    public static String fingerprint(Candidate candidate) throws IOException {
        return guarded(INVALID, () -> LegacyCopyIndex.sha(LegacyCopyIndex.from(candidate).bytes()));
    }

    /** Historical payload bytes, excluding the working copy and Git overhead. */
    public static long copyBytes(Candidate candidate) throws IOException {
        return guarded(INVALID, () -> candidate.bytes() + LegacyCopyIndex.from(candidate).bytes().length);
    }

    @FunctionalInterface private interface Operation<T> { T run() throws IOException; }

    private static <T> T guarded(String message, Operation<T> action) throws IOException {
        try {
            return action.run();
        } catch (IOException | RuntimeException failure) {
            // A path, PDF parser or Git diagnostic can contain private source data.
            throw new IOException(Thread.currentThread().isInterrupted() ? "导入已中断，保留已复制的历史材料。" : message);
        }
    }

    private static void require(boolean ok) throws IOException {
        if (!ok || Thread.currentThread().isInterrupted()) throw new IOException();
    }

    private static Object directory(Path path) throws IOException {
        require(RecoveryFiles.attributes(path).isDirectory());
        return RecoveryFiles.fileKey(path);
    }

    /** Recheck one selected paper and all approved files before starting a new game repository. */
    public static Material prepare(Path workspace, Candidate candidate) throws IOException {
        return guarded(INVALID, () -> {
            var index = LegacyCopyIndex.from(candidate);
            Object root = directory(workspace);
            Path paper = workspace.resolve("papers").resolve(index.directory());
            Object folder = directory(paper);
            require(index.equals(LegacyCopyIndex.from(LegacyPreview.selected(workspace, index.directory()))));
            var keys = new HashMap<String, Object>();
            var article = new LegacyCopyPayload();
            for (var row : index.entries()) {
                Path source = paper.resolve(row.original().path());
                Object key = RecoveryFiles.fileKey(source);
                article.accept(index, row.original(), read(source, row));
                require(key.equals(RecoveryFiles.fileKey(source)));
                keys.put(row.file(), key);
            }
            require(root.equals(directory(workspace)) && folder.equals(directory(paper)));
            return new Material(workspace, root, folder, index, Map.copyOf(keys), article);
        });
    }

    private static byte[] read(Path file, LegacyCopyIndex.Entry entry) throws IOException {
        var item = entry.original();
        byte[] data = RecoveryFiles.read(file, Math.toIntExact(item.bytes()));
        require(data.length == item.bytes() && LegacyCopyIndex.sha(data).equals(item.sha256()));
        return data;
    }

    /** Only prepare can create a material. Original names never control where a file is written. */
    public static final class Material {
        private final Path workspace;
        private final Object root, folder;
        private final LegacyCopyIndex index;
        private final String fingerprint;
        private final Map<String, Object> keys;
        private final LegacyCopyPayload article;

        private Material(Path workspace, Object root, Object folder, LegacyCopyIndex index,
                         Map<String, Object> keys, LegacyCopyPayload article) throws IOException {
            this.workspace = workspace;
            this.root = root;
            this.folder = folder;
            this.index = index;
            this.keys = keys;
            this.article = article;
            fingerprint = LegacyCopyIndex.sha(index.bytes());
        }

        /** Stable digest for idempotent import and post-commit readback. */
        public String fingerprint() { return fingerprint; }

        /** Title of this reviewed edition. */
        public String title() { return index.title(); }

        /** The main text only. Its unmodified original bytes are in the historical archive. */
        public Optional<String> source() { return Optional.ofNullable(article.source); }

        /** Independent copy of the sole selected manuscript PDF, when present. */
        public Optional<byte[]> pdf() { return Optional.ofNullable(article.pdf).map(byte[]::clone); }

        private Path paper() { return workspace.resolve("papers").resolve(index.directory()); }

        /** Check before creating a staging area or a game repository, and again before copying. */
        public void checkTarget(Path target) throws IOException {
            guarded("请将旧工作区和新论文集合分开，并检查路径和目录身份。", () -> {
                require(target.isAbsolute() && !target.startsWith(workspace) && !workspace.startsWith(target));
                PreviewFiles.root(target, true);
                require(root.equals(directory(workspace)) && folder.equals(directory(paper())));
                return null;
            });
        }

        /**
         * Copy into the caller-created research/legacy directory. A retry may reuse only matching files.
         * A complete index is published last, after rereading the original and every copied file.
         */
        public void copyTo(Path history) throws IOException {
            checkTarget(history);
            guarded(CHANGED, () -> {
                Object location = directory(history);
                inventory(history, index, false);
                var manifest = history.resolve(LegacyCopyIndex.FILE);
                if (!Files.notExists(manifest, NOFOLLOW_LINKS)) {
                    require(index.equals(LegacyCopyIndex.from(LegacyPreview.selected(workspace, index.directory()))));
                    verify(history);
                    return null;
                }
                for (var row : index.entries()) {
                    Path source = paper().resolve(row.original().path());
                    require(folder.equals(directory(paper())) && keys.get(row.file()).equals(RecoveryFiles.fileKey(source)));
                    byte[] data = read(source, row);
                    require(keys.get(row.file()).equals(RecoveryFiles.fileKey(source)));
                    Path dest = history.resolve(row.file());
                    require(location.equals(directory(history)));
                    if (Files.notExists(dest, NOFOLLOW_LINKS)) create(dest, data, location);
                    read(dest, row);
                }
                checkTarget(history);
                require(index.equals(LegacyCopyIndex.from(LegacyPreview.selected(workspace, index.directory()))));
                require(location.equals(directory(history)));
                create(manifest, index.bytes(), location);
                verify(history);
                return null;
            });
        }

        /** Bind all history bytes to the exact reviewed candidate, including source path mapping. */
        public void verify(Path history) throws IOException {
            requireMatch(fingerprint, LegacyCopy.verify(history, title(), article.source, article.pdf));
        }
    }

    private static void create(Path path, byte[] data, Object parent) throws IOException {
        require(parent.equals(directory(path.getParent())));
        try (var channel = FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
            Object key = RecoveryFiles.fileKey(path);
            var bytes = java.nio.ByteBuffer.wrap(data);
            while (bytes.hasRemaining()) require(channel.write(bytes) > 0);
            channel.force(true);
            require(parent.equals(directory(path.getParent())) && key.equals(RecoveryFiles.fileKey(path)));
        }
    }

    private static void inventory(Path history, LegacyCopyIndex index, boolean complete) throws IOException {
        var expected = new HashSet<String>();
        expected.add(LegacyCopyIndex.FILE);
        for (var entry : index.entries()) expected.add(entry.file());
        try (var contents = Files.newDirectoryStream(history)) {
            for (var file : contents) {
                require(expected.remove(file.getFileName().toString()) && RecoveryFiles.attributes(file).isRegularFile());
                RecoveryFiles.fileKey(file);
                if (java.io.File.separatorChar == '/') require(!Files.isExecutable(file));
            }
        }
        require(!complete || expected.isEmpty());
    }

    private static void requireMatch(String first, String second) throws IOException {
        if (!Objects.equals(first, second)) throw new IOException(HISTORY);
    }

    /** Verify the archive alone, without consulting the old workspace. Returns the original digest. */
    public static String verify(Path history) throws IOException {
        return verify(history, null, null, null, false);
    }

    /** Verify the archive and its correspondence to the imported first edition. Null means absent. */
    public static String verify(Path history, String title, String source, byte[] pdf) throws IOException {
        return verify(history, title, source, pdf, true);
    }

    private static String verify(Path history, String title, String source, byte[] pdf, boolean compare) throws IOException {
        return guarded(HISTORY, () -> {
            Object location = directory(history);
            Path manifest = history.resolve(LegacyCopyIndex.FILE);
            byte[] bytes = RecoveryFiles.read(manifest, LegacyCopyIndex.MAX_INDEX);
            var index = LegacyCopyIndex.parse(bytes);
            inventory(history, index, true);
            var article = new LegacyCopyPayload();
            for (var row : index.entries()) {
                article.accept(index, row.original(), read(history.resolve(row.file()), row));
            }
            if (compare) {
                require(index.title().equals(title) && Objects.equals(source, article.source) && Arrays.equals(pdf, article.pdf));
            }
            require(location.equals(directory(history))
                    && Arrays.equals(bytes, RecoveryFiles.read(manifest, LegacyCopyIndex.MAX_INDEX)));
            inventory(history, index, true);
            return LegacyCopyIndex.sha(bytes);
        });
    }
}
