package com.xenoamess.cyan_potion.laevateinn.migration;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyRegistry.key;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Local inventory of a legacy workspace. No checkout, copying, execution or authorization.
 * Treat all labels, paths, digests and manuscripts as private until separately reviewed.
 */
public final class LegacyPreview {
    /** Hard stops for a single preview, in addition to a 1 MiB metadata cap. */
    public record Limits(int entries, int depth, long fileBytes, long totalBytes) {
        public Limits {
            if (entries < 1 || depth < 1 || depth > 64 || fileBytes < 1 || totalBytes < 1) {
                throw new IllegalArgumentException("无效的迁移预览限制");
            }
        }
    }

    /** Maximum 50,000 entries, 16 levels, 64 MiB per file and 2 GiB of candidate content. */
    public static final Limits DEFAULT = new Limits(50_000, 16, 64L << 20, 2L << 30);

    /** The observed use of a file does not imply that it is safe to open or execute. */
    public enum Kind { MAIN, SOURCE, ATTACHMENT, PDF, BIBLIOGRAPHY, LEAN, LEAN_LOCK, EVIDENCE, EXPERIMENT }

    /** Relative to the candidate directory. No file body appears in the report. */
    public record Item(String path, Kind kind, long bytes, String sha256) {
        @Override public String toString() { return "Item[" + kind + ", bytes=" + bytes + "]"; }
    }

    /** Reasons to review a candidate or repeat an incomplete scan. */
    public enum Issue {
        MISSING, EMPTY, NO_MAIN, AMBIGUOUS_MAIN, PDF_ONLY, BAD_PDF_HEADER, MISSING_LEAN_LOCK,
        UNPINNED_LEAN, CONFLICTING_LEAN, BAD_REFERENCE, BAD_METADATA, DUPLICATE_ID, DUPLICATE_TITLE, DUPLICATE_CONTENT, NAME_COLLISION,
        LINK_OR_SPECIAL, FILE_CHANGED, UNREADABLE, TOO_LARGE, DEPTH_LIMIT, ENTRY_LIMIT, TOTAL_LIMIT,
        PRIVATE_OMITTED, UNRECOGNIZED_OMITTED, POSSIBLE_IDENTITY, UNREGISTERED
    }

    /** Directory is one component under papers/. Historical metadata never advances a workflow. */
    public record Candidate(String directory, boolean indexed, boolean registered, boolean present,
                            String paperId, String title, String stage, String leanVersion,
                            List<Item> items, Set<Issue> issues) {
        public Candidate {
            items = List.copyOf(items);
            issues = Set.copyOf(issues);
        }

        @Override public String toString() {
            return "Candidate[items=" + items.size() + ", issues=" + issues + "]";
        }

        /** Recovery checks. Never repeat a path or URL supplied by a registry. */
        public List<String> recoveryHints() {
            if (registered && (issues.contains(Issue.EMPTY) || issues.contains(Issue.MISSING))) {
                return List.of("子模块未检出，请定位本机已检出的副本再预检");
            }
            if (issues.contains(Issue.EMPTY)) return List.of("请定位含原稿的本机副本");
            if (indexed && issues.contains(Issue.MISSING)) {
                return List.of("仅有索引，请从本机备份找回对应原稿再预检");
            }
            var hints = new ArrayList<String>();
            if (issues.contains(Issue.BAD_METADATA)) {
                hints.add("请核对 papers/INDEX.md 与 research/state.json 的论文编号和格式");
            }
            if (items.stream().anyMatch(item -> item.kind() == Kind.MAIN && item.path().toLowerCase(Locale.ROOT).endsWith(".tex"))) {
                if (issues.contains(Issue.UNREADABLE) || issues.contains(Issue.BAD_REFERENCE)) {
                    hints.add("请核对 TeX 主稿引用的分章、插图、书目和外部依赖");
                }
                if (issues.contains(Issue.TOO_LARGE)) {
                    hints.add("本篇 TeX 依赖预检最多读取 4 MiB 源码，超限部分需人工核对");
                }
            }
            return List.copyOf(hints);
        }

        /** Combined size of stable, recognized candidate files, excluding omitted entries. */
        public long bytes() {
            return items.stream().mapToLong(Item::bytes).sum();
        }
    }

    /** Global issues include unreadable registration data and incomplete tree enumeration. */
    public record Report(List<Candidate> papers, Set<Issue> issues) {
        public Report {
            papers = List.copyOf(papers);
            issues = Set.copyOf(issues);
        }

        /** Missing registration never prevents a read-only scan of actual local directories. */
        public List<String> recoveryHints() {
            if (issues.contains(Issue.ENTRY_LIMIT)) {
                return List.of("目录扫描未完成，请缩小预检范围后重试，暂不判定哪些原件缺失。");
            }
            if (issues.contains(Issue.MISSING)) {
                return List.of("请重新选择包含 papers 目录的旧工作区根目录。");
            }
            if (papers.stream().noneMatch(Candidate::indexed)) {
                return List.of("未识别到 papers/INDEX.md 的索引条目。仍可按本机目录预览，请逐篇核对编号和主稿。");
            }
            return List.of();
        }

        /** Only an estimate for the reviewed files, excluding any Git or staging overhead. */
        public long bytes() {
            return papers.stream().mapToLong(Candidate::bytes).sum();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?:^|[._ -])(?:private|identity|profile|orcid|authors?|credentials?|secrets?|keys?|tokens?|"
            + "passwords?|journal|submissions?|receipts?|letters?|signed|address|email|contacts?|"
            + "personal|auth|api[-_]?key|署名|身份|个人|私密|凭据)(?:$|[._ -])");
    private static final Set<String> SKIP = Set.of(".git", ".hg", ".svn", ".lake", "node_modules",
            "__pycache__", "target", "build", ".venv", "dist", "out");
    private final Limits limits;
    private final Map<String, Paper> papers = new TreeMap<>();
    private final Set<Issue> issues = new HashSet<>();
    private long remaining;
    private int entries;

    private LegacyPreview(Limits limits) {
        this.limits = limits;
        remaining = limits.totalBytes();
    }

    /** Read only the selected workspace, without consulting any configured game directory. */
    public static Report scan(Path workspace) throws IOException {
        return scan(workspace, null, DEFAULT);
    }

    /** If provided, the proposed target must be separate. Its contents are not scanned. */
    public static Report scan(Path workspace, Path target, Limits limits) throws IOException {
        Path root = PreviewFiles.root(workspace, false);
        if (target != null) {
            Path destination = PreviewFiles.root(target, true);
            if (destination.startsWith(root) || root.startsWith(destination)) {
                throw new IOException("迁入目录与来源重叠");
            }
        }
        return new LegacyPreview(limits).read(root);
    }

    // Rebuild only the selected on-disk candidate at copy time. Never trust a caller-supplied
    // list of paths or classifications. Batch-wide registry and duplicate checks remain in scan().
    static Candidate selected(Path workspace, String directory) throws IOException {
        var scanner = new LegacyPreview(DEFAULT);
        if (!LegacyRegistry.safe(directory) || skip(directory, scanner.issues)) throw new IOException();
        Path paper = PreviewFiles.root(workspace.resolve("papers").resolve(directory), false);
        var result = new Paper(directory);
        result.present = true;
        scanner.visit(paper, result, "", 1);
        result.dependencies();
        result.issues.addAll(scanner.issues);
        return result.freeze(true);
    }

    private Report read(Path root) {
        Path folder = root.resolve("papers");
        var registry = new LegacyRegistry(issues, limits.entries());
        registry.modules(root.resolve(".gitmodules"));
        try {
            if (Files.notExists(folder, NOFOLLOW_LINKS)) {
                issues.add(Issue.MISSING);
            } else if (!PreviewFiles.inspect(folder).isDirectory()) {
                issues.add(Issue.LINK_OR_SPECIAL);
            } else {
                registry.index(folder.resolve("INDEX.md"));
                for (Path path : children(folder)) {
                    String name = path.getFileName().toString();
                    if (name.equalsIgnoreCase("INDEX.md") || skip(name, issues)) continue;
                    try {
                        if (PreviewFiles.inspect(path).isDirectory()) {
                            Paper paper = papers.computeIfAbsent(name, Paper::new);
                            paper.present = true;
                            // Release snapshots after each paper, even if a directory becomes unreadable.
                            try {
                                visit(path, paper, "", 1);
                                paper.dependencies();
                            } finally {
                                paper.tex.clear();
                            }
                        }
                    } catch (IOException | DirectoryIteratorException problem) {
                        papers.computeIfAbsent(name, Paper::new).issues.add(PreviewFiles.reason(problem));
                    }
                }
            }
        } catch (IOException | DirectoryIteratorException problem) {
            issues.add(PreviewFiles.reason(problem));
        }

        for (String directory : registry.modules) papers.computeIfAbsent(directory, Paper::new).registered = true;
        for (String directory : registry.paths) papers.computeIfAbsent(directory, Paper::new).indexed = true;
        var unmatched = new HashMap<>(registry.ids);
        var conflicts = new HashMap<String, Paper>();
        for (Paper paper : papers.values()) {
            String id = key(paper.id);
            String directory = key(paper.directory);
            paper.indexed |= registry.ids.containsKey(id) || registry.ids.containsKey(directory);
            String listed = registry.listedIds.get(paper.directory);
            if (listed != null) {
                if (listed.isEmpty() || !id.isEmpty() && !listed.equals(id)) paper.issues.add(Issue.BAD_METADATA);
                // A linked ID can reveal a collision even without state.json. Keep it out of the archive.
                if (id.isEmpty()) id = listed;
            }
            paper.match(conflicts, Issue.DUPLICATE_ID, id);
            unmatched.remove(id);
            unmatched.remove(directory);
        }
        for (String id : unmatched.values()) {
            var missing = new Paper(id);
            missing.id = id;
            missing.indexed = true;
            papers.put(id, missing);
        }
        for (Paper p : papers.values()) {
            p.match(conflicts, Issue.NAME_COLLISION, p.directory);
            p.match(conflicts, Issue.DUPLICATE_TITLE, p.title);
            for (Item item : p.items) {
                if (item.kind() == Kind.MAIN && item.bytes() > 0 || item.kind() == Kind.PDF) {
                    p.match(conflicts, Issue.DUPLICATE_CONTENT, item.sha256());
                }
            }
        }
        boolean complete = !issues.contains(Issue.ENTRY_LIMIT);
        return new Report(papers.values().stream().map(p -> p.freeze(complete)).toList(), issues);
    }

    private List<Path> children(Path folder) throws IOException {
        var children = new ArrayList<Path>();
        try (var directory = Files.newDirectoryStream(folder)) {
            for (Path child : directory) {
                if (entries >= limits.entries()) {
                    issues.add(Issue.ENTRY_LIMIT);
                    break;
                }
                entries++;
                children.add(child);
            }
        }
        children.sort(Comparator.comparing(path -> path.getFileName().toString()));
        return children;
    }

    private static boolean skip(String name, Set<Issue> issues) {
        if (SKIP.contains(name.toLowerCase(Locale.ROOT))) return true;
        if (name.startsWith(".") || PRIVATE.matcher(name).find()) {
            issues.add(Issue.PRIVATE_OMITTED);
            return true;
        }
        if (!LegacyRegistry.safe(name)) {
            issues.add(Issue.BAD_REFERENCE);
            return true;
        }
        return false;
    }

    private void visit(Path folder, Paper paper, String prefix, int depth) throws IOException {
        for (Path path : children(folder)) {
            String name = path.getFileName().toString();
            if (!name.equals(".git")) paper.hasEntries = true;
            if (ProfileRecords.named(path)) {
                paper.issues.add(Issue.PRIVATE_OMITTED);
                continue;
            }
            if (skip(name, paper.issues)) continue;
            String relative = prefix + name;
            try {
                var attrs = PreviewFiles.inspect(path);
                if (attrs.isDirectory()) {
                    if (depth >= limits.depth()) paper.issues.add(Issue.DEPTH_LIMIT);
                    else visit(path, paper, relative + "/", depth + 1);
                } else {
                    inspect(path, attrs, paper, relative);
                }
            } catch (IOException | DirectoryIteratorException problem) {
                paper.issues.add(PreviewFiles.reason(problem));
            }
        }
    }

    private void inspect(Path path, BasicFileAttributes attrs, Paper paper, String relative) throws IOException {
        String lower = relative.toLowerCase(Locale.ROOT);
        Kind type = classify(lower);
        if (type == null) {
            paper.issues.add(Issue.UNRECOGNIZED_OMITTED);
            return;
        }
        boolean state = lower.equals("research/state.json");
        if (attrs.size() > limits.fileBytes() || state && attrs.size() > PreviewFiles.MAX_METADATA) {
            paper.issues.add(Issue.TOO_LARGE);
            return;
        }
        if (attrs.size() > remaining) {
            issues.add(Issue.TOTAL_LIMIT);
            paper.issues.add(Issue.TOTAL_LIMIT);
            return;
        }
        remaining -= attrs.size();
        boolean tex = (type == Kind.MAIN || type == Kind.SOURCE) && lower.endsWith(".tex");
        boolean keepSource = tex && attrs.size() <= paper.texRemaining;
        int prefix = state ? PreviewFiles.MAX_METADATA : keepSource ? Paper.TEX_LIMIT : 8192;
        var snapshot = PreviewFiles.snapshot(path, attrs, prefix);
        if (keepSource) {
            paper.tex.put(relative, snapshot.prefix());
            paper.texRemaining -= (int) attrs.size();
        } else if (tex) {
            paper.issues.add(Issue.TOO_LARGE);
        }
        if (type == Kind.PDF && !snapshot.prefix().startsWith("%PDF-")) {
            paper.issues.add(Issue.BAD_PDF_HEADER);
            return;
        }
        if (type == Kind.SOURCE && snapshot.prefix().contains("\\documentclass")) type = Kind.MAIN;
        if (snapshot.possibleIdentity()) paper.issues.add(Issue.POSSIBLE_IDENTITY);
        if (state) paper.state(snapshot.prefix());
        if (lower.equals("lean/lean-toolchain") || lower.equals("lean-toolchain")) {
            paper.lock(attrs.size() > 512 ? "" : snapshot.prefix());
        }
        paper.items.add(new Item(relative, type, attrs.size(), snapshot.digest()));
    }

    private static Kind classify(String relative) {
        String name = relative.substring(relative.lastIndexOf('/') + 1);
        String suffix = name.substring(name.lastIndexOf('.') + 1);
        if (name.equals("lean-toolchain") || name.equals("lake-manifest.json")) return Kind.LEAN_LOCK;
        if (name.equals("lakefile.toml") || suffix.equals("lean")) return Kind.LEAN;
        if (Set.of("bib", "bibtex", "ris", "csl").contains(suffix)) return Kind.BIBLIOGRAPHY;
        if (relative.startsWith("references/") || relative.startsWith("research/")) {
            return Set.of("md", "txt", "json", "csv", "pdf").contains(suffix) ? Kind.EVIDENCE : null;
        }
        if (suffix.equals("pdf")) return relative.startsWith("figures/") ? Kind.ATTACHMENT : Kind.PDF;
        if (relative.matches("(?:(?:src|manuscript|paper)/)?(?:main|paper|manuscript)\\.(?:tex|md|typ)")) {
            return Kind.MAIN;
        }
        return switch (suffix) {
            case "tex", "ltx", "typ" -> Kind.SOURCE;
            case "png", "jpg", "jpeg", "svg", "eps", "tikz", "csv", "tsv", "dat", "bst",
                    "sty", "cls", "txt", "md" -> Kind.ATTACHMENT;
            case "py", "cpp", "cc", "jl", "r", "ipynb" -> relative.startsWith("experiments/")
                    ? Kind.EXPERIMENT : null;
            default -> null;
        };
    }

    private static final class Paper {
        static final int TEX_LIMIT = 4 * 1024 * 1024;
        int texRemaining = TEX_LIMIT;
        final Map<String, String> tex = new HashMap<>();
        final String directory;
        final Set<Issue> issues = new HashSet<>();
        final List<Item> items = new ArrayList<>();
        boolean present, registered, indexed, hasEntries;
        String id = "", title = "", stage = "", leanVersion = "";

        Paper(String directory) {
            this.directory = directory;
        }

        // Static preflight only. Never resolve a manuscript-supplied path against the filesystem.
        void dependencies() {
            if (tex.isEmpty()) return;
            var mains = items.stream().filter(i -> i.kind() == Kind.MAIN).toList();
            if (mains.size() != 1 || !tex.containsKey(mains.getFirst().path())) return;
            var assets = new HashSet<String>();
            for (var item : items) {
                if (item.bytes() > 0 && (item.kind() == Kind.ATTACHMENT || item.kind() == Kind.PDF
                        || item.kind() == Kind.BIBLIOGRAPHY)) {
                    assets.add(item.path());
                }
            }
            var report = TexPreflight.inspect(mains.getFirst().path(), tex, assets);
            for (var issue : report.issues()) {
                switch (issue.kind()) {
                    case MISSING_FILE, LIMIT -> issues.add(Issue.UNREADABLE);
                    case INVALID_PATH, EXTERNAL_ACTION, INCLUDE_CYCLE -> issues.add(Issue.BAD_REFERENCE);
                    default -> { /* Editorial and formatting checks belong to the research desk. */ }
                }
            }
        }

        void match(Map<String, Paper> seen, Issue reason, String value) {
            if (value.isBlank()) return;
            var other = seen.putIfAbsent(reason + "/" + key(value), this);
            if (other != null && other != this) {
                issues.add(reason);
                other.issues.add(reason);
            }
        }

        void lock(String text) {
            try {
                String version = LeanToolchains.choose(text).version();
                if (version.equals("stable")) issues.add(Issue.UNPINNED_LEAN);
                else if (!leanVersion.isEmpty() && !version.equals(leanVersion)) issues.add(Issue.CONFLICTING_LEAN);
                else leanVersion = version;
            } catch (IllegalArgumentException unrecognized) {
                issues.add(Issue.UNPINNED_LEAN);
            }
        }

        void state(String text) {
            try {
                var node = JSON.readTree(text);
                if (!node.isObject()) throw new IOException();
                // Absent fields are optional. Never match an index entry using a coerced number or boolean.
                for (String field : List.of("paper_id", "title", "stage")) {
                    if (node.has(field) && !node.get(field).isTextual()) throw new IOException();
                }
                String rawId = node.path("paper_id").asText("");
                if (!rawId.isEmpty() && !LegacyRegistry.safe(rawId)) throw new IOException();
                String rawTitle = node.path("title").asText("");
                String rawStage = node.path("stage").asText("");
                if (rawTitle.length() > 512 || rawStage.length() > 128
                        || (rawStage + rawTitle).chars().anyMatch(Character::isISOControl)) throw new IOException();
                id = rawId;
                title = rawTitle;
                stage = rawStage;
            } catch (IOException invalid) {
                issues.add(Issue.BAD_METADATA);
            }
        }

        Candidate freeze(boolean complete) {
            if (complete && !present && !issues.contains(Issue.LINK_OR_SPECIAL) && !issues.contains(Issue.UNREADABLE)) {
                issues.add(Issue.MISSING);
            }
            if (present && !registered && !indexed) issues.add(Issue.UNREGISTERED);
            if (complete && present && !hasEntries && !issues.contains(Issue.UNREADABLE)) issues.add(Issue.EMPTY);
            long main = items.stream().filter(item -> item.kind() == Kind.MAIN).count();
            if (main > 1) issues.add(Issue.AMBIGUOUS_MAIN);
            else if (main == 0 && present && !items.isEmpty()) {
                issues.add(Issue.NO_MAIN);
                if (items.stream().noneMatch(i -> i.kind() == Kind.SOURCE)
                        && items.stream().anyMatch(i -> i.kind() == Kind.PDF)) issues.add(Issue.PDF_ONLY);
            }
            if (items.stream().anyMatch(i -> i.kind() == Kind.LEAN)
                    && items.stream().noneMatch(i -> i.path().equalsIgnoreCase("lean/lean-toolchain")
                    || i.path().equalsIgnoreCase("lean-toolchain"))) issues.add(Issue.MISSING_LEAN_LOCK);
            String pin = issues.contains(Issue.CONFLICTING_LEAN) || issues.contains(Issue.UNPINNED_LEAN)
                    ? "" : leanVersion;
            return new Candidate(directory, indexed, registered, present, id, title, stage, pin, items, issues);
        }
    }
}
