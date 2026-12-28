package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Pure, single-file subset of apply_patch. PaperWorkspace checks the path on disk and commits once. */
final class ResearchPatch {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_LINES = 65_536;
    private static final int MAX_HUNKS = 128;
    private static final String ADD = "*** Add File: ";
    private static final String UPDATE = "*** Update File: ";
    private static final String EOF = "*** End of File";

    private ResearchPatch() {}

    private record Hunk(String anchor, String before, String after, boolean atEnd, boolean dropsTail) {}
    private record Patch(String path, boolean add, List<Hunk> hunks) {}

    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("请核对单文件补丁的格式、大小和唯一匹配的原文。");
    }

    private static void checkActive() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private static void checkText(String text) throws IOException {
        checkActive();
        require(text != null && text.length() <= MAX_BYTES && text.indexOf('\0') < 0
                && UTF_8.newEncoder().canEncode(text) && text.getBytes(UTF_8).length <= MAX_BYTES);
    }

    static String path(String patch) throws IOException {
        return parse(patch).path;
    }

    private static Patch parse(String patch) throws IOException {
        checkText(patch);
        patch = patch.replace("\r\n", "\n");
        require(patch.indexOf('\r') < 0);
        var lines = patch.lines().limit(MAX_LINES + 1).toList();
        require(lines.size() >= 3 && lines.size() <= MAX_LINES
                && lines.getFirst().equals("*** Begin Patch") && lines.getLast().equals("*** End Patch"));
        String header = lines.get(1);
        boolean add = header.startsWith(ADD);
        require(add || header.startsWith(UPDATE));
        String path = header.substring(add ? ADD.length() : UPDATE.length());
        require(!path.isBlank() && path.length() <= 4096 && path.equals(path.strip()) && !path.contains(":")
                && path.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || c == 0x2028 || c == 0x2029));
        for (var part : path.replace('\\', '/').split("/", -1))
            require(!part.isBlank() && !part.endsWith(".") && !part.endsWith(" "));

        var hunks = new ArrayList<Hunk>();
        int end = lines.size() - 1;
        int i = 2;
        do {
            String anchor = "";
            if (!add) {
                require(i < end && hunks.size() < MAX_HUNKS);
                String marker = lines.get(i++);
                require(marker.equals("@@") || marker.startsWith("@@ ") && marker.length() > 3);
                if (marker.length() > 2) anchor = marker.substring(3) + "\n";
            }
            var before = new StringBuilder();
            var after = new StringBuilder();
            boolean added = false;
            while (i < end) {
                String line = lines.get(i);
                if (!add && (line.startsWith("@@") || line.equals(EOF))) break;
                require(!line.isEmpty());
                char prefix = line.charAt(0);
                require(prefix == '+' || !add && (prefix == ' ' || prefix == '-'));
                if (prefix != '-') added = prefix == '+';
                if (prefix != '+') before.append(line, 1, line.length()).append('\n');
                if (prefix != '-') after.append(line, 1, line.length()).append('\n');
                i++;
            }
            boolean dropsTail = !added && lines.get(i - 1).startsWith("-");
            boolean atEnd = i < end && lines.get(i).equals(EOF);
            if (atEnd) {
                i++;
                require(i == end);
            }
            var hunk = new Hunk(anchor, before.toString(), after.toString(), atEnd, dropsTail);
            require(add || !hunk.before.equals(hunk.after));
            hunks.add(hunk);
        } while (i < end);
        checkActive();
        return new Patch(path, add, hunks);
    }

    static String apply(String patch, String old) throws IOException {
        var parsed = parse(patch);
        require(parsed.add == (old == null));
        if (parsed.add) return parsed.hunks.getFirst().after;

        checkText(old);
        boolean crlf = old.contains("\r\n");
        String text = old.replace("\r\n", "\n");
        require(text.indexOf('\r') < 0 && (!crlf || text.replace("\n", "\r\n").equals(old)));
        boolean unterminated = !text.isEmpty() && !text.endsWith("\n");
        if (unterminated) text += "\n";
        int cursor = 0;
        var result = new StringBuilder();
        for (var hunk : parsed.hunks) {
            // Earlier replacements cannot create new matches in later hunks.
            int start = cursor;
            if (!hunk.anchor.isEmpty()) start = unique(text, start, hunk.anchor) + hunk.anchor.length();
            int at;
            if (hunk.atEnd) {
                at = text.length() - hunk.before.length();
                require(at >= start && (at == 0 || text.charAt(at - 1) == '\n') && text.endsWith(hunk.before));
            } else if (hunk.before.isEmpty()) {
                require(text.isEmpty() || !hunk.anchor.isEmpty());
                at = start;
            } else {
                at = unique(text, start, hunk.before);
            }
            result.append(text, cursor, at).append(hunk.after);
            cursor = at + hunk.before.length();
            // Deleting the last line must not remove a newline that belonged to an untouched line.
            if (cursor == text.length() && hunk.dropsTail) unterminated = false;
        }
        result.append(text, cursor, text.length());
        if (unterminated && !result.isEmpty()) result.setLength(result.length() - 1);
        String updated = crlf ? result.toString().replace("\n", "\r\n") : result.toString();
        checkText(updated);
        return updated;
    }

    // Linear search, including overlapping matches, even for long runs of identical context lines.
    private static int unique(String text, int start, String block) throws IOException {
        checkActive();
        require(block.length() <= text.length() - start);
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
