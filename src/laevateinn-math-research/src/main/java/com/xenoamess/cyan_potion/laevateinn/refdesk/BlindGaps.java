package com.xenoamess.cyan_potion.laevateinn.refdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Citation;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Inventory;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Reference;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Read-only preview. A lexical inventory alone never certifies a full audit. */
final class BlindGaps {
    private BlindGaps() { }

    record Preview(Inventory inventory, String text) {}

    static String report(String paperId, String digest, BibliographyIndex.Report index) {
        return preview(paperId, digest, index).text();
    }

    static Preview preview(String paperId, String digest, BibliographyIndex.Report index) {
        var text = new StringBuilder(reportText("独立盲核  ·  待核\n"));
        if (index.incomplete()) text.append(reportText("索引未能完整解析，请先补查缺失的材料与语法。\n"));
        // This snapshot covers one input only. Never infer a submission manifest, sealed
        // tables, a comparison session or verified findings from a player's notes.
        var snapshot = new Freeze(paperId, digest, "desk-preview", digest);
        var inventory = candidates(snapshot, index);
        // Check the freeze and missing receipts once. An unsealed preview cannot establish
        // denominators, so do not allocate a full set of audit cells and diagnostics per row.
        var empty = new Inventory(snapshot, false, List.of(), List.of(), Map.of(), Set.of());
        var result = ReferenceAudit.verify(empty, null, null, null, List.of());
        var correspondence = result.rates().get(Metric.CORRESPONDENCE);
        if (correspondence != null) {
            text.append(reportText("候选书目 ")).append(inventory.references().size()).append(reportText(" 条（含缺项占位），"))
                    .append(reportText("正文引文键出现 ")).append(inventory.citations().size()).append(reportText(" 次。\n"));
            correspondence = knownGaps(inventory);
            int problems = correspondence.failed().size();
            if (problems > 0) text.append(reportText("有 ")).append(problems).append(reportText(" 条书目需补查条目或用途。\n"));
        } else {
            text.append(reportText("缺少有效的稿件标识或版本摘要。\n"));
        }
        text.append(reportText("请按实际主张拆分引用，核对漏引与最终交付件后再确定分母。"));
        for (Metric metric : Metric.values()) {
            var rate = metric == Metric.CORRESPONDENCE ? correspondence : result.rates().get(metric);
            text.append('\n').append(reportText(metric.toString())).append("  ·  ").append(rate == null ? reportText("待核定") : rate.summary());
        }
        String missing = StepReport.required(6).stream().sorted()
                .filter(check -> result.receipts().stream().noneMatch(r -> r.check() == check))
                .map(check -> switch (check) {
                    case METRICS -> reportText("七项指标的核验依据");
                    case ZERO_ERRORS -> reportText("三类错误与待核项的复查记录");
                    default -> reportText(check.description());
                }).collect(Collectors.joining(reportText("、")));
        text.append(reportText("\n尚缺可信回执  ·  ")).append(missing)
                .append(reportText("\n提交初核表后，独立复核人应在只读会话中对同一版先交盲核表，再对照两表并回查原文裁定分歧。"));
        return new Preview(inventory, text.toString());
    }

    // Only known gaps are displayed. A cited placeholder is still missing, ambiguous keys
    // stay unlinked, and a manual note never establishes a separate reading basis.
    private static ReferenceAudit.Rate knownGaps(Inventory inventory) {
        var cited = inventory.citations().stream().map(Citation::reference).collect(Collectors.toSet());
        var missing = inventory.references().stream().filter(r -> !r.present() || !cited.contains(r.id()))
                .map(Reference::id).collect(Collectors.toSet());
        return new ReferenceAudit.Rate(0, missing.size(), false, "", missing, Set.of());
    }

    private static Inventory candidates(Freeze snapshot, BibliographyIndex.Report index) {
        var references = new ArrayList<Reference>();
        var citations = new ArrayList<Citation>();
        var keys = new HashMap<String, String>();
        for (var entry : index.entries()) {
            String id = "R" + (references.size() + 1);
            references.add(new Reference(id, true, List.of(), ""));
            // Retain duplicate definitions and do not silently choose one.
            keys.merge(entry.key(), id, (a, b) -> "");
        }
        for (var occurrence : index.citations()) {
            if (occurrence.key().equals("*") && occurrence.bibliographyOnly()) continue;
            String ref = keys.computeIfAbsent(occurrence.key(), key -> {
                String id = "R" + (references.size() + 1);
                references.add(new Reference(id, false, List.of(), ""));
                return id;
            });
            if (occurrence.bibliographyOnly()) continue;
            var at = occurrence.keyAt();
            // A key alone does not identify the mathematical claim or its use.
            citations.add(new Citation("C" + (citations.size() + 1), at.line() + ":" + at.column(), "", ref, null));
        }
        return new Inventory(snapshot, false, references, citations, Map.of(), Set.of());
    }
}
