package com.xenoamess.cyan_potion.laevateinn.sources;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Profile-local pointers to player-selected PDFs and authorized public copies. No uploads or citation verdicts. */
public final class SourceDesk {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            // Optional fields are omitted in older indices, including when recomputing their checksums.
            .defaultSetterInfo(JsonSetter.Value.forValueNulls(Nulls.FAIL))
            .build();
    private static final List<String> KEYS = List.of("操作", "编号", "题名", "来源", "版本", "用途", "页码", "PDF", "确认码", "关键词");
    private static final Pattern PAGES = Pattern.compile("([1-9][0-9]*+)(?:-([1-9][0-9]*+))?");
    private static final Pattern DOI = Pattern.compile("(?i)(?:doi:\\s*|https?://(?:dx\\.)?doi\\.org/)?(10\\.\\d{4,9}/\\S+)");
    private static final Pattern REFERENCE = Pattern.compile("^\\[[1-9][0-9]*+\\]\\h+(.+)$");
    private static final Pattern CACHE_NAME = Pattern.compile("public-[0-9a-f]{64}(?:-[0-9a-f-]{36})?\\.pdf");
    private static final int LIMIT = 1024 * 1024;

    private SourceDesk() { }

    // Apply the same policy at registration and on every subsequent read, including after a restart.
    private enum Storage {
        LOCAL, CACHE;

        byte[] bytes(Path pdf) throws IOException {
            checkCancelled();
            return RecoveryFiles.read(pdf, PaperPdf.bookByteBudget());
        }

        <T> T parse(byte[] bytes, PaperPdf.Reader<T> reader) throws IOException {
            return PaperPdf.readBook(bytes, reader);
        }

        String identity(Path pdf) throws IOException {
            // Keep historical stamps stable. RecoveryFiles.read also checks single-link identity.
            var info = RecoveryFiles.attributes(pdf);
            if (!info.isRegularFile()) throw new IOException();
            return hash((info.fileKey() + "|" + info.creationTime() + "|" + info.lastModifiedTime()
                    + "|" + info.size()).getBytes(UTF_8));
        }
    }

    private enum Use { CURRENT, READING, HISTORY }
    private record Provenance(Use use, String address, boolean restricted) {}

    private record Source(String title, String origin, String version, String purpose, String pages, String path,
                          int count, String sha256, String identity,
                          @JsonInclude(JsonInclude.Include.NON_NULL) @JsonSetter(nulls = Nulls.SET)
                          PublicPreprint.Receipt receipt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) @JsonSetter(nulls = Nulls.SET)
                          Provenance provenance) {
        Use use() { return provenance == null ? Use.CURRENT : provenance.use; }
        String address() { return provenance == null ? origin : provenance.address; }
        boolean restricted() {
            return storage() == Storage.LOCAL || !pages.equals(allPages(count))
                    || provenance != null && provenance.restricted;
        }
        String label() {
            return switch (use()) {
                case CURRENT -> "";
                case READING -> " · 出处待核，仅供阅读";
                case HISTORY -> " · 已失效，保留旧版记录";
            };
        }

        Source retired() {
            return new Source(title, origin, version, purpose, pages, path, count, sha256, identity, receipt,
                    new Provenance(Use.HISTORY, address(), restricted()));
        }

        // Managed copies persist just a generated basename. A restored index cannot fall back to
        // another profile. Player-selected paths are absolute and retain their original semantics.
        Storage storage() { return CACHE_NAME.matcher(path).matches() ? Storage.CACHE : Storage.LOCAL; }

        Path file(Path registry) throws IOException {
            return storage() == Storage.CACHE ? registry.resolveSibling(path) : local(path);
        }

        boolean sameDocument(Source other) {
            return count == other.count && version.equals(other.version) && path.equals(other.path)
                    && identity.equals(other.identity) && sha256.equals(other.sha256);
        }
    }
    private record Archive(String scope, String checksum, Map<String, Source> items) { }

    /** Check only previously registered files for this saved edition. No path or free text leaves the profile. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Path file = index(notebook, paperId, edition, profile);
        var sources = read(file);
        if (sources.isEmpty()) return reportText("第 ") + edition + reportText(" 版还没有资料。请在本机登记一份前作 PDF 和页码。")
                + (edition > 1 ? reportText("\n若书目与上版相同，可在「登记资料」中选择「沿用」，按编号逐份确认。") : "");
        StringBuilder text = new StringBuilder(reportText("资料档案 · 第 ")).append(edition).append(reportText(" 版\n"));
        for (var item : sources.entrySet()) {
            Source source = item.getValue();
            text.append(item.getKey()).append(source.label()).append(reportText(" · 登记时 PDF 第 ")).append(source.pages).append(reportText(" 页，共 "))
                    .append(source.count).append(reportText(" 页 · 登记摘要 ")).append(source.sha256, 0, 12)
                    .append("\n");
            if (source.use() != Use.HISTORY) text.append(status(file, source).detail).append("\n");
        }
        return text.append(reportText("点「登记资料」查看题名、出处和版本。文件一致只表示字节相同。")).toString();
    }

    /**
     * Local review candidate for this edition. Only validated page numbers, counts and fixed
     * status labels may be included. Even the player's short source identifiers are private.
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Path file = index(notebook, paperId, edition, profile);
        var sources = read(file).values().stream().filter(source -> source.use() == Use.CURRENT).toList();
        if (sources.isEmpty()) return "";
        StringBuilder text = new StringBuilder("第 ").append(edition).append(" 版的前作资料登记共 ")
                .append(sources.size()).append(" 条。只有登记页码与文件比对状态，未提供原文，不能据此认定引用成立。");
        int shown = 0;
        for (Source source : sources) {
            Status current = status(file, source);
            String pages = current == Status.SAME
                    ? "登记时 PDF 第 " + source.pages + " 页，共 " + source.count + " 页 · " : "";
            String row = "\n第 " + (shown + 1) + " 条 · " + pages + current.summary;
            if (text.length() + row.length() > 1960) {
                text.append("\n摘录不完整，另有 ").append(sources.size() - shown).append(" 条未列出。");
                break;
            }
            text.append(row);
            shown++;
        }
        return text.toString();
    }

    /** For the excerpt index only. Check the same snapshot, including its possible omission notice. */
    public static boolean needsReview(String excerpt) {
        return excerpt.lines().skip(1).anyMatch(row -> !row.endsWith(Status.SAME.summary));
    }

    /** Local availability for checking a citation. No state grants permission to send PDF contents. */
    public enum Availability {
        /** At least one registered page contains searchable text for a short quotation. */
        READY,
        /** No matching registration exists in this profile for this manuscript edition. */
        MISSING,
        /** The selected edition, registration or original cannot be verified. */
        STALE,
        /** The requested identifier is out of scope or access to the registered file is denied. */
        UNAUTHORIZED,
        /** No registered page has enough text to check a short quotation. */
        NO_TEXT,
        /** The same identifier resolves to conflicting registered files or versions. */
        AMBIGUOUS
    }

    /** Local-only positions of possible scan hits, separate from verified text locators. */
    public record ScanHints(List<ScanRegion> candidates, List<Integer> unreadablePages) {
        static final ScanHints EMPTY = new ScanHints(List.of(), List.of());
        public ScanHints {
            candidates = List.copyOf(candidates);
            unreadablePages = List.copyOf(unreadablePages);
        }
    }

    /** A locator alone establishes a match. Signed one-based code point positions advise on
     * spaces in an already submitted public quote. Positive inserts after, negative removes after. */
    public record QuoteCheck(Optional<String> locator, List<Integer> spaces, boolean clipped, ScanHints scanHints) {
        public QuoteCheck(Optional<String> locator, List<Integer> spaces, boolean clipped) {
            this(locator, spaces, clipped, ScanHints.EMPTY);
        }
        public QuoteCheck(Optional<String> locator, List<Integer> spaces) { this(locator, spaces, false); }
        private static final QuoteCheck EMPTY = new QuoteCheck(Optional.empty(), List.of());
        public QuoteCheck { spaces = List.copyOf(spaces); }
    }

    private record Lookup(Availability availability, QuoteCheck result) {
        Lookup(Availability availability) { this(availability, QuoteCheck.EMPTY); }
    }

    /**
     * Check one source using only the pages authorized by the local registration. Returns no PDF
     * text, title, path, file digest or registration identifier. This is not an audit verdict.
     *
     * @param notebook current local notebook
     * @param paperId paper owning the registration
     * @param edition current saved manuscript edition
     * @param profile local player's profile
     * @param origin public HTTPS address or DOI of the cited work
     * @return local availability, independent of any proposed quotation
     * @throws IOException if the probe is cancelled
     */
    public static Availability probe(Notebook notebook, String paperId, int edition, Path profile, String origin)
            throws IOException {
        try {
            return lookup(notebook, paperId, edition, profile, origin, null, 0).availability();
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (AccessDeniedException | SecurityException denied) {
            checkCancelled();
            return Availability.UNAUTHORIZED;
        } catch (IOException unavailable) {
            checkCancelled();
            return Availability.STALE;
        }
    }

    /** Check the shape of a quotation without consulting the registry or the source document. */
    public static boolean hasQuoteContent(String text) {
        return text != null && SourcePages.hasContent(text) && text.codePoints().noneMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.SURROGATE);
    }

    /**
     * Locate a short quotation on a unique registered PDF page. This only establishes a text location,
     * not that the quoted result supports the manuscript's claim. Never accepts a file path from a model.
     *
     * @param notebook current local notebook
     * @param paperId paper owning the registration
     * @param edition current saved manuscript edition
     * @param profile local player's profile
     * @param origin public HTTPS address or DOI of the cited work
     * @param shortQuote minimal verbatim excerpt identifying the relevant passage on one page
     * @return a SHA-256 and one-based PDF page, or empty if the match is missing or ambiguous
     * @throws IOException if the manuscript or registry cannot be verified or the search is cancelled
     */
    public static Optional<String> matchQuote(Notebook notebook, String paperId, int edition, Path profile,
                                              String origin, String shortQuote) throws IOException {
        return matchQuote(notebook, paperId, edition, profile, origin, shortQuote, 0);
    }

    /** A real physical page in the verified file lies outside the union of authorized page ranges. */
    public static final class UnregisteredPage extends IOException {
        private static final long serialVersionUID = 1L;
        private UnregisteredPage() { super("指定的 PDF 页未登记。"); }
    }

    /**
     * As above, but constrain the unique match to an explicitly stated one-based physical PDF
     * page. A zero means no such claim. The supplied number never extends the registered ranges.
     *
     * @throws UnregisteredPage if the verified PDF contains that page but the registration does not
     * @throws IOException if the manuscript or registry cannot be verified or the search is cancelled
     */
    public static Optional<String> matchQuote(Notebook notebook, String paperId, int edition, Path profile,
                                              String origin, String shortQuote, int physicalPage) throws IOException {
        return checkQuote(notebook, paperId, edition, profile, origin, shortQuote, physicalPage).locator();
    }

    /** As matchQuote, with spacing diagnostics restricted to automatically registered public copies. */
    public static QuoteCheck checkQuote(Notebook notebook, String paperId, int edition, Path profile,
                                       String origin, String shortQuote, int physicalPage) throws IOException {
        checkCancelled();
        if (physicalPage < 0 || shortQuote == null || edition < 1
                || !hasQuoteContent(SourcePages.normalize(shortQuote))) return QuoteCheck.EMPTY;
        return lookup(notebook, paperId, edition, profile, origin, shortQuote, physicalPage).result();
    }

    private static Lookup lookup(Notebook notebook, String paperId, int edition, Path profile, String origin,
                                 String quote, int physicalPage) throws IOException {
        checkCancelled();
        String key = originKey(origin);
        if (key == null || profile == null) return new Lookup(Availability.UNAUTHORIZED);
        if (edition < 1 || notebook.store().open(paperId).versions().size() != edition) {
            return new Lookup(Availability.STALE);
        }
        Path file = index(notebook, paperId, edition, profile);
        Map<String, Source> entries = read(file);
        Source selected = null;
        var pages = new SourcePages.Ranges();
        for (Source source : entries.values()) {
            if (source.use() != Use.CURRENT || !key.equals(originKey(source.origin))) continue;
            // Separate registrations can authorize non-contiguous pages of the same file.
            if (selected != null && !selected.sameDocument(source)) {
                return new Lookup(Availability.AMBIGUOUS);
            }
            selected = source;
            var range = range(source.pages);
            if (range == null) return new Lookup(Availability.STALE);
            pages.add(range.first, range.last);
        }
        if (selected == null) return new Lookup(Availability.MISSING);
        checkCancelled();
        SourcePages.Search search;
        try {
            byte[] bytes = verifiedBytes(file, selected);
            if (bytes == null) return new Lookup(Availability.STALE);
            int count = selected.count;
            var storage = selected.storage();
            String normalized = quote == null ? null : SourcePages.normalize(quote);
            search = storage.parse(bytes, document -> SourcePages.inspect(document, count, pages, normalized,
                    physicalPage, storage == Storage.CACHE ? quote : null));
            if (!selected.identity.equals(storage.identity(selected.file(file)))) return new Lookup(Availability.STALE);
        } catch (AccessDeniedException | SecurityException denied) {
            checkCancelled();
            return new Lookup(Availability.UNAUTHORIZED);
        } catch (IOException | RuntimeException unavailable) {
            checkCancelled();
            return new Lookup(Availability.STALE);
        }
        checkCancelled();
        if (!file.equals(latest(notebook, paperId, edition, profile)) || !entries.equals(read(file))) {
            return new Lookup(Availability.STALE);
        }
        checkCancelled();
        if (!search.searchable()) return new Lookup(Availability.NO_TEXT,
                new QuoteCheck(Optional.empty(), List.of(), false, search.scanHints()));
        if (physicalPage > 0 && physicalPage <= selected.count && !pages.contains(physicalPage)) {
            throw new UnregisteredPage();
        }
        if (search.matchedPage() <= 0 || physicalPage > 0 && physicalPage != search.matchedPage()) {
            return new Lookup(Availability.READY,
                    new QuoteCheck(Optional.empty(), search.spaces(), search.clipped(), search.scanHints()));
        }
        String locator = "sha256:" + selected.sha256 + "#page=" + search.matchedPage();
        return new Lookup(Availability.READY, new QuoteCheck(Optional.of(locator), List.of()));
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消资料定位。");
    }

    private record PublicSlot(Path file, Object profileKey, String scope, String title, Map<String, Source> items,
                              String replacedId, Source stale) {
        String id() { return "P" + scope.substring(0, 15); }
        Path cache() {
            String suffix = stale == null ? "" : "-" + UUID.randomUUID();
            return file.resolveSibling("public-" + scope + suffix + ".pdf");
        }

        String pages(int count) {
            // A failed private pointer or a narrowed public copy never authorizes additional pages.
            return stale != null && stale.restricted() ? stale.pages : allPages(count);
        }

        Provenance provenance(String origin, String address) {
            boolean restricted = stale != null && stale.restricted();
            return !restricted && address.equals(origin) ? null : new Provenance(Use.CURRENT, address, restricted);
        }
    }

    private static String allPages(int count) { return count == 1 ? "1" : "1-" + count; }

    private static String publicScope(String paperId, String key) {
        return hash((paperId + "\n" + key).getBytes(UTF_8));
    }

    private static Optional<String> registeredIdentity(String origin) {
        // Preserve the editor's DOI spellings as well as locally recognized arXiv aliases.
        String normalized = originKey(origin);
        return PublicPreprint.identity(normalized == null ? origin : normalized);
    }

    private static Path removal(Path file, String scope) {
        return file.resolveSibling("removed-" + scope);
    }

    private static Path knownEmpty(Path file) {
        return file.resolveSibling(file.getFileName() + ".cleared");
    }

    /** Recheck the current pointer before fetching. A missing file and a player removal are distinct. */
    public static synchronized boolean canRegisterPublic(Notebook notebook, String paperId, int edition, Path profile,
                                                         String origin) throws IOException {
        return canRegisterPublic(notebook, paperId, edition, profile, origin, origin);
    }

    public static synchronized boolean canRegisterPublic(Notebook notebook, String paperId, int edition, Path profile,
                                                         String origin, String candidate) throws IOException {
        return publicSlot(notebook, paperId, edition, profile, origin, candidate, null) != null;
    }

    private static boolean withdrawn(Path file, String paperId, String identity) {
        return !Files.notExists(removal(file, publicScope(paperId, identity)), NOFOLLOW_LINKS);
    }

    /** Collect only this paper's files. The count includes reading copies outside the audit inventory. */
    public static int collectWorkspace(Notebook notebook, String paperId, int edition, Path profile)
            throws IOException {
        checkCancelled();
        if (profile == null || !profile.isAbsolute() || !profile.equals(profile.normalize())
                || profile.startsWith(notebook.collection()) || notebook.collection().startsWith(profile.resolve("sources"))
                || edition < 1 || notebook.kind(paperId) != Notebook.Kind.NOTES
                || notebook.store().open(paperId).versions().size() != edition
                || !notebook.store().readVersion(paperId, edition).equals(notebook.store().readDraft(paperId))) return 0;
        Path root = notebook.store().open(paperId).directory().resolve("private/workspace");
        if (Files.notExists(root, NOFOLLOW_LINKS)) return 0;
        var desk = new Workspace(notebook, paperId, edition, profile, RecoveryFiles.fileKey(profile),
                latest(notebook, paperId, edition, profile));
        var urls = new HashMap<String, String>();
        referenceRows(notebook, paperId, edition, urls);
        int added = 0;
        for (Path folder : List.of(root, root.resolve("sources"))) {
            if (Files.notExists(folder, NOFOLLOW_LINKS)) continue;
            try {
                var directory = new RecoveryFiles.SourceDirectory(folder);
                try (var paths = Files.newDirectoryStream(folder)) {
                    for (Path path : paths) {
                        checkCancelled();
                        String name = path.getFileName().toString();
                        if (name.startsWith(".") || !name.toLowerCase(Locale.ROOT).endsWith(".pdf")) continue;
                        try {
                            if (desk.collect(directory, path, urls)) added++;
                        } catch (IOException | SecurityException invalid) {
                            checkCancelled(); // One incomplete or unsafe file cannot suppress other works.
                        }
                    }
                }
            } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException unavailable) {
                checkCancelled();
            }
        }
        return added;
    }

    private record Workspace(Notebook notebook, String paperId, int edition, Path profile, Object owner, Path registry) {
        // A sibling name.pdf.url suggests one public address. It is neither a receipt nor a network request.
        private String address(Path path) throws IOException {
            Path sidecar = path.resolveSibling(path.getFileName() + ".url");
            if (Files.notExists(sidecar, NOFOLLOW_LINKS)) return "";
            String value = new String(RecoveryFiles.read(sidecar, LIMIT), UTF_8).strip();
            return originKey(value) != null && PublicPreprint.supports(value) ? value : "";
        }

        boolean collect(RecoveryFiles.SourceDirectory directory, Path path, Map<String, String> urls) throws IOException {
            var original = directory.inspectFile(path);
            String address = address(path);
            var work = registeredIdentity(address);
            if (work.filter(id -> withdrawn(registry, paperId, id)).isPresent()) return false;
            byte[] bytes = Storage.LOCAL.bytes(path);
            String digest = hash(bytes);
            if (withdrawn(registry, paperId, "sha256:" + digest)
                    || !original.key().equals(directory.inspectFile(path).key())) return false;
            // A visible, versioned arXiv stamp is independently checkable without HTTP.
            // A model-supplied URL or an ordinary DOI in the body cannot replace it.
            for (var entry : urls.entrySet()) {
                String url = entry.getValue();
                if (!PublicPreprint.provider(url).equals("arXiv") || withdrawn(registry, paperId, entry.getKey())
                        || !address.isEmpty() && !work.filter(entry.getKey()::equals).isPresent()) continue;
                PublicPreprint copy;
                try {
                    copy = PublicPreprint.verify(url, bytes);
                } catch (IOException invalid) {
                    checkCancelled();
                    continue;
                }
                if (address.isEmpty() || copy.matches(address)) {
                    return registerPublic(notebook, paperId, edition, profile, url, copy);
                }
            }
            return readingCopy(path, address, digest, bytes);
        }

        private boolean readingCopy(Path path, String address, String digest, byte[] bytes) throws IOException {
            var items = read(registry);
            String id = "W" + digest.substring(0, 15);
            if (items.containsKey(id)) return false;
            var work = registeredIdentity(address);
            // Never expose an extra page through an unverified duplicate of a restricted original.
            for (int number = edition; number >= 1; number--) {
                checkCancelled();
                Path archive = number == edition ? registry : index(notebook, paperId, number, profile);
                if (Files.notExists(archive, NOFOLLOW_LINKS)) continue;
                var previous = number == edition ? items : read(archive);
                if (previous.isEmpty() && Files.notExists(knownEmpty(archive), NOFOLLOW_LINKS)) return false;
                for (var source : previous.values()) {
                    if (source.use() == Use.READING && number != edition) continue;
                    if (source.sha256.equals(digest) || work.isPresent() && source.use() == Use.CURRENT
                            && work.equals(registeredIdentity(source.origin))) return false;
                }
            }
            int pages = PaperPdf.readBook(bytes, PDDocument::getNumberOfPages);
            String origin = address.isEmpty() ? "本篇工作区，出处未知" : address;
            String stamp = Storage.LOCAL.identity(path);
            var source = new Source("主笔取得的 PDF", origin, "sha256-" + digest, "本机阅读", allPages(pages),
                    path.toString(), pages, digest, stamp, null, new Provenance(Use.READING, origin, true));
            return locked(registry, () -> {
                if (!owner.equals(RecoveryFiles.fileKey(profile)) || !registry.equals(latest(notebook, paperId, edition, profile))
                        || !items.equals(read(registry)) || withdrawn(registry, paperId, "sha256:" + digest)
                        || work.filter(key -> withdrawn(registry, paperId, key)).isPresent()
                        || !notebook.store().readVersion(paperId, edition).equals(notebook.store().readDraft(paperId))
                        || !RecoveryFiles.matches(path, bytes) || !stamp.equals(Storage.LOCAL.identity(path))) return false;
                var changed = new TreeMap<>(items);
                changed.put(id, source);
                checkCancelled();
                publish(registry, items, changed, false);
                return true;
            });
        }
    }

    // A failed read caused by permissions, a link or a transient race is not a missing PDF.
    // Compare every byte even when the file's size and timestamp match.
    private static boolean invalidated(Path registry, Source source) throws IOException {
        try {
            Path path = source.file(registry);
            String before = source.storage().identity(path);
            String digest = RecoveryFiles.digest(path);
            return before.equals(source.storage().identity(path))
                    && (!source.identity.equals(before) || !source.sha256.equals(digest));
        } catch (java.nio.file.NoSuchFileException absent) {
            return Files.notExists(source.file(registry), NOFOLLOW_LINKS);
        } catch (IOException | SecurityException unavailable) {
            checkCancelled();
            return false;
        }
    }

    // A missing carry alone cannot authorize a replacement. Check the last registration of
    // this exact reference and all prior withdrawals, including aliases of the proposed copy.
    private static PublicSlot publicSlot(Notebook notebook, String paperId, int edition, Path profile,
                                         String origin, String candidate, String digest) throws IOException {
        checkCancelled();
        String key = originKey(origin);
        if (key == null || !PublicPreprint.supports(candidate) || profile == null || edition < 1
                || !profile.isAbsolute() || !profile.equals(profile.normalize())
                || profile.startsWith(notebook.collection()) || notebook.collection().startsWith(profile.resolve("sources"))
                || notebook.kind(paperId) != Notebook.Kind.NOTES
                || notebook.store().open(paperId).versions().size() != edition) return null;
        Object owner = RecoveryFiles.fileKey(profile);
        Path file = latest(notebook, paperId, edition, profile);
        String identity = registeredIdentity(origin).orElse(null);
        String alternate = registeredIdentity(candidate).orElse(null);
        if (identity == null || alternate == null || withdrawn(file, paperId, identity)
                || withdrawn(file, paperId, alternate)
                || digest != null && withdrawn(file, paperId, "sha256:" + digest)) return null;
        String scope = publicScope(paperId, identity);
        var rows = referenceRows(notebook, paperId, edition);
        String title = rows.get(key);
        if (title == null || title.isBlank() || rows.keySet().stream().anyMatch(other -> !other.equals(key)
                && registeredIdentity(other).filter(id -> id.equals(identity) || id.equals(alternate)).isPresent())
                || !notebook.store().readVersion(paperId, edition).equals(notebook.store().readDraft(paperId))) return null;
        var items = read(file);
        String replaced = null;
        Source stale = null;
        for (int number = edition; number >= 1; number--) {
            checkCancelled();
            if (Files.notExists(file.getParent(), NOFOLLOW_LINKS)) break;
            Path archive = number == edition ? file : index(notebook, paperId, number, profile);
            if (Files.notExists(archive, NOFOLLOW_LINKS)) continue;
            var sources = number == edition ? items : read(archive);
            // An empty legacy index has lost the origin of the last confirmed removal. A known
            // removal blocks only that work, so other public references can still be attached.
            if (sources.isEmpty()) {
                if (Files.notExists(knownEmpty(archive), NOFOLLOW_LINKS)) return null;
                RecoveryFiles.read(knownEmpty(archive), 0);
            }
            boolean inspect = stale == null;
            for (var entry : sources.entrySet()) {
                var source = entry.getValue();
                if (source.use() != Use.CURRENT) continue;
                String work = registeredIdentity(source.origin).orElse("");
                if (!work.equals(identity)) {
                    if (source.sha256.equals(digest) || work.equals(alternate)
                            || registeredIdentity(source.address()).filter(alternate::equals).isPresent()) return null;
                    continue;
                }
                if (!inspect) continue;
                if (stale != null || !key.equals(originKey(source.origin))
                        || number != edition && !title.equals(referenceRows(notebook, paperId, number).get(key))
                        || !invalidated(archive, source)) return null;
                stale = source;
                if (number == edition) replaced = entry.getKey();
            }
        }
        var slot = new PublicSlot(file, owner, scope, title, items, replaced, stale);
        if (stale == null && !Files.notExists(slot.cache(), NOFOLLOW_LINKS)) return null;
        for (String id : items.keySet()) {
            if (slot.id().equalsIgnoreCase(id) && !id.equals(replaced)) return null;
        }
        return slot;
    }

    /**
     * Attach an already fetched public edition to one unambiguous reference. A prior registration,
     * removal or local conflict is never permission to replace a file or extend a page range.
     */
    public static synchronized boolean registerPublic(Notebook notebook, String paperId, int edition, Path profile,
                                                       String origin, String version, byte[] pdf) throws IOException {
        checkCancelled();
        if (pdf == null || pdf.length == 0 || pdf.length > PaperPdf.bookByteBudget() || version == null
                || version.isBlank() || origin == null || !PublicPreprint.supports(origin)) return false;
        PublicPreprint verified;
        try {
            verified = PublicPreprint.verify(origin, pdf);
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException | IllegalArgumentException invalid) {
            checkCancelled();
            return false;
        }
        return version.equals(verified.version()) && registerPublic(notebook, paperId, edition, profile, origin, verified);
    }

    /** Retain the official version checks with the exact snapshot that passed them. */
    public static synchronized boolean registerPublic(Notebook notebook, String paperId, int edition, Path profile,
                                                       String origin, PublicPreprint verified) throws IOException {
        return registerPublic(notebook, paperId, edition, profile, origin, origin, verified);
    }

    /** An alternative download has to identify this work independently of who suggested its URL. */
    public static synchronized boolean registerPublic(Notebook notebook, String paperId, int edition, Path profile,
                                                       String origin, String candidate, PublicPreprint verified) throws IOException {
        checkCancelled();
        if (verified == null || !verified.matches(candidate)) return false;
        byte[] bytes = verified.pdf();
        String digest = hash(bytes);
        var slot = publicSlot(notebook, paperId, edition, profile, origin, candidate, digest);
        if (slot == null || !verified.matches(origin)
                && !SourceIdentity.sameWork(origin, slot.title, candidate, verified, bytes)) return false;
        return locked(slot.file, () -> {
            if (!slot.equals(publicSlot(notebook, paperId, edition, profile, origin, candidate, digest))) return false;
            if (verified.receipt() != null && verified.receipt().route() != null) {
                for (String url : verified.receipt().route()) {
                    if (registeredIdentity(url).filter(id -> withdrawn(slot.file, paperId, id)).isPresent()) return false;
                }
            }
            Path cache = slot.cache();
            Object created = null;
            try {
                checkCancelled();
                try (var channel = FileChannel.open(cache, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                    created = RecoveryFiles.fileKey(cache);
                    var buffer = ByteBuffer.wrap(bytes);
                    while (buffer.hasRemaining()) channel.write(buffer);
                    channel.force(true);
                } catch (FileAlreadyExistsException conflict) {
                    return false;
                }
                String stamp = Storage.CACHE.identity(cache);
                int count = verified.pages();
                var source = new Source(slot.title, origin, verified.version(), "公开原文", slot.pages(count),
                        cache.getFileName().toString(), count, digest, stamp, verified.receipt(),
                        slot.provenance(origin, candidate));
                if (!validPages(source) || !slot.file.equals(latest(notebook, paperId, edition, profile))
                        || !notebook.store().readVersion(paperId, edition).equals(notebook.store().readDraft(paperId))
                        || notebook.kind(paperId) != Notebook.Kind.NOTES
                        || !slot.profileKey.equals(RecoveryFiles.fileKey(profile))
                        || !created.equals(RecoveryFiles.fileKey(cache))
                        || !RecoveryFiles.matches(cache, bytes) || !stamp.equals(Storage.CACHE.identity(cache))) return false;
                var changed = new TreeMap<>(slot.items);
                if (slot.replacedId != null) {
                    // Never overwrite the old file, including when its current bytes no longer match.
                    if (!invalidated(slot.file, slot.stale)) return false;
                    changed.remove(slot.replacedId);
                    String id = "H" + hash(JSON.writeValueAsBytes(slot.stale)).substring(0, 15);
                    if (changed.putIfAbsent(id, slot.stale.retired()) != null) return false;
                }
                changed.values().removeIf(prior -> prior.use() == Use.READING && prior.sha256.equals(digest));
                changed.put(slot.id(), source);
                checkCancelled();
                publish(slot.file, slot.items, changed, false);
                created = null;
                return true;
            } finally {
                if (created != null && created.equals(RecoveryFiles.fileKey(cache))) Files.delete(cache);
            }
        });
    }

    private static String originKey(String value) {
        if (value == null || value.contains("#") || value.contains("@") || value.contains("\\")) return null;
        String origin = value.strip();
        if (origin.contains("?")) return PublicAddress.publication(origin).map(URI::toString).orElse(null);
        var doi = DOI.matcher(origin);
        if (doi.matches()) return doi.group(1).toLowerCase(Locale.ROOT);
        try {
            URI uri = URI.create(origin);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return null;
            return "https://" + uri.getRawAuthority().toLowerCase(Locale.ROOT) + uri.getRawPath();
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Native editor only. The guide includes prior metadata for lookup, never a preselected file path. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var items = read(latest(notebook, paperId, edition, profile));
        StringBuilder form = new StringBuilder("""
                # 每次登记一份本机 PDF。确认后，查看档案会只读检查已登记文件。
                # 编号如 S1。来源填公开标识或出处。页码按 PDF 页序，如 5 或 5-8。
                # PDF 填本机绝对路径。更新时只填编号和改动字段，按提示填确认码。
                # 来源、版本或 PDF 内容变动后，请按原件重新填写页码。页码相同也要填写。
                # 移除时只填操作和编号，再按提示确认。不会删除 PDF。本篇后续版本也不会自动重新获取已移除的公开原件。
                # 操作改为「查找」，只填关键词，可查本版题名、出处、版本和用途。
                # 操作改为「定位」，填编号和关键词，只查已登记页，不保存查询。
                # 扫描页可显示本机识别候选，请对照原件核实。
                操作=登记
                编号=
                题名=
                来源=
                版本=
                用途=
                页码=
                PDF=
                确认码=
                关键词=
                """);
        items.forEach((id, item) -> form.append("\n# ").append(id).append(item.label()).append(" · ").append(item.title)
                .append(" · ").append(item.origin).append(" · ").append(item.version).append(" · ").append(item.purpose)
                .append(item.address().equals(item.origin) ? "" : " · 副本 " + item.address())
                .append(" · 第 ").append(item.pages).append(" 页\n# SHA-256 ").append(item.sha256).append('\n'));
        if (edition > 1) {
            // Opening the native editor reads the previous registry, never the PDFs it points to.
            try {
                var previous = read(index(notebook, paperId, edition - 1, profile));
                if (previous.keySet().stream().anyMatch(id -> !items.containsKey(id))) {
                    form.append("\n# 上版登记（第 ").append(edition - 1).append(" 版）。下列资料尚未沿用。\n")
                            .append("# 两版书目相同且原件未变时，填「操作=沿用」和一个上版编号，其余留空。\n")
                            .append("# 核对页码、版本和原件摘要，再按提示填确认码。仅授权本机查原页，不沿用核验结论。\n");
                    previous.forEach((id, item) -> {
                        if (item.use() == Use.CURRENT && !items.containsKey(id)) form.append("# ").append(id).append(" · ").append(item.title)
                                .append(" · ").append(item.origin).append(" · ").append(item.version)
                                .append(" · 第 ").append(item.pages).append(" 页 · SHA-256 ")
                                .append(item.sha256).append('\n');
                    });
                }
            } catch (IOException unavailable) {
                form.append("\n# 上版登记无法核对，请直接登记本版资料。\n");
            }
        }
        return form.toString();
    }

    /** Register one source. Rebinding and removal require a short confirmation bound to the exact old and new data. */
    public static synchronized String save(Notebook notebook, String paperId, int edition, Path gameHome,
                                           Path profile, String form) throws IOException {
        Path file = latest(notebook, paperId, edition, profile);
        var fields = parse(form);
        String id = fields.get("编号");
        var items = read(file);
        if (fields.get("操作").equals("查找") || fields.get("操作").equals("定位")) {
            return lookup(file, items, fields);
        }
        if (fields.get("操作").equals("沿用")) {
            return reuse(notebook, paperId, edition, profile, file, items, fields);
        }
        Source old = items.get(id);
        boolean remove = "移除".equals(fields.get("操作"));
        if (old != null && old.use() != Use.CURRENT && !remove) return "此记录仅供查阅。核清出处后请用新编号登记原件。";
        if (remove && old == null) return "当前版本没有这个编号，未移除资料。";
        Source next = remove ? null : inspect(file, fields, old);
        if (!remove && old != null && !fields.containsKey("页码") && (!old.sha256.equals(next.sha256)
                || !old.origin.equals(next.origin) || !old.version.equals(next.version))) {
            return "来源、版本或 PDF 内容已变。请按原件重新填写页码（共 " + next.count + " 页）。原登记仍保留。";
        }
        if (!remove && !validPages(next)) throw new IOException("页码顺序或范围有误。共 " + next.count + " 页。");
        if (!remove && next.equals(old)) return "登记内容未变化。";
        String reason = remove ? "只移除本版本的登记" : "新增资料";
        if (old != null) {
            if (!remove) {
                reason = old.path.equals(next.path) ? "原位置" : "位置已变";
                reason += !old.sha256.equals(next.sha256) ? "，PDF 内容已变，请重新核对页码"
                        : !old.identity.equals(next.identity) ? "，文件记录已变，内容一致" : "，内容一致";
                if (!old.origin.equals(next.origin) || !old.version.equals(next.version)) {
                    reason += "，来源或版本已变";
                }
                if (!old.pages.equals(next.pages)) {
                    reason += "，PDF 页码由第 " + old.pages + " 页改为第 " + next.pages + " 页";
                }
            }
            String token = hash(JSON.writeValueAsBytes(java.util.Arrays.asList(file.getFileName().toString(),
                    id, old, next))).substring(0, 12);
            if (!token.equals(fields.get("确认码"))) {
                return reason + "。原登记仍保留。确认时用相同的输入，另填\n确认码=" + token;
            }
        } else if (fields.containsKey("确认码")) {
            return "原登记已不存在，请重新核对编号。";
        }
        var changed = new TreeMap<>(items);
        if (remove) changed.remove(id);
        else changed.put(id, next);
        if (!file.equals(latest(notebook, paperId, edition, profile))) throw new IOException("稿件已变化，请重新打开。");
        // Keep the player's choice even when removing the last pointer or rebinding its ID.
        var removed = new ArrayList<Path>();
        if (old != null && (remove || !old.origin.equals(next.origin))) {
            var addresses = new java.util.HashSet<>(List.of(old.origin, old.address()));
            if (old.receipt != null && old.receipt.route() != null) addresses.addAll(old.receipt.route());
            for (String address : addresses) registeredIdentity(address)
                    .ifPresent(key -> removed.add(removal(file, publicScope(paperId, key))));
            removed.add(removal(file, publicScope(paperId, "sha256:" + old.sha256)));
        }
        write(file, items, changed, null, removed);
        return remove ? "已移除 " + id + " 的登记。没有删除或读取 PDF。"
                : "已登记 " + id + " · " + reason + "\n第 " + next.pages + " 页，共 " + next.count
                + " 页\nSHA-256 " + next.sha256 + "\n原件留在本机。" + related(items, id, next);
    }

    /**
     * Called after an authorized research edit. Carry only the previous edition's exact local
     * pointers and page ranges. An existing registry, including an empty one, belongs to the player.
     * No PDF contents, quotations or audit results are transferred.
     *
     * @return the number of registrations added to a new index
     */
    public static synchronized int carryUnchanged(Notebook notebook, String paperId, int edition, Path profile)
            throws IOException {
        checkCancelled();
        if (edition < 2 || profile == null || notebook.kind(paperId) != Notebook.Kind.NOTES
                || notebook.store().open(paperId).versions().size() != edition) return 0;
        Path file = latest(notebook, paperId, edition, profile);
        if (!Files.notExists(file, NOFOLLOW_LINKS)) return 0;
        Path previous = index(notebook, paperId, edition - 1, profile);
        var prior = read(previous);
        if (prior.isEmpty()) return 0;
        Object directory = RecoveryFiles.fileKey(file.getParent());
        var oldUrls = new HashMap<String, String>();
        var newUrls = new HashMap<String, String>();
        var oldRows = referenceRows(notebook, paperId, edition - 1, oldUrls);
        var newRows = referenceRows(notebook, paperId, edition, newUrls);
        var publicIds = new HashMap<String, String>();
        var digests = new HashMap<String, String>();
        prior.forEach((id, source) -> {
            if (source.use() != Use.CURRENT) return;
            registeredIdentity(source.origin).ifPresent(work -> publicIds.merge(work, id, (a, b) -> ""));
            digests.merge(source.sha256, id, (a, b) -> "");
        });
        var groups = new HashMap<String, Map<String, Source>>();
        var corrected = new java.util.ArrayList<PublicSlot>();
        var carried = new TreeMap<String, Source>();
        for (var entry : prior.entrySet()) {
            checkCancelled();
            var source = entry.getValue();
            if (source.use() != Use.CURRENT) continue;
            String key = originKey(source.origin);
            if (key == null) continue;
            String row = oldRows.get(key);
            String next = newRows.get(key);
            if (row == null || row.isEmpty() || next == null || next.isEmpty()) continue;
            if (row.equals(next)) {
                groups.computeIfAbsent(key, ignored -> new HashMap<>()).put(entry.getKey(), source);
                continue;
            }
            // A corrected description need not invalidate the exact version already obtained here.
            // A second registration, duplicate reference or alternate URL makes this ambiguous.
            String work = registeredIdentity(source.origin).orElse(null);
            if (work == null || !entry.getKey().equals(publicIds.get(work))
                    || !entry.getKey().equals(digests.get(source.sha256))
                    || !source.origin.equals(oldUrls.get(work)) || !source.origin.equals(newUrls.get(work))
                    || !source.title.equals(row) || !source.purpose.equals("公开原文")) continue;
            var slot = new PublicSlot(file, RecoveryFiles.fileKey(file.getParent().getParent()),
                    publicScope(paperId, work), next, prior, null, null);
            if (entry.getKey().equals(slot.id()) && verifiedPublicCopy(slot, source)) {
                corrected.add(slot);
                carried.put(slot.id(), new Source(next, source.origin, source.version, source.purpose,
                        source.pages, source.path, source.count, source.sha256, source.identity, source.receipt, source.provenance));
            }
        }
        for (var group : groups.values()) {
            checkCancelled();
            // Check ambiguity before probing the original. A missing conflicting file must
            // not let us silently select the other version. Never fill gaps between ranges.
            Source first = group.values().iterator().next();
            if (!group.values().stream().allMatch(first::sameDocument)) continue;
            try {
                if (verifiedBytes(previous, first) != null) carried.putAll(group);
            } catch (IOException | InvalidPathException | SecurityException unavailable) {
                checkCancelled();
            }
        }
        checkCancelled();
        if (carried.isEmpty()) return 0;
        boolean created = write(file, Map.of(), carried, () -> {
            for (var slot : corrected) {
                if (!slot.profileKey.equals(RecoveryFiles.fileKey(file.getParent().getParent()))
                        || !Files.notExists(removal(file, slot.scope), NOFOLLOW_LINKS)
                        || !prior.get(slot.id()).identity.equals(Storage.CACHE.identity(prior.get(slot.id()).file(slot.file)))) return false;
            }
            return directory.equals(RecoveryFiles.fileKey(file.getParent()))
                    && notebook.kind(paperId) == Notebook.Kind.NOTES
                    && file.equals(latest(notebook, paperId, edition, profile))
                    && previous.equals(index(notebook, paperId, edition - 1, profile))
                    && notebook.store().readVersion(paperId, edition).equals(notebook.store().readDraft(paperId))
                    && prior.equals(read(previous));
        });
        return created ? carried.size() : 0;
    }

    private static boolean verifiedPublicCopy(PublicSlot slot, Source source) throws IOException {
        // Only a managed basename can point to our cached copy. A player's absolute path never can.
        // Rechecking a stamp or a receipt's heading needs page one, even for a narrowed range.
        if (source.storage() != Storage.CACHE || !source.path.startsWith("public-" + slot.scope)
                || range(source.pages).first != 1
                || !(source.origin.endsWith("/" + source.version) || source.origin.endsWith("/" + source.version + ".pdf"))
                || !Files.notExists(removal(slot.file, slot.scope), NOFOLLOW_LINKS)) return false;
        try {
            byte[] bytes = verifiedBytes(slot.file, source);
            if (bytes == null) return false;
            return PublicPreprint.verifyCached(source.origin, source.version, source.count, bytes, source.receipt);
        } catch (IOException | SecurityException unavailable) {
            checkCancelled();
            return false;
        }
    }

    // The manual editor still requires an explicit confirmation for each selected pointer.
    private static String reuse(Notebook notebook, String paperId, int edition, Path profile, Path file,
                                Map<String, Source> items, Map<String, String> fields) throws IOException {
        checkCancelled();
        if (!List.of("操作", "编号", "确认码").containsAll(fields.keySet())) {
            return "沿用只填上版编号和确认码。要更换文件或页码，请在本版另行登记。";
        }
        String id = fields.get("编号");
        if (edition < 2) return "本篇没有上一版，请直接登记资料。";
        if (items.containsKey(id)) return "本版已登记这个编号，未覆盖现有资料。";
        Path previous = index(notebook, paperId, edition - 1, profile);
        Source source = read(previous).get(id);
        if (source == null) return "上版没有这个编号，未沿用资料。";
        if (source.use() != Use.CURRENT) return "上版记录仅供查阅，请核对出处并登记原件。";
        String key = originKey(source.origin);
        String oldRow = key == null ? null : referenceRows(notebook, paperId, edition - 1).get(key);
        if (oldRow == null || oldRow.isEmpty() || !oldRow.equals(referenceRows(notebook, paperId, edition).get(key))) {
            return "两版没有唯一且相同的书目与公开来源。请核对本版参考文献并重新登记。";
        }
        if (items.values().stream().anyMatch(other -> other.use() == Use.CURRENT
                && key.equals(originKey(other.origin)) && !source.sameDocument(other))) {
            return "本版同一来源已经登记了不同的文件或版本，请先核对资料档案。";
        }
        try {
            if (verifiedBytes(previous, source) == null) return "上版原件或内容已变，请核对本版原件和页码后重新登记。";
        } catch (IOException | SecurityException unavailable) {
            checkCancelled();
            return "上版原件无法核对，请检查读取权限并在本版重新登记。";
        }
        checkCancelled();
        String token = hash(JSON.writeValueAsBytes(List.of("reuse", previous.toString(), file.toString(),
                id, source, items))).substring(0, 12);
        if (!token.equals(fields.get("确认码"))) {
            return "尚未沿用。请核对 " + id + " 从第 " + (edition - 1) + " 版到第 " + edition + " 版的登记。"
                    + "\n原件第 " + source.pages + " 页，共 " + source.count + " 页。SHA-256 " + source.sha256
                    + "\n仅限本机核对原页，仍须重新核验引用。确认时再填「操作=沿用」和相同编号，另填\n确认码=" + token;
        }
        if (!file.equals(latest(notebook, paperId, edition, profile))
                || !previous.equals(index(notebook, paperId, edition - 1, profile))
                || !source.equals(read(previous).get(id))) {
            return "稿件或上版资料已经变化，未沿用。请重新打开并核对。";
        }
        var changed = new TreeMap<>(items);
        changed.put(id, source);
        checkCancelled();
        write(file, items, changed);
        return "第 " + edition + " 版已沿用 " + id + " 的登记。仅授权在本机核对原件第 " + source.pages
                + " 页。没有复制或发送 PDF，引用仍须重新核验。";
    }

    // The same public link may lead to another revision. Match the bibliographic description too,
    // allowing a renumbered entry but never substituting a mention in the body for a reference.
    private static Map<String, String> referenceRows(Notebook notebook, String paperId, int edition) throws IOException {
        return referenceRows(notebook, paperId, edition, null);
    }

    private static Map<String, String> referenceRows(Notebook notebook, String paperId, int edition,
                                                     Map<String, String> publicUrls) throws IOException {
        var draft = notebook.draft(paperId, edition);
        if (draft.isEmpty()) return Map.of();
        boolean references = false;
        var rows = new HashMap<String, String>();
        for (String line : draft.get().body().split("\\R")) {
            String text = line.strip();
            if (text.equalsIgnoreCase("# References")) {
                if (references) return Map.of();
                references = true;
            } else if (references && !text.isEmpty()) {
                var match = REFERENCE.matcher(text);
                if (!match.matches()) return Map.of();
                BibliographySources parsed;
                try {
                    parsed = BibliographySources.parse(match.group(1));
                } catch (IOException invalid) {
                    return Map.of();
                }
                String url = parsed.candidates().getFirst();
                String key = originKey(url);
                if (publicUrls != null) registeredIdentity(url)
                        .ifPresent(work -> publicUrls.merge(work, url, (a, b) -> ""));
                // A duplicate public origin stays ambiguous even if its descriptions match.
                if (key != null) rows.merge(key, SourcePages.normalize(parsed.description()), (a, b) -> "");
            }
        }
        return rows;
    }

    private static String related(Map<String, Source> items, String id, Source next) {
        var doi = DOI.matcher(next.origin);
        String key = doi.matches() ? doi.group(1) : "";
        String sameFile = "", conflictingDoi = "";
        for (var entry : items.entrySet()) {
            if (id.equals(entry.getKey())) continue;
            Source other = entry.getValue();
            if (next.sha256.equals(other.sha256)) {
                if (sameFile.isEmpty()) sameFile = entry.getKey();
            } else if (!key.isEmpty() && conflictingDoi.isEmpty()) {
                var previous = DOI.matcher(other.origin);
                if (previous.matches() && key.equalsIgnoreCase(previous.group(1))) conflictingDoi = entry.getKey();
            }
            if (!sameFile.isEmpty() && (key.isEmpty() || !conflictingDoi.isEmpty())) break;
        }
        return (sameFile.isEmpty() ? "" : "\n本版 " + sameFile + " 的登记摘要相同。请核对引用页码，两条登记各自保留。")
                + (conflictingDoi.isEmpty() ? "" : "\n本版 " + conflictingDoi + " 的 DOI 相同，登记摘要不同。请核对前作版本和页码。");
    }

    private static String lookup(Path file, Map<String, Source> items, Map<String, String> fields) {
        String term = SourcePages.fold(fields.getOrDefault("关键词", ""));
        if (term.isEmpty() || !List.of("操作", "编号", "关键词").containsAll(fields.keySet()))
            return "未开始查找。请填写关键词，登记和移除字段留空。";
        String id = fields.get("编号");
        if (id != null && !items.containsKey(id)) return "本版没有该编号，请先核对资料档案。";
        if (fields.get("操作").equals("定位")) {
            if (id == null) return "请指定一份已登记资料的编号和关键词。";
            return locate(file, id, items.get(id), term);
        }
        StringBuilder rows = new StringBuilder();
        int matches = 0;
        for (var entry : items.entrySet()) {
            if (Thread.currentThread().isInterrupted()) return "已取消查找。";
            if (id != null && !entry.getKey().equals(id)) continue;
            Source source = entry.getValue();
            if (List.of(source.title, source.origin, source.version, source.purpose).stream()
                    .noneMatch(value -> SourcePages.fold(value).contains(term))) continue;
            if (++matches <= 16) {
                rows.append('\n').append(entry.getKey()).append(" · 第 ").append(source.pages)
                        .append(" 页").append(source.label());
                if (source.use() != Use.HISTORY) rows.append(" · ").append(status(file, source).detail);
            }
        }
        return "本版登记资料匹配 " + matches + " 条。" + (matches > 16 ? "仅列前 16 条，请缩小范围。" : "")
                + rows + "\n在「登记资料」按编号查看版本，选「定位」查原文页码。";
    }

    private static String locate(Path file, String id, Source source, String term) {
        try {
            byte[] bytes = verifiedBytes(file, source);
            if (bytes == null) return "文件内容或记录已变。请重新核对并登记后定位。";
            var pages = range(source.pages);
            if (pages == null) throw new IOException();
            String locations = source.storage().parse(bytes,
                    document -> SourcePages.locate(document, source.count, pages.first, pages.last, term));
            checkCancelled();
            if (!source.equals(read(file).get(id)) || !source.identity.equals(source.storage().identity(source.file(file))))
                return "文件内容或记录已变。请重新核对并登记后定位。";
            return id + " · 仅查登记的第 " + source.pages + " 页\n" + locations;
        } catch (IOException | RuntimeException unreadable) {
            return Thread.currentThread().isInterrupted() ? "已取消定位。"
                    : "未完成定位。原件或文字层不可读，或文字量超过限制。请对照原件。";
        }
    }

    private static byte[] verifiedBytes(Path registry, Source source) throws IOException {
        Path path = source.file(registry);
        var storage = source.storage();
        if (!source.identity.equals(storage.identity(path))) return null;
        byte[] bytes = storage.bytes(path);
        return source.identity.equals(storage.identity(path)) && source.sha256.equals(hash(bytes)) ? bytes : null;
    }

    private static Map<String, String> parse(String form) throws IOException {
        if (form == null || form.length() > LIMIT) throw new IOException("请核对资料表单大小。");
        Map<String, String> fields = new HashMap<>();
        for (String row : form.lines().toList()) {
            String line = row.strip();
            if (line.isBlank() || line.startsWith("#")) continue;
            int split = line.indexOf('=');
            if (split < 1) throw new IOException("请按字段名和等号填写资料。");
            String name = line.substring(0, split).strip();
            String value = line.substring(split + 1).strip();
            if (!KEYS.contains(name) || fields.putIfAbsent(name, value) != null
                    || value.length() > (name.equals("PDF") ? 2048 : 180)
                    || value.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
                throw new IOException("请检查字段名称、重复字段及填写长度。");
            }
        }
        fields.values().removeIf(String::isEmpty);
        if (!List.of("登记", "移除", "查找", "定位", "沿用").contains(fields.getOrDefault("操作", ""))) {
            throw new IOException("操作请填登记、移除、查找、定位或沿用。");
        }
        boolean query = fields.get("操作").equals("查找") || fields.get("操作").equals("定位");
        if (!query && fields.containsKey("关键词")) throw new IOException("仅查找和定位时填写关键词。");
        if ((!query || fields.containsKey("编号")) && !fields.getOrDefault("编号", "").matches("[A-Za-z][A-Za-z0-9_-]{0,15}")) {
            throw new IOException("编号请用英文字母开头，最多 16 个字母、数字、短横线或下划线。");
        }
        return fields;
    }

    private static Source inspect(Path registry, Map<String, String> fields, Source old) throws IOException {
        String title = fields.getOrDefault("题名", old == null ? "" : old.title);
        String origin = fields.getOrDefault("来源", old == null ? "" : old.origin);
        String version = fields.getOrDefault("版本", old == null ? "" : old.version);
        String purpose = fields.getOrDefault("用途", old == null ? "" : old.purpose);
        String pages = fields.getOrDefault("页码", old == null ? "" : old.pages);
        String path = fields.getOrDefault("PDF", old == null ? "" : old.path);
        if (origin.matches("(?i)(?:file:.*|[a-z]:[\\\\/].*|[\\\\/].*|https?://.*[?@].*)")
                && originKey(origin) == null) {
            throw new IOException("来源请填公开标识或出处，不要填文件路径或带访问参数的链接。");
        }
        if (title.isBlank() || origin.isBlank() || version.isBlank() || path.isBlank()) {
            throw new IOException("首次登记请填写题名、公开来源、版本、页码和本机 PDF 路径。");
        }
        if (range(pages) == null) throw new IOException("页码请用正整数或连续范围，如 5-8。");
        Source selected;
        try {
            boolean useRegistered = old != null && !fields.containsKey("PDF");
            Path pdf = useRegistered ? old.file(registry) : local(path);
            Storage storage = useRegistered ? old.storage() : Storage.LOCAL;
            String stamp = storage.identity(pdf);
            byte[] content = storage.bytes(pdf);
            int count = storage.parse(content, PDDocument::getNumberOfPages);
            String digest = hash(content);
            var receipt = useRegistered && old.identity.equals(stamp) && old.origin.equals(origin)
                    && old.version.equals(version) && old.sha256.equals(digest) ? old.receipt : null;
            selected = new Source(title, origin, version, purpose, pages, useRegistered ? old.path : pdf.toString(),
                    count, digest, stamp, receipt, useRegistered && old.origin.equals(origin) ? old.provenance : null);
            if (!stamp.equals(storage.identity(pdf))) throw new IOException();
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("请指定可读、未加密的本机 PDF，并核对可用内存。不支持网络路径或链接。");
        }
        return selected;
    }

    private record Range(int first, int last) {}

    private static Range range(String pages) {
        var match = PAGES.matcher(pages);
        if (!match.matches()) return null;
        try {
            int first = Integer.parseInt(match.group(1));
            int last = match.group(2) == null ? first : Integer.parseInt(match.group(2));
            return first <= last ? new Range(first, last) : null;
        } catch (NumberFormatException overflow) {
            return null;
        }
    }

    private static boolean validPages(Source source) {
        var pages = range(source.pages);
        return pages != null && pages.last <= source.count;
    }

    private enum Status {
        UNSTABLE("读取时文件变化，请再次查看。", "读取期间有变化，待核"),
        CHANGED("内容已变，原页码待核。请确认文件是否已替换。", "文件已变，原页码待核"),
        SAME("内容一致。", "文件字节与登记一致"),
        REPLACED("文件记录已变，内容一致。请核对是否已替换。", "文件记录已变，字节一致"),
        UNAVAILABLE("原位置不可读或已移动。请核对后按原编号重新登记。", "原件不可读，待核");

        final String detail;
        final String summary;

        Status(String detail, String summary) {
            this.detail = detail;
            this.summary = summary;
        }
    }

    private static Status status(Path registry, Source source) {
        try {
            Path pdf = source.file(registry);
            var storage = source.storage();
            String before = storage.identity(pdf);
            byte[] bytes = storage.bytes(pdf);
            if (!before.equals(storage.identity(pdf))) return Status.UNSTABLE;
            if (!hash(bytes).equals(source.sha256)) return Status.CHANGED;
            return before.equals(source.identity) ? Status.SAME : Status.REPLACED;
        } catch (IOException | RuntimeException unavailable) {
            return Status.UNAVAILABLE;
        }
    }

    private static Path local(String value) throws IOException {
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() > 1) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.replace('\\', '/').startsWith("//") || !value.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new IOException();
        }
        Path path = Path.of(value);
        if (!path.isAbsolute() || !path.equals(path.normalize())) throw new IOException();
        return path;
    }

    static String hash(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static Path latest(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        Path file = index(notebook, paperId, edition, profile);
        if (notebook.store().open(paperId).versions().size() != edition) {
            throw new IOException("历史版本只供查阅。请在最新版登记资料。");
        }
        return file;
    }

    private static Path index(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        try {
            String manuscript = notebook.store().readVersion(paperId, edition);
            String scope = hash((paperId + "\n" + edition + "\n" + manuscript).getBytes(UTF_8));
            return profile.toAbsolutePath().normalize().resolve("sources").resolve(scope + ".json");
        } catch (IOException | InvalidPathException invalid) {
            throw new IOException("请先选择已保存且原稿完整的论文版本。");
        }
    }

    private static Map<String, Source> read(Path file) throws IOException {
        try {
            Path dir = file.getParent();
            if (Files.notExists(dir, NOFOLLOW_LINKS)) return Map.of();
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !dir.equals(dir.toRealPath())) throw new IOException();
            if (Files.notExists(file, NOFOLLOW_LINKS)) return Map.of();
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.equals(file.toRealPath())) throw new IOException();
            byte[] bytes = RecoveryFiles.read(file, LIMIT);
            Archive saved = JSON.readValue(bytes, Archive.class);
            if (!saved.scope.equals(file.getFileName().toString())
                    || !saved.checksum.equals(hash(JSON.writeValueAsBytes(saved.items)))) throw new IOException();
            for (var entry : saved.items.entrySet()) {
                if (!entry.getKey().matches("[A-Za-z][A-Za-z0-9_-]{0,15}") || entry.getValue() == null
                        || !validPages(entry.getValue())
                        || !entry.getValue().sha256.matches("[0-9a-f]{64}")) throw new IOException();
                var source = entry.getValue();
                if (source.receipt != null && (!CACHE_NAME.matcher(source.path).matches()
                        || !source.receipt.matches(source.address(), source.version, source.sha256))) throw new IOException();
            }
            return new TreeMap<>(saved.items);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("本机资料索引不可用，请检查或恢复该版本的档案。");
        }
    }

    private static void write(Path file, Map<String, Source> prior, Map<String, Source> items) throws IOException {
        write(file, prior, items, null);
    }

    @FunctionalInterface
    private interface CreationCheck {
        boolean current() throws IOException;
    }

    private static boolean write(Path file, Map<String, Source> prior, Map<String, Source> items,
                                 CreationCheck createOnly) throws IOException {
        return write(file, prior, items, createOnly, List.of());
    }

    private static boolean write(Path file, Map<String, Source> prior, Map<String, Source> items,
                                 CreationCheck createOnly, List<Path> removed) throws IOException {
        return locked(file, () -> {
            if (createOnly != null) {
                if (!Files.notExists(file, NOFOLLOW_LINKS) || !createOnly.current()) return false;
                checkCancelled();
            }
            if (!removed.isEmpty()) {
                if (!read(file).equals(prior)) throw new IOException();
                // Persist the denial before dropping the old pointer. It contains no PDF or path.
                for (Path marker : removed) mark(marker);
                if (items.isEmpty()) mark(knownEmpty(file));
            }
            publish(file, prior, items, createOnly != null);
            return true;
        });
    }

    private static void mark(Path file) throws IOException {
        try {
            Files.createFile(file);
        } catch (FileAlreadyExistsException exists) {
            RecoveryFiles.read(file, 0);
        }
    }

    private static boolean locked(Path file, CreationCheck action) throws IOException {
        Path dir = file.getParent();
        try {
            Object profile = RecoveryFiles.fileKey(dir.getParent());
            if (Files.notExists(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir);
            Object folder = RecoveryFiles.fileKey(dir);
            try (var channel = FileChannel.open(dir.resolve("index.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.tryLock()) {
                if (lock == null || !profile.equals(RecoveryFiles.fileKey(dir.getParent()))
                        || !folder.equals(RecoveryFiles.fileKey(dir))) throw new IOException();
                RecoveryFiles.fileKey(dir.resolve("index.lock"));
                return action.current();
            }
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException | RuntimeException conflict) {
            throw new IOException("未保存资料，请重新打开并核对本机档案和目录权限。");
        }
    }

    private static void publish(Path file, Map<String, Source> prior, Map<String, Source> items,
                                boolean createOnly) throws IOException {
        String checksum = hash(JSON.writeValueAsBytes(items));
        byte[] bytes = JSON.writeValueAsBytes(new Archive(file.getFileName().toString(), checksum, items));
        if (bytes.length > LIMIT) throw new IOException();
        Path temp = Files.createTempFile(file.getParent(), "source-", ".tmp");
        try {
            Files.write(temp, bytes, WRITE, NOFOLLOW_LINKS);
            if (createOnly || prior.isEmpty() && Files.notExists(file, NOFOLLOW_LINKS)) Files.move(temp, file);
            else {
                if (!read(file).equals(prior)) throw new IOException();
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
