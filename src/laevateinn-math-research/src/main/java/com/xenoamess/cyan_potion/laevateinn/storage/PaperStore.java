package com.xenoamess.cyan_potion.laevateinn.storage;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** A directory of independent local papers. Browsing works without Git or a writable collection. */
public final class PaperStore {
    private static final String METADATA = "paper.json";
    private static final int MAX_METADATA_SIZE = 8 * 1024 * 1024;
    private static final String TEX = "manuscript/main.tex";
    private static final String PDF = "manuscript/main.pdf";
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

    private record Manifest(int schema, @JsonProperty("paper_id") String id, String title, List<Edition> versions) {}
    private record Edition(int number, String created, String sourceSha256, String pdfSha256) {
        String folder() {
            return String.format(Locale.ROOT, "editions/v%03d", number);
        }
    }

    /** Select a collection. The directory is created lazily when a first paper is opened for writing. */
    public PaperStore(Path collection) {
        this.collection = collection.toAbsolutePath().normalize();
    }

    /** Start a new paper, or reopen the existing identity without changing its title or history. */
    public Paper create(String id, String title) throws IOException {
        validateId(id);
        if (title == null || title.isBlank()) {
            throw new IOException("请填写论文题名");
        }
        Files.createDirectories(collection);
        var existing = find(id);
        if (existing.isPresent()) {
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

    /** Scan recognized copies in directory order. Unrelated and damaged entries do not hide other books. */
    public List<Paper> list() throws IOException {
        return scan(null);
    }

    private List<Paper> scan(String id) throws IOException {
        if (Files.notExists(collection)) {
            return List.of();
        }
        Path shelf = collection.toRealPath();
        var papers = new ArrayList<Paper>();
        try (var entries = Files.list(shelf)) {
            for (Path entry : entries.sorted().toList()) {
                try {
                    String name = entry.getFileName().toString();
                    if (name.startsWith(".creating-")) {
                        continue;
                    }
                    Path root = inside(shelf, name);
                    if (Files.isDirectory(root) && Files.isRegularFile(root.resolve(METADATA), LinkOption.NOFOLLOW_LINKS)) {
                        Manifest manifest = metadata(root);
                        if (id == null || id.equals(manifest.id)) {
                            papers.add(describe(root, manifest));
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

    private Optional<Paper> find(String id) throws IOException {
        validateId(id);
        var matches = scan(id);
        if (matches.size() > 1) {
            throw new IOException("存在同一论文的多个副本，请先选择唯一的工作副本");
        }
        return matches.stream().findFirst();
    }

    /** Save an explicit edition and update the working copy. A null PDF marks a source-only edition. */
    public Paper saveDraft(String id, String latex, byte[] pdf) throws IOException {
        byte[] source = latex.getBytes(StandardCharsets.UTF_8);
        return write(id, (root, git, manifest) -> {
            var edition = new Edition(manifest.versions.size() + 1, Instant.now().toString(),
                    digest(source), pdf == null ? null : digest(pdf));
            Path destination = inside(root, edition.folder());
            if (Files.exists(destination)) {
                throw new IOException("稿件目录已存在，请先核对未登记的文件 " + destination);
            }
            var paths = new ArrayList<>(List.of(METADATA, TEX, edition.folder() + "/main.tex"));
            if (pdf != null) {
                paths.add(PDF);
                paths.add(edition.folder() + "/main.pdf");
            }
            Path main = inside(root, TEX);
            Path preview = inside(root, PDF);
            var versions = new ArrayList<>(manifest.versions);
            versions.add(edition);
            var updated = new Manifest(1, id, manifest.title, versions);
            byte[] encoded = encode(updated);
            git.checkClean(paths);

            Path snapshot = Files.createTempDirectory(root.resolve(".local"), "edition-");
            Files.write(snapshot.resolve("main.tex"), source, StandardOpenOption.CREATE_NEW);
            if (pdf != null) {
                Files.write(snapshot.resolve("main.pdf"), pdf, StandardOpenOption.CREATE_NEW);
            }
            // A Git assume-unchanged flag can conceal a modified working copy from status.
            if (!manifest.versions.isEmpty()) {
                verifyFile(main, manifest.versions.getLast().sourceSha256);
            }
            Files.createDirectories(destination.getParent());
            Files.move(snapshot, destination);
            replace(root, main, source);
            if (pdf != null) {
                replace(root, preview, pdf);
            }
            replace(root, root.resolve(METADATA), encoded);
            git.commit("Archive draft " + edition.number, paths);
            return describe(root, updated);
        });
    }

    /** Read editable UTF-8 LaTeX, including external edits. An unopened manuscript starts empty. */
    public String readDraft(String id) throws IOException {
        Paper paper = open(id);
        Path source = inside(paper.directory, TEX);
        return paper.versions.isEmpty() && Files.notExists(source) ? "" : Files.readString(source);
    }

    /** Resolve an existing PDF. Zero selects the current preview, positive numbers select archived editions. */
    public Optional<Path> pdf(String id, int version) throws IOException {
        Paper paper = open(id);
        Manifest manifest = metadata(paper.directory);
        if (version == 0) {
            if (manifest.versions.isEmpty() || manifest.versions.getLast().pdfSha256 == null) {
                return Optional.empty();
            }
            return regularFile(inside(paper.directory, PDF));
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

    private static void verifyFile(Path path, String expected) throws IOException {
        try (var stream = new DigestInputStream(Files.newInputStream(path), sha256())) {
            stream.transferTo(OutputStream.nullOutputStream());
            if (!HexFormat.of().formatHex(stream.getMessageDigest().digest()).equals(expected)) {
                throw new IOException("文件已在外部变更 " + path);
            }
        }
    }

    /** Read an archived manuscript after checking its recorded content digest. */
    public String readVersion(String id, int version) throws IOException {
        Path root = open(id).directory;
        Edition edition = registered(metadata(root), version);
        Path path = inside(root, edition.folder() + "/main.tex");
        byte[] bytes = Files.readAllBytes(path);
        if (!digest(bytes).equals(edition.sourceSha256)) {
            throw new IOException("存档源码已在外部变更 " + path);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static Edition registered(Manifest manifest, int version) throws IOException {
        if (version < 1 || version > manifest.versions.size()) {
            throw new IOException("未登记此稿件版本 " + version);
        }
        return manifest.versions.get(version - 1);
    }

    /** Record one file under research/, lean/, references/ or experiments/. An identical save is a no-op. */
    public void saveEvidence(String id, String relativePath, byte[] data) throws IOException {
        write(id, (root, git, manifest) -> {
            Path file = evidence(root, relativePath);
            var paths = List.of(relativePath);
            git.checkClean(paths);
            if (!Files.exists(file) || !java.util.Arrays.equals(Files.readAllBytes(file), data)) {
                replace(root, file, data);
                git.commit("Save research evidence", paths);
            }
            return null;
        });
    }

    /** Read a research artifact by its paper-relative path, without starting any external process. */
    public Optional<byte[]> readEvidence(String id, String relativePath) throws IOException {
        Path file = evidence(open(id).directory, relativePath);
        return Files.notExists(file) ? Optional.empty() : Optional.of(Files.readAllBytes(file));
    }

    @FunctionalInterface
    private interface Change<T> {
        T apply(Path root, PaperGit git, Manifest manifest) throws IOException;
    }

    private <T> T write(String id, Change<T> change) throws IOException {
        Path root = open(id).directory;
        Path lock = inside(root, ".local/writer.lock");
        Files.createDirectories(lock.getParent());
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var writer = channel.tryLock()) {
            if (writer == null) {
                throw new IOException("此论文正在写入");
            }
            Manifest manifest = metadata(root);
            if (!id.equals(manifest.id)) {
                throw new IOException("论文身份发生变化");
            }
            return change.apply(root, new PaperGit(root), manifest);
        } catch (OverlappingFileLockException busy) {
            throw new IOException("此论文正在写入", busy);
        }
    }

    private static Manifest metadata(Path root) throws IOException {
        Path path = inside(root, METADATA);
        if (Files.size(path) > MAX_METADATA_SIZE) {
            throw new IOException("论文清单过大");
        }
        Manifest manifest = JSON.readValue(Files.readAllBytes(path), Manifest.class);
        if (manifest == null || manifest.schema != 1 || manifest.title == null || manifest.title.isBlank()
                || manifest.versions == null) {
            throw new IOException("无法识别论文清单");
        }
        validateId(manifest.id);
        int next = 1;
        for (Edition edition : manifest.versions) {
            if (edition == null || edition.number != next++ || edition.sourceSha256 == null) {
                throw new IOException("稿件清单缺损");
            }
        }
        return manifest;
    }

    private static Paper describe(Path root, Manifest manifest) throws IOException {
        var versions = new ArrayList<Version>();
        for (Edition edition : manifest.versions) {
            Path source = inside(root, edition.folder() + "/main.tex");
            Optional<Path> pdf = edition.pdfSha256 == null ? Optional.empty()
                    : regularFile(inside(root, edition.folder() + "/main.pdf"));
            versions.add(new Version(edition.number, source, pdf));
        }
        return new Paper(manifest.id, manifest.title, root, versions);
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
                var attrs = Files.readAttributes(cursor, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink() || attrs.isOther() || !cursor.toRealPath().equals(cursor)) {
                    throw new IOException("拒绝通过链接访问论文文件 " + cursor);
                }
            } catch (NoSuchFileException absent) {
                break;
            }
        }
        return root.resolve(relative);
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
