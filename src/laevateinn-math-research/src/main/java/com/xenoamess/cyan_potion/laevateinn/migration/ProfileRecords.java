package com.xenoamess.cyan_potion.laevateinn.migration;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Recognize loose player records even when copied outside the original protected profile. */
final class ProfileRecords {
    private static final Set<String> NAMES = Set.of("last-reading.tsv", "reading-bookmarks", "reading-archive",
            "send-accounts.json", "collection.txt", "chatgpt-registration.json", "renewal.bin", ".renewal.lock",
            "draw-requests", "draw-stops", "revision-recovery", "proof-batches", "proof-scratch", "stage-history",
            "manuscript-scratch", "review-checkpoints", "chat-history", "conversations.bin");
    // RevisionRecovery v1 starts with RVC, a version byte and a 32-byte checksum. Look for
    // the title and the start of the body, or a long title prefix within the scanner's overlap.
    private static final String REVISION = "RVC\001";
    private static final Pattern MANUSCRIPT = Pattern.compile(
            "[\\t\\P{Cc}]{1,255}+\\n[\\t\\n\\r\\P{Cc}]|[\\t\\P{Cc}]{256}");
    private static final String UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    // SourceDesk keeps an edition index beside cached PDFs and zero-byte removal markers.
    // A bare digest.json is common in research data. Require the parent or the archive header for it.
    private static final Pattern SOURCE_INDEX = Pattern.compile("[0-9a-f]{64}\\.json");
    private static final Pattern SOURCE_FILE = Pattern.compile(
            "(?i:public-[0-9a-f]{64}\\.pdf|removed-[0-9a-f]{64}|" + SOURCE_INDEX.pattern() + "\\.cleared)");
    // Match short, distinctive record fields, including those spanning the scanner's 512-character overlap.
    // Ordinary TSV tables and unrelated network research must remain eligible.
    private static final Pattern RECORD = Pattern.compile(
            "v1\\t" + UUID + "\\t[^\\s\\x00]{1,260}\\t[0-9a-f]{64}" // NetworkProxy and StudioDrawRequest.Terminal
            // Both chat formats retain the header after renaming, even when the binary body is incomplete.
            + "|chat-history-v[12]\\t[0-9a-f]{64}\\r?\\n"
            // Only bookmarks and the reading archive use a bare v1, optionally with a count.
            + "|v1\\t[0-9a-f]{64}(?:\\t[0-9]{1,10}(?:\\t|\\r?\\n)|\\r?\\n)"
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
            // ProofBatchStore fixes the envelope order but preserves each declaration's field order.
            // Require the first declaration field so ordinary key/checksum tables remain eligible.
            + "|\\{\\s{0,16}\"key\"\\s{0,16}:\\s{0,16}\"[0-9a-f]{64}\"\\s{0,16},\\s{0,16}"
            + "\"sha256\"\\s{0,16}:\\s{0,16}\"[0-9a-f]{64}\"\\s{0,16},\\s{0,16}"
            + "\"prefix\"\\s{0,16}:\\s{0,16}\\[\\s{0,16}\\{\\s{0,16}"
            + "\"(?:target|statement|proof)\"\\s{0,16}:\\s{0,16}\""
            // SourceDesk.Archive writes this envelope even when the last pointer was removed.
            + "|\\{\\s{0,16}\"scope\"\\s{0,16}:\\s{0,16}\"" + SOURCE_INDEX.pattern() + "\"\\s{0,16},\\s{0,16}"
            + "\"checksum\"\\s{0,16}:\\s{0,16}\"[0-9a-f]{64}\"\\s{0,16},\\s{0,16}"
            + "\"items\"\\s{0,16}:\\s{0,16}\\{"
            // Private drafts, coordinator history and review sheets carry a binding key and a content digest.
            + "|(?:proof-scratch|stage-history|manuscript-scratch|review-checkpoint)-v1\\t[0-9a-f]{64}\\t[0-9a-f]{64}\\r?\\n"
            // Git tree entries retain the original names even after a file disappears from the worktree.
            + "|(?:100644|100755) " + SOURCE_FILE.pattern() + "\\x00"
            + "|(?:100644|100755|40000) (?i:send-accounts\\.json|last-reading\\.tsv|reading-bookmarks|reading-archive"
            + "|chatgpt-registration\\.json|renewal\\.bin|\\.renewal\\.lock|draw-requests|draw-stops|conversations\\.bin)\\x00"
            + "|40000 (?i:revision-recovery|proof-batches|proof-scratch|stage-history|manuscript-scratch|review-checkpoints|chat-history)\\x00");

    private ProfileRecords() { }

    static boolean named(Path entry) {
        String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
        if (NAMES.contains(name) || SOURCE_FILE.matcher(name).matches()) return true;
        if (entry.getNameCount() < 2) return false;
        String parent = entry.getParent().getFileName().toString();
        return parent.equalsIgnoreCase("sources") && SOURCE_INDEX.matcher(name).matches()
                || name.equals("proxy.tsv") && parent.equalsIgnoreCase("network")
                || name.equals("watch.json") && parent.equalsIgnoreCase("tracking")
                || name.equals("selection.json") && parent.equalsIgnoreCase("rules");
    }

    static boolean contains(String text) {
        return RECORD.matcher(text).find() || revision(text);
    }

    private static boolean revision(String text) {
        for (int at = text.indexOf(REVISION); at >= 0; at = text.indexOf(REVISION, at + REVISION.length())) {
            // CredentialCheck decodes binary blocks as UTF-8. A replacement character may
            // represent one to three bytes. Try only boundaries that could end the checksum.
            int min = 0, max = 0;
            for (int i = at + REVISION.length(); i < text.length() && min < 32;) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                int width = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
                min += cp == 0xfffd ? 1 : width;
                max += width;
                if (min <= 32 && max >= 32 && MANUSCRIPT.matcher(text).region(i, text.length()).lookingAt()) {
                    return true;
                }
            }
        }
        return false;
    }
}
