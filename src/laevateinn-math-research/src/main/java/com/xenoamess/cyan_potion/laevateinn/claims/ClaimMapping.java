package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/** Compares local annotation names with the current paper's registered names only. */
final class ClaimMapping {
    private ClaimMapping() {}

    static String report(Notebook notebook, String paperId, int edition, Path gameHome, List<ClaimForm.Entry> entries) {
        try {
            var store = notebook.store();
            if (edition < 1 || edition != store.open(paperId).versions().size()) {
                return "知识索引仅登记最新版，未将当前版本与其他版本混合比对。";
            }
            var rules = new RuleLoader(gameHome.resolve("math_research_public"));
            var index = KnowledgeIndex.rebuild(store, rules, Set.of(paperId));
            if (index.unavailable().containsKey(paperId)) {
                return "尚无可用的同版登记，请核对本篇 research/claims.json 与稿件版本。";
            }
            var targets = new HashMap<String, String>();
            for (var hit : index.search(new KnowledgeIndex.Query("", paperId, "", Set.of(), ""))) {
                if (hit.entry().pin().edition() != edition) return "稿件已换版，请重新打开后比对。";
                var claim = hit.entry().claim();
                targets.put(claim.id(), claim.target());
            }
            if (targets.isEmpty()) return "本版登记清单为空，暂无可比对的 Lean 声明。";
            int matched = 0, missing = 0, mismatch = 0;
            for (var entry : entries) {
                String name = targets.remove(entry.id());
                if (name == null) missing++;
                else if (name.isBlank() || !name.equals(entry.lean())) mismatch++;
                else matched++;
            }
            if (missing == 0 && mismatch == 0 && targets.isEmpty()) {
                return "同版登记的 " + matched + " 项编号和 Lean 声明名均与本页一致，仍需核对命题并重放证明。";
            }
            return "同版编号及 Lean 声明名一致 " + matched + " 项，声明名缺失或不同 " + mismatch
                    + " 项，仅本页有 " + missing + " 项，仅登记表有 " + targets.size() + " 项。";
        } catch (IOException | IllegalArgumentException unavailable) {
            return "无法比对登记表，请检查稿件及本机公共研究规范。";
        }
    }
}
