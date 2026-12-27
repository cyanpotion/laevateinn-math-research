package com.xenoamess.cyan_potion.laevateinn.migration;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Recognize loose player records even when copied outside the original protected profile. */
final class ProfileRecords {
    private static final Set<String> NAMES = Set.of("last-reading.tsv", "reading-bookmarks", "send-accounts.json",
            "collection.txt");
    private static final String UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    // Match short, distinctive record fields, including those spanning the scanner's 512-character overlap.
    // Ordinary TSV tables and unrelated network research must remain eligible.
    private static final Pattern RECORD = Pattern.compile(
            "v1\\t" + UUID + "\\t[^\\s\\x00]{1,260}\\t[0-9a-f]{64}"                         // NetworkProxy
            + "|v1\\t[0-9a-f]{64}(?:\\t[0-9]{1,10}(?:\\t|\\r?\\n)|\\r?\\n)"            // StudioPageMarks
            + "|v2\\t[A-Za-z0-9_-]{1,96}\\t[0-9]{1,10}\\t[0-9]{1,10}\\t[0-9a-f]{64}" // StudioLibraryMark
            + "|[,{]\"(?:topics|paper:topics|" + UUID + ")\":\"" + UUID + "\"[,}]"    // StudioConsent
            // Git tree entries retain the original names even after a file disappears from the worktree.
            + "|(?:100644|100755|40000) (?i:send-accounts\\.json|last-reading\\.tsv|reading-bookmarks)\\x00");

    private ProfileRecords() { }

    static boolean named(Path entry) {
        String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
        return NAMES.contains(name) || name.equals("proxy.tsv")
                && entry.getParent().getFileName().toString().equalsIgnoreCase("network");
    }

    static boolean contains(String text) {
        return RECORD.matcher(text).find();
    }
}
