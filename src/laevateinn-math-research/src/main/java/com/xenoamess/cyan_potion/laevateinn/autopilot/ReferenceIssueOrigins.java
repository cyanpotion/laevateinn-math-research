package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Navigation across editions. An identical bibliography URL establishes neither identity of claims nor support. */
final class ReferenceIssueOrigins {
    private ReferenceIssueOrigins() { }

    private record Match(String priorWork, int priorLine, String work) { }

    static String hints(Context c, Set<String> issues) throws IOException {
        var editions = priorEditions(c, issues);
        if (editions.isEmpty()) return "";
        var current = archived(c, c.edition(), Set.of(c.revision()));
        if (current == null) return "";
        var matches = match(c, current, editions);
        if (matches.isEmpty()) return "";
        var text = new StringBuilder("\n以下旧问题的同源候选均未确认。只按两版书目网址（含 DOI 解析网址）逐字相同列出，"
                + "请逐项核对原文和主张，注意拆分、合并与换源。未列出的旧问题仍须复查。");
        var works = new HashSet<String>();
        matches.forEach((issue, row) -> {
            text.append('\n').append(issue).append("（原").append(row.priorWork).append("，L")
                    .append(row.priorLine).append("）→ 本版 ").append(row.work);
            works.add(row.work);
        });
        // Print the list once per work, even when many previous issues refer to it.
        citations(current, works).forEach((work, ids) -> text.append("\n本版 ").append(work)
                .append(" 的引文候选 ").append(String.join("、", ids)));
        return text.toString();
    }

    /** The final opinion receives the same numeric candidates, never an earlier manuscript or its URLs. */
    static void include(ObjectNode coverage, Context c, ReferenceStageInventory current, Set<String> issues)
            throws IOException {
        var matches = sameSources(c, current, issues);
        if (matches.isEmpty()) return;
        var candidates = coverage.putObject("sameSourceCandidates");
        matches.forEach(candidates.putObject("workByIssue")::put);
        var byWork = candidates.putObject("citationsByWork");
        citations(current, new HashSet<>(matches.values())).forEach((work, ids) -> ids.forEach(byWork.putArray(work)::add));
    }

    static Map<String, String> sameSources(Context c, ReferenceStageInventory current, Set<String> issues)
            throws IOException {
        var editions = priorEditions(c, issues);
        if (editions.isEmpty()) return Map.of();
        var works = new TreeMap<String, String>();
        match(c, current, editions).forEach((issue, row) -> works.put(issue, row.work));
        return works;
    }

    private static Map<String, List<String>> citations(ReferenceStageInventory current, Set<String> works) {
        var ids = new TreeMap<String, List<String>>();
        for (var use : current.uses()) {
            String work = "R" + use.number();
            if (works.contains(work)) ids.computeIfAbsent(work, _ -> new ArrayList<>()).add(use.id());
        }
        return ids;
    }

    private static Map<Integer, List<String>> priorEditions(Context c, Set<String> issues) {
        var editions = new HashMap<Integer, List<String>>();
        for (String issue : issues) {
            if (!ReferenceStageIssues.issue(issue) || ReferenceStageIssues.subject(issue)
                    || ReferenceOmissions.issue(issue)) continue;
            try {
                int edition = Integer.parseInt(issue, 1, issue.indexOf('-'), 10);
                if (edition < c.edition()) editions.computeIfAbsent(edition, _ -> new ArrayList<>()).add(issue);
            } catch (NumberFormatException overflow) {
                // An unresolvable historical ID remains due, without a suggested match.
            }
        }
        return editions;
    }

    private static Map<String, Match> match(Context c, ReferenceStageInventory current,
                                            Map<Integer, List<String>> editions) throws IOException {
        var revisions = new HashSet<String>();
        for (var event : c.run().history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() == 6 && ReferenceStageArchive.recorded(event)) {
                // A revision is committed on the new edition but its findings name the original.
                revisions.add(event.attempt().revision());
            }
        }
        var byOrigin = new HashMap<String, String>();
        for (int i = 0; i < current.origins().size(); i++) {
            for (String origin : current.candidates(i)) {
                if (ReferenceStageInventory.publicPointer(origin)) byOrigin.put(origin, current.works().get(i).id());
            }
        }
        var matches = new TreeMap<String, Match>();
        for (var item : editions.entrySet()) {
            var old = archived(c, item.getKey(), revisions);
            if (old == null) continue;
            for (String issue : item.getValue()) {
                String subject = issue.substring(issue.indexOf('-') + 1, issue.lastIndexOf('-'));
                var site = old.sites().get(subject);
                if (site == null) continue;
                int number = Integer.parseInt(subject.substring(1));
                if (subject.startsWith("C")) number = old.uses().get(number - 1).number();
                // An old row split across several works has no unique suggested transfer.
                var candidates = new HashSet<String>();
                for (String origin : old.candidates(number - 1)) {
                    String work = byOrigin.get(origin);
                    if (work != null) candidates.add(work);
                }
                if (candidates.size() == 1) {
                    matches.put(issue, new Match("R" + number, site.line(), candidates.iterator().next()));
                }
            }
        }
        return matches;
    }

    private static ReferenceStageInventory archived(Context c, int edition, Set<String> revisions) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        try {
            var draft = c.notebook().draft(c.id(), edition);
            if (draft.isEmpty() || !revisions.contains(LessonBook.archivedRevision(c.notebook().store(), c.id(), edition)))
                return null;
            return ReferenceStageInventory.forRevision(draft.get().body());
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException | SecurityException unavailable) {
            // Missing or malformed historical material cannot grant a match or erase an obligation.
            return null;
        }
    }
}
