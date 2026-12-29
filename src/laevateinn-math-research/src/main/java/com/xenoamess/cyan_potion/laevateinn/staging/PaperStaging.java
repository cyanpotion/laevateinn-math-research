package com.xenoamess.cyan_potion.laevateinn.staging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/**
 * Prepares and compares one anonymous working copy. No paper content is executed or written back.
 * A trusted caller must supply anonymized, approved text and a private parent directory. Keep
 * writers stopped during preparation and review. OS isolation and separate authorization are
 * required for tool execution. Retain the copy until conflicts have been resolved. Close the
 * staging area after acceptance, rejection or cancellation once all tool processes have stopped.
 */
public final class PaperStaging implements AutoCloseable {
    private final StagingFiles.Root paper;
    private final StagingFiles.Root copy;
    private final Map<Path, StagingFiles.Root> copiedFolders = new HashMap<>();
    private final Map<String, StagingFiles.Draft> unselectedManuscripts;
    private final Map<String, String> original;
    private final byte[] manifestDigest;
    private enum State { OPEN, DISCARDING, CLOSED }
    private State state = State.OPEN;

    private PaperStaging(StagingFiles.Root paper, StagingFiles.Root copy, Map<String, String> original,
                         byte[] manifestDigest, Map<String, StagingFiles.Draft> unselectedManuscripts) {
        this.manifestDigest = manifestDigest;
        this.paper = paper;
        this.copy = copy;
        this.original = original;
        this.unselectedManuscripts = unselectedManuscripts;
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
     * slashes. Values must match the complete UTF-8 file, including line endings.
     * Both root directories must already exist and be disjoint.
     * The private temporary directory must also be outside other papers.
     * Supported paths are manuscript/{main,supplement,chapterN}.tex, manuscript/references.bib,
     * research/{problem,claims}.md,
     * lean/{Main,Proof,LemmaN}.lean, experiments/{main,check,experimentN}.{py,cpp} with ASCII digits for N.
     */
    public static PaperStaging prepare(Path paperRoot, Path privateTempRoot, Map<String, String> approvedInputs)
            throws IOException {
        var paper = StagingFiles.directory(paperRoot);
        var parent = StagingFiles.directory(privateTempRoot);
        if (paper.path().startsWith(parent.path()) || parent.path().startsWith(paper.path())) {
            throw new IOException("请将工作副本和论文放在互不包含的目录");
        }
        // A sibling paper's private scratch directory is disjoint too. Only probe markers on
        // the path to the temporary directory, stopping before the shared ancestor.
        for (Path dir = parent.path(); dir != null && !paper.path().startsWith(dir); dir = dir.getParent()) {
            StagingFiles.checkOutsidePaper(dir);
        }
        if (approvedInputs.isEmpty()) throw new IOException("请明确选择至少一个匿名源文件");
        byte[] digest = StagingFiles.manifestDigest(paper.path());
        var inputs = Map.copyOf(approvedInputs);
        var unselected = StagingFiles.unselectedManuscripts(paper.path(), inputs.keySet());
        var reader = new StagingFiles();
        for (var entry : inputs.entrySet()) {
            Path source = StagingFiles.resolve(paper.path(), entry.getKey());
            StagingFiles.checkText(entry.getValue());
            if (!reader.matches(source, entry.getValue())) {
                throw new IOException("授权后的原稿已变更，请重新核对");
            }
        }
        reader.verify();
        paper.verify();
        parent.verify();
        reader.checkSpace(parent.path());
        var copy = StagingFiles.directory(Files.createTempDirectory(parent.path(), "review-"));
        var staging = new PaperStaging(paper, copy, inputs, digest, unselected);
        try {
            for (var entry : inputs.entrySet()) {
                copy.verify();
                Path file = StagingFiles.resolve(copy.path(), entry.getKey());
                Path folder = file.getParent();
                var prepared = staging.copiedFolders.get(folder);
                if (prepared == null) {
                    Files.createDirectory(folder);
                    staging.copiedFolders.put(folder, StagingFiles.directory(folder));
                } else {
                    prepared.verify();
                }
                StagingFiles.checkFolder(folder);
                try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, CREATE_NEW, NOFOLLOW_LINKS)) {
                    writer.write(entry.getValue());
                }
            }
            staging.verifyCopy();
            return staging;
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            try {
                staging.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            if (failure instanceof OutOfMemoryError) throw new IOException("内存不足，无法创建研究副本", failure);
            throw failure;
        }
    }

    /** The private copy. Never grant a tool access to the source paper or the parent of this path. */
    public Path directory() {
        return copy.path();
    }

    // Editors may replace files when saving. A replacement of a whole prepared directory
    // can bring in a different paper and must never be accepted or discarded.
    private void verifyCopy() throws IOException {
        copy.verify();
        for (var folder : copiedFolders.values()) {
            if (!Files.notExists(folder.path(), NOFOLLOW_LINKS)) folder.verify();
        }
    }

    /** Compare against the approved input. Reject unsafe outputs and deletion requests. */
    public synchronized Review review() throws IOException {
        if (state != State.OPEN) throw new IOException("工作副本已停用，不能继续核对或接受修改");
        try {
            return compare();
        } catch (OutOfMemoryError exhausted) {
            throw new IOException("内存不足，无法完整保留研究副本的修改", exhausted);
        }
    }

    private Review compare() throws IOException {
        paper.verify();
        verifyCopy();
        var proposed = new TreeSet<String>();
        var reader = new StagingFiles();
        try (var folders = Files.newDirectoryStream(copy.path())) {
            for (Path folder : folders) {
                reader.folder(folder);
                try (var files = Files.newDirectoryStream(folder)) {
                    for (Path file : files) {
                        String path = folder.getFileName() + "/" + file.getFileName();
                        StagingFiles.resolve(copy.path(), path);
                        if (!proposed.add(path)) throw new IOException("副本文件重名");
                    }
                }
            }
        }
        if (!proposed.containsAll(original.keySet())) {
            throw new IOException("提议删除了已授权的输入，保留原稿等待核对");
        }
        var changes = new ArrayList<Change>();
        var conflicts = new TreeSet<String>();
        var baseline = new StagingFiles();
        for (String relative : proposed) {
            String previous = original.get(relative);
            String proposal = reader.read(StagingFiles.resolve(copy.path(), relative), previous);
            Path source = StagingFiles.resolve(paper.path(), relative);
            if (previous == null) {
                if (!Files.notExists(source.getParent(), NOFOLLOW_LINKS)) {
                    baseline.folder(source.getParent());
                }
                if (!Files.notExists(source, NOFOLLOW_LINKS)) {
                    conflicts.add(relative);
                }
            } else if (!baseline.matches(source, previous)) {
                conflicts.add(relative);
            }
            if (!proposal.equals(previous)) {
                changes.add(new Change(relative, Optional.ofNullable(previous), proposal));
            }
        }
        reader.verify();
        baseline.verify();
        // Compare both key sets. A local deletion while the agent writes must not turn
        // a previously unapproved chapter into an apparently new file.
        var current = StagingFiles.unselectedManuscripts(paper.path(), original.keySet());
        for (String path : unselectedManuscripts.keySet()) {
            if (!Objects.equals(unselectedManuscripts.get(path), current.get(path))) conflicts.add(path);
        }
        for (String path : current.keySet()) {
            if (!unselectedManuscripts.containsKey(path)) conflicts.add(path);
        }
        var orderedConflicts = new ArrayList<>(conflicts);
        if (!Arrays.equals(manifestDigest, StagingFiles.manifestDigest(paper.path()))) {
            orderedConflicts.addFirst("paper.json");
        }
        paper.verify();
        verifyCopy();
        return new Review(changes, orderedConflicts);
    }

    /**
     * Revalidate both sides against a previously reviewed proposal. Returns immutable text only.
     * Unselected manuscript files are compared by identity, size and modification time only.
     * A caller saving accepted changes must hold the paper writer lock across revalidation and saving,
     * and independently verify the current manuscript digest under that lock.
     */
    public synchronized List<Change> verifiedChanges(Review approved) throws IOException {
        if (!approved.belongsTo(this) || !approved.conflicts.isEmpty()) {
            throw new IOException("工作副本不匹配或原稿存在冲突");
        }
        var current = review();
        if (!current.conflicts.isEmpty() || !current.changes.equals(approved.changes)) {
            throw new IOException("核对后文件发生变化，请保留双方并重新审阅");
        }
        return current.changes;
    }

    /**
     * Discard this private copy only. Never follow links or clean a replacement directory.
     * All approvals expire immediately, even when cleanup fails. Cleanup may be retried after
     * stopping writers and resolving the reported obstacle.
     */
    @Override
    public synchronized void close() throws IOException {
        if (state == State.CLOSED) return;
        state = State.DISCARDING;
        paper.verify();
        verifyCopy();
        // The default walker does not follow symbolic links. Also check for Windows junctions
        // before visiting their children. Delete link entries only, never their targets.
        Files.walkFileTree(copy.path(), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                copy.verify();
                if (StagingFiles.isLink(dir, attributes)) {
                    Files.delete(dir);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                StagingFiles.directory(dir);
                StagingFiles.checkOutsidePaper(dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                copy.verify();
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                copy.verify();
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
        state = State.CLOSED;
    }
}
