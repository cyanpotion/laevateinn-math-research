package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Parse file edits without touching disk. PaperWorkspace checks and commits the whole batch. */
final class ResearchPatch {
    private static final String ADD = "*** Add File: ";
    private static final String UPDATE = "*** Update File: ";
    private static final String DELETE = "*** Delete File: ";
    private static final String MOVE = "*** Move to: ";
    private static final String COPY_FILE = "*** Copy File: ";
    private static final String COPY_DIRECTORY = "*** Copy Directory: ";
    private static final String COPY_TO = "*** Copy to: ";
    private static final String EOF = "*** End of File";
    private static final String END = "*** End Patch";

    private ResearchPatch() {}

    private record Hunk(String anchor, String before, String after, boolean atEnd, boolean dropsTail) {}
    enum Operation { ADD, UPDATE, DELETE, COPY_FILE, COPY_DIRECTORY }

    record Patch(String path, Operation operation, String destination, List<Hunk> hunks) {
        boolean add() { return operation == Operation.ADD; }
        boolean delete() { return operation == Operation.DELETE; }
        boolean move() { return operation == Operation.UPDATE && destination != null; }
        boolean copy() { return operation == Operation.COPY_FILE || operation == Operation.COPY_DIRECTORY; }

        String apply(String old) throws IOException {
            require(!delete() && !copy() && add() == (old == null));
            if (move() && hunks.isEmpty()) return old;
            return add() ? hunks.getFirst().after : update(old, hunks);
        }

        @Override public String toString() { return "Research patch"; }
    }

    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("请核对补丁格式、文件路径和唯一匹配的原文。");
    }

    private static void checkActive() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private static void checkText(String text) throws IOException {
        checkActive();
        // Unpaired UTF-16 surrogates cannot be encoded as UTF-8. Avoid an encoded copy of a whole module.
        require(text != null && text.codePoints().noneMatch(c -> c == 0 || Character.getType(c) == Character.SURROGATE));
    }

    static String path(String patch) throws IOException {
        return parse(patch).path;
    }

    static Patch parse(String patch) throws IOException {
        var files = parseAll(patch);
        // The single-path helpers cannot represent removing a source or renaming it.
        require(files.size() == 1 && !files.getFirst().delete() && files.getFirst().destination == null);
        return files.getFirst();
    }

    static List<Patch> parseAll(String patch) throws IOException {
        checkText(patch);
        patch = patch.replace("\r\n", "\n");
        require(patch.indexOf('\r') < 0);
        var lines = patch.lines().iterator();
        require(lines.hasNext() && lines.next().equals("*** Begin Patch") && lines.hasNext());
        var files = new ArrayList<Patch>();
        var paths = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        String header = lines.next();
        do {
            checkActive();
            header = section(header, lines, files);
            var file = files.getLast();
            register(paths, file.path);
            if (file.destination != null) register(paths, file.destination);
        } while (!header.equals(END));
        require(!lines.hasNext());
        // A destination cannot also be a parent directory, in either section order.
        for (String path : paths) {
            String prefix = path + "/";
            String child = paths.ceiling(prefix);
            require(child == null || !child.regionMatches(true, 0, prefix, 0, prefix.length()));
        }
        checkActive();
        return List.copyOf(files);
    }

    private static boolean boundary(String line) {
        return line.equals(END) || line.startsWith(ADD) || line.startsWith(UPDATE) || line.startsWith(DELETE)
                || line.startsWith(COPY_FILE) || line.startsWith(COPY_DIRECTORY);
    }

    private static void register(TreeSet<String> paths, String path) throws IOException {
        require(!path.isBlank() && path.equals(path.strip()) && !path.contains(":")
                && path.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || c == 0x2028 || c == 0x2029));
        for (var part : path.replace('\\', '/').split("/", -1))
            require(!part.isBlank() && !part.endsWith(".") && !part.endsWith(" "));
        require(paths.add(Normalizer.normalize(path.replace('\\', '/'), Normalizer.Form.NFC)));
    }

    private static String section(String header, Iterator<String> lines, List<Patch> files) throws IOException {
        require(lines.hasNext());
        String line = lines.next();
        if (header.startsWith(DELETE)) {
            require(boundary(line));
            files.add(new Patch(header.substring(DELETE.length()), Operation.DELETE, null, List.of()));
            return line;
        }
        if (header.startsWith(COPY_FILE) || header.startsWith(COPY_DIRECTORY)) {
            require(line.startsWith(COPY_TO) && lines.hasNext());
            boolean directory = header.startsWith(COPY_DIRECTORY);
            var path = header.substring(directory ? COPY_DIRECTORY.length() : COPY_FILE.length());
            files.add(new Patch(path, directory ? Operation.COPY_DIRECTORY : Operation.COPY_FILE,
                    line.substring(COPY_TO.length()), List.of()));
            line = lines.next();
            require(boundary(line));
            return line;
        }
        boolean add = header.startsWith(ADD);
        require(add || header.startsWith(UPDATE));
        String path = header.substring(add ? ADD.length() : UPDATE.length());
        String moveTo = null;
        if (!add && line.startsWith(MOVE)) {
            require(lines.hasNext());
            moveTo = line.substring(MOVE.length());
            line = lines.next();
            if (boundary(line)) {
                files.add(new Patch(path, Operation.UPDATE, moveTo, List.of()));
                return line;
            }
        }
        var hunks = new ArrayList<Hunk>();
        do {
            String anchor = "";
            if (!add) {
                require(lines.hasNext() && (line.equals("@@") || line.startsWith("@@ ") && line.length() > 3));
                if (line.length() > 2) anchor = line.substring(3) + "\n";
                line = lines.next();
            }
            var before = new StringBuilder();
            var after = new StringBuilder();
            boolean added = false, dropsTail = false;
            while (!boundary(line) && (add || !line.startsWith("@@") && !line.equals(EOF))) {
                checkActive();
                require(!line.isEmpty() && lines.hasNext());
                char prefix = line.charAt(0);
                require(prefix == '+' || !add && (prefix == ' ' || prefix == '-'));
                if (prefix != '-') added = prefix == '+';
                dropsTail = !added && prefix == '-';
                if (prefix != '+') before.append(line, 1, line.length()).append('\n');
                if (prefix != '-') after.append(line, 1, line.length()).append('\n');
                line = lines.next();
            }
            boolean atEnd = line.equals(EOF);
            if (atEnd) {
                require(lines.hasNext());
                line = lines.next();
                require(boundary(line));
            }
            var hunk = new Hunk(anchor, before.toString(), after.toString(), atEnd, dropsTail);
            require(add || !hunk.before.equals(hunk.after));
            hunks.add(hunk);
        } while (!boundary(line));
        files.add(new Patch(path, add ? Operation.ADD : Operation.UPDATE, moveTo, List.copyOf(hunks)));
        return line;
    }

    static String apply(String patch, String old) throws IOException {
        return parse(patch).apply(old);
    }

    private static String update(String old, List<Hunk> hunks) throws IOException {
        checkText(old);
        boolean crlf = old.contains("\r\n");
        String text = old.replace("\r\n", "\n");
        require(text.indexOf('\r') < 0 && (!crlf || text.replace("\n", "\r\n").equals(old)));
        boolean unterminated = !text.isEmpty() && !text.endsWith("\n");
        if (unterminated) text += "\n";
        int cursor = 0;
        var result = new StringBuilder(text.length());
        var positions = positions(text, hunks);
        for (var hunk : hunks) {
            // Earlier replacements cannot create new matches in later hunks.
            int start = cursor;
            if (!hunk.anchor.isEmpty()) start = unique(text, start, hunk.anchor, positions) + hunk.anchor.length();
            int at;
            if (hunk.atEnd) {
                at = text.length() - hunk.before.length();
                require(at >= start && (at == 0 || text.charAt(at - 1) == '\n') && text.endsWith(hunk.before));
            } else if (hunk.before.isEmpty()) {
                require(text.isEmpty() || !hunk.anchor.isEmpty());
                at = start;
            } else {
                at = unique(text, start, hunk.before, positions);
            }
            result.append(text, cursor, at).append(hunk.after);
            cursor = at + hunk.before.length();
            // Deleting the last line must not remove a newline that belonged to an untouched line.
            if (cursor == text.length() && hunk.dropsTail) unterminated = false;
        }
        result.append(text, cursor, text.length());
        if (unterminated && !result.isEmpty()) result.setLength(result.length() - 1);
        checkActive();
        return crlf ? result.toString().replace("\n", "\r\n") : result.toString();
    }

    // Index just the lines requested by this patch. Thousands of distinct theorem names need one scan.
    private static Map<String, Integer> positions(String text, List<Hunk> hunks) throws IOException {
        if (hunks.size() == 1) return Map.of();
        var positions = new HashMap<String, Integer>();
        for (var hunk : hunks) {
            hunk.anchor.lines().forEach(line -> positions.put(line, -1));
            hunk.before.lines().forEach(line -> positions.put(line, -1));
        }
        for (int i = 0; i < text.length();) {
            checkActive();
            int end = text.indexOf('\n', i);
            String line = text.substring(i, end);
            var prior = positions.get(line);
            if (prior != null) positions.put(line, prior == -1 ? i : -2);
            i = end + 1;
        }
        return positions;
    }

    // Linear search, including overlapping matches, even for long runs of identical context lines.
    private static int unique(String text, int start, String block, Map<String, Integer> positions) throws IOException {
        checkActive();
        require(block.length() <= text.length() - start);
        if (!positions.isEmpty()) {
            for (int i = 0; i < block.length();) {
                int end = block.indexOf('\n', i);
                int position = positions.get(block.substring(i, end));
                require(position != -1);
                if (position >= 0) {
                    int at = position - i;
                    require(at >= start && (at == 0 || text.charAt(at - 1) == '\n') && text.startsWith(block, at));
                    return at;
                }
                i = end + 1;
            }
        }
        int[] prefix = new int[block.length()];
        for (int i = 1, n = 0; i < block.length(); i++) {
            while (n > 0 && block.charAt(i) != block.charAt(n)) n = prefix[n - 1];
            if (block.charAt(i) == block.charAt(n)) n++;
            prefix[i] = n;
        }
        int found = -1;
        for (int i = start, n = 0; i < text.length(); i++) {
            if ((i & 65535) == 0) checkActive();
            while (n > 0 && text.charAt(i) != block.charAt(n)) n = prefix[n - 1];
            if (text.charAt(i) == block.charAt(n)) n++;
            if (n == block.length()) {
                int at = i + 1 - n;
                if (at == 0 || text.charAt(at - 1) == '\n') {
                    require(found < 0);
                    found = at;
                }
                n = prefix[n - 1];
            }
        }
        require(found >= 0);
        return found;
    }
}
