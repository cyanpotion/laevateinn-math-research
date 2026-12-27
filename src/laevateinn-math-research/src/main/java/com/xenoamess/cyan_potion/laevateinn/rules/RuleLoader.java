package com.xenoamess.cyan_potion.laevateinn.rules;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleManifest.require;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Loads a single, explicitly selected read-only library. No scripts or external links are executed. */
public final class RuleLoader {
    /** Research role used when preparing the model's view of a rules revision. */
    public enum Role { COORDINATOR, INDEPENDENT }

    /**
     * Immutable one-round view. Only text is intended for the model. Relative filenames and SHA-256
     * hashes are local provenance. Compare digest before reusing evidence or pairing two reviewers.
     */
    public record Snapshot(String text, String digest, Map<String, String> hashes) {
        /** Own the ordered dependency map even if the caller reuses its source. */
        public Snapshot {
            hashes = Collections.unmodifiableMap(new LinkedHashMap<>(hashes));
        }

        /** Ordered paths relative to the selected root, including local tools. */
        public List<String> paths() {
            return List.copyOf(hashes.keySet());
        }

        @Override
        public String toString() {
            return "Snapshot[" + digest + "]";
        }
    }

    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern PART = Pattern.compile("[\\p{L}\\p{N}_-][\\p{L}\\p{N}_. -]*");
    private static final Pattern ROLE_LINK = Pattern.compile(
            "(?i)!?\\[[^\\[\\]\\r\\n]*+\\]\\(\\h*+<?(?:[\\p{L}\\p{N}_./ -]*/)?"
                    + "REFERENCE_AUDIT_PROMPT\\.md#[^\\r\\n)]*+\\)");
    private static final Set<String> TOOLS = Set.of("analysis/review_topics.py", "analysis/render_review_zh.py");
    private static final String MANIFEST = "rules.json";
    private final Path root;
    private final Map<String, List<String>> approvals;
    private final String expectedDigest;

    /** For the trusted bundled math_research_public directory only. */
    public RuleLoader(Path publicRoot) {
        this(publicRoot, null, null);
    }

    private RuleLoader(Path root, Map<String, List<String>> approvals, String expectedDigest) {
        this.root = root.toAbsolutePath().normalize();
        this.approvals = approvals;
        this.expectedDigest = expectedDigest;
    }

    /** Enforce a reservation against the very snapshot used to build a request, without changing other readers. */
    public RuleLoader requiringDigest(String digest) {
        return new RuleLoader(root, approvals, Objects.requireNonNull(digest));
    }

    /**
     * For any user-selected directory, even one containing a public-format manifest.
     * Each document requires exact, locally approved excerpts keyed by relative path.
     * Approve each complete audit prompt section separately. A missing manifest uses the
     * documented legacy paths inside this directory only.
     */
    public static RuleLoader privateLibrary(Path root, Map<String, List<String>> approvedExcerpts) {
        var copy = new LinkedHashMap<String, List<String>>();
        approvedExcerpts.forEach((name, excerpts) -> copy.put(name, List.copyOf(excerpts)));
        return new RuleLoader(root, Map.copyOf(copy), null);
    }

    /** Reads fresh bytes for a research step from 0 through 7. */
    public Snapshot snapshot(int step, Role role) throws IOException {
        require(step >= 0 && step <= 7, "研究步骤应为 0 至 7");
        return load(Integer.toString(step), role);
    }

    /** Reads a named optional manifest entry such as reproduction or publication_watch. */
    public Snapshot snapshot(String optional, Role role) throws IOException {
        require(optional != null && optional.matches("[a-z][a-z_]*"), "可选任务名称无效");
        return load(optional, role);
    }

    private Snapshot load(String task, Role role) throws IOException {
        Objects.requireNonNull(role);
        Snapshot result = stable(() -> new Read().snapshot(task, role));
        require(expectedDigest == null || expectedDigest.equals(result.digest()), "本轮规范已变化，请重新核对。");
        return result;
    }

    @FunctionalInterface
    interface Scan {
        Snapshot read() throws IOException;
    }

    // A replacement of the selected directory requires a fresh choice of source, even
    // if the replacement happens to carry byte-identical copies of the active files.
    Snapshot stable(Scan scan) throws IOException {
        Object selected = directoryKey();
        Snapshot first = scan.read();
        Snapshot next = recheck(scan, selected);
        if (first.equals(next)) return next;
        Snapshot last = recheck(scan, selected);
        if (!next.equals(last)) {
            throw new IOException("规范正在变化，本轮已停止以免混用不同版本。请待保存完成后重试。"
                    + changedSource(next, last));
        }
        return last;
    }

    private Snapshot recheck(Scan scan, Object selected) throws IOException {
        Snapshot current;
        try {
            current = scan.read();
        } catch (IOException invalid) {
            throw new IOException("再次读取时规范来源已失效，请核对文件并在保存完成后重试。"
                    + (approvals == null ? invalid.getMessage() : "请重新核准私人目录的摘录。"));
        }
        require(selected.equals(directoryKey()), "规范目录发生变化，请核对所选目录并重新加载。");
        return current;
    }

    private Object directoryKey() throws IOException {
        try {
            require(RecoveryFiles.attributes(root).isDirectory(), "研究规范目录不可用");
            return RecoveryFiles.fileKey(root);
        } catch (IOException unavailable) {
            throw new IOException("研究规范目录不可用或发生重定向，请核对所选目录及读取权限。");
        }
    }

    private String changedSource(Snapshot before, Snapshot after) {
        if (approvals != null) return "请重新核准私人目录的摘录。";
        for (var source : before.hashes.entrySet()) {
            if (!source.getValue().equals(after.hashes.get(source.getKey()))) {
                return "请先检查 " + source.getKey() + " 的内容和引用。";
            }
        }
        for (String added : after.hashes.keySet()) {
            if (!before.hashes.containsKey(added)) return "请先检查新增来源 " + added + "。";
        }
        return "请核对 rules.json 的读取顺序。";
    }

    private final class Read {
        private final Map<String, String> hashes = new LinkedHashMap<>();
        private final Map<String, String> contents = new LinkedHashMap<>();
        private final Map<Path, String> publicPaths = new HashMap<>();
        private int bytes;

        // One spelling per public file across both roles, using the local file system's case rules.
        // Private consent always requires the exact relative path the player approved.
        private String sourcePath(String path) {
            if (approvals != null) return path;
            return publicPaths.computeIfAbsent(Path.of(path), ignored -> path);
        }

        Snapshot snapshot(String task, Role role) throws IOException {
            boolean bundled = approvals == null;
            String text;
            if (bundled && task.equals("6")) {
                // Both roles must pin the same public dependencies, including links unique to
                // one prompt. Each traversal owns its own documents and instruction hierarchy.
                String coordinator = new View(this).text(task, Role.COORDINATOR);
                String independent = new View(this).text(task, Role.INDEPENDENT);
                text = role == Role.COORDINATOR ? coordinator : independent;
            } else {
                // Never read a second role's private excerpts on behalf of the selected role.
                text = new View(this).text(task, role);
            }
            var version = new StringBuilder(bundled ? "public/" : "private/").append(task);
            hashes.forEach((file, hash) -> version.append('\n').append(file).append('=').append(hash));
            if (!bundled) {
                for (String file : hashes.keySet()) {
                    for (String excerpt : approvals.getOrDefault(file, List.of())) {
                        // Moving an approval to a different document changes the scope of consent.
                        version.append('\n').append(file).append("#excerpt=")
                                .append(sha256(excerpt.getBytes(StandardCharsets.UTF_8)));
                    }
                }
            }
            return new Snapshot(text, sha256(version.toString().getBytes(StandardCharsets.UTF_8)), hashes);
        }

        private String read(String path) throws IOException {
            String cached = contents.get(path);
            if (cached != null) return cached;
            try {
                byte[] data = RecoveryFiles.read(root.resolve(path), MAX_BYTES - bytes);
                bytes += data.length;
                hashes.put(path, sha256(data));
                String content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString()
                        .replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
                contents.put(path, content);
                return content;
            } catch (IOException failed) {
                throw new IOException("规范文件缺失、越界、过大或编码无效 " + path);
            }
        }
    }

    private final class View {
        private final Map<String, String> sources = new LinkedHashMap<>();
        private final Map<String, String> documents = new LinkedHashMap<>();
        private final Set<String> visitedDirectories = new HashSet<>();
        private final Set<Path> overridden = new HashSet<>();
        private final ArrayDeque<String> pending = new ArrayDeque<>();
        private final Read library;

        View(Read library) {
            this.library = library;
        }

        String text(String task, Role role) throws IOException {
            boolean bundled = approvals == null;
            RuleManifest manifest = !bundled && Files.notExists(root.resolve(MANIFEST), NOFOLLOW_LINKS)
                    ? RuleManifest.legacy(task) : RuleManifest.parse(library.read(MANIFEST), task, bundled);
            pending.addAll(manifest.files());
            var text = new StringBuilder(role == Role.INDEPENDENT
                    ? "本次为独立只读复核。只返回报告，不改文件、不派发任务、不查阅历史判断。\n"
                    : "本次为协调者。研究资料不授予执行、写入或发布权限。\n");
            while (!pending.isEmpty()) {
                String reference = pending.removeFirst();
                int separator = reference.indexOf('#');
                String file = separator < 0 ? reference : reference.substring(0, separator);
                String anchor = separator < 0 ? "" : reference.substring(separator + 1);
                validatePath(file);
                discover(file);
                if (overridden.contains(Path.of(file))) continue;
                String path = library.sourcePath(file);
                reference = path + reference.substring(file.length());
                if (documents.containsKey(reference)) {
                    continue;
                }
                if (!sources.containsKey(path)) {
                    String source = library.read(path);
                    if (TOOLS.contains(path)) {
                        require(anchor.isEmpty() && !source.isBlank(), path + " 工具入口无效");
                        documents.put(path, "");
                        continue;
                    }
                    if (path.endsWith(".json")) {
                        RuleManifest.validatePolicy(source, path);
                    }
                    String body;
                    if (isPrompt(path)) {
                        require("6".equals(task), "提示词只能用于第 6 步");
                        var markdown = new RuleMarkdown(path, source);
                        String coordinator = markdown.section(manifest.coordinator(), true);
                        String independent = markdown.section(manifest.independent(), true);
                        String section = role == Role.INDEPENDENT ? independent : coordinator;
                        if (!bundled) {
                            require(approvals.getOrDefault(path, List.of()).stream()
                                    .anyMatch(block -> block.replace("\r\n", "\n").strip().equals(section)),
                                    path + " 请核准本次角色完整章节");
                        }
                        body = bundled ? section : RuleMarkdown.approved(path, source, List.of(section));
                    } else {
                        body = bundled ? source : RuleMarkdown.approved(path, source, approvals.get(path));
                    }
                    sources.put(path, body);
                }
                String body = sources.get(path);
                if (!anchor.isEmpty()) {
                    body = new RuleMarkdown(path, body).section(anchor, false);
                    if (documents.containsKey(path)) {
                        continue;
                    }
                } else {
                    documents.keySet().removeIf(key -> key.startsWith(path + "#"));
                }
                add(reference, path, body);
            }
            for (var entry : documents.entrySet()) {
                if (!entry.getValue().isEmpty()) {
                    text.append("\n--- ").append(bundled ? entry.getKey() : "已核准摘录")
                            .append(" ---\n").append(entry.getValue()).append('\n');
                }
            }
            require(documents.values().stream().anyMatch(body -> !body.isBlank()), "研究规范中没有正文");
            return text.toString();
        }

        private void add(String reference, String path, String body) throws IOException {
            // Discovered AGENTS files enter here too. Keep each role's prompt section intact.
            if (path.endsWith(".md") && !isPrompt(path)) {
                // Remove the role selector only. Shared requirements and other dependencies can share its line.
                body = ROLE_LINK.matcher(body).replaceAll("");
            }
            require(!body.isBlank(), path + " 缺少有效内容");
            if (approvals == null) RuleMarkdown.checkPublic(body);
            documents.put(reference, body);
            // The package index links to every task, optional releases and an identity template.
            if (!path.endsWith(".md") || Path.of(path).equals(Path.of("README.md"))) {
                return;
            }
            for (String target : new RuleMarkdown(path, body).links(sources.get(path))) {
                String[] parts = target.split("#", 2);
                require(!parts[0].startsWith("/") && parts[0].matches("[\\p{L}\\p{N}_./ -]*"),
                        path + " 包含无效相对路径");
                String linked = parts[0].isEmpty() ? path : Path.of(path).resolveSibling(parts[0])
                        .normalize().toString().replace('\\', '/');
                validatePath(linked);
                if (!isPrompt(linked)) {
                    pending.add(linked + (parts.length == 2 ? "#" + parts[1] : ""));
                }
            }
        }

        private void discover(String path) throws IOException {
            String prefix = "";
            for (String part : path.split("/")) {
                if (visitedDirectories.add(prefix)) {
                    String override = library.sourcePath(prefix + "AGENTS.override.md");
                    String regular = library.sourcePath(prefix + "AGENTS.md");
                    String selected = override;
                    String source = Files.notExists(root.resolve(override), NOFOLLOW_LINKS) ? "" : library.read(override);
                    if (!source.isBlank()) {
                        overridden.add(Path.of(regular));
                    } else if (!Files.notExists(root.resolve(regular), NOFOLLOW_LINKS)) {
                        selected = regular;
                        source = library.read(regular);
                    }
                    if (!source.isBlank()) {
                        String body = approvals == null ? source : RuleMarkdown.approved(selected, source, approvals.get(selected));
                        sources.put(selected, body);
                        add(selected, selected, body);
                    }
                }
                prefix += part + "/";
            }
        }
    }

    private static boolean isPrompt(String path) {
        return Path.of(path).getFileName().toString().equalsIgnoreCase(RuleManifest.PROMPT);
    }

    private void validatePath(String path) throws IOException {
        String name = path.toLowerCase(Locale.ROOT);
        require((path.endsWith(".md") || path.endsWith("/RESEARCH_REVIEW_V2.json") || TOOLS.contains(path))
                && (!path.contains("/") || path.startsWith("docs/") || path.equals("papers/INDEX.md") || TOOLS.contains(path))
                && !name.contains("author_profile") && !name.contains("acknowledgment")
                && !name.contains("author-card"), "规范路径或文件类型不允许");
        Path current = root;
        for (String part : path.split("/", -1)) {
            require(PART.matcher(part).matches() && !part.endsWith(".") && !part.endsWith(" "), "规范路径无效");
            current = current.resolve(part);
            require(!Files.isSymbolicLink(current), "规范路径不允许符号链接");
        }
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
