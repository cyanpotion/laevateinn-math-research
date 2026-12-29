package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributes;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** One bounded scan of the paper workspace while PaperWorkspace holds the shell lock. */
final class ResearchFiles {
    private static final int OUTPUT_BYTES = 12 * 1024;
    private static final int DIRECTORY_BATCH = 32 * 1024;
    private static final int DIRECTORY_CHARS = 1024 * 1024;
    private static final int INSPECTION_BATCH = 32;
    private static final int MAX_DEPTH = 12;
    private static final int CONTEXT = 80;
    private static final String TRUNCATED = "[truncated]";
    private static final int ROW_BYTES = OUTPUT_BYTES - TRUNCATED.length() - "[next offset=9223372036854775807]\n".length();
    private static final Set<String> RESERVED = Set.of("tools", "packages", "system volume information",
            "$recycle.bin", "windows", "system32", "proc", "sys", "dev");
    private static final Pattern DEVICE = Pattern.compile(
            "(?iu)(?:con|prn|aux|nul|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]) *(?:\\..*)?");

    private final Path root;
    private final String literal;
    private final int[] fallback;
    private final int literalBytes;
    private final long offset;
    private final StringBuilder output = new StringBuilder();
    // The pool starts threads only for wide directories. Each scan joins its own workers.
    private final ExecutorService inspectors = Executors.newFixedThreadPool(4);
    private int outputLeft = ROW_BYTES;
    private long rows;
    private boolean partial;
    private boolean done;

    private ResearchFiles(Path root, String literal, long offset) throws IOException, InterruptedException {
        this.root = root;
        this.literal = literal;
        this.offset = offset;
        fallback = literal == null ? null : prefixes(literal);
        literalBytes = literal == null || literal.length() > ROW_BYTES ? Integer.MAX_VALUE : literal.getBytes(UTF_8).length;
    }

    static String list(Path root) throws IOException, InterruptedException {
        return list(root, 0);
    }

    static String list(Path root, long offset) throws IOException, InterruptedException {
        return new ResearchFiles(root, null, offset).scan();
    }

    /** Case-sensitive, single-line literal matches, numbered from one. */
    static String search(Path root, String literal) throws IOException, InterruptedException {
        return search(root, literal, 0);
    }

    static String search(Path root, String literal, long offset) throws IOException, InterruptedException {
        interrupted();
        if (literal == null || literal.isBlank() || literal.codePoints().anyMatch(c ->
                c == '\0' || c == '\n' || c == '\r' || Character.getType(c) == Character.SURROGATE)) {
            throw new IOException("Expected a nonblank single-line search string");
        }
        return new ResearchFiles(root, literal, offset).scan();
    }

    // One KMP table per call. A repetitive formula can span many chunks without rescanning a line.
    private static int[] prefixes(String literal) throws IOException, InterruptedException {
        int[] table;
        try {
            table = new int[literal.length()];
        } catch (OutOfMemoryError exhausted) {
            throw new IOException("Insufficient memory for this search", exhausted);
        }
        for (int i = 1, matched = 0; i < table.length; i++) {
            if ((i & 8191) == 0) interrupted();
            char c = literal.charAt(i);
            while (matched > 0 && c != literal.charAt(matched)) {
                if ((matched & 8191) == 0) interrupted();
                matched = table[matched - 1];
            }
            if (c == literal.charAt(matched)) matched++;
            table[i] = matched;
        }
        return table;
    }

    private static void interrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }

    private String scan() throws IOException, InterruptedException {
        interrupted();
        if (offset < 0) throw new IOException();
        var entry = RecoveryFiles.inspect(root);
        if (!entry.attributes().isDirectory()) throw new IOException();
        try (inspectors) {
            visit(root, entry.key(), 0);
        }
        interrupted();
        if (done) output.append("[next offset=").append(rows).append("]\n");
        if (partial || done) output.append(TRUNCATED);
        if (output.isEmpty()) return literal == null ? "[no files]" : "[no matches]";
        return output.toString();
    }

    private static boolean allowed(String name) {
        return !name.isBlank() && !name.startsWith(".") && !name.endsWith(".") && !name.endsWith(" ")
                && !name.contains(":") && !name.contains("\\") && !DEVICE.matcher(name).matches()
                && !RESERVED.contains(name.toLowerCase(Locale.ROOT))
                && name.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || c == 0x2028 || c == 0x2029) && UTF_8.newEncoder().canEncode(name);
    }

    private void visit(Path directory, Object key, int depth) throws IOException, InterruptedException {
        if (depth > MAX_DEPTH) {
            partial = true;
            return;
        }
        // Reuse the checked parent while still inspecting each direct file, including its link count.
        var source = new RecoveryFiles.SourceDirectory(directory);
        var start = mark();
        try {
            visitChildren(directory, key, depth, source);
            source.verifyUnchanged();
        } catch (IOException unsafe) {
            rollback(start);
            throw unsafe;
        }
    }

    private void visitChildren(Path directory, Object key, int depth, RecoveryFiles.SourceDirectory source)
            throws IOException, InterruptedException {
        String after = "";
        while (!done) {
            DirectoryBatch children;
            try (var stream = Files.newDirectoryStream(directory)) {
                children = batch(stream, after);
            } catch (DirectoryIteratorException failed) {
                throw failed.getCause();
            }
            if (!key.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
            var paths = children.names().values().iterator();
            while (!done && paths.hasNext()) {
                interrupted();
                if (children.names().size() < INSPECTION_BATCH) {
                    visitChild(inspect(directory.resolve(paths.next()), source), depth, source);
                    continue;
                }
                // Only overlap metadata checks. Consume them in name order and never prefetch contents.
                var checks = new ArrayList<Callable<Child>>(INSPECTION_BATCH);
                while (paths.hasNext() && checks.size() < INSPECTION_BATCH) {
                    var path = directory.resolve(paths.next());
                    checks.add(() -> inspect(path, source));
                }
                for (var check : inspectors.invokeAll(checks)) {
                    if (done) break;
                    interrupted();
                    try {
                        visitChild(check.get(), depth, source);
                    } catch (ExecutionException failed) {
                        if (failed.getCause() instanceof Error fatal) throw fatal;
                        throw new IOException(failed.getCause());
                    }
                }
            }
            if (!key.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
            if (!children.more()) return;
            after = children.names().lastKey();
        }
    }

    private record Child(Path path, RecoveryFiles.Entry entry) {}

    private static Child inspect(Path path, RecoveryFiles.SourceDirectory source) {
        try {
            // This hint only selects the inspection. Both branches reject aliases and special files.
            return new Child(path, Files.isRegularFile(path, NOFOLLOW_LINKS)
                    ? source.inspectFile(path) : RecoveryFiles.inspect(path));
        } catch (IOException unsafe) {
            return new Child(path, null);
        }
    }

    private void visitChild(Child child, int depth, RecoveryFiles.SourceDirectory source) throws InterruptedException {
        var path = child.path();
        var entry = child.entry();
        if (entry == null) {
            partial = true;
            return;
        }
        try {
            if (java.io.File.separatorChar == '\\') {
                var dos = entry.attributes() instanceof DosFileAttributes flags
                        ? flags : Files.readAttributes(path, DosFileAttributes.class, NOFOLLOW_LINKS);
                if (dos.isHidden() || dos.isSystem()) return;
            }
            if (entry.attributes().isDirectory()) {
                visit(path, entry.key(), depth + 1);
            } else if (literal == null || entry.attributes().size() != 0) {
                // Empty files still pass all path and link checks and participate in listing offsets.
                String name = root.relativize(path).toString().replace('\\', '/');
                if (literal == null) append(name);
                else searchFile(path, name, entry, source);
            }
        } catch (IOException unsafe) {
            // Do not return the offending path or filesystem diagnostics.
            partial = true;
        }
    }

    record DirectoryBatch(TreeMap<String, Path> names, boolean more) {}

    // Retain leaf paths, without repeating a long parent prefix or reconstructing native names
    // from their display strings. If a budget is exhausted, resume after the last retained name.
    static DirectoryBatch batch(Iterable<Path> entries, String after) throws InterruptedException {
        var children = new TreeMap<String, Path>();
        int chars = 0;
        boolean more = false;
        for (Path child : entries) {
            interrupted();
            Path leaf = child.getFileName();
            String name = leaf.toString();
            if (name.compareTo(after) <= 0 || more && name.compareTo(children.lastKey()) > 0
                    || !allowed(name)) continue;
            if (children.put(name, leaf) != null) continue;
            chars += name.length();
            while (children.size() > DIRECTORY_BATCH || chars > DIRECTORY_CHARS && children.size() > 1) {
                chars -= children.pollLastEntry().getKey().length();
                more = true;
            }
        }
        return new DirectoryBatch(children, more);
    }

    private record Mark(int length, int budget, long rows) {}

    private Mark mark() {
        return new Mark(output.length(), outputLeft, rows);
    }

    private void rollback(Mark start) {
        output.setLength(start.length());
        outputLeft = start.budget();
        rows = start.rows();
        done = false;
    }

    private void searchFile(Path file, String name, RecoveryFiles.Entry entry, RecoveryFiles.SourceDirectory source)
            throws IOException, InterruptedException {
        // Keep this file's results provisional until its identity and UTF-8 contents have been checked.
        var startOfFile = mark();
        boolean accepted = false;
        try {
            try (var reader = new InputStreamReader(Files.newInputStream(file, NOFOLLOW_LINKS), UTF_8.newDecoder())) {
                var line = new Line(name);
                char[] chunk = new char[8192];
                boolean cr = false;
                for (int n; (n = reader.read(chunk)) != -1;) {
                    interrupted();
                    int start = 0;
                    for (int i = 0; i < n; i++) {
                        char c = chunk[i];
                        if (c == '\0') return;
                        if (!done && (c == '\n' || c == '\r')) {
                            if (!cr || c != '\n') line.accept(chunk, start, i, true);
                            start = i + 1;
                        }
                        cr = c == '\r';
                    }
                    if (!done) line.accept(chunk, start, n, false);
                }
                if (!done) line.accept(chunk, 0, 0, true);
            } catch (CharacterCodingException binary) {
                return;
            }
            if (!PaperWorkspace.unchanged(entry, source.inspectFile(file))) throw new IOException();
            accepted = true;
        } finally {
            if (!accepted) rollback(startOfFile);
        }
    }

    // Keep whole surrogate pairs at the edges of a snippet.
    private static int tailStart(CharSequence text) {
        int start = Math.max(0, text.length() - CONTEXT);
        return start > 0 && Character.isLowSurrogate(text.charAt(start)) ? start - 1 : start;
    }

    private static int headEnd(CharSequence text) {
        int end = Math.min(text.length(), CONTEXT);
        return end < text.length() && Character.isLowSurrogate(text.charAt(end)) ? end + 1 : end;
    }

    // A generated line may span the whole file. Only its context is buffered. Matched characters
    // are already available in the literal, even when a later mismatch moves the start forward.
    private final class Line {
        private final String name;
        private final StringBuilder before = new StringBuilder(), after = new StringBuilder();
        private long number = 1;
        private int matched;
        private boolean clipped, emitted;

        Line(String name) { this.name = name; }

        void accept(char[] chunk, int from, int to, boolean last) throws InterruptedException {
            for (int i = from; !emitted && i < to; i++) {
                char c = chunk[i];
                if (matched == literal.length()) {
                    after.append(c);
                    if (after.length() > CONTEXT + 1) emit();
                    continue;
                }
                int previous = matched;
                while (matched > 0 && c != literal.charAt(matched)) {
                    if ((matched & 8191) == 0) interrupted();
                    matched = fallback[matched - 1];
                }
                if (previous > matched) {
                    int lost = previous - matched;
                    if (lost > CONTEXT + 1) clipped = true;
                    before.append(literal, Math.max(0, lost - CONTEXT - 1), lost);
                    trim();
                }
                if (c == literal.charAt(matched)) matched++;
                else {
                    before.append(c);
                    trim();
                }
            }
            if (last) {
                if (!emitted && matched == literal.length()) emit();
                number++;
                matched = 0;
                before.setLength(0);
                after.setLength(0);
                clipped = emitted = false;
            }
        }

        private void trim() {
            if (before.length() > 2 * CONTEXT) {
                before.delete(0, before.length() - CONTEXT - 1);
                clipped = true;
            }
        }

        private void emit() {
            emitted = true;
            int start = tailStart(before), end = headEnd(after);
            String prefix = name + ":" + number + ": " + (clipped || start > 0 ? "…" : "") + before.substring(start);
            String suffix = after.substring(0, end) + (end < after.length() ? "…" : "");
            // A single hit must fit on an empty page, even if the formula exceeds the whole page.
            String hit = literalBytes <= ROW_BYTES - prefix.getBytes(UTF_8).length - suffix.getBytes(UTF_8).length - 1
                    ? literal : literal.substring(0, headEnd(literal)) + "…" + literal.substring(tailStart(literal));
            append(prefix + hit + suffix);
        }
    }

    private void append(String row) {
        if (rows < offset) {
            rows++;
            return;
        }
        int bytes = row.getBytes(UTF_8).length + 1;
        if (bytes > ROW_BYTES) {
            partial = true;
            rows++;
            return;
        }
        if (bytes > outputLeft) {
            done = true;
            return;
        }
        output.append(row).append('\n');
        outputLeft -= bytes;
        rows++;
    }
}
