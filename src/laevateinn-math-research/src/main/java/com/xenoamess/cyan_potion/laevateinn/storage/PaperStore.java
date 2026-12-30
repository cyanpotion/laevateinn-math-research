package com.xenoamess.cyan_potion.laevateinn.storage;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/** A directory of independent local papers. Browsing works without Git or a writable collection. */
public final class PaperStore {
    private static final String METADATA = "paper.json";
    private static final String PENDING = ".local/save-pending.json";
    private static final String PENDING_EVIDENCE = ".local/evidence-pending.json";
    private static final String PRIOR_EVIDENCE = ".local/evidence-prior";
    private record PriorEvidence(String relative, String sha256) { }
    private static final int MAX_METADATA_SIZE = 8 * 1024 * 1024;
    private static final int MAX_BUILD_BYTES = 64 * 1024;
    private static final String BUILD = "build.json";
    private static final String TEX = "manuscript/main.tex";
    private static final String PDF = "manuscript/main.pdf";
    private static final String HISTORY = "research/legacy";
    static final String HISTORY_INDEX = HISTORY + "/history.json";
    private static final String WORKFLOW = "research/workflow/state.json";
    // Keep these as exact producer paths. Other evidence can include arbitrary attachments.
    private static final Pattern DELIVERY = Pattern.compile(
            "editions/v(?:00[1-9]|0[1-9][0-9]|[1-9][0-9]{2,})/(?:main\\.(?:tex|pdf)|build\\.json)"
                    + "|research/opening/attempt-[1-9][0-9]*-(?:partial|prior)\\.txt"
                    + "|research/journal/(?:attempt-[1-9][0-9]*-draft\\.json|first-choice\\.json|search-sources\\.md)"
                    + "|research/optimization/round-[1-9][0-9]*(?:\\.json|-sources\\.md)"
                    + "|research/(?:claims|proofs/(?:[0-9a-f]{64}|candidates/v[1-9][0-9]*))\\.json"
                    + "|lean/(?:(?:Challenge|Solution)\\.lean|comparator\\.json)"
                    + "|research/reviews/auto-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.json"
                    + "|references/audit-[0-9a-f]{64}\\.json");
    private static final List<String> BASELINE = List.of(".gitignore", METADATA, "manuscript", "editions", WORKFLOW, HISTORY);
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final Pattern RESERVED = Pattern.compile("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?");
    private final Path collection;

    /** A snapshot of the shelf entry. The directory can be renamed without changing the ID. */
    public record Paper(String id, String title, Path directory, List<Version> versions) {
        public Paper {
            versions = List.copyOf(versions);
        }
    }

    /** Archived version, with an empty PDF when none was saved or the file is missing. */
    public record Version(int number, Path source, Optional<Path> pdf) {}

    /** Local comparison inputs. Only the workflow record and the latest archived source are included. */
    public record ShelfItem(String id, String title, Optional<byte[]> workflow, Optional<String> source,
                            boolean incomplete) {}

    private record Manifest(int schema, @JsonProperty("paper_id") String id, String title, List<Edition> versions) {}
    private record Edition(int number, String created, String sourceSha256, String pdfSha256,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String buildSha256) {
        String folder() {
            return String.format(Locale.ROOT, "editions/v%03d", number);
        }

        Path source(Path root) throws IOException {
            return inside(root, folder() + "/main.tex");
        }
    }

    /** Select a collection. The directory is created lazily when a first paper is opened for writing. */
    public PaperStore(Path collection) {
        this.collection = collection.toAbsolutePath().normalize();
    }

    /** Start a new paper, or reopen the existing identity without changing its title or history. */
    public Paper create(String id, String title) throws IOException {
        return create(id, title, true);
    }

    /** Never adopt an existing workspace, even after a failed profile link or a directory rename. */
    public Paper createNew(String id, String title) throws IOException {
        return create(id, title, false);
    }

    private Paper create(String id, String title, boolean reopen) throws IOException {
        validateId(id);
        if (title == null || title.isBlank()) {
            throw new IOException("请填写论文题名");
        }
        Files.createDirectories(collection);
        var existing = find(id);
        if (existing.isPresent()) {
            if (!reopen) throw new IOException("本集合中已有同编号论文，请重新核对");
            return existing.get();
        }
        Path shelf = collection.toRealPath();
        Path destination = shelf.resolve("paper-" + id);
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("已有未识别的同名目录，请先核对 " + destination);
        }
        // A missing Git installation or interrupted init must not occupy the permanent path.
        Path root = Files.createTempDirectory(shelf, ".creating-");
        var git = new PaperGit(root);
        git.init();
        Files.writeString(root.resolve(".gitignore"), "/private/\n/.local/\n", StandardOpenOption.CREATE_NEW);
        Files.write(root.resolve(METADATA), encode(new Manifest(1, id, title, List.of())), StandardOpenOption.CREATE_NEW);
        git.commit("Open research workspace", List.of(".gitignore", METADATA));
        Files.move(root, destination);
        return new Paper(id, title, destination, List.of());
    }

    /** Source is absent for a PDF-only migration. No source text belongs in diagnostics. */
    public record Legacy(String fingerprint, Optional<String> source) {
        @Override public String toString() { return "Legacy[source=" + source.isPresent() + "]"; }
    }

    /**
     * Freeze one reviewed project in a new local repository before making any of it visible.
     * Only the ordinary main manuscript and PDF occupy active file names. Old records stay inert.
     */
    public Paper importLegacy(String id, LegacyCopy.Material material, byte[] workflow) throws IOException {
        validateId(id);
        material.checkTarget(collection);
        String title = material.title();
        byte[] source = material.source().orElse("").getBytes(StandardCharsets.UTF_8);
        byte[] pdf = material.pdf().orElse(null);
        if (title == null || title.isBlank() || source.length == 0 && pdf == null) {
            throw new IOException("旧项目缺少题名、主稿或可读 PDF");
        }
        Files.createDirectories(collection);
        Path shelf = collection.toRealPath();
        Path destination = shelf.resolve("paper-" + id);
        if (find(id).isPresent() || !Files.notExists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("旧项目目标已存在，请核对现有存档");
        }
        // Resume reviewed files only. A previous attempt's Git directory, hooks and index are
        // never used to create a repository, even when the copy itself can be continued.
        Path pending = inside(shelf, ".creating-legacy-" + id);
        if (Files.notExists(pending, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(pending);
        Object copyKey = RecoveryFiles.fileKey(pending);
        material.copyTo(pending);
        Path root = Files.createTempDirectory(shelf, ".creating-");
        Object key = RecoveryFiles.fileKey(root);
        Path history = root.resolve(HISTORY);
        try {
            var edition = new Edition(1, Instant.now().toString(), digest(source), pdf == null ? null : digest(pdf), null);
            var manifest = new Manifest(1, id, title, List.of(edition));
            Files.createDirectories(root.resolve(TEX).getParent());
            Files.createDirectories(root.resolve(edition.folder()));
            Files.createDirectories(root.resolve(WORKFLOW).getParent());
            Files.write(root.resolve(WORKFLOW), workflow, StandardOpenOption.CREATE_NEW);
            Files.write(root.resolve(TEX), source, StandardOpenOption.CREATE_NEW);
            Files.write(edition.source(root), source, StandardOpenOption.CREATE_NEW);
            if (pdf != null) {
                Files.write(root.resolve(PDF), pdf, StandardOpenOption.CREATE_NEW);
                Files.write(root.resolve(edition.folder() + "/main.pdf"), pdf, StandardOpenOption.CREATE_NEW);
            }
            Files.write(root.resolve(METADATA), encode(manifest), StandardOpenOption.CREATE_NEW);
            Files.writeString(root.resolve(".gitignore"), "/private/\n/.local/\n", StandardOpenOption.CREATE_NEW);
            var git = new PaperGit(root);
            git.init();
            if (!copyKey.equals(RecoveryFiles.fileKey(pending))) throw new IOException("历史副本已变化");
            Files.move(pending, history);
            git.commit("Import read-only historical project", BASELINE);
            var archive = verifyLegacy(root, id, workflow, true);
            if (!material.fingerprint().equals(archive.fingerprint()) || !key.equals(RecoveryFiles.fileKey(root))
                    || !shelf.equals(collection.toRealPath())) {
                throw new IOException("旧项目材料或目标已发生变化");
            }
            if (Thread.currentThread().isInterrupted()) throw new IOException("本次导入已取消");
            // A same-directory move, without REPLACE_EXISTING, cannot adopt another window's paper.
            Files.move(root, destination);
            return describe(destination, manifest);
        } catch (IOException | RuntimeException failed) {
            try {
                if (Files.exists(root, LinkOption.NOFOLLOW_LINKS) && root.getParent().equals(shelf)
                        && root.equals(root.toRealPath()) && key.equals(RecoveryFiles.fileKey(root))) {
                    if (!Files.notExists(history, LinkOption.NOFOLLOW_LINKS)) {
                        if (!copyKey.equals(RecoveryFiles.fileKey(history))) throw new IOException("历史副本已变化");
                        Files.move(history, pending);
                    }
                    try (var paths = Files.walk(root)) {
                        for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                            Files.delete(inside(root, root.relativize(path).toString()));
                        }
                    }
                }
            } catch (IOException | RuntimeException cleanup) {
                failed.addSuppressed(cleanup);
            }
            throw failed;
        }
    }

    /**
     * Reopen the baseline without its old workspace. A duplicate check also requires a clean local
     * commit and rejects unrelated projects occupying the requested ID. Reading alone never runs Git.
     */
    public Optional<Legacy> readLegacy(String id, byte[] workflow, boolean duplicateCheck) throws IOException {
        var paper = find(id);
        if (paper.isEmpty()) {
            if (duplicateCheck && !Files.notExists(collection.resolve("paper-" + id), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("该旧项目的目录已存在，但清单不可读");
            }
            return Optional.empty();
        }
        Path root = paper.get().directory();
        if (!duplicateCheck && Files.notExists(inside(root, HISTORY_INDEX), LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        return Optional.of(verifyLegacy(root, id, workflow, duplicateCheck));
    }

    private static Legacy verifyLegacy(Path root, String id, byte[] workflow, boolean checkCommit) throws IOException {
        requirePublished(root);
        var manifest = metadata(root, id);
        if (manifest.versions.size() != 1 || manifest.versions.getFirst().buildSha256 != null
                || !Files.notExists(inside(root, PENDING_EVIDENCE), LinkOption.NOFOLLOW_LINKS)
                || !JSON.readTree(workflow).equals(JSON.readTree(RecoveryFiles.read(inside(root, WORKFLOW), 4096)))) {
            throw new IOException("旧项目的只读记录与归档不一致");
        }
        var edition = manifest.versions.getFirst();
        String source = decode(verified(readBounded(edition.source(root), 4 * 1024 * 1024), edition.sourceSha256));
        verifyFile(inside(root, TEX), edition.sourceSha256);
        Path archived = inside(root, edition.folder() + "/main.pdf");
        byte[] pdf = null;
        if (edition.pdfSha256 != null) {
            pdf = verified(readBounded(archived, 32 * 1024 * 1024), edition.pdfSha256);
            verifyFile(inside(root, PDF), edition.pdfSha256);
        } else if (!Files.notExists(archived) || !Files.notExists(inside(root, PDF))) {
            throw new IOException("旧项目出现未登记的 PDF");
        }
        String text = source.isEmpty() ? null : source;
        String fingerprint = LegacyCopy.verify(inside(root, HISTORY), manifest.title, text, pdf);
        if (checkCommit) new PaperGit(root).checkClean(BASELINE);
        return new Legacy(fingerprint, Optional.ofNullable(text));
    }

    /** Scan recognized copies in directory order. Unrelated and damaged entries do not hide other books. */
    public List<Paper> list() throws IOException {
        return scan(null, Integer.MAX_VALUE, PaperStore::describe);
    }

    /** The paper snapshot may be retained. Manuscript reads are valid only inside the projection. */
    public static final class WorkflowSource {
        private final Paper paper;
        private volatile CheckedSource source;

        private WorkflowSource(CheckedSource source) {
            this.paper = source.paper;
            this.source = source;
        }

        public Paper paper() { return paper; }

        private CheckedSource current() throws IOException {
            var entry = source;
            if (entry == null) throw new IOException("本次书架读取已结束，请重新核对");
            entry.checkDirectory();
            return entry;
        }

        /** Verify and decode only the latest registered edition. */
        public String archived() throws IOException {
            return readVersion(paper.directory, current().manifest, paper.versions.size(), Integer.MAX_VALUE - 8);
        }

        /** Read the editable draft under the same reservation checks as an individual read. */
        public String draft() throws IOException {
            current();
            return readDraft(paper);
        }
    }

    /** Project a single checkpoint without retaining every paper's workflow. Results are provisional until rechecked. */
    @FunctionalInterface
    public interface WorkflowReader<T> {
        T read(WorkflowSource source, Optional<byte[]> workflow) throws IOException;
    }

    /** Directory order, counting every unavailable copy even when several share an ID. */
    public record WorkflowBatch<T>(List<T> readable, List<String> unavailable) {
        public WorkflowBatch {
            readable = List.copyOf(readable);
            unavailable = List.copyOf(unavailable);
        }

        @Override public String toString() {
            return "WorkflowBatch[readable=" + readable.size() + ", unavailable=" + unavailable.size() + "]";
        }
    }

    private record CheckedSource(Paper paper, Manifest manifest, Object directoryKey) {
        private void checkDirectory() throws IOException {
            if (!directoryKey.equals(RecoveryFiles.fileKey(paper.directory))) throw new IOException("论文目录已变化");
        }

        Optional<byte[]> workflow() throws IOException {
            checkDirectory();
            return readEvidence(paper.directory, WORKFLOW, Integer.MAX_VALUE - 8);
        }

        <T> T project(WorkflowReader<T> reader, Optional<byte[]> workflow) throws IOException {
            var view = new WorkflowSource(this);
            try {
                return reader.read(view, workflow);
            } finally {
                view.source = null;
            }
        }
    }

    private static CheckedSource workflowSource(Path root, Manifest manifest) {
        try {
            return new CheckedSource(describe(root, manifest), manifest, RecoveryFiles.fileKey(root));
        } catch (IOException unavailable) {
            // A recognized but unverified copy must still block another copy with the same ID.
            return new CheckedSource(null, manifest, null);
        }
    }

    private List<CheckedSource> workflowSources() throws IOException {
        return scan(null, Integer.MAX_VALUE, PaperStore::workflowSource, true);
    }

    private CheckedSource uniqueSource(String id) throws IOException {
        checkInterrupted();
        var matches = scan(id, 2, PaperStore::workflowSource, true);
        checkInterrupted();
        if (matches.size() > 1) throw new IOException("存在同一论文的多个副本，请先选择唯一的工作副本");
        if (matches.isEmpty() || matches.getFirst().directoryKey == null) throw new IOException("找不到可读取的论文 " + id);
        return matches.getFirst();
    }

    /** Read one paper and its checkpoint together. A changed or newly ambiguous copy invalidates the result. */
    public <T> T readWorkflow(String id, WorkflowReader<T> reader) throws IOException {
        validateId(id);
        var entry = uniqueSource(id);
        var workflow = entry.workflow();
        var checkpoint = workflow.map(PaperStore::digest);
        T result = entry.project(reader, workflow);
        if (!entry.equals(uniqueSource(id)) || !checkpoint.equals(entry.workflow().map(PaperStore::digest))) {
            throw new IOException("稿件或研究记录已变更，请重新核对。");
        }
        checkInterrupted();
        return result;
    }

    private static HashMap<String, CheckedSource> uniqueSources(List<CheckedSource> entries) {
        var unique = new HashMap<String, CheckedSource>();
        for (var entry : entries) {
            String id = entry.manifest.id;
            unique.put(id, unique.containsKey(id) ? null : entry);
        }
        return unique;
    }

    /**
     * Two collection scans per refresh, independent of the number of papers. Use a side-effect-free reader:
     * a changed directory, manifest, visible checkpoint or newly ambiguous ID invalidates its result.
     */
    public <T> WorkflowBatch<T> readWorkflows(WorkflowReader<T> reader) throws IOException {
        checkInterrupted();
        var entries = workflowSources();
        var unique = uniqueSources(entries);
        record Projection<T>(Optional<String> checkpoint, T value) {}
        var values = new HashMap<String, Projection<T>>();
        for (var entry : entries) {
            checkInterrupted();
            String id = entry.manifest.id;
            if (entry.directoryKey == null || unique.get(id) == null) continue;
            try {
                var workflow = entry.workflow();
                values.put(id, new Projection<>(workflow.map(PaperStore::digest), entry.project(reader, workflow)));
            } catch (InterruptedIOException cancelled) {
                throw cancelled;
            } catch (IOException unavailable) {
                // One unreadable checkpoint does not hide other papers.
            }
        }
        checkInterrupted();
        var current = uniqueSources(workflowSources());
        var readable = new ArrayList<T>();
        var unavailable = new ArrayList<String>();
        for (var entry : entries) {
            checkInterrupted();
            String id = entry.manifest.id;
            var result = values.get(id);
            if (result != null && entry.equals(current.get(id))) {
                try {
                    if (result.checkpoint().equals(entry.workflow().map(PaperStore::digest))) {
                        readable.add(result.value());
                        continue;
                    }
                } catch (InterruptedIOException cancelled) {
                    throw cancelled;
                } catch (IOException unavailableNow) {
                    // The workflow or its reservation could have changed during the refresh.
                }
            }
            unavailable.add(id);
        }
        checkInterrupted();
        return new WorkflowBatch<>(readable, unavailable);
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    /** One local topic comparison pass. Enumerating the entries does not touch manuscripts, PDFs or Git. */
    public List<TopicArchive> topicArchives() throws IOException {
        return scan(null, Integer.MAX_VALUE, TopicArchive::new);
    }

    /** Read-only duplicate scan for a new identity. A damaged default destination is occupied too. */
    public List<TopicArchive> topicArchivesForNewPaper(String id) throws IOException {
        validateId(id);
        var papers = topicArchives();
        if (!newPaperPathAvailable(id) || papers.stream().anyMatch(paper -> paper.id().equals(id))) {
            throw new IOException("本集合中已有同编号论文或目录，请重新核对");
        }
        return papers;
    }

    /** A batch preview checks registered IDs separately, once per collection scan. */
    public boolean newPaperPathAvailable(String id) throws IOException {
        validateId(id);
        return Files.notExists(collection.resolve("paper-" + id), LinkOption.NOFOLLOW_LINKS);
    }

    /** Read complete comparison inputs from registered editions and known evidence paths only. */
    public static final class TopicArchive {
        private final Path root;
        private final Manifest manifest;

        private TopicArchive(Path root, Manifest manifest) {
            this.root = root;
            this.manifest = manifest;
        }

        public String id() { return manifest.id; }
        public String title() { return manifest.title; }
        public int versions() { return manifest.versions.size(); }
        public String sourceDigest(int edition) throws IOException {
            return registered(manifest, edition).sourceSha256;
        }

        public String source(int edition) throws IOException {
            return readVersion(root, manifest, edition, Integer.MAX_VALUE - 8);
        }

        public Optional<byte[]> workflow() throws IOException {
            return readEvidence(root, WORKFLOW, Integer.MAX_VALUE - 8);
        }

        public Optional<byte[]> goal(String location) throws IOException {
            if (!location.matches("research/opening/goal-[a-f0-9]{64}\\.txt")) throw new IOException("衍生目标路径无效");
            return readEvidence(root, location, Integer.MAX_VALUE - 8);
        }
    }

    @FunctionalInterface
    private interface ShelfReader<T> {
        T read(Path root, Manifest manifest) throws IOException;
    }

    private <T> List<T> scan(String id, int limit, ShelfReader<T> reader) throws IOException {
        return scan(id, limit, reader, false);
    }

    private <T> List<T> scan(String id, int limit, ShelfReader<T> reader, boolean cancellable) throws IOException {
        if (limit < 0) throw new IOException("书架读取篇数不能为负数");
        if (limit == 0 || Files.notExists(collection)) {
            return List.of();
        }
        Path shelf = collection.toRealPath();
        var papers = new ArrayList<T>();
        try (var entries = Files.list(shelf)) {
            for (Path entry : entries.sorted().toList()) {
                if (cancellable) checkInterrupted();
                try {
                    String name = entry.getFileName().toString();
                    if (name.startsWith(".creating-")) {
                        continue;
                    }
                    Path root = inside(shelf, name);
                    if (Files.isDirectory(root) && Files.isRegularFile(root.resolve(METADATA), LinkOption.NOFOLLOW_LINKS)) {
                        Manifest manifest = metadata(root);
                        if (id == null || id.equals(manifest.id)) {
                            papers.add(reader.read(root, manifest));
                            if (papers.size() == limit) break;
                        }
                    }
                } catch (IOException damagedEntry) {
                    // Keep the directory untouched, including partial snapshots and newer formats.
                }
            }
        }
        return List.copyOf(papers);
    }

    /** Locate by permanent ID. Multiple copies require explicit disambiguation outside the store. */
    public Paper open(String id) throws IOException {
        return find(id).orElseThrow(() -> new IOException("找不到可读取的论文 " + id));
    }

    /** A renamed copy or an unreadable default destination still precludes a new opening. */
    public boolean exists(String id) throws IOException {
        validateId(id);
        return !Files.notExists(collection.resolve("paper-" + id), LinkOption.NOFOLLOW_LINKS)
                || find(id).isPresent();
    }

    private Optional<Paper> find(String id) throws IOException {
        validateId(id);
        var matches = scan(id, 2, PaperStore::describe);
        if (matches.size() > 1) {
            throw new IOException("存在同一论文的多个副本，请先选择唯一的工作副本");
        }
        return matches.stream().findFirst();
    }

    /** Append to the edition current at call time. Editors should pass their original version count. */
    public Paper saveDraft(String id, String latex, byte[] pdf) throws IOException {
        return saveDraft(id, open(id).versions().size(), latex, pdf);
    }

    /**
     * Append only if the number of editions still matches the editor's snapshot (zero for a first draft).
     * A null PDF marks a source-only edition. A stale save fails without altering files or Git history.
     */
    public Paper saveDraft(String id, int expectedVersions, String latex, byte[] pdf) throws IOException {
        return saveDraft(id, expectedVersions, latex, pdf, null);
    }

    /**
     * Archive a local build record together with the exact source and PDF in one Git commit.
     * A null record keeps the original layout for notes, PDF imports and source-only drafts.
     * The caller supplies the build-specific fields. The store checks the JSON container and byte limits.
     */
    public Paper saveDraft(String id, int expectedVersions, String latex, byte[] pdf, byte[] buildRecord)
            throws IOException {
        if (buildRecord != null && (pdf == null || pdf.length == 0 || buildRecord.length > MAX_BUILD_BYTES)) {
            throw new IOException("构建记录需要同版 PDF，且记录应在 64 KiB 以内");
        }
        byte[] build = buildRecord == null ? null : checkedBuild(buildRecord.clone());
        byte[] previewBytes = build == null ? pdf : pdf.clone();
        byte[] source = latex.getBytes(StandardCharsets.UTF_8);
        return write(id, (root, git, manifest) -> {
            // Compare the freshly loaded manifest while holding the cross-process paper lock.
            if (expectedVersions != manifest.versions.size()) {
                throw new IOException("稿件版本已变化，请重新载入并核对修改");
            }
            var edition = new Edition(manifest.versions.size() + 1, Instant.now().toString(),
                    digest(source), previewBytes == null ? null : digest(previewBytes), build == null ? null : digest(build));
            Path destination = inside(root, edition.folder());
            if (Files.exists(destination)) {
                throw new IOException("稿件目录已存在，请先核对未登记的文件 " + destination);
            }
            var paths = new ArrayList<>(List.of(METADATA, TEX, edition.folder() + "/main.tex"));
            if (previewBytes != null) {
                paths.add(PDF);
                paths.add(edition.folder() + "/main.pdf");
            }
            if (build != null) paths.add(edition.folder() + "/" + BUILD);
            Path main = inside(root, TEX);
            Path preview = inside(root, PDF);
            var versions = new ArrayList<>(manifest.versions);
            versions.add(edition);
            var updated = new Manifest(1, id, manifest.title, versions);
            byte[] encoded = encode(updated);
            git.checkClean(paths);

            Path snapshot = Files.createTempDirectory(root.resolve(".local"), "edition-");
            Files.write(snapshot.resolve("main.tex"), source, StandardOpenOption.CREATE_NEW);
            if (previewBytes != null) {
                Files.write(snapshot.resolve("main.pdf"), previewBytes, StandardOpenOption.CREATE_NEW);
            }
            if (build != null) Files.write(snapshot.resolve(BUILD), build, StandardOpenOption.CREATE_NEW);
            // A Git assume-unchanged flag can conceal a modified working copy from status.
            if (!manifest.versions.isEmpty()) {
                verifyFile(main, manifest.versions.getLast().sourceSha256);
            }
            Files.createDirectories(destination.getParent());
            // Readers cannot use Git or a writable lock file. Preserve the visible manifest before
            // changing any of the files, including the working copy. A crash leaves it in place.
            Path pending = inside(root, PENDING);
            // Recovery compares the previous Git blob byte for byte, including its line endings.
            byte[] previous = readBounded(inside(root, METADATA), MAX_METADATA_SIZE);
            if (!manifest.equals(parseManifest(previous))) {
                throw new IOException("稿件清单已变化，请重新载入并核对修改");
            }
            replace(root, pending, previous);
            Files.move(snapshot, destination);
            replace(root, main, source);
            if (previewBytes != null) {
                replace(root, preview, previewBytes);
            }
            replace(root, root.resolve(METADATA), encoded);
            git.commit("Archive draft " + edition.number, paths);
            Files.delete(pending);
            return describe(root, updated);
        });
    }

    /** Read editable UTF-8 LaTeX, including external edits. An unopened manuscript starts empty. */
    public String readDraft(String id) throws IOException {
        return readDraft(open(id));
    }

    private static String readDraft(Paper paper) throws IOException {
        Path source = inside(paper.directory, TEX);
        String draft = paper.versions.isEmpty() && Files.notExists(source) ? "" : Files.readString(source);
        // A reservation can survive a rollback or a crash before the first rename. Let the
        // editor reopen only the exact prior text. Reads never run Git or clear a marker.
        Path marker = inside(paper.directory, PENDING);
        if (!Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
            Manifest visible = metadata(paper.directory, paper.id);
            boolean sameText = visible.versions.isEmpty()
                    ? draft.isEmpty() && Files.notExists(source, LinkOption.NOFOLLOW_LINKS)
                    : digest(draft.getBytes(StandardCharsets.UTF_8)).equals(visible.versions.getLast().sourceSha256);
            if (!sameText || !visible.equals(readManifest(inside(paper.directory, METADATA)))) {
                throw new IOException("稿件保存曾中断，请先核对工作稿与本地 Git 历史");
            }
        }
        return draft;
    }

    /** Resolve an existing PDF. Zero selects the current preview, positive numbers select archived editions. */
    public Optional<Path> pdf(String id, int version) throws IOException {
        Paper paper = open(id);
        Manifest manifest = metadata(paper.directory, id);
        if (version == 0) {
            if (manifest.versions.isEmpty() || manifest.versions.getLast().pdfSha256 == null) {
                return Optional.empty();
            }
            var preview = regularFile(inside(paper.directory, PDF));
            requirePublished(paper.directory);
            return preview;
        }
        Edition edition = registered(manifest, version);
        if (edition.pdfSha256 == null) {
            return Optional.empty();
        }
        Path path = inside(paper.directory, edition.folder() + "/main.pdf");
        if (Files.notExists(path)) {
            return Optional.empty();
        }
        verifyFile(path, edition.pdfSha256);
        return Optional.of(path);
    }

    /** Read the complete verified PDF of a numbered edition, subject to available memory. */
    public byte[] readPdf(String id, int version) throws IOException {
        return readPdf(id, version, Integer.MAX_VALUE - 8);
    }

    /**
     * Read one numbered edition within the caller's byte budget. The returned bytes themselves are
     * verified against paper.json. Missing PDFs, the mutable working copy and changed files fail closed.
     */
    public byte[] readPdf(String id, int version, int maxBytes) throws IOException {
        Path root = open(id).directory;
        Edition edition = registered(metadata(root, id), version);
        if (edition.pdfSha256 == null) {
            throw new IOException("该版本未登记 PDF");
        }
        Path file = inside(root, edition.folder() + "/main.pdf");
        return verified(RecoveryFiles.read(file, maxBytes), edition.pdfSha256);
    }

    /**
     * Read an archived build record only while its source, PDF and record still match their registered bytes.
     * An unregistered record is absent, including for editions written before build records were supported.
     */
    public Optional<byte[]> readBuildRecord(String id, int version, int maxBytes) throws IOException {
        if (maxBytes < 0) throw new IOException("构建记录读取上限不能为负数");
        Path root = open(id).directory;
        Edition edition = registered(metadata(root, id), version);
        if (edition.buildSha256 == null) return Optional.empty();
        Path path = inside(root, edition.folder() + "/" + BUILD);
        byte[] bytes = RecoveryFiles.read(path, Math.min(maxBytes, MAX_BUILD_BYTES));
        checkedBuild(verified(bytes, edition.buildSha256));
        verifyFile(edition.source(root), edition.sourceSha256);
        verifyFile(inside(root, edition.folder() + "/main.pdf"), edition.pdfSha256);
        return Optional.of(bytes);
    }

    private static byte[] checkedBuild(byte[] bytes) throws IOException {
        try {
            var record = JSON.readTree(decode(bytes));
            if (record != null && record.isObject() && !record.isEmpty()) return bytes;
        } catch (IOException malformed) {
            // Build logs can contain private details. Keep parser excerpts out of the error shown in the desk.
        }
        throw new IOException("构建记录应为非空 UTF-8 JSON 对象");
    }

    /** Verify the numbered edition's PDF on disk when one was registered. Source-only editions need no PDF. */
    public void verifyArchivedPdf(String id, int version) throws IOException {
        Path root = open(id).directory;
        Edition edition = registered(metadata(root, id), version);
        if (edition.pdfSha256 != null) {
            verifyFile(inside(root, edition.folder() + "/main.pdf"), edition.pdfSha256);
        }
    }

    private static void verifyFile(Path path, String expected) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("论文文件缺失或类型无效 " + path);
        }
        Object key = RecoveryFiles.fileKey(path);
        try (var stream = new DigestInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), sha256())) {
            stream.transferTo(OutputStream.nullOutputStream());
            if (!HexFormat.of().formatHex(stream.getMessageDigest().digest()).equals(expected)
                    || !key.equals(RecoveryFiles.fileKey(path))) {
                throw new IOException("文件已在外部变更 " + path);
            }
        }
    }

    /** Read an archived manuscript after checking its recorded content digest. */
    public String readVersion(String id, int version) throws IOException {
        return readVersion(id, version, Integer.MAX_VALUE - 8);
    }

    /** Read and strictly decode a verified archived UTF-8 manuscript within the supplied byte budget. */
    public String readVersion(String id, int version, int maxBytes) throws IOException {
        Path root = open(id).directory;
        return readVersion(root, metadata(root, id), version, maxBytes);
    }

    private static String readVersion(Path root, Manifest manifest, int version, int maxBytes) throws IOException {
        Edition edition = registered(manifest, version);
        return decode(verified(RecoveryFiles.read(edition.source(root), maxBytes), edition.sourceSha256));
    }

    private static String decode(byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法解码完整的论文文件。", unavailable);
        }
    }

    private static byte[] verified(byte[] bytes, String expected) throws IOException {
        if (!digest(bytes).equals(expected)) {
            throw new IOException("存档内容已在外部变更");
        }
        return bytes;
    }

    private static byte[] readBounded(Path file, int limit) throws IOException {
        var before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() > limit) {
            throw new IOException("论文文件类型无效或超过读取上限");
        }
        byte[] bytes = new byte[(int) before.size()];
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            if (stream.readNBytes(bytes, 0, bytes.length) != bytes.length || stream.read() != -1) {
                throw new IOException("读取时文件大小发生变化");
            }
        }
        var after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!after.isRegularFile() || before.size() != after.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !Objects.equals(before.fileKey(), after.fileKey())) {
            throw new IOException("读取时文件发生变化");
        }
        return bytes;
    }

    private static Edition registered(Manifest manifest, int version) throws IOException {
        if (version < 1 || version > manifest.versions.size()) {
            throw new IOException("未登记此稿件版本 " + version);
        }
        return manifest.versions.get(version - 1);
    }

    /**
     * Read up to the requested number of recognized papers in one scan, without consulting mutable drafts.
     * Missing optional inputs are empty. Other read failures mark the item incomplete.
     */
    public List<ShelfItem> readShelf(int limit) throws IOException {
        return readShelf(limit, Function.identity());
    }

    /**
     * Extract compact comparison fields one paper at a time. Do not retain the raw inputs in the result.
     */
    public <T> List<T> readShelf(int limit, Function<ShelfItem, T> extract) throws IOException {
        return scan(null, limit, (root, manifest) -> extract.apply(readShelfItem(root, manifest)), true);
    }

    private static ShelfItem readShelfItem(Path root, Manifest manifest) {
        var archive = new TopicArchive(root, manifest);
        boolean incomplete = false;
        Optional<byte[]> workflow = Optional.empty();
        Optional<String> source = Optional.empty();
        try {
            workflow = archive.workflow();
        } catch (IOException unavailable) {
            incomplete = true;
        }
        if (archive.versions() > 0) {
            try {
                source = Optional.of(archive.source(archive.versions()));
            } catch (IOException unavailable) {
                incomplete = true;
            }
        }
        try {
            // Do not pair a newer paper's workflow with an older archive after a concurrent save.
            if (!manifest.equals(metadata(root))
                    || !Files.notExists(inside(root, PENDING), LinkOption.NOFOLLOW_LINKS) && !committedDraft(root)
                    || !Files.notExists(inside(root, PENDING_EVIDENCE), LinkOption.NOFOLLOW_LINKS) && !committedEvidence(root)) {
                workflow = Optional.empty();
                incomplete = true;
            }
        } catch (IOException unavailable) {
            workflow = Optional.empty();
            incomplete = true;
        }
        return new ShelfItem(archive.id(), archive.title(), workflow, source, incomplete);
    }

    /** Record one file under research/, lean/, references/ or experiments/. An identical save is a no-op. */
    public void saveEvidence(String id, String relativePath, byte[] data) throws IOException {
        writeEvidence(id, relativePath, null, data, () -> true);
    }

    /** Compare the previous bytes under the paper lock. An empty expectation requires an absent file. */
    public void saveEvidence(String id, String relativePath, Optional<byte[]> expected, byte[] data) throws IOException {
        saveEvidenceIf(id, relativePath, expected, data, () -> true);
    }

    @FunctionalInterface
    public interface EvidenceCondition {
        boolean current() throws IOException;
    }

    @FunctionalInterface
    public interface WorkflowHistory {
        void earlier(byte[] checkpoint) throws IOException;
    }

    /** Verify the tip and visit each previous distinct workflow, newest first, without invoking Git. */
    public void checkWorkflowHistory(String id, Optional<byte[]> expected, WorkflowHistory check) throws IOException {
        var root = open(id).directory();
        var commit = new PaperCommit(root, null);
        commit.after(METADATA, null);
        commit.history(WORKFLOW, expected.orElse(null), check);
        commit.finish();
    }

    /** Evaluate related read-only preconditions under the same writer lock as the byte comparison. */
    public void saveEvidenceIf(String id, String relativePath, Optional<byte[]> expected, byte[] data,
                               EvidenceCondition check) throws IOException {
        Optional<byte[]> snapshot;
        try {
            snapshot = expected.map(byte[]::clone);
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法保留待核对的原始证据。", unavailable);
        }
        writeEvidence(id, relativePath, snapshot, data, check);
    }

    private void writeEvidence(String id, String relativePath, Optional<byte[]> expected, byte[] data,
                               EvidenceCondition check) throws IOException {
        write(id, (root, git, manifest) -> {
            if (!check.current()) throw new IOException("稿件、研究进度或证据已变化，请重新核对。");
            Path file = evidence(root, relativePath);
            var paths = List.of(relativePath);
            git.checkClean(paths);
            boolean absent = Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
            byte[] current;
            if (expected == null) {
                current = absent ? null : RecoveryFiles.read(file);
            } else {
                // The private snapshot doubles as the recovery copy once every byte is verified.
                current = expected.orElse(null);
                if (current == null ? !absent : absent || !RecoveryFiles.matches(file, current))
                    throw new IOException("研究记录已变化，请重新载入并核对修改");
            }
            if (!Arrays.equals(current, data)) {
                // Keep the last committed evidence visible until Git accepts the replacement.
                // The candidate remains on disk for recovery if staging or committing fails.
                Path prior = inside(root, PRIOR_EVIDENCE);
                Path marker = inside(root, PENDING_EVIDENCE);
                if (current != null) replace(root, prior, current);
                replace(root, marker, JSON.writeValueAsBytes(new PriorEvidence(relativePath,
                        current == null ? "-" : digest(current))));
                replace(root, file, data);
                git.commit("Save research evidence", paths);
                Files.delete(marker);
                if (current != null) Files.delete(prior);
            }
            return null;
        });
    }

    /** Read a research artifact by its paper-relative path, without starting any external process. */
    public Optional<byte[]> readEvidence(String id, String relativePath) throws IOException {
        return readEvidence(id, relativePath, Integer.MAX_VALUE - 8);
    }

    /** Read an optional research file, checking its size before allocating the result. */
    public Optional<byte[]> readEvidence(String id, String relativePath, int maxBytes) throws IOException {
        if (maxBytes < 0) throw new IOException("证据读取上限不能为负数");
        return readEvidence(open(id).directory, relativePath, maxBytes);
    }

    // A stage can deliver the complete manuscript or all findings in one blob. Use the
    // original logical name even when a pending save put the old bytes at .local/evidence-prior.
    static int committedLimit(String relative) {
        return TEX.equals(relative) || PDF.equals(relative) || WORKFLOW.equals(relative)
                || DELIVERY.matcher(relative).matches() ? Integer.MAX_VALUE - 8 : 64 << 20;
    }

    /** Check committed evidence using the storage budget for this kind of record. */
    public Optional<byte[]> readCommittedEvidence(String id, String relative) throws IOException {
        return readCommittedEvidence(id, relative, Integer.MAX_VALUE - 8);
    }

    /**
     * Read a bounded evidence file only when its bytes match the current local master tree.
     * Absence also needs confirmation on both sides. Unverifiable histories, including packed
     * objects and unconfirmed saves, fail closed. No process runs and no index is updated.
     */
    public Optional<byte[]> readCommittedEvidence(String id, String relative, int limit) throws IOException {
        if (limit < 0) throw new IOException("证据读取上限不能为负数");
        Path root = open(id).directory();
        Path file = evidence(root, relative);
        requirePublished(root);
        if (!Files.notExists(inside(root, PENDING_EVIDENCE), LinkOption.NOFOLLOW_LINKS) && !committedEvidence(root)) {
            throw new IOException("本篇证据保存尚未核对");
        }
        var commit = new PaperCommit(root, null);
        commit.after(METADATA, null);
        metadata(root, id);
        byte[] bytes = null;
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            commit.stillPublished(relative, null, null);
        } else {
            bytes = RecoveryFiles.read(file, Math.min(limit, committedLimit(relative)));
            commit.after(relative, digest(bytes));
        }
        commit.finish();
        return Optional.ofNullable(bytes);
    }

    private static Optional<byte[]> readEvidence(Path root, String relativePath, int maxBytes) throws IOException {
        Path file = evidence(root, relativePath);
        Path marker = inside(root, PENDING_EVIDENCE);
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                if (!Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
                    var prior = priorEvidence(marker);
                    if (file.equals(evidence(root, prior.relative))) {
                        String saved = committedEvidenceDigest(root, prior);
                        if (saved != null) return Optional.of(verified(RecoveryFiles.read(file, maxBytes), saved));
                        return prior.sha256.equals("-") ? Optional.empty()
                                : Optional.of(verified(RecoveryFiles.read(inside(root, PRIOR_EVIDENCE), maxBytes), prior.sha256));
                    }
                }
                var result = Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
                        ? Optional.<byte[]>empty() : Optional.of(RecoveryFiles.read(file, maxBytes));
                // The reservation might have appeared after the first check.
                if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) return result;
                if (!file.equals(evidence(root, priorEvidence(marker).relative))) return result;
            } catch (NoSuchFileException committed) {
                // A concurrent commit can remove the marker and backup as we read them.
            }
        }
        throw new IOException("证据在读取时发生变化，请重新载入");
    }

    private static PriorEvidence priorEvidence(Path marker) throws IOException {
        var prior = JSON.readValue(RecoveryFiles.read(marker, MAX_METADATA_SIZE), PriorEvidence.class);
        if (prior == null || prior.sha256 == null || !prior.sha256.matches("-|[0-9a-f]{64}")) {
            throw new IOException("待核对的证据记录缺失");
        }
        return prior;
    }

    /**
     * Read-only inspection of a surviving reservation. True only when the desk's actual last
     * commit and its parent account for both sides of the interrupted evidence update.
     */
    public static boolean committedEvidence(Path root) {
        try {
            return committedEvidenceDigest(root, priorEvidence(inside(root, PENDING_EVIDENCE))) != null;
        } catch (IOException | RuntimeException uncertain) {
            return false;
        }
    }

    /** A surviving marker still describes the actual tip. Other results may simply be unverifiable. */
    public static boolean previousCommitIntact(Path root) {
        try {
            Path draft = inside(root, PENDING);
            Path marker = inside(root, PENDING_EVIDENCE);
            boolean hasDraft = !Files.notExists(draft, LinkOption.NOFOLLOW_LINKS);
            boolean hasEvidence = !Files.notExists(marker, LinkOption.NOFOLLOW_LINKS);
            if (hasDraft == hasEvidence) return false;
            var commit = new PaperCommit(root, null);
            if (hasDraft) {
                readManifest(draft);
                commit.stillPublished(METADATA, draft, null);
            } else {
                PriorEvidence prior = priorEvidence(marker);
                evidence(root, prior.relative);
                commit.after(METADATA, null);
                commit.stillPublished(prior.relative, prior.sha256.equals("-") ? null : inside(root, PRIOR_EVIDENCE),
                        prior.sha256);
            }
            commit.finish();
            return true;
        } catch (IOException | RuntimeException uncertain) {
            return false;
        }
    }

    private static String committedEvidenceDigest(Path root, PriorEvidence prior) {
        try {
            if (!Files.notExists(inside(root, PENDING), LinkOption.NOFOLLOW_LINKS)) return null;
            evidence(root, prior.relative);
            var commit = new PaperCommit(root, "Save research evidence");
            String metadata = commit.after(METADATA, null);
            commit.before(METADATA, inside(root, METADATA), metadata);
            Path backup = prior.sha256.equals("-") ? null : inside(root, PRIOR_EVIDENCE);
            commit.before(prior.relative, backup, prior.sha256);
            String saved = commit.after(prior.relative, null);
            commit.finish();
            if (saved.equals(prior.sha256) || !prior.equals(priorEvidence(inside(root, PENDING_EVIDENCE)))) return null;
            return saved;
        } catch (IOException | RuntimeException uncertain) {
            return null;
        }
    }

    @FunctionalInterface
    private interface Change<T> {
        T apply(Path root, PaperGit git, Manifest manifest) throws IOException;
    }

    private <T> T write(String id, Change<T> change) throws IOException {
        Path root = open(id).directory;
        if (!Files.notExists(inside(root, HISTORY_INDEX), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("旧项目历史副本只读，请保留导入基线");
        }
        Path lock = inside(root, ".local/writer.lock");
        Files.createDirectories(lock.getParent());
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var writer = channel.tryLock()) {
            if (writer == null) {
                throw new IOException("此论文正在写入");
            }
            var git = new PaperGit(root);
            Manifest manifest = metadata(root, id);
            resumeRestored(root, git, manifest);
            return change.apply(root, git, manifest);
        } catch (OverlappingFileLockException busy) {
            throw new IOException("此论文正在写入", busy);
        }
    }

    // Only the writer can retire an obsolete reservation. Never adopt an uncommitted candidate,
    // move an orphan, run a reset, or overwrite the player's changes to make a retry succeed.
    private static void resumeRestored(Path root, PaperGit git, Manifest prior) throws IOException {
        Path draft = inside(root, PENDING);
        Path evidenceMarker = inside(root, PENDING_EVIDENCE);
        if (!Files.notExists(draft, LinkOption.NOFOLLOW_LINKS)) {
            String next = String.format(Locale.ROOT, "editions/v%03d", prior.versions.size() + 1);
            if (!Files.notExists(evidenceMarker, LinkOption.NOFOLLOW_LINKS)
                    || !prior.equals(readManifest(inside(root, METADATA)))
                    || !Files.notExists(inside(root, next), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("稿件保存曾中断，请核对版本清单和本地 Git 历史再处理 .local/save-pending.json");
            }
            Path source = inside(root, TEX);
            Path preview = inside(root, PDF);
            var paths = new ArrayList<>(List.of(METADATA, TEX, PDF));
            if (!prior.versions.isEmpty()) paths.add(prior.versions.getLast().folder());
            git.checkClean(paths);
            if (prior.versions.isEmpty()) {
                if (!Files.notExists(source, LinkOption.NOFOLLOW_LINKS)
                        || !Files.notExists(preview, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("有未登记的工作稿，请先核对");
                }
            } else {
                Edition latest = prior.versions.getLast();
                verifyFile(source, latest.sourceSha256);
                verifyFile(latest.source(root), latest.sourceSha256);
                if (latest.pdfSha256 != null) {
                    verifyFile(preview, latest.pdfSha256);
                    verifyFile(inside(root, latest.folder() + "/main.pdf"), latest.pdfSha256);
                }
                if (latest.buildSha256 != null) {
                    verifyFile(inside(root, latest.folder() + "/" + BUILD), latest.buildSha256);
                }
            }
            // A clean checkout alone cannot confirm the reservation while the branch is locked
            // or when the saved manifest no longer matches the original Git blob.
            boolean confirmed = prior.equals(readManifest(draft)) ? previousCommitIntact(root) : committedDraft(root);
            if (!confirmed) {
                throw new IOException("无法核对稿件提交记录，保留中断标记以供核对");
            }
            Files.delete(draft);
        } else if (!Files.notExists(evidenceMarker, LinkOption.NOFOLLOW_LINKS)) {
            var record = priorEvidence(evidenceMarker);
            Path file = evidence(root, record.relative);
            git.checkClean(List.of(record.relative));
            boolean absent = record.sha256.equals("-");
            Path backup = inside(root, PRIOR_EVIDENCE);
            if (committedEvidenceDigest(root, record) == null) {
                // A failed commit can be retried only from the intact prior working copy.
                if (!previousCommitIntact(root)) {
                    throw new IOException("无法核对证据提交记录，保留中断标记以供核对");
                }
                if (absent) {
                    if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("有未核实的新证据，请先核对本地 Git 历史");
                    }
                } else {
                    verifyFile(backup, record.sha256);
                    verifyFile(file, record.sha256);
                }
            }
            Files.delete(evidenceMarker);
            if (!absent) Files.delete(backup);
        }
    }

    private static Manifest metadata(Path root, String id) throws IOException {
        Manifest manifest = metadata(root);
        if (!id.equals(manifest.id)) {
            throw new IOException("论文身份发生变化");
        }
        return manifest;
    }

    private static void requirePublished(Path root) throws IOException {
        if (!Files.notExists(inside(root, PENDING), LinkOption.NOFOLLOW_LINKS) && !committedDraft(root)) {
            throw new IOException("此论文正在写入或保存曾中断。请核对工作稿、版本清单和本地 Git 历史再处理 .local/save-pending.json");
        }
    }

    private static Manifest metadata(Path root) throws IOException {
        Manifest current;
        try {
            current = readManifest(inside(root, METADATA));
        } catch (IOException changedDuringRead) {
            // An atomic replacement between the file attribute checks warrants a fresh read.
            current = readManifest(inside(root, METADATA));
        }
        // Check the marker *after* reading paper.json. An absent marker then implies the
        // manifest we just read had already been committed or predates the writer.
        Path pending = inside(root, PENDING);
        if (Files.notExists(pending, LinkOption.NOFOLLOW_LINKS)) return current;
        Manifest prior;
        try {
            prior = readManifest(pending);
        } catch (NoSuchFileException committed) {
            return current;
        }
        int count = prior.versions.size();
        if (!prior.id.equals(current.id) || !prior.title.equals(current.title)
                || current.versions.size() < count || current.versions.size() > count + 1
                || !current.versions.subList(0, count).equals(prior.versions)) {
            throw new IOException("待核对的保存记录与论文清单不符");
        }
        return committedDraft(root, prior, current) ? current : prior;
    }

    /** Check a surviving draft reservation without running Git, editing files or clearing the marker. */
    public static boolean committedDraft(Path root) {
        try {
            return committedDraft(root, readManifest(inside(root, PENDING)), readManifest(inside(root, METADATA)));
        } catch (IOException | RuntimeException uncertain) {
            return false;
        }
    }

    private static boolean committedDraft(Path root, Manifest prior, Manifest current) {
        int count = prior.versions.size();
        if (current.versions.size() != count + 1 || !current.id.equals(prior.id) || !current.title.equals(prior.title)
                || !current.versions.subList(0, count).equals(prior.versions)) return false;
        try {
            if (!Files.notExists(inside(root, PENDING_EVIDENCE), LinkOption.NOFOLLOW_LINKS)) return false;
            var edition = current.versions.getLast();
            var commit = new PaperCommit(root, "Archive draft " + edition.number);
            commit.before(METADATA, inside(root, PENDING), null);
            commit.after(METADATA, null);
            commit.after(TEX, edition.sourceSha256);
            commit.after(edition.folder() + "/main.tex", edition.sourceSha256);
            if (edition.pdfSha256 != null) {
                commit.after(PDF, edition.pdfSha256);
                commit.after(edition.folder() + "/main.pdf", edition.pdfSha256);
            }
            if (edition.buildSha256 != null) commit.after(edition.folder() + "/" + BUILD, edition.buildSha256);
            commit.finish();
            return prior.equals(readManifest(inside(root, PENDING))) && current.equals(readManifest(inside(root, METADATA)));
        } catch (IOException | RuntimeException uncertain) {
            return false;
        }
    }

    private static Manifest readManifest(Path file) throws IOException {
        return parseManifest(readBounded(file, MAX_METADATA_SIZE));
    }

    private static Manifest parseManifest(byte[] bytes) throws IOException {
        Manifest manifest = JSON.readValue(bytes, Manifest.class);
        if (manifest == null || manifest.schema != 1 || manifest.title == null || manifest.title.isBlank()
                || manifest.versions == null) {
            throw new IOException("无法识别论文清单");
        }
        validateId(manifest.id);
        int next = 1;
        for (Edition edition : manifest.versions) {
            if (edition == null || edition.number != next++ || edition.sourceSha256 == null
                    || edition.buildSha256 != null && (edition.pdfSha256 == null
                    || !edition.buildSha256.matches("[0-9a-f]{64}"))) {
                throw new IOException("稿件清单缺损");
            }
        }
        return manifest;
    }

    private static Paper describe(Path root, Manifest manifest) throws IOException {
        var versions = new ArrayList<Version>(manifest.versions.size());
        for (Edition edition : manifest.versions) {
            String folder = edition.folder();
            Path source = listedFile(root, folder + "/main.tex");
            Optional<Path> pdf = edition.pdfSha256 == null ? Optional.empty()
                    : regularFile(listedFile(root, folder + "/main.pdf"));
            versions.add(new Version(edition.number, source, pdf));
        }
        return new Paper(manifest.id, manifest.title, root, versions);
    }

    // Only for the two fixed names under editions/vNNN. On Windows, resolving the
    // complete leaf already resolves both parent names. Check each parent for
    // reparse points before and after that walk, without reusing any path result.
    private static Path listedFile(Path root, String relative) throws IOException {
        if (java.io.File.separatorChar != '\\' || root.getFileSystem() != java.nio.file.FileSystems.getDefault())
            return inside(root, relative);
        Path file = root.resolve(relative);
        Path version = file.getParent();
        try {
            checkEditionParents(version);
            checkComponent(file);
            checkEditionParents(version);
            return file;
        } catch (NoSuchFileException missing) {
            // No complete path to resolve. Recheck every existing prefix as usual.
            return inside(root, relative);
        }
    }

    private static void checkEditionParents(Path version) throws IOException {
        for (Path path : List.of(version.getParent(), version)) {
            int flags = (int) Files.getAttribute(path, "dos:attributes", LinkOption.NOFOLLOW_LINKS);
            // DIRECTORY, DEVICE, REPARSE_POINT
            if ((flags & 0x450) != 0x10) throw new IOException("拒绝通过链接访问论文目录 " + path);
        }
    }

    private static Optional<Path> regularFile(Path file) {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) ? Optional.of(file) : Optional.empty();
    }

    private static void validateId(String id) throws IOException {
        if (id == null || !ID.matcher(id).matches()) {
            throw new IOException("无效论文 ID");
        }
    }

    private static Path evidence(Path root, String relative) throws IOException {
        if (relative == null || !relative.matches("(research|references|lean|experiments)/.+")) {
            throw new IOException("证据必须保存在指定的研究目录中");
        }
        for (String part : relative.split("/", -1)) {
            if (!part.matches("[\\p{L}\\p{N}_-][\\p{L}\\p{N} _.-]*") || part.endsWith(".") || part.endsWith(" ")
                    || RESERVED.matcher(part).matches()) {
                throw new IOException("无效的证据文件名");
            }
        }
        return inside(root, relative);
    }

    // Only fixed names and validated relative components enter this resolver. Check junctions as well as links.
    static Path inside(Path root, String relative) throws IOException {
        Path cursor = root;
        for (Path component : Path.of(relative)) {
            cursor = cursor.resolve(component);
            try {
                checkComponent(cursor);
            } catch (NoSuchFileException absent) {
                break;
            }
        }
        return root.resolve(relative);
    }

    private static void checkComponent(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther() || !path.toRealPath().equals(path)) {
            throw new IOException("拒绝通过链接访问论文文件 " + path);
        }
    }

    // Share ancestor checks only while enumerating one directory. Close before invoking Git.
    static final class DirectoryScan implements AutoCloseable {
        private final Path root, directory;
        private final List<Object> original;

        DirectoryScan(Path root, String relative) throws IOException {
            this.root = root;
            directory = root.resolve(relative);
            if (Path.of(relative).getRoot() != null || !directory.startsWith(root) || directory.equals(root)
                    || !directory.normalize().equals(directory)) throw new IOException("无效的论文子目录");
            original = identities();
        }

        Path directory() { return directory; }

        void check(Path child) throws IOException {
            if (!directory.equals(child.getParent()) || !child.normalize().equals(child)) {
                throw new IOException("论文目录项越界");
            }
            if (java.io.File.separatorChar == '\\'
                    && ((int) Files.getAttribute(child, "dos:attributes", LinkOption.NOFOLLOW_LINKS) & 0x400) != 0) {
                throw new IOException("拒绝通过重解析点访问论文文件 " + child);
            }
            // Unlike a prospective write target, an entry returned by this scan must still exist.
            checkComponent(child);
        }

        private List<Object> identities() throws IOException {
            var keys = new ArrayList<>();
            for (Path path = directory; ; path = path.getParent()) {
                var entry = RecoveryFiles.inspect(path);
                if (!entry.attributes().isDirectory()) throw new IOException("论文目录已变化");
                keys.add(entry.key());
                if (path.equals(directory)) keys.add(entry.attributes().lastModifiedTime());
                if (path.equals(root)) return keys;
            }
        }

        @Override public void close() throws IOException {
            if (!original.equals(identities())) throw new IOException("扫描期间论文目录已变化，请重新核对");
        }
    }

    private static void replace(Path root, Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(root.resolve(".local"), "save-", ".tmp");
        Files.write(temp, bytes);
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static byte[] encode(Manifest manifest) throws IOException {
        byte[] encoded = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest);
        if (encoded.length > MAX_METADATA_SIZE) {
            throw new IOException("论文清单过大");
        }
        return encoded;
    }

    private static String digest(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
