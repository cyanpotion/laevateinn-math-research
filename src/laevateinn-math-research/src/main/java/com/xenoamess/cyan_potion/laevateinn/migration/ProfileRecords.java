package com.xenoamess.cyan_potion.laevateinn.migration;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Recognize loose player records even when copied outside the original protected profile. */
final class ProfileRecords {
    private static final Set<String> NAMES = Set.of("last-reading.tsv", "reading-bookmarks", "send-accounts.json",
            "collection.txt", "chatgpt-registration.json", "renewal.bin", ".renewal.lock", "draw-requests");
    private static final String UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    // Match short, distinctive record fields, including those spanning the scanner's 512-character overlap.
    // Ordinary TSV tables and unrelated network research must remain eligible.
    private static final Pattern RECORD = Pattern.compile(
            "v1\\t" + UUID + "\\t[^\\s\\x00]{1,260}\\t[0-9a-f]{64}"                         // NetworkProxy
            + "|v1\\t[0-9a-f]{64}(?:\\t[0-9]{1,10}(?:\\t|\\r?\\n)|\\r?\\n)"            // StudioPageMarks
            + "|v2\\t[A-Za-z0-9_-]{1,96}\\t[0-9]{1,10}\\t[0-9]{1,10}\\t[0-9a-f]{64}" // StudioLibraryMark
            // The old four-column reading record lacks a collection digest. Require a UUID
            // to avoid confusing ordinary versioned research tables with a reading position.
            + "|v1\\t" + UUID + "\\t[1-9][0-9]{0,9}\\t[0-9]{1,10}\\r?\\n"
            // StudioDrawRequest writes the client UUID even before the server assigns any IDs.
            // Match through the event cursor, before the optional native thread and turn UUIDs.
            + "|" + UUID + "\\t(?:DIRECT|CODEX)\\t[1-9][0-9]{0,2}\\t"
            + "(?:req_[A-Za-z0-9_-]{1,124}|[0-9a-fA-F]{32}|(?i:" + UUID + "))?\\t"
            + "(?:resp_[A-Za-z0-9_-]{1,123})?\\t(?:-1|[0-9]{1,19})\\t"
            // StudioConsent accepts formatted JSON as well as the compact form it writes.
            + "|[,{]\\s{0,64}\"(?:topics|paper:topics|" + UUID + ")\"\\s{0,64}:\\s{0,64}\""
            + UUID + "\"\\s{0,64}[,}]"
            // WatchStore ends its settings with this fixed sequence, even with long lists of terms.
            // A Git tree name alone cannot distinguish an unrelated watch.json from tracking/watch.json.
            + "|\"budget\"\\s{0,16}:\\s{0,16}[0-9]{1,3}\\s{0,16},\\s{0,16}"
            + "\"quietStart\"\\s{0,16}:\\s{0,16}[0-9]{1,2}\\s{0,16},\\s{0,16}"
            + "\"quietEnd\"\\s{0,16}:\\s{0,16}[0-9]{1,2}\\s{0,16}\\}\\s{0,16},\\s{0,16}"
            + "\"items\"\\s{0,16}:\\s{0,16}\\["
            // RuleSelectionStore writes these after the local path, before any approved filenames.
            + "|\"identity\"\\s{0,16}:\\s{0,16}\"(?:[0-9a-f]{64})?\"\\s{0,16},\\s{0,16}"
            + "\"revision\"\\s{0,16}:\\s{0,16}\"" + UUID + "\"\\s{0,16},\\s{0,16}"
            + "\"approvals\"\\s{0,16}:\\s{0,16}\\{"
            // Git tree entries retain the original names even after a file disappears from the worktree.
            + "|(?:100644|100755|40000) (?i:send-accounts\\.json|last-reading\\.tsv|reading-bookmarks"
            + "|chatgpt-registration\\.json|renewal\\.bin|\\.renewal\\.lock|draw-requests)\\x00");

    private ProfileRecords() { }

    static boolean named(Path entry) {
        String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
        if (NAMES.contains(name)) return true;
        if (entry.getNameCount() < 2) return false;
        String parent = entry.getParent().getFileName().toString();
        return name.equals("proxy.tsv") && parent.equalsIgnoreCase("network")
                || name.equals("watch.json") && parent.equalsIgnoreCase("tracking")
                || name.equals("selection.json") && parent.equalsIgnoreCase("rules");
    }

    static boolean contains(String text) {
        return RECORD.matcher(text).find();
    }
}
