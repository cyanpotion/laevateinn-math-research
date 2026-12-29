package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;

import java.io.IOException;

/** A working copy only. No receipt, claim acceptance or review crosses the revision boundary. */
final class StudioProofRevision {
    private StudioProofRevision() {}

    static String preview(ProofScratch.Draft draft, boolean started) {
        String folder = started ? "previous/lean/" : "lean/";
        return "\n附上同一账号和通道的上一版证明草稿，供主笔核对修订。"
                + (started ? "本版已有草稿，旧稿单独放置。" : "从旧稿副本开始修订。")
                + "新稿须重新核验和独立复核。\n"
                + file(folder, "Challenge.lean", draft.challenge())
                + file(folder, "Solution.lean", draft.solution())
                + file(folder, "claims.json", draft.claims());
    }

    private static String file(String folder, String name, String text) {
        return text.isEmpty() ? "" : folder + name + "\n" + text + "\n";
    }

    static String restore(PaperWorkspace work, ProofScratch.Draft prior, ProofScratch.Draft current,
                          Notebook book, String id, String revision) throws IOException {
        String help = restore(work, prior, current);
        if (prior.claims().isBlank()) return help;
        int edition = book.store().open(id).versions().size();
        if (edition < 2 || !revision.equals(Stage.revisionOf(book, id))) return help;
        var before = book.draft(id, edition - 1);
        var after = book.draft(id, edition);
        if (before.isEmpty() || after.isEmpty()) return help;
        help += StudioProofRevisionIndex.changes(before.get().body(), after.get().body());
        String index = StudioProofRevisionIndex.build(prior, current, before.get().body(), after.get().body());
        if (index.isEmpty()) return help;
        work.restoreReferenceIndex(index);
        String folder = current == null ? "lean/" : "previous/lean/";
        return help + "核对本版未决项后，按需用 research_tools.read_file 读取 previous/locations.tsv，按旧目标定位未核实的上版草稿。"
                + "仅列两版都能唯一定位且逐字相同的结论行和证据起始行。hint 为 reference 表示恢复前本版未占用该目标名。"
                + "relocate 表示本版清单中唯一同名条目与上版完全相同，但至少一处行号待迁移。"
                + "请按 oldTarget 在 lean/claims.json 定位原项，核对后再按 line 和 evidenceLine 修正行号。"
                + "premiseMoves 提示 premises 中逐字唯一匹配的移位行号（如 L5→L7）。范围只列端点，"
                + "须逐行复查。未列的前提也可能已改动，请对照全文核实。"
                + "保留本版已改内容，不要重复添加目标。索引不会改稿或核定结论。"
                + "old 开头的列指上版。清单序号和正文行号从 1 起。可用 research_tools.read_files 按对应的 offset 和 length 一起读取 "
                + folder + "Challenge.lean 与 " + folder + "Solution.lean，偏移从 0 起，单位为 Unicode 码点。"
                + "位置以本轮编辑前为准。行文相同不能证明语义或前提未变，仍须逐项对照本版全文，补查索引外的结论。\n";
    }

    static String restore(PaperWorkspace work, ProofScratch.Draft prior, ProofScratch.Draft current)
            throws IOException {
        String location;
        if (current == null) {
            work.restore(prior);
            location = "已将上一版证明草稿复制到 lean/，请以此为起点修订。";
        } else {
            work.restoreReference(prior);
            location = "本版草稿仍在 lean/。上一版证明草稿另放在 previous/lean/，只供对照。"
                    + "比较两版时保留本版进度，复用仍适用的证明。只收取 lean/ 下的交付文件。";
        }
        return location + "旧版结论和行号可能已变化。对照本版全文检查新增、修改和删除的结论，"
                + "核对声明、前提与论证位置，更新清单和证明并试编。上一版的通过记录不适用于本版。\n";
    }
}
