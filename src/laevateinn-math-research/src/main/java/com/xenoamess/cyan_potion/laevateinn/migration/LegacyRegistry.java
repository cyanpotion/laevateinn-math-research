package com.xenoamess.cyan_potion.laevateinn.migration;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue;

/** Registration is a hint. Directory entries alone determine what paths are visited. */
final class LegacyRegistry {
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)\\r\\n]{1,1024})\\)");
    private static final Pattern SUBMODULE = Pattern.compile("(?i)^\\s*path\\s*=\\s*(.*)$");
    private static final Pattern RESERVED = Pattern.compile(
            "(?i)^(?:con|prn|aux|nul|com\\d|lpt\\d)(?:\\..*)?$|[\\\\/:*?\"<>|%\\p{Cc}\\p{Cf}]");

    final Set<String> modules = new HashSet<>();
    final Map<String, String> ids = new HashMap<>();
    final Set<String> paths = new HashSet<>();
    // Only explicit ID columns paired with an unambiguous local link can corroborate state.json.
    final Map<String, String> listedIds = new HashMap<>();
    private final Set<Issue> issues;
    private final int cap;

    LegacyRegistry(Set<Issue> issues, int cap) {
        this.issues = issues;
        this.cap = cap;
    }

    // Compare old and current shelf labels alike. Never use a folded key as a path or archived ID.
    static String key(String text) {
        return Normalizer.normalize(text.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    static boolean safe(String name) {
        return !name.isBlank() && name.length() <= 255 && !name.startsWith(".") && !name.endsWith(".")
                && name.strip().equals(name) && !RESERVED.matcher(name).find();
    }

    private String read(Path file) {
        try {
            return PreviewFiles.metadata(file);
        } catch (IOException failure) {
            issues.add(PreviewFiles.reason(failure));
            return "";
        }
    }

    void modules(Path file) {
        for (String line : read(file).lines().toList()) {
            var match = SUBMODULE.matcher(line);
            if (!match.matches()) continue;
            String value = match.group(1).strip();
            if (value.startsWith("\"") && value.endsWith("\"") && value.length() > 1) {
                value = value.substring(1, value.length() - 1);
            }
            if (value.regionMatches(true, 0, "papers/", 0, 7)) add(modules, value.substring(7));
            else issues.add(Issue.BAD_REFERENCE);
        }
    }

    void index(Path file) {
        boolean idTable = false;
        for (String line : read(file).lines().toList()) {
            String row = line.strip();
            var directories = new HashSet<String>();
            boolean rejectedLink = false;
            var link = LINK.matcher(row);
            while (link.find()) {
                String target = link.group(1);
                if (target.startsWith("#")) continue;
                String directory = path(target);
                if (directory != null) directories.add(directory);
                else rejectedLink = true;
            }
            if (!row.startsWith("|")) {
                idTable = false;
                continue;
            }
            int end = row.indexOf('|', 1);
            if (end < 0) continue;
            String column = row.substring(1, end).strip().replace("`", "");
            if (column.matches("(?i)(?:论文 *|paper[_ ]?)?id")) {
                idTable = true;
                continue;
            }
            // Never turn an external or escaping link into an index-only candidate
            // by falling back to the text in its ID column.
            if (!idTable || rejectedLink || column.matches(":?-+:?")) continue;
            if (column.startsWith("[") && column.contains("](")) {
                if (directories.isEmpty()) continue;
                column = column.substring(1, column.indexOf("](")).strip();
            }
            if (directories.isEmpty()) {
                if (column.contains("/")) path(column);
                else if (accept(ids.size(), column)) ids.putIfAbsent(key(column), column);
            } else if (directories.size() == 1 && safe(column)) {
                listedIds.merge(directories.iterator().next(), key(column), (a, b) -> a.equals(b) ? a : "");
            }
        }
    }

    private String path(String path) {
        if (path.startsWith("<") && path.endsWith(">")) path = path.substring(1, path.length() - 1);
        if (path.startsWith("./")) path = path.substring(2);
        if (path.regionMatches(true, 0, "papers/", 0, 7)) path = path.substring(7);
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        String[] segments = path.replace("%20", " ").split("/", -1);
        for (String segment : segments) {
            if (!safe(segment)) {
                issues.add(Issue.BAD_REFERENCE);
                return null;
            }
        }
        add(paths, segments[0]);
        return paths.contains(segments[0]) ? segments[0] : null;
    }

    private void add(Set<String> target, String entry) {
        if (accept(target.size(), entry)) target.add(entry);
    }

    private boolean accept(int count, String entry) {
        if (!safe(entry)) issues.add(Issue.BAD_REFERENCE);
        else if (count >= cap) issues.add(Issue.ENTRY_LIMIT);
        else return true;
        return false;
    }
}
