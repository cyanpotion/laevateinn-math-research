package com.xenoamess.cyan_potion.laevateinn.claims;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/** Literal comparison within one edition. Textual agreement cannot establish mathematical equivalence. */
final class ClaimMapping {
    private static final String UNAVAILABLE = "尚无可用的同版登记，请核对本篇 research/claims.json 与稿件版本。";

    private ClaimMapping() {}

    static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                         List<ClaimForm.Entry> entries) {
        try {
            var store = notebook.store();
            var paper = store.open(paperId);
            if (edition < 1 || edition != paper.versions().size()) {
                return reportText("知识索引仅登记最新版，未将当前版本与其他版本混合比对。");
            }
            // Annotations alone create no manifest. Skip loading the research rules in this common
            // case. Only KnowledgeIndex can validate an existing manifest and bind it to this edition.
            try {
                RecoveryFiles.attributes(paper.directory().resolve("research/claims.json"));
            } catch (NoSuchFileException absent) {
                return UNAVAILABLE;
            }
            var rules = RuleLoader.selected(gameHome, profile);
            var index = KnowledgeIndex.rebuild(store, rules, Set.of(paperId));
            if (index.unavailable().containsKey(paperId)) return UNAVAILABLE;
            var targets = new HashMap<String, KnowledgeIndex.Claim>();
            for (var hit : index.search(new KnowledgeIndex.Query("", paperId, "", Set.of(), ""))) {
                if (hit.entry().pin().edition() != edition) return reportText("稿件已换版，请重新打开后比对。");
                var claim = hit.entry().claim();
                targets.put(claim.id(), claim);
            }
            if (targets.isEmpty()) return reportText("本版登记清单为空，暂无可比对的 Lean 声明。")
                    + positions(reportText("仅本页有"), entries.stream().map(ClaimForm.Entry::displayLines).toList());
            int matched = 0;
            var missing = new ArrayList<String>();
            var mismatch = new ArrayList<String>();
            var statements = new ArrayList<String>();
            var premises = new ArrayList<String>();
            for (var entry : entries) {
                var claim = targets.remove(entry.id());
                if (claim == null) {
                    missing.add(entry.displayLines());
                    continue;
                }
                if (claim.target().isBlank() || !claim.target().equals(entry.lean())) {
                    mismatch.add(entry.displayLines());
                } else {
                    matched++;
                }
                if (!claim.statement().equals(entry.statement())) statements.add(entry.displayLines());
                String expected = claim.premises().isEmpty() ? reportText("无") : String.join(reportText("；"), claim.premises());
                if (!expected.equals(entry.premises())) premises.add(entry.displayLines());
            }
            String names = missing.isEmpty() && mismatch.isEmpty() && targets.isEmpty()
                    ? reportText("同版登记的 ") + matched + reportText(" 项编号和 Lean 声明名均与本页一致，仍需核对命题并重放证明。")
                    : reportText("同版编号及 Lean 声明名一致 ") + matched + reportText(" 项，声明名缺失或不同 ") + mismatch.size()
                    + reportText(" 项，仅本页有 ") + missing.size() + reportText(" 项，仅登记表有 ") + targets.size() + reportText(" 项。");
            names += positions(reportText("Lean 声明名缺失或不同"), mismatch) + positions(reportText("仅本页有"), missing);
            if (matched == 0 && mismatch.isEmpty()) return names;
            return names + differences(reportText("结论"), statements) + differences(reportText("前提"), premises)
                    + reportText("\n只按登记原文逐字对照，仍须核对定义、量词和边界。");
        } catch (IOException | IllegalArgumentException unavailable) {
            return reportText("无法比对登记表，请检查稿件，并按当前选择核对公共研究规范或私人摘录的核准状态。");
        }
    }

    private static String differences(String field, List<String> rows) {
        if (rows.isEmpty()) return reportText("\n同编号的") + field + reportText("文字相同。");
        return positions(reportText("同编号的") + field + reportText("文字不同或待补 ") + rows.size() + reportText(" 项"), rows);
    }

    private static String positions(String label, List<String> rows) {
        if (rows.isEmpty()) return "";
        return "\n" + label + reportText(" · 正文第 ")
                + String.join(reportText("、"), rows.subList(0, Math.min(rows.size(), 8)))
                + (rows.size() > 8 ? "…" : "") + reportText(" 行。");
    }
}
