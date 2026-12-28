package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributes;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** One bounded scan of the disposable copy while PaperWorkspace holds the shell lock. */
final class ResearchFiles {
    private static final int OUTPUT_BYTES = 12 * 1024;
    private static final int DIRECTORY_BATCH = 1024;
    private static final int MAX_DEPTH = 12;
    private static final String TRUNCATED = "[truncated]";
    private static final int ROW_BYTES = OUTPUT_BYTES - TRUNCATED.length() - "[next offset=9223372036854775807]\n".length();
    private static final Set<String> RESERVED = Set.of("tools", "packages", "system volume information",
            "$recycle.bin", "windows", "system32", "proc", "sys", "dev");
    private static final Pattern DEVICE = Pattern.compile(
            "(?iu)(?:con|prn|aux|nul|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]) *(?:\\..*)?");

    private final Path root;
    private final String literal;
    private final long offset;
    private final StringBuilder output = new StringBuilder();
    private int outputLeft = ROW_BYTES;
    private long rows;
    private boolean partial;
    private boolean done;

    private ResearchFiles(Path root, String literal, long offset) {
        this.root = root;
        this.literal = literal;
        this.offset = offset;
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
        if (literal == null || literal.length() > 256 || literal.isBlank() || literal.indexOf('\0') >= 0
                || literal.indexOf('\n') >= 0 || literal.indexOf('\r') >= 0 || !UTF_8.newEncoder().canEncode(literal)) {
            throw new IOException("Expected a short single-line search string");
        }
        return new ResearchFiles(root, literal, offset).scan();
    }

    private static void interrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }

    private String scan() throws IOException, InterruptedException {
        interrupted();
        if (offset < 0) throw new IOException();
        var entry = RecoveryFiles.inspect(root);
        if (!entry.attributes().isDirectory()) throw new IOException();
        visit(root, entry.key(), 0);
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
        String after = "";
        while (!done) {
            var children = children(directory, after);
            if (!key.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
            for (var child : children.values()) {
                if (done) break;
                interrupted();
                try {
                    var entry = RecoveryFiles.inspect(child);
                    if (java.io.File.separatorChar == '\\') {
                        var dos = Files.readAttributes(child, DosFileAttributes.class, NOFOLLOW_LINKS);
                        if (dos.isHidden() || dos.isSystem()) continue;
                    }
                    if (entry.attributes().isDirectory()) {
                        visit(child, entry.key(), depth + 1);
                    } else {
                        String name = root.relativize(child).toString().replace('\\', '/');
                        if (literal == null) append(name);
                        else searchFile(child, name, entry);
                    }
                } catch (IOException unsafe) {
                    // Do not return the offending path or filesystem diagnostics.
                    partial = true;
                }
            }
            if (!key.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
            if (children.size() < DIRECTORY_BATCH) return;
            after = children.lastKey();
        }
    }

    // Retain a bounded, sorted batch even when an untrusted command produced a wide tree.
    private static TreeMap<String, Path> children(Path directory, String after) throws IOException, InterruptedException {
        var children = new TreeMap<String, Path>();
        try (var stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream) {
                interrupted();
                String name = child.getFileName().toString();
                if (name.compareTo(after) <= 0 || !allowed(name)) continue;
                children.put(name, child);
                if (children.size() > DIRECTORY_BATCH) children.pollLastEntry();
            }
        } catch (DirectoryIteratorException failed) {
            throw failed.getCause();
        }
        return children;
    }

    private void searchFile(Path file, String name, RecoveryFiles.Entry entry) throws IOException, InterruptedException {
        // Keep this file's results provisional until its identity and UTF-8 contents have been checked.
        int priorLength = output.length(), priorBudget = outputLeft;
        long priorRows = rows;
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
            if (!PaperWorkspace.unchanged(entry, RecoveryFiles.inspect(file))) throw new IOException();
            accepted = true;
        } finally {
            if (!accepted) {
                output.setLength(priorLength);
                outputLeft = priorBudget;
                rows = priorRows;
                done = false;
            }
        }
    }

    // A generated line may span the whole file. Retain enough for a cross-chunk hit plus its snippet.
    private final class Line {
        private final String name;
        private final StringBuilder text = new StringBuilder();
        private long number = 1;
        private boolean clipped, emitted;

        Line(String name) { this.name = name; }

        void accept(char[] chunk, int from, int to, boolean last) {
            if (!emitted) {
                text.append(chunk, from, to - from);
                int hit = text.indexOf(literal);
                int keep = literal.length() + 81;
                if (hit >= 0 && (last || text.length() > hit + keep)) {
                    int start = Math.max(0, hit - 80);
                    int end = Math.min(text.length(), hit + literal.length() + 80);
                    if (Character.isLowSurrogate(text.charAt(start))) start--;
                    if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end++;
                    append(name + ":" + number + ": " + (clipped || start > 0 ? "…" : "") + text.substring(start, end)
                            + (end < text.length() ? "…" : ""));
                    emitted = true;
                } else if (hit < 0 && text.length() > keep) {
                    text.delete(0, text.length() - keep);
                    clipped = true;
                }
            }
            if (last) {
                number++;
                text.setLength(0);
                clipped = emitted = false;
            }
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
