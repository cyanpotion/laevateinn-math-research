package com.xenoamess.cyan_potion.laevateinn.staging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/**
 * Prepares and compares one anonymous working copy. No paper content is executed or written back.
 * A trusted caller must supply anonymized, approved text and a private parent directory. Keep
 * writers stopped during preparation and review. OS isolation and separate authorization are
 * required for tool execution. Retain the copy until conflicts have been resolved.
 */
public final class PaperStaging {
    private final Path paper;
    private final Path directory;
    private final Map<String, String> original;
    private final byte[] manifestDigest;

    private PaperStaging(Path paper, Path directory, Map<String, String> original, byte[] manifestDigest) {
        this.manifestDigest = manifestDigest;
        this.paper = paper;
        this.directory = directory;
        this.original = original;
    }

    /** A proposed addition or edit, without a reference to live file contents. */
    public record Change(String path, Optional<String> original, String proposed) {
        @Override
        public String toString() {
            return "Change[" + path + "]";
        }
    }

    /** Immutable comparison, bound to the working copy that produced it. */
    public final class Review {
        private final List<Change> changes;
        private final List<String> conflicts;

        private Review(List<Change> changes, List<String> conflicts) {
            this.changes = List.copyOf(changes);
            this.conflicts = List.copyOf(conflicts);
        }

        /** Proposed UTF-8 text and the originals reviewed before the task began. */
        public List<Change> changes() {
            return changes;
        }

        /** Changed inputs or manifest, plus proposed additions already present in the paper. */
        public List<String> conflicts() {
            return conflicts;
        }

        private boolean belongsTo(PaperStaging staging) {
            return staging == PaperStaging.this;
        }
    }

    /**
     * Copy only the selected, already anonymized text. Map keys are paper-relative paths with forward
     * slashes. Values must match the complete UTF-8 file, including line endings. Maximum 32 files,
     * 512 KiB each and 4 MiB altogether. Both root directories must already exist and be disjoint.
     * Supported paths are manuscript/{main,supplement}.tex, research/{problem,claims}.md,
     * lean/{Main,Proof,LemmaN}.lean, experiments/{main,check,experimentN}.{py,cpp} with 1–4 digits for N.
     */
    public static PaperStaging prepare(Path paperRoot, Path privateTempRoot, Map<String, String> approvedInputs)
            throws IOException {
        Path paper = StagingFiles.directory(paperRoot);
        Path parent = StagingFiles.directory(privateTempRoot);
        if (paper.startsWith(parent) || parent.startsWith(paper)) {
            throw new IOException("请将工作副本和论文放在互不包含的目录");
        }
        if (approvedInputs.isEmpty() || approvedInputs.size() > StagingFiles.MAX_FILES) {
            throw new IOException("请明确选择 1 至 32 个匿名源文件");
        }
        byte[] digest = StagingFiles.manifestDigest(paper);
        var inputs = Map.copyOf(approvedInputs);
        var reader = new StagingFiles();
        for (var entry : inputs.entrySet()) {
            if (!reader.matches(StagingFiles.resolve(paper, entry.getKey()), entry.getValue())) {
                throw new IOException("授权后的原稿已变更，请重新核对");
            }
        }
        Path copy = Files.createTempDirectory(parent, "review-");
        for (var entry : inputs.entrySet()) {
            Path file = StagingFiles.resolve(copy, entry.getKey());
            Files.createDirectories(file.getParent());
            StagingFiles.checkFolder(file.getParent());
            Files.writeString(file, entry.getValue(), CREATE_NEW, NOFOLLOW_LINKS);
        }
        return new PaperStaging(paper, copy, inputs, digest);
    }

    /** The private copy. Never grant a tool access to the source paper or the parent of this path. */
    public Path directory() {
        return directory;
    }

    /** Compare against the approved input. Reject unsafe outputs and deletion requests. */
    public Review review() throws IOException {
        StagingFiles.directory(paper);
        StagingFiles.directory(directory);
        var proposed = new TreeMap<String, String>();
        var reader = new StagingFiles();
        try (var folders = Files.newDirectoryStream(directory)) {
            for (Path folder : folders) {
                StagingFiles.checkFolder(folder);
                try (var files = Files.newDirectoryStream(folder)) {
                    for (Path file : files) {
                        String path = folder.getFileName() + "/" + file.getFileName();
                        proposed.put(path, reader.read(StagingFiles.resolve(directory, path)));
                    }
                }
            }
        }
        if (!proposed.keySet().containsAll(original.keySet())) {
            throw new IOException("提议删除了已授权的输入，保留原稿等待核对");
        }
        var changes = new ArrayList<Change>();
        var conflicts = new ArrayList<String>();
        if (!Arrays.equals(manifestDigest, StagingFiles.manifestDigest(paper))) {
            conflicts.add("paper.json");
        }
        var baseline = new StagingFiles();
        for (var entry : proposed.entrySet()) {
            String relative = entry.getKey();
            String previous = original.get(relative);
            Path source = StagingFiles.resolve(paper, relative);
            if (previous == null) {
                if (!Files.notExists(source.getParent(), NOFOLLOW_LINKS)) {
                    StagingFiles.checkFolder(source.getParent());
                }
                if (!Files.notExists(source, NOFOLLOW_LINKS)) {
                    conflicts.add(relative);
                }
            } else if (!baseline.matches(source, previous)) {
                conflicts.add(relative);
            }
            if (!entry.getValue().equals(previous)) {
                changes.add(new Change(relative, Optional.ofNullable(previous), entry.getValue()));
            }
        }
        return new Review(changes, conflicts);
    }

    /**
     * Revalidate both sides against a previously reviewed proposal. Returns immutable text only.
     * A caller saving accepted changes must hold the paper writer lock and recheck its own write preconditions.
     */
    public List<Change> verifiedChanges(Review approved) throws IOException {
        if (!approved.belongsTo(this) || !approved.conflicts.isEmpty()) {
            throw new IOException("工作副本不匹配或原稿存在冲突");
        }
        var current = review();
        if (!current.conflicts.isEmpty() || !current.changes.equals(approved.changes)) {
            throw new IOException("核对后文件发生变化，请保留双方并重新审阅");
        }
        return current.changes;
    }
}
