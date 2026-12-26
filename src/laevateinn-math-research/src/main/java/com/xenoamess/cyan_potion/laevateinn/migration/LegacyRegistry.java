package com.xenoamess.cyan_potion.laevateinn.migration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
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
    final Set<String> ids = new HashSet<>();
    final Set<String> paths = new HashSet<>();
    private final Set<Issue> issues;
    private final int cap;

    LegacyRegistry(Set<Issue> issues, int cap) {
        this.issues = issues;
        this.cap = cap;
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
            if (value.startsWith("papers/")) add(modules, value.substring(7));
            else issues.add(Issue.BAD_REFERENCE);
        }
    }

    void index(Path file) {
        boolean idTable = false;
        for (String line : read(file).lines().toList()) {
            String row = line.strip();
            boolean linked = false;
            var link = LINK.matcher(row);
            while (link.find()) {
                String target = link.group(1);
                if (target.startsWith("#")) continue;
                linked = true;
                path(target);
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
            if (!idTable || linked || column.matches(":?-+:?")) continue;
            if (column.contains("/")) path(column);
            else add(ids, column);
        }
    }

    private void path(String path) {
        if (path.startsWith("<") && path.endsWith(">")) path = path.substring(1, path.length() - 1);
        if (path.startsWith("./")) path = path.substring(2);
        if (path.startsWith("papers/")) path = path.substring(7);
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        String[] segments = path.replace("%20", " ").split("/", -1);
        for (String segment : segments) {
            if (!safe(segment)) {
                issues.add(Issue.BAD_REFERENCE);
                return;
            }
        }
        add(paths, segments[0]);
    }

    private void add(Set<String> target, String entry) {
        if (!safe(entry)) issues.add(Issue.BAD_REFERENCE);
        else if (target.size() >= cap) issues.add(Issue.ENTRY_LIMIT);
        else target.add(entry);
    }
}
