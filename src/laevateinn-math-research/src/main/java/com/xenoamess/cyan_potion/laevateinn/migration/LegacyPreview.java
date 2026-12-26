package com.xenoamess.cyan_potion.laevateinn.migration;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;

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
    public record Item(String path, Kind kind, long bytes, String sha256) {}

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
                            visit(path, paper, "", 1);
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
        var unmatched = new HashSet<>(registry.ids);
        for (Paper paper : papers.values()) {
            paper.indexed |= registry.ids.contains(paper.id) || registry.ids.contains(paper.directory);
            unmatched.remove(paper.id);
            unmatched.remove(paper.directory);
        }
        for (String id : unmatched) {
            var missing = new Paper(id);
            missing.id = id;
            missing.indexed = true;
            papers.put(id, missing);
        }
        var conflicts = new HashMap<String, Paper>();
        for (Paper p : papers.values()) {
            p.match(conflicts, Issue.NAME_COLLISION, p.directory);
            p.match(conflicts, Issue.DUPLICATE_ID, p.id);
            p.match(conflicts, Issue.DUPLICATE_TITLE, p.title);
            for (Item item : p.items) {
                if (item.kind() == Kind.MAIN && item.bytes() > 0 || item.kind() == Kind.PDF) {
                    p.match(conflicts, Issue.DUPLICATE_CONTENT, item.sha256());
                }
            }
        }
        return new Report(papers.values().stream().map(Paper::freeze).toList(), issues);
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
        Kind type = classify(relative.toLowerCase(Locale.ROOT));
        if (type == null) {
            paper.issues.add(Issue.UNRECOGNIZED_OMITTED);
            return;
        }
        boolean state = relative.equals("research/state.json");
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
        var snapshot = PreviewFiles.snapshot(path, attrs, state ? PreviewFiles.MAX_METADATA : 8192);
        if (type == Kind.PDF && !snapshot.prefix().startsWith("%PDF-")) {
            paper.issues.add(Issue.BAD_PDF_HEADER);
            return;
        }
        if (type == Kind.SOURCE && snapshot.prefix().contains("\\documentclass")) type = Kind.MAIN;
        if (snapshot.possibleIdentity()) paper.issues.add(Issue.POSSIBLE_IDENTITY);
        if (state) paper.state(snapshot.prefix());
        if (relative.equals("lean/lean-toolchain") || relative.equals("lean-toolchain")) {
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
        final String directory;
        final Set<Issue> issues = new HashSet<>();
        final List<Item> items = new ArrayList<>();
        boolean present, registered, indexed, hasEntries;
        String id = "", title = "", stage = "", leanVersion = "";

        Paper(String directory) {
            this.directory = directory;
        }

        void match(Map<String, Paper> seen, Issue reason, String key) {
            if (key.isBlank()) return;
            var other = seen.putIfAbsent(reason + "/" + key.strip().toLowerCase(Locale.ROOT), this);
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
                String rawId = node.path("paper_id").asText("");
                if (!rawId.isBlank() && !LegacyRegistry.safe(rawId)) throw new IOException();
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

        Candidate freeze() {
            if (!present && !issues.contains(Issue.LINK_OR_SPECIAL) && !issues.contains(Issue.UNREADABLE)) {
                issues.add(Issue.MISSING);
            }
            if (present && !registered && !indexed) issues.add(Issue.UNREGISTERED);
            if (present && !hasEntries && !issues.contains(Issue.UNREADABLE)) issues.add(Issue.EMPTY);
            long main = items.stream().filter(item -> item.kind() == Kind.MAIN).count();
            if (main > 1) issues.add(Issue.AMBIGUOUS_MAIN);
            else if (main == 0 && present && !items.isEmpty()) {
                issues.add(Issue.NO_MAIN);
                if (items.stream().noneMatch(i -> i.kind() == Kind.SOURCE)
                        && items.stream().anyMatch(i -> i.kind() == Kind.PDF)) issues.add(Issue.PDF_ONLY);
            }
            if (items.stream().anyMatch(i -> i.kind() == Kind.LEAN)
                    && items.stream().noneMatch(i -> i.path().equals("lean/lean-toolchain")
                    || i.path().equals("lean-toolchain"))) issues.add(Issue.MISSING_LEAN_LOCK);
            String pin = issues.contains(Issue.CONFLICTING_LEAN) || issues.contains(Issue.UNPINNED_LEAN)
                    ? "" : leanVersion;
            return new Candidate(directory, indexed, registered, present, id, title, stage, pin, items, issues);
        }
    }
}
