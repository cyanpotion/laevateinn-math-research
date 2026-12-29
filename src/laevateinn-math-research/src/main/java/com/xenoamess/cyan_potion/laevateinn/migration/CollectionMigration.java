package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Explicit, local copy of one game collection. All three operations run on a worker.
 * No preferences, authorizations, profile files or original paper files are written.
 */
public final class CollectionMigration {
    private CollectionMigration() {}

    static final String CHANGED = "原库或副本已变化，请先核对两处文件，重新预览后再复制。";
    static final String BUSY = "有论文正在保存或研究请求尚未结束，请先暂停并核对进度。";
    static final String UNSAFE = "发现链接、特殊文件、路径重名或无法核对的资料，请先检查论文库。";
    static final String PRIVATE = "发现疑似账号、令牌或其他档案，请先分离私人资料，勿直接复制。";
    static final String HISTORY = "本机 Git 历史、索引或配置无法核对，请检查本机 Git 和原仓库。";
    private static final String LOCATION = "请填写未占用的本机绝对路径，父目录须存在，且与原库和玩家档案分开。";
    private static final String KEEP = "原库仍是当前位置。若生成了未完成的副本，请保留现场，勿直接切换。";
    private static final Set<String> RESERVED = Set.of(".git", ".codex", ".laevateinn", "paper_lessons_learned",
            "math_research_public");

    static final class Problem extends IOException {
        private static final long serialVersionUID = 1L;
        Problem(String note) { super(note); }
    }

    @FunctionalInterface
    private interface Action<T> { T run() throws IOException; }

    // Never include exceptions from a filesystem, a parser or a subprocess in the desktop report.
    private static <T> T safely(Action<T> action, boolean writing) throws IOException {
        try {
            return action.run();
        } catch (IOException | RuntimeException failed) {
            String text = switch (failed) {
                case Problem problem -> problem.getMessage();
                case NoSuchFileException missing -> "找不到论文文件或目录。请核对盘符和路径，确认存储设备已连接。";
                default -> UNSAFE;
            };
            if (Thread.currentThread().isInterrupted()) text = "本次操作已中断。";
            throw new IOException(writing ? text + KEEP : text);
        }
    }

    static void require(boolean ok, String reason) throws Problem {
        if (!ok) throw new Problem(reason);
        if (Thread.currentThread().isInterrupted()) throw new Problem("本次操作已中断。");
    }

    private static boolean separate(Path first, Path second) {
        return !first.startsWith(second) && !second.startsWith(first);
    }

    private static boolean local(Path path) {
        return path != null && path.isAbsolute() && path.getParent() != null && path.normalize().equals(path)
                && !path.toString().startsWith("\\\\") && path.getFileSystem() == java.nio.file.FileSystems.getDefault();
    }

    /**
     * Inspect the currently selected collection, a proposed nonexistent directory and the profile to exclude.
     * No directory is created. The desktop also checks its installation and automation boundaries.
     */
    public static Preview preview(Path source, Path target, Path profile) throws IOException {
        return safely(() -> {
            require(local(source) && local(target) && local(profile) && separate(source, target)
                    && separate(profile, source) && separate(profile, target), LOCATION);
            PreviewFiles.root(profile, true);
            PreviewFiles.root(source, false);
            CollectionFiles.name(target.getFileName().toString());
            for (Path part : target) require(!RESERVED.contains(part.toString().toLowerCase(Locale.ROOT)), LOCATION);
            var parent = parentKey(target.getParent());
            available(target, parent);
            try (var guard = new CollectionFiles(source)) {
                var original = guard.inspect();
                int changes = guard.checkHistory();
                long space = available(target, parent);
                require(space >= original.bytes(), "目标磁盘剩余空间不足，请更换目标位置。");
                return new Preview(source, target, parent, original, changes, space);
            }
        }, false);
    }

    private static long available(Path target, Object expected) throws IOException {
        Path parent = target.getParent();
        require(expected.equals(parentKey(parent)), CHANGED);
        require(Files.isWritable(parent) && Files.notExists(target, NOFOLLOW_LINKS), LOCATION);
        return Files.getFileStore(parent).getUsableSpace();
    }

    // A player can choose a new directory directly below the root of a local volume.
    static Object parentKey(Path parent) throws IOException {
        if (parent.getParent() == null) {
            require(parent.equals(parent.toRealPath()) && Files.isDirectory(parent, NOFOLLOW_LINKS), LOCATION);
            // Windows FileStore.equals compares drive letters even when a different volume is mounted.
            var volume = Files.getFileStore(parent);
            return java.io.File.separatorChar == '\\' ? volume.getAttribute("volume:vsn") : volume;
        }
        var entry = RecoveryFiles.inspect(parent);
        require(entry.attributes().isDirectory(), LOCATION);
        return entry.key();
    }

    /** Immutable manifest held locally until the player authorizes creating the copy. */
    public static final class Preview {
        private final Path source, target;
        private final Object parent;
        private final CollectionFiles.Snapshot original;
        private final int changes;
        private final long space;
        private final AtomicBoolean used = new AtomicBoolean();

        private Preview(Path source, Path target, Object parent, CollectionFiles.Snapshot original,
                        int changes, long space) {
            this.source = source;
            this.target = target;
            this.parent = parent;
            this.original = original;
            this.changes = changes;
            this.space = space;
        }

        /** Localized summary. The caller displays the chosen paths only in a private native dialog. */
        public String report() {
            return "复制论文库预检  ·  尚未复制或切换\n" + original.describe()
                    + "\n目标盘可用 " + space + " 字节。另需文件系统开销。"
                    + "\nGit 检出未提交或未跟踪的文件 " + changes + " 项。本篇私有和本地目录中的文件 "
                    + original.privateFiles() + " 项。"
                    + "\n复制论文原稿、工作稿、存档、研究记录和本地 Git 历史。临时锁与可重建缓存不复制。"
                    + "\n仅供本人使用，请确认没有混入凭据或其他档案。玩家档案及共享经验目录留在原处。";
        }

        /** Copy once after explicit approval. A failure never removes either directory. */
        public Verified copy() throws IOException {
            return safely(() -> {
                require(used.compareAndSet(false, true), "本次预览已使用，请重新预览。");
                require(original.rootKey().equals(RecoveryFiles.fileKey(source)), CHANGED);
                try (var from = new CollectionFiles(source)) {
                    require(original.equals(from.inspect()), CHANGED);
                    require(available(target, parent) >= original.bytes(), "目标磁盘空间不足。");
                    Files.createDirectory(target);
                    from.copy(original, target);
                    try (var to = new CollectionFiles(target)) {
                        var duplicate = to.inspect();
                        require(original.sameContent(duplicate), CHANGED);
                        require(changes == to.checkHistory(), HISTORY);
                        require(original.equals(from.inspect()) && duplicate.equals(to.inspect()), CHANGED);
                        checkLocations(duplicate);
                        return new Verified(this, duplicate);
                    }
                }
            }, true);
        }

        // One volume may disappear while a long scan of the other is in progress.
        private void checkLocations(CollectionFiles.Snapshot duplicate) throws IOException {
            require(parent.equals(parentKey(target.getParent()))
                    && original.rootKey().equals(RecoveryFiles.fileKey(source))
                    && duplicate.rootKey().equals(RecoveryFiles.fileKey(target)), CHANGED);
        }
    }

    /** A verified copy does not switch the active shelf. */
    public static final class Verified {
        private final Preview preview;
        private final CollectionFiles.Snapshot duplicate;

        private Verified(Preview preview, CollectionFiles.Snapshot duplicate) {
            this.preview = preview;
            this.duplicate = duplicate;
        }

        /** Summary without private paths or paper data. */
        public String report() {
            return "复制完成，尚未切换。\n" + duplicate.describe()
                    + "\n已核对论文编号、版本、Git 历史及全部复制文件的 SHA-256。原库保留在原处。"
                    + "\n切换后请只在新位置继续写作，避免两处稿件分叉。";
        }

        /** Check the requested pair without scanning. Only verifyForSwitch can authorize a switch. */
        public boolean matches(Path source, Path target) {
            return preview.source.equals(source) && preview.target.equals(target);
        }

        /** A copy of a different shelf cannot authorize transferring the active shelf's private drafts. */
        public Path verifyForSwitch(Path selected) throws IOException {
            if (!preview.source.equals(selected)) throw new IOException(CHANGED);
            return verifyForSwitch();
        }

        /** Recheck both copies immediately before applying the player's separate switch decision. */
        public Path verifyForSwitch() throws IOException {
            return safely(() -> {
                preview.checkLocations(duplicate);
                try (var from = new CollectionFiles(preview.source); var to = new CollectionFiles(preview.target)) {
                    require(duplicate.equals(to.inspect()) && preview.original.equals(from.inspect()), CHANGED);
                    preview.checkLocations(duplicate);
                    return preview.target;
                }
            }, false);
        }
    }
}
