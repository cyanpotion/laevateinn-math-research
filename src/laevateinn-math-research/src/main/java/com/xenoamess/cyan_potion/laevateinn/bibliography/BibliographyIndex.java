package com.xenoamess.cyan_potion.laevateinn.bibliography;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Lexical inventory of one explicitly selected, frozen manuscript. Never evaluates TeX or
 * follows file requests. Source counts alone cannot establish the number of claims, PDF
 * coverage, bibliographic accuracy or reference-audit completion.
 */
public final class BibliographyIndex {
    /**
     * One-based physical source coordinates.
     *
     * @param file paper-relative name
     * @param line one-based physical line
     * @param column one-based UTF-16 position on that line, excluding any BOM
     */
    public record Location(String file, int line, int column) {}

    /**
     * An entry in a BibTeX database, an inline bibitem or a numbered article bibliography.
     *
     * @param key exact literal identifier
     * @param type lowercase entry type, bibitem or numbered
     * @param location first character of the key
     */
    public record Entry(String key, String type, Location location) {}

    /**
     * One key occurrence, preserving repeats and both the command and key location.
     *
     * @param key literal identifier or a nocite wildcard
     * @param command control word without the backslash or star, or numbered for article markers
     * @param commandAt start of the control sequence
     * @param keyAt first character of this particular key, or the opening bracket of a numbered marker
     */
    public record Citation(String key, String command, Location commandAt, Location keyAt) {
        /** {@return whether this only asks for inclusion in the bibliography} */
        public boolean bibliographyOnly() {
            return command.equals("nocite");
        }
    }

    /**
     * A literal link between database entries, distinct from a manuscript citation.
     *
     * @param child referencing database key
     * @param parent key supplying inherited data
     * @param field name of the link field, in lowercase
     * @param location position of the field name
     */
    public record Link(String child, String parent, String field, Location location) {}

    /**
     * An unsupported construct or malformed source requiring manual review.
     *
     * @param location site to inspect
     * @param reason diagnostic in Chinese
     */
    public record Issue(Location location, String reason) {}

    /**
     * Key comparisons are case-sensitive and relative to the selected files only.
     *
     * @param sha256 original file digests keyed by paper-relative name
     * @param entries known definitions in source order
     * @param citations individual occurrences including bibliography-only requests
     * @param issues syntactic gaps requiring review
     * @param links literal cross-references in the selected databases
     */
    public record Report(Map<String, String> sha256, List<Entry> entries, List<Citation> citations, List<Issue> issues,
                         List<Link> links) {
        /**
         * Inventory without database links.
         *
         * @param sha256 source digests
         * @param entries known definitions
         * @param citations citation occurrences
         * @param issues gaps requiring review
         */
        public Report(Map<String, String> sha256, List<Entry> entries, List<Citation> citations, List<Issue> issues) {
            this(sha256, entries, citations, issues, List.of());
        }

        /** Immutable copies of this scan. */
        public Report {
            sha256 = Map.copyOf(sha256);
            entries = List.copyOf(entries);
            citations = List.copyOf(citations);
            issues = List.copyOf(issues);
            links = List.copyOf(links);
        }

        /** {@return every definition sharing a key with another definition, including the first one} */
        public List<Entry> duplicates() {
            var counts = entries.stream().collect(Collectors.groupingBy(Entry::key, Collectors.counting()));
            return entries.stream().filter(e -> counts.get(e.key) > 1).toList();
        }

        /** {@return all missing key occurrences. A nocite wildcard is a request, not a literal key} */
        public List<Citation> unresolved() {
            Set<String> defined = entries.stream().map(Entry::key).collect(Collectors.toSet());
            return citations.stream().filter(c -> !c.key.equals("*") && !defined.contains(c.key)).toList();
        }

        /** {@return all entries without a textual citation, even if included by nocite} */
        public List<Entry> uncited() {
            return unmatched(false);
        }

        /** {@return entries unreachable from both citations and explicit bibliography requests} */
        public List<Entry> unused() {
            return unmatched(true);
        }

        private List<Entry> unmatched(boolean countRequests) {
            Set<String> used = new HashSet<>();
            for (Citation cite : citations) {
                if (countRequests || !cite.bibliographyOnly()) used.add(cite.key);
            }
            if (used.contains("*")) return List.of();
            if (countRequests && !links.isEmpty()) {
                var parents = links.stream().collect(Collectors.groupingBy(Link::child));
                var queue = new ArrayDeque<>(used);
                while (!queue.isEmpty()) {
                    for (Link link : parents.getOrDefault(queue.remove(), List.of())) {
                        if (used.add(link.parent)) queue.add(link.parent);
                    }
                }
            }
            return entries.stream().filter(e -> !used.contains(e.key)).toList();
        }

        /** {@return true if even the lexical inventory needs additional manual inspection} */
        public boolean incomplete() {
            return !issues.isEmpty();
        }
    }

    private BibliographyIndex() {}

    private record Input(String text, String digest) {
        @Override public String toString() { return "Input[private]"; }
    }

    @FunctionalInterface
    private interface Source {
        Input read() throws IOException;
    }

    /**
     * Inspect a single in-memory manuscript as main.tex. No paths are opened.
     *
     * @param latex source text as entered
     * @return the lexical inventory with a digest of its UTF-8 encoding
     * @throws IOException for invalid input or insufficient resources to build the full index
     */
    public static Report scanText(String latex) throws IOException {
        return readSources(Map.of("main.tex", () -> {
            // Validate every code point and hash the original line endings without creating a
            // second complete manuscript just to decode it back to the caller's string.
            var hash = sha256();
            try (var writer = new BufferedWriter(new OutputStreamWriter(
                    new DigestOutputStream(OutputStream.nullOutputStream(), hash), StandardCharsets.UTF_8.newEncoder()))) {
                writer.write(latex);
            }
            return new Input(latex, HexFormat.of().formatHex(hash.digest()));
        }));
    }

    /**
     * Index UTF-8 sources in caller order. File references in TeX never expand this allowlist.
     *
     * @param directory trusted root for this frozen manuscript
     * @param files explicit relative .tex and .bib names, including selected chapters and databases
     * @return immutable inventory plus a digest for each original byte stream
     * @throws IOException for unreadable, redirected, duplicate or unsupported inputs or insufficient resources
     */
    public static Report scan(Path directory, Collection<String> files) throws IOException {
        if (files.isEmpty()) throw new IOException("请至少选择一个稿件源文件");
        // Resolving the root first would silently approve the target of a redirected directory.
        Path root = directory.toAbsolutePath().normalize();
        if (!RecoveryFiles.attributes(root).isDirectory()) throw new IOException("请选择本地稿件目录");
        Map<String, Source> sources = new LinkedHashMap<>();
        Set<Path> seen = new HashSet<>();
        for (String name : files) {
            String normalized = name.replace('\\', '/');
            String suffix = normalized.toLowerCase(Locale.ROOT);
            if ((!suffix.endsWith(".tex") && !suffix.endsWith(".bib")) || normalized.contains(":")) {
                throw new IOException("仅支持 TeX 和 BibTeX 源文件");
            }
            Path file = root;
            for (String part : normalized.split("/", -1)) {
                if (part.isBlank() || part.equals(".") || part.equals("..")) throw new IOException("稿件路径无效");
                file = file.resolve(part);
            }
            if (!file.startsWith(root) || !seen.add(file)) {
                throw new IOException("源文件重复或不在指定目录内");
            }
            Path approved = file;
            // The shared reader validates parent components, link count, size and identity around the read.
            sources.put(normalized, () -> {
                byte[] bytes = RecoveryFiles.read(approved);
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                return new Input(text, HexFormat.of().formatHex(sha256().digest(bytes)));
            });
        }
        return readSources(sources);
    }

    private static Report readSources(Map<String, Source> sources) throws IOException {
        try {
            return inventory(sources);
        } catch (OutOfMemoryError insufficient) {
            // Like RecoveryFiles.read, fail the entire request if a complete snapshot cannot fit.
            throw new IOException("本机可用内存不足，无法完整建立书目与引文索引。", insufficient);
        }
    }

    private static Report inventory(Map<String, Source> sources) throws IOException {
        var hashes = new LinkedHashMap<String, String>();
        List<Entry> entries = new ArrayList<>();
        List<Citation> citations = new ArrayList<>();
        List<Issue> issues = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (var source : sources.entrySet()) {
            Input input = source.getValue().read();
            String text = input.text();
            if (text.indexOf('\0') >= 0) throw new IOException("请提供 UTF-8 文本稿件");
            if (text.startsWith("\ufeff")) text = text.substring(1);
            String file = source.getKey();
            hashes.put(file, input.digest());
            var reader = new SourceScanner(file, text.replace("\r\n", "\n").replace('\r', '\n'), sources.keySet(),
                    entries, citations, issues, links);
            reader.scan();
        }
        if (!links.isEmpty()) checkLinks(entries, links, issues);
        return new Report(hashes, entries, citations, issues, links);
    }

    // Check only after all selected databases have been scanned, including forward references.
    private static void checkLinks(List<Entry> entries, List<Link> links, List<Issue> issues) {
        var definitions = entries.stream().filter(e -> !e.type.equals("bibitem"))
                .collect(Collectors.groupingBy(Entry::key, Collectors.counting()));
        var children = new HashMap<String, List<String>>();
        var remaining = new HashMap<String, Integer>();
        for (Link link : links) {
            if (definitions.getOrDefault(link.parent, 0L) != 1 || definitions.getOrDefault(link.child, 0L) != 1) {
                issues.add(new Issue(link.location, "书目关联键缺失或重复，需核对生成的文献表"));
                continue;
            }
            children.computeIfAbsent(link.parent, k -> new ArrayList<>()).add(link.child);
            remaining.putIfAbsent(link.parent, 0);
            remaining.merge(link.child, 1, Integer::sum);
        }
        var ready = new ArrayDeque<String>();
        remaining.forEach((key, count) -> { if (count == 0) ready.add(key); });
        while (!ready.isEmpty()) {
            for (String child : children.getOrDefault(ready.remove(), List.of())) {
                if (remaining.merge(child, -1, Integer::sum) == 0) ready.add(child);
            }
        }
        for (Link link : links) {
            if (remaining.getOrDefault(link.parent, 0) > 0) {
                issues.add(new Issue(link.location, "书目关联中存在循环依赖"));
                break;
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException required) {
            throw new AssertionError(required);
        }
    }
}
