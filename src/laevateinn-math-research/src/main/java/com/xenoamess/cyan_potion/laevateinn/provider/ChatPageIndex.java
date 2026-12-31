package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.BitSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** Local hints for an approved PDF. Expose page numbers only, never unrequested excerpts or PDF metadata. */
final class ChatPageIndex {
    private static final Pattern CONTENTS = Pattern.compile(
            "(?imu)^\\h*(?:(?:table of )?contents|目\\h*录)\\h*$");
    private static final Pattern SECTION = Pattern.compile("(?imu)^\\h*(?:"
            + "(?:abstract|introduction|conclusions?|references|bibliography|appendix|chapter|section)\\b"
            + "|第[一二三四五六七八九十百0-9]+[章节]|摘要|引言|参考文献|附录|\\d++(?:\\.\\d++)*+\\.?\\h+\\p{L})");
    // Overlapping pairs let a Chinese query match inside a sentence without a dictionary.
    private static final Pattern TERM = Pattern.compile(
            "(?=(\\p{IsHan}{2}))|[\\p{L}\\p{N}&&[^\\p{IsHan}]]{2,}");

    private ChatPageIndex() { }

    static ObjectNode index(String[] pages, int currentPage, String question) {
        var query = new HashSet<String>();
        terms(question, null, query);
        var contents = new BitSet();
        var sections = new BitSet();
        var noText = new BitSet();
        var relevant = new BitSet();
        int best = 0;
        for (int i = 0; i < pages.length; i++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            var text = pages[i];
            if (text.isBlank()) {
                noText.set(i);
                continue;
            }
            if (CONTENTS.matcher(text).find()) contents.set(i);
            if (SECTION.matcher(text).find()) sections.set(i);
            if (query.isEmpty()) continue;
            var matches = new HashSet<String>();
            terms(text, query, matches);
            if (matches.size() > best) {
                best = matches.size();
                relevant.clear();
            }
            if (best > 0 && matches.size() == best) relevant.set(i);
        }
        var index = JsonNodeFactory.instance.objectNode();
        index.put("contentsPages", ranges(contents)).put("sectionPages", ranges(sections))
                .put("noTextPages", ranges(noText)).put("relevantPages", ranges(relevant));
        // A ready-to-use first contact sheet. The complete index remains available for subsequent batches.
        var first = new LinkedHashSet<Integer>();
        for (var candidates : new BitSet[]{relevant, contents, sections}) {
            candidates.stream().limit(ChatDocument.CONTACT_SHEET_PAGES).forEach(i -> first.add(i + 1));
        }
        first.add(currentPage);
        first.add(1);
        first.add(pages.length);
        first.stream().limit(ChatDocument.CONTACT_SHEET_PAGES).forEach(index.putArray("suggestedOverview")::add);
        return index;
    }

    private static void terms(String text, Set<String> query, Set<String> result) {
        var matcher = TERM.matcher(text);
        while (matcher.find()) {
            String term = matcher.group(1) == null ? matcher.group().toLowerCase(Locale.ROOT) : matcher.group(1);
            if (query == null || query.contains(term)) result.add(term);
        }
    }

    static String ranges(BitSet pages) {
        var result = new StringJoiner(",");
        for (int i = pages.nextSetBit(0); i >= 0; ) {
            int end = pages.nextClearBit(i);
            result.add(end == i + 1 ? Integer.toString(end) : (i + 1) + "-" + end);
            i = pages.nextSetBit(end);
        }
        return result.toString();
    }
}
