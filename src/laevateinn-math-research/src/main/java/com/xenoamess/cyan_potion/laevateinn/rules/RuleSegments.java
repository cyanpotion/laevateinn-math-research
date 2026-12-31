package com.xenoamess.cyan_potion.laevateinn.rules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleManifest.require;

/** Converts ordered, inclusive line ranges into the exact excerpts used by the private loader. */
final class RuleSegments {
    private static final String INVALID = "请按行号升序填写不重叠的范围，例如 1,3-6,8。";
    private static final String PROMPT = "请按角色分别选取完整的引用核查提示章节。";

    private RuleSegments() { }

    // Bind the exact ordered blocks to their approved source and role mapping. Hash blocks
    // separately so embedded newlines cannot move a boundary between two approved excerpts.
    static String approvalDigest(String directory, String path, String ranges, RuleManifest manifest,
                                 List<String> blocks) {
        var scope = new StringBuilder(directory).append('\n').append(path).append('\n').append(ranges);
        if (manifest != null) {
            scope.append("\ncoordinator=").append(manifest.coordinator())
                    .append("\nindependent=").append(manifest.independent());
        }
        for (String block : blocks) scope.append('\n').append(RuleLoader.sha256(block.getBytes(StandardCharsets.UTF_8)));
        return RuleLoader.sha256(scope.toString().getBytes(StandardCharsets.UTF_8));
    }

    static List<String> select(String path, String source, String ranges, RuleManifest manifest) throws IOException {
        require(path != null && !path.isBlank() && source != null && ranges != null, INVALID);
        int name = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1;
        boolean prompt = RuleManifest.PROMPT.equalsIgnoreCase(path.substring(name));
        require(prompt == (manifest != null), PROMPT);

        var selected = new LinkedHashSet<String>();
        int line = 0, offset = 0, token = 0;
        while (true) {
            int comma = ranges.indexOf(',', token);
            int stop = comma < 0 ? ranges.length() : comma;
            int dash = ranges.indexOf('-', token, stop);
            int first = number(ranges, token, dash < 0 ? stop : dash);
            int last = dash < 0 ? first : number(ranges, dash + 1, stop);
            require(first > line && last >= first, INVALID);

            // Scan each LF once. A final newline does not start another selectable line.
            int start = offset, end = offset;
            while (line < last) {
                require(offset < source.length(), "所选行号超出文档范围。");
                if (++line == first) start = offset;
                end = source.indexOf('\n', offset);
                if (end < 0) end = source.length();
                offset = end + 1;
            }
            String block = source.substring(start, end).strip();
            require(!block.isEmpty() && selected.add(block), "选取的规范段落为空或重复。");
            if (comma < 0) break;
            token = comma + 1;
        }

        List<String> excerpts = List.copyOf(selected);
        if (prompt) {
            var markdown = new RuleMarkdown(path, source);
            String coordinator = markdown.section(manifest.coordinator(), true);
            String independent = markdown.section(manifest.independent(), true);
            require(!coordinator.equals(independent), PROMPT);
            for (String excerpt : excerpts) {
                require(excerpt.equals(coordinator) || excerpt.equals(independent), PROMPT);
                RuleMarkdown.approved(path, source, List.of(excerpt));
            }
        } else {
            // Checking the list together also rejects a whole document split into pieces.
            RuleMarkdown.approved(path, source, excerpts);
        }
        return excerpts;
    }

    private static int number(String text, int start, int end) throws IOException {
        require(start < end && text.charAt(start) != '0', INVALID);
        int value = 0;
        for (int i = start; i < end; i++) {
            int digit = text.charAt(i) - '0';
            require(digit >= 0 && digit <= 9 && value <= (Integer.MAX_VALUE - digit) / 10, INVALID);
            value = 10 * value + digit;
        }
        return value;
    }
}
