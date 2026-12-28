package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Fault;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;

/** A citation number identifies a location in one edition, not every problem at that location. */
final class ReferenceStageIssues {
    private static final Pattern SUBJECT = Pattern.compile("[RC]" + ReferenceStageInventory.NUMBER);
    private static final Pattern ISSUE = Pattern.compile("I[1-9][0-9]{0,9}-(" + SUBJECT + ")-([A-Z_]+)");
    private static final Set<String> KINDS = kinds();
    private static final Pattern ROW_GAP = Pattern.compile(SUBJECT + " (?:缺原文|待核|书目与核验来源不符。|引用来源不符。"
            + "|请摘录该次引文所在句的原文主张，不能只填编号。|缺少核验项目或适用范围不符。|核验依据不足。"
            + "|核验依据与通过结论矛盾。"
            + "|两表摘录的主张不重叠，请对照原句重核。若有多个主张，请拆分引用标记。)");
    private static final Pattern FIELD_GAP = Pattern.compile("核验表缺少有效字段 "
            + "(?:mode|id|origin|corrections|quote|locator|ref|claim|use|basis|result|metric|now|title|reason)。");

    private ReferenceStageIssues() {}

    // Only the coordinator sees these reminders. Never forward free text from the reply, a
    // registration or a compiler error. The caller has checked the matching local commit.
    static String followUp(JsonNode packet, StepReport report) {
        String prompt = "\n本版上轮未完成点（本机核对）";
        String gap = packet.path("gap").asText("");
        if (!gap.isEmpty() && report.localGaps().contains(gap)) {
            if (ROW_GAP.matcher(gap).matches() || FIELD_GAP.matcher(gap).matches()
                    || ReferenceOmissions.guidance(gap) || ReviewStage.referenceCorrectionNotice(gap)) return prompt + gap;
            if ("revise".equals(packet.at("/coordinator/data/mode").asText())) {
                return prompt + "修订稿未采纳，请核对待修编号、影响说明、完整英文正文、公式和书目格式。";
            }
            if (!packet.has("manifest")) return prompt + "引文索引不完整，请核对书目编号、来源和正文引用标记，必要时修稿。";
            if (!packet.has("blind")) return prompt + "初核表未封存，请逐行补齐全部 R/C 编号、证据、指标与三类错误。";
        }
        if (!packet.has("blind")) return "";
        if (!"COMPLETE".equals(packet.at("/blind/meaning").asText())) {
            return prompt + "独立盲核未明确完成，请重新初核后另派全量盲核。";
        }
        if (!"COMPLETE".equals(packet.at("/coordinator/meaning").asText())) {
            return prompt + "对照未明确完成，请重新初核和独立盲核，再逐项裁决、复查并明确报告本版结论。";
        }
        return prompt + "两表对照或复查未通过。请重核两表的全部分歧、三类错误及旧问题，勿沿用上轮结论。";
    }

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
        if (ReferenceOmissions.issue(key)) return ReferenceOmissions.mapsTo(edition, key, now);
        var match = ISSUE.matcher(key);
        return !key.startsWith("I" + edition + "-") || match.matches() && match.group(1).equals(now);
    }

    static boolean subject(String id) { return SUBJECT.matcher(id).matches(); }

    static boolean issue(String key) {
        var match = ISSUE.matcher(key);
        return subject(key) || ReferenceOmissions.issue(key) || match.matches() && KINDS.contains(match.group(2));
    }

    // Read only receipt-bound local IDs. Keep legacy R/C identifiers exact for old recheck forms.
    static Set<String> stored(JsonNode array) throws IOException {
        require(array.isArray(), "旧问题清单缺失。");
        var result = new HashSet<String>();
        for (var value : array) {
            String key = value.asText("");
            require(value.isTextual() && issue(key) && result.add(key), "旧问题编号无效或重复。");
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
                        if (negative(row.path("checks").path(metric.name()))) {
                            issues.add(id(edition, subject, metric.name()));
                        }
                    }
                }
                for (var fault : Fault.values()) {
                    add(issues, edition, subjects, data.path("faults").path(fault.name()), fault.name());
                }
            } else if (data.path("mode").asText().strip().equals("compare")) {
                // The coordinator may have discovered a new problem that neither reader listed.
                for (var ruling : data.path("rulings")) {
                    String subject = ruling.path("id").asText("").strip();
                    if (!subjects.contains(subject) || !negative(ruling)) continue;
                    String name = ruling.path("metric").asText("").strip();
                    for (var metric : Metric.values()) {
                        if (metric.name().equals(name)) issues.add(id(edition, subject, name));
                    }
                }
            }
            add(issues, edition, subjects, data.path("pending"), "PENDING");
        }
        write(packet, issues);
    }

    private static boolean negative(JsonNode check) {
        String verdict = check.path("result").asText("").strip();
        if (verdict.equals("FAIL") || verdict.equals("PENDING")) return true;
        String basis = check.path("basis").asText("");
        return verdict.equals("PASS") && ReferenceBasis.contradictsPass(basis);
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
