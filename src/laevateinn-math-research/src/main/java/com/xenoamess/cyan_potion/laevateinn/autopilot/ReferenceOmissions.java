package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;

/** An uncited claim has no C number until the manuscript is repaired. Track it by its old line. */
final class ReferenceOmissions {
    static final String INVALID = "omissions 须逐项填写本版正文行号，不能填写标题、空行或书目。";
    static final String OPEN = "本版仍有应引未引的主张，请查阅原文并用 revise 补齐正文引文和书目。";
    private static final Pattern ISSUE = Pattern.compile("I([1-9][0-9]{0,9})-L[1-9][0-9]{0,6}-OMISSION" + ReferenceStageInventory.NUMBER);
    private static final Pattern PLACEHOLDER = Pattern.compile("正文第 [1-9][0-9]{0,6} 行有待补引用，请核对原文后补齐书目和编号。");

    private ReferenceOmissions() {}

    static boolean guidance(String gap) {
        return OPEN.equals(gap) || INVALID.equals(gap) || PLACEHOLDER.matcher(gap).matches();
    }

    static boolean issue(String id) { return ISSUE.matcher(id).matches(); }

    static boolean mapsTo(int edition, String id, String now) {
        var match = ISSUE.matcher(id);
        return match.matches() && Long.parseLong(match.group(1)) < edition && now.startsWith("C")
                && ReferenceStageIssues.subject(now);
    }

    static boolean current(int edition, Set<String> issues) {
        String prefix = "I" + edition + "-";
        return issues.stream().anyMatch(key -> key.startsWith(prefix) && issue(key));
    }

    static boolean reported(ObjectNode packet) {
        for (String role : List.of("blind", "coordinator")) {
            var list = packet.path(role).path("data").path("omissions");
            if (!list.isMissingNode() && (!list.isArray() || !list.isEmpty())) return true;
        }
        return false;
    }

    // The two readers report independently. Preserve all valid observations even if the other
    // reply is malformed. A second report of the same line must not double the obligations.
    static void collect(ObjectNode packet, int edition, String body, boolean revising) throws IOException {
        var issues = new TreeSet<>(ReferenceStageIssues.stored(packet.path("issues")));
        if (revising) {
            var counts = new HashMap<Integer, Integer>();
            for (int line : ReferenceStageInventory.omissionLines(body)) {
                issues.add(id(edition, line, counts.merge(line, 1, Integer::sum)));
            }
        }
        String[] lines = body.split("\\R");
        int end = 0;
        while (end < lines.length && !lines[end].strip().equalsIgnoreCase("# References")) end++;
        boolean valid = true;
        for (String role : List.of("blind", "coordinator")) {
            var list = packet.path(role).path("data").path("omissions");
            if (list.isMissingNode()) continue; // Older audit tables have no omissions field.
            if (!list.isArray()) {
                valid = false;
                continue;
            }
            var counts = new HashMap<Integer, Integer>();
            for (var item : list) {
                int line = item.intValue();
                if (!item.isIntegralNumber() || !item.canConvertToInt() || line < 1 || line > end
                        || lines[line - 1].isBlank() || lines[line - 1].stripLeading().startsWith("#")) {
                    valid = false;
                    continue;
                }
                issues.add(id(edition, line, counts.merge(line, 1, Integer::sum)));
            }
        }
        issues.forEach(packet.putArray("issues")::add);
        require(valid, INVALID);
    }

    private static String id(int edition, int line, int ordinal) {
        return ReferenceStageIssues.id(edition, "L" + line, "OMISSION" + ordinal);
    }
}
