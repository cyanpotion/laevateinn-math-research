package com.xenoamess.cyan_potion.laevateinn.bibliography;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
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
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_RECORDS = 100_000;

    /**
     * One-based physical source coordinates.
     *
     * @param file paper-relative name
     * @param line one-based physical line
     * @param column one-based UTF-16 position on that line, excluding any BOM
     */
    public record Location(String file, int line, int column) {}

    /**
     * An entry in a BibTeX database or an inline bibitem, at its literal key.
     *
     * @param key exact literal identifier
     * @param type lowercase entry type or bibitem
     * @param location first character of the key
     */
    public record Entry(String key, String type, Location location) {}

    /**
     * One key occurrence, preserving repeats and both the command and key location.
     *
     * @param key literal identifier or a nocite wildcard
     * @param command control word without the backslash or star
     * @param commandAt start of the control sequence
     * @param keyAt first character of this particular key
     */
    public record Citation(String key, String command, Location commandAt, Location keyAt) {
        /** {@return whether this only asks for inclusion in the bibliography} */
        public boolean bibliographyOnly() {
            return command.equals("nocite");
        }
    }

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
     */
    public record Report(Map<String, String> sha256, List<Entry> entries, List<Citation> citations, List<Issue> issues) {
        /** Immutable copies of this scan. */
        public Report {
            sha256 = Map.copyOf(sha256);
            entries = List.copyOf(entries);
            citations = List.copyOf(citations);
            issues = List.copyOf(issues);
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

        /** {@return entries with neither a textual citation nor an explicit bibliography request} */
        public List<Entry> unused() {
            return unmatched(true);
        }

        private List<Entry> unmatched(boolean countRequests) {
            Set<String> used = new HashSet<>();
            for (Citation cite : citations) {
                if (countRequests || !cite.bibliographyOnly()) used.add(cite.key);
            }
            if (used.contains("*")) return List.of();
            return entries.stream().filter(e -> !used.contains(e.key)).toList();
        }

        /** {@return true if even the lexical inventory needs additional manual inspection} */
        public boolean incomplete() {
            return !issues.isEmpty();
        }
    }

    private BibliographyIndex() {}

    @FunctionalInterface
    private interface Source {
        byte[] read(int limit) throws IOException;
    }

    /**
     * Inspect a single in-memory manuscript as main.tex. No paths are opened.
     *
     * @param latex source text as entered
     * @return the lexical inventory with a digest of its UTF-8 encoding
     * @throws IOException for invalid or oversized input
     */
    public static Report scanText(String latex) throws IOException {
        if (latex.length() > MAX_BYTES || !StandardCharsets.UTF_8.newEncoder().canEncode(latex)) {
            throw new IOException("请提供不超过 8 MiB 的 UTF-8 文本稿件");
        }
        return readSources(Map.of("main.tex", limit -> latex.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Index UTF-8 sources in caller order. File references in TeX never expand this allowlist.
     *
     * @param directory trusted root for this frozen manuscript
     * @param files explicit relative .tex and .bib names, including selected chapters and databases
     * @return immutable inventory plus a digest for each original byte stream
     * @throws IOException for unreadable, redirected, oversized, duplicate or unsupported inputs
     */
    public static Report scan(Path directory, Collection<String> files) throws IOException {
        if (files.isEmpty() || files.size() > 256) throw new IOException("请选择 1 到 256 个稿件源文件");
        Path root = directory.toRealPath();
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
                if (Files.isSymbolicLink(file)) throw new IOException("稿件路径含链接");
            }
            if (!file.startsWith(root) || !file.toRealPath().equals(file)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !seen.add(file)) {
                throw new IOException("源文件重复或不是指定目录内的普通文件");
            }
            Path approved = file;
            sources.put(normalized, limit -> {
                try (var in = Files.newInputStream(approved, LinkOption.NOFOLLOW_LINKS)) {
                    return in.readNBytes(limit);
                }
            });
        }
        return readSources(sources);
    }

    private static Report readSources(Map<String, Source> sources) throws IOException {
        var hashes = new LinkedHashMap<String, String>();
        List<Entry> entries = new ArrayList<>();
        List<Citation> citations = new ArrayList<>();
        List<Issue> issues = new ArrayList<>();
        int remaining = MAX_BYTES;
        for (var source : sources.entrySet()) {
            byte[] bytes = source.getValue().read(remaining + 1);
            remaining -= bytes.length;
            if (remaining < 0) throw new IOException("本次索引的稿件文件总量超过 8 MiB");
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (text.indexOf('\0') >= 0) throw new IOException("请提供 UTF-8 文本稿件");
            if (text.startsWith("\ufeff")) text = text.substring(1);
            String file = source.getKey();
            hashes.put(file, digest(bytes));
            var reader = new SourceScanner(file, text.replace("\r\n", "\n").replace('\r', '\n'), sources.keySet(),
                    entries, citations, issues);
            reader.scan(MAX_RECORDS);
        }
        return new Report(hashes, entries, citations, issues);
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException required) {
            throw new AssertionError(required);
        }
    }
}
