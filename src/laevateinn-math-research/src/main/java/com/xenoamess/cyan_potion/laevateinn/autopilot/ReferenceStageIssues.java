package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Fault;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;

/** A citation number identifies a location in one edition, not every problem at that location. */
final class ReferenceStageIssues {
    private static final Pattern SUBJECT = Pattern.compile("[RC][1-9][0-9]{0,3}");
    private static final Pattern ISSUE = Pattern.compile("I[1-9][0-9]{0,9}-(" + SUBJECT + ")-([A-Z_]+)");
    private static final Set<String> KINDS = kinds();

    private ReferenceStageIssues() {}

    private static Set<String> kinds() {
        var names = new HashSet<>(Set.of("PENDING", "EDIT"));
        for (var metric : Metric.values()) names.add(metric.name());
        for (var fault : Fault.values()) names.add(fault.name());
        return Set.copyOf(names);
    }

    static String id(int edition, String subject, String kind) {
        return "I" + edition + "-" + subject + "-" + kind;
    }

    // A remapped row is possible after a revision, but a same-edition dispute still names its row.
    static boolean matches(int edition, String key, String now) {
        var match = ISSUE.matcher(key);
        return !key.startsWith("I" + edition + "-") || match.matches() && match.group(1).equals(now);
    }

    // Read only receipt-bound local IDs. Keep legacy R/C identifiers exact for old recheck forms.
    static Set<String> stored(JsonNode array) throws IOException {
        require(array.isArray(), "旧问题清单缺失。");
        var result = new HashSet<String>();
        for (var value : array) {
            String key = value.asText("");
            var match = ISSUE.matcher(key);
            require(value.isTextual() && (SUBJECT.matcher(key).matches()
                    || match.matches() && KINDS.contains(match.group(2))) && result.add(key),
                    "旧问题编号无效或重复。");
        }
        return Set.copyOf(result);
    }

    // Capture negative observations even when no passing table can be signed. Only reference
    // positions already known from the local manuscript or the validated seal can introduce IDs.
    static void collect(ObjectNode packet, int edition, Set<String> subjects, JsonNode... reports) throws IOException {
        var issues = new TreeSet<>(stored(packet.path("issues")));
        for (var data : reports) {
            if (data.path("mode").asText().strip().equals("audit")) {
                for (var row : data.path("rows")) {
                    String subject = row.path("id").asText("").strip();
                    if (!subjects.contains(subject)) continue;
                    for (var metric : Metric.values()) {
                        String verdict = row.path("checks").path(metric.name()).path("result").asText("").strip();
                        if (verdict.equals("FAIL") || verdict.equals("PENDING")) {
                            issues.add(id(edition, subject, metric.name()));
                        }
                    }
                }
                for (var fault : Fault.values()) {
                    add(issues, edition, subjects, data.path("faults").path(fault.name()), fault.name());
                }
            }
            add(issues, edition, subjects, data.path("pending"), "PENDING");
        }
        write(packet, issues);
    }

    private static void add(Set<String> issues, int edition, Set<String> subjects, JsonNode list, String kind) {
        if (!list.isArray()) return;
        for (var item : list) {
            String subject = item.asText("");
            if (subjects.contains(subject)) issues.add(id(edition, subject, kind));
        }
    }

    // A coordinator may discover a new problem and revise before there is an audit table.
    static void edits(ObjectNode packet, int edition, Set<String> subjects) throws IOException {
        var issues = new TreeSet<>(stored(packet.path("issues")));
        for (String subject : subjects) issues.add(id(edition, subject, "EDIT"));
        write(packet, issues);
    }

    private static void write(ObjectNode packet, Set<String> issues) {
        issues.forEach(packet.putArray("issues")::add);
    }
}
