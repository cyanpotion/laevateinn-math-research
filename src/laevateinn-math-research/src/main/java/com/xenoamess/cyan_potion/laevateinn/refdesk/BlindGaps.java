package com.xenoamess.cyan_potion.laevateinn.refdesk;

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
    // The verifier expands each entry into multiple cells and detailed diagnostics.
    private static final int MAX_ROWS = 4096;

    private BlindGaps() { }

    record Preview(Inventory inventory, String text) {}

    static String report(String paperId, String digest, BibliographyIndex.Report index) {
        return preview(paperId, digest, index).text();
    }

    static Preview preview(String paperId, String digest, BibliographyIndex.Report index) {
        var text = new StringBuilder("独立盲核  ·  待核\n");
        boolean oversized = index.entries().size() + index.citations().size() > MAX_ROWS;
        if (oversized) text.append("索引超过 ").append(MAX_ROWS).append(" 项，本次未展开逐项清单。\n");
        else if (index.incomplete()) text.append("索引未能完整解析，请先补查缺失的材料与语法。\n");
        // This snapshot covers one input only. Never infer a submission manifest, sealed
        // tables, a comparison session or verified findings from a player's notes.
        var snapshot = new Freeze(paperId, digest, "desk-preview", digest);
        var inventory = oversized ? null : candidates(snapshot, index);
        var result = ReferenceAudit.verify(inventory, null, null, null, List.of());
        if (inventory != null && !result.rates().isEmpty()) {
            text.append("候选书目 ").append(inventory.references().size()).append(" 条（含缺项占位），")
                    .append("正文引文键出现 ").append(inventory.citations().size()).append(" 次。\n");
            int problems = result.rates().get(Metric.CORRESPONDENCE).failed().size();
            if (problems > 0) text.append("有 ").append(problems).append(" 条书目需补查条目或用途。\n");
        } else if (!oversized) {
            text.append("缺少有效的稿件标识或版本摘要。\n");
        }
        text.append("请按实际主张拆分引用，核对漏引与最终交付件后再确定分母。");
        for (Metric metric : Metric.values()) {
            var rate = result.rates().get(metric);
            text.append('\n').append(metric).append("  ·  ").append(rate == null ? "待核定" : rate.summary());
        }
        String missing = StepReport.required(6).stream().sorted()
                .filter(check -> result.receipts().stream().noneMatch(r -> r.check() == check))
                .map(check -> switch (check) {
                    case METRICS -> "七项指标的核验依据";
                    case ZERO_ERRORS -> "三类错误与待核项的复查记录";
                    default -> check.description();
                }).collect(Collectors.joining("、"));
        text.append("\n尚缺可信回执  ·  ").append(missing)
                .append("\n提交初核表后，独立复核人应在只读会话中对同一版先交盲核表，再对照两表并回查原文裁定分歧。");
        return new Preview(inventory, text.toString());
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
