package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** One bounded scan of the disposable copy while PaperWorkspace holds the shell lock. */
final class ResearchFiles {
    private static final int OUTPUT_BYTES = 12 * 1024;
    private static final int FILE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_DEPTH = 12;
    private static final String TRUNCATED = "[truncated]";
    private static final Set<String> RESERVED = Set.of("tools", "packages", "system volume information",
            "$recycle.bin", "windows", "system32", "proc", "sys", "dev");
    private static final Pattern DEVICE = Pattern.compile(
            "(?iu)(?:con|prn|aux|nul|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]) *(?:\\..*)?");

    private final Path root;
    private final String literal;
    private final StringBuilder output = new StringBuilder();
    private int entriesLeft = 1024;
    private int bytesLeft = 16 * 1024 * 1024;
    private int linesLeft = 100_000;
    private int outputLeft = OUTPUT_BYTES - TRUNCATED.length();
    private boolean partial;
    private boolean done;

    private ResearchFiles(Path root, String literal) {
        this.root = root;
        this.literal = literal;
    }

    static String list(Path root) throws IOException, InterruptedException {
        return new ResearchFiles(root, null).scan();
    }

    /** Case-sensitive, single-line literal matches, numbered from one. */
    static String search(Path root, String literal) throws IOException, InterruptedException {
        if (literal == null || literal.length() > 256 || literal.isBlank() || literal.indexOf('\0') >= 0
                || literal.indexOf('\n') >= 0 || literal.indexOf('\r') >= 0 || !UTF_8.newEncoder().canEncode(literal)) {
            throw new IOException("Expected a short single-line search string");
        }
        return new ResearchFiles(root, literal).scan();
    }

    private static void interrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }

    private String scan() throws IOException, InterruptedException {
        interrupted();
        var entry = RecoveryFiles.inspect(root);
        if (!entry.attributes().isDirectory()) throw new IOException();
        visit(root, entry.key(), 0);
        interrupted();
        if (partial) output.append(TRUNCATED);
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
        if (depth > MAX_DEPTH || entriesLeft == 0) {
            partial = true;
            return;
        }
        var children = new ArrayList<Path>();
        try (var stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream) {
                interrupted();
                // Charge even ignored names before sorting. A command can leave a very wide tree.
                if (entriesLeft == 0) {
                    partial = true;
                    break;
                }
                entriesLeft--;
                if (allowed(child.getFileName().toString())) children.add(child);
            }
        } catch (DirectoryIteratorException failed) {
            throw failed.getCause();
        }
        if (!key.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
        children.sort(Comparator.comparing(path -> path.getFileName().toString()));
        for (Path child : children) {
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
                    else searchFile(child, name, entry.attributes().size());
                }
            } catch (IOException unsafe) {
                // Do not return the offending path or filesystem diagnostics.
                partial = true;
            }
        }
        if (!key.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
    }

    private void searchFile(Path file, String name, long size) throws IOException, InterruptedException {
        if (size > Math.min(FILE_BYTES, bytesLeft)) {
            partial = true;
            return;
        }
        bytesLeft -= (int) size;
        byte[] bytes = RecoveryFiles.read(file, (int) size);
        interrupted();
        String text;
        try {
            text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException binary) {
            return;
        }
        if (text.indexOf('\0') >= 0) return;
        var lines = text.lines().iterator();
        for (int number = 1; !done && lines.hasNext(); number++) {
            interrupted();
            if (linesLeft-- == 0) {
                partial = done = true;
                break;
            }
            String line = lines.next();
            int hit = line.indexOf(literal);
            if (hit < 0) continue;
            // Keep the match visible even near the end of a generated, single-line file.
            int start = Math.max(0, hit - 80);
            int end = Math.min(line.length(), hit + literal.length() + 80);
            if (Character.isLowSurrogate(line.charAt(start))) start--;
            if (end < line.length() && Character.isLowSurrogate(line.charAt(end))) end++;
            append(name + ":" + number + ": " + (start > 0 ? "…" : "") + line.substring(start, end)
                    + (end < line.length() ? "…" : ""));
        }
    }

    private void append(String row) {
        int bytes = row.getBytes(UTF_8).length + 1;
        if (bytes > outputLeft) {
            partial = done = true;
            return;
        }
        output.append(row).append('\n');
        outputLeft -= bytes;
    }
}
