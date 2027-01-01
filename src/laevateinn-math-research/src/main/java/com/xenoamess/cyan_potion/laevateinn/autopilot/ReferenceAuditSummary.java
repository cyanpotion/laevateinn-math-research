package com.xenoamess.cyan_potion.laevateinn.autopilot;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Fault;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Use;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Event;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageTable.field;

/** Read-only player display. Never include this audit history in blind review or conversation material. */
public final class ReferenceAuditSummary {
    private static final String UNAVAILABLE = "待核\n本版稿件、规范或提交记录未能同时核对。请在研究历程中查看第 6 步。";

    private ReferenceAuditSummary() { }

    /**
     * Show the local decision only when the selected edition and both committed tables still match.
     * This reads no literature files and makes no requests. It cannot grant a workflow receipt.
     * @param notebook local notebook
     * @param paperId selected paper
     * @param edition one-based edition
     * @return safe, player-only summary or empty text before the first audit
     */
    public static String report(Notebook notebook, String paperId, int edition) {
        if (edition < 1) return "";
        String title = reportText("第 6 步自动核验  ·  第 ") + edition + reportText(" 版  ·  ");
        try {
            var run = notebook.run(paperId).orElse(null);
            if (run == null || run.step() < 6) return "";
            int current = notebook.store().open(paperId).versions().size();
            if (edition > current) return title + UNAVAILABLE;
            if (edition < current) return title + reportText("历史稿\n仅对最新版重放验收记录。");
            if (run.skipped().contains(6)) return title + reportText("已跳过，未验证。");
            Event latest = null;
            int rounds = 0;
            for (var event : run.history().reversed()) {
                if (event.action() == Action.DERIVE || event.action() == Action.REAUDIT) break;
                if (event.step() != 6 || !ReferenceStageArchive.recorded(event)) continue;
                if (latest == null) latest = event;
                rounds++;
            }
            if (latest == null) return title + reportText("待核\n当前流程尚无引用核验提交。");
            if (latest.action() != Action.PASS) return title + pending(notebook, run, latest, rounds);
            var checked = ReferenceStage.verifiedPublication(notebook, paperId, latest);
            if (checked.edition() != edition || !run.equals(checked.run())
                    || !notebook.auditApplies(run, checked.revision())) return title + UNAVAILABLE;
            return title + summary(checked, rounds);
        } catch (IOException | RuntimeException unavailable) {
            return title + UNAVAILABLE;
        }
    }

    private static String pending(Notebook notebook, ResearchRun run, Event latest, int rounds) throws IOException {
        var record = ReferenceStageArchive.committed(notebook, run.id(), latest);
        String status = record.path("sealed").asBoolean() ? reportText("最近记录为初核封存")
                : record.has("revised") ? reportText("最近记录为修订，新稿须全量复核") : reportText("尚无完整验收记录");
        return reportText("待核\n") + status + reportText("。当前流程记录 ") + rounds + reportText(" 轮。\n最近一份记录  ")
                + ReferenceStageArchive.path(latest.attempt().id());
    }

    private static String summary(ReferenceStage.VerifiedPublication checked, int rounds) throws IOException {
        var index = checked.index();
        var finalRecord = checked.comparison();
        var initial = uses(index, checked.seal().path("coordinator").path("data"));
        var blind = uses(index, finalRecord.path("blind").path("data"));
        require(initial.equals(blind), "两表的引文分类不一致。");
        String first = field(finalRecord, "initialAttempt");
        var freeze = new Freeze(checked.run().id(), checked.revision(), first, index.manifest());
        var inventory = index.inventory(freeze, initial, Set.of());
        // Only ask the existing verifier to enumerate denominators. It has no tables here and grants
        // no approval. The separately verified METRICS and ZERO_ERRORS receipts certify every numerator.
        var counts = ReferenceAudit.verify(inventory, null, null, null, List.of()).rates();
        var out = new StringBuilder(reportText("存档验收通过\n已核对本版稿件、PDF、两表和验收回执，未重新查阅外部原文。\n"))
                .append(reportText("当前流程记录 ")).append(rounds).append(reportText(" 轮，书目 ")).append(index.works().size())
                .append(reportText(" 条，正文引文 ")).append(index.uses().size()).append(reportText(" 处。"));
        for (var metric : Metric.values()) {
            var rate = counts.get(metric);
            require(rate != null && rate.denominatorKnown() && (rate.counted() > 0 || rate.complete()),
                    "核验分母未能重建。");
            out.append('\n').append(metric).append("  ");
            if (rate.counted() == 0) out.append(rate.summary());
            else out.append(rate.counted()).append('/').append(rate.counted()).append(reportText("（100%）"));
        }
        for (var fault : Fault.values()) out.append('\n').append(fault).append("  0");
        for (int step : List.of(4, 5)) if (checked.run().skipped().contains(step)) {
            out.append(reportText("\n第 ")).append(step).append(reportText(" 步已跳过，仍未验证。"));
        }
        return out.append("\nPDF SHA-256  ").append(index.pdfHash())
                .append(reportText("\n从论文目录查看本机记录\n初核  ")).append(ReferenceStageArchive.path(first))
                .append(reportText("\n盲核与裁决  ")).append(ReferenceStageArchive.path(field(finalRecord, "attempt")))
                .toString();
    }

    private static Map<String, Use> uses(ReferenceStageInventory index, JsonNode data) throws IOException {
        require(field(data, "mode").equals("audit") && data.path("rows").isArray(), "缺少核验表。");
        var rows = new HashMap<String, JsonNode>();
        for (var row : data.path("rows")) {
            require(rows.put(field(row, "id"), row) == null, "核验编号重复。");
        }
        require(rows.keySet().equals(index.sites().keySet()), "两表与本版清单不符。");
        var types = new HashMap<String, Use>();
        for (var site : index.uses()) {
            var row = rows.get(site.id());
            require(field(row, "ref").equals("R" + site.number()), "引文来源不符。");
            types.put(site.id(), Use.valueOf(field(row, "use")));
        }
        return types;
    }
}
