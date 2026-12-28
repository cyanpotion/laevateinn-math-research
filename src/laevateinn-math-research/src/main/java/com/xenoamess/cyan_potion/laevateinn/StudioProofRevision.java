package com.xenoamess.cyan_potion.laevateinn;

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

    static String restore(PaperWorkspace work, ProofScratch.Draft prior, ProofScratch.Draft current)
            throws IOException {
        String location;
        if (current == null) {
            work.restore(prior);
            location = "已将上一版证明草稿复制到 lean/，请以此为起点修订。";
        } else {
            work.restoreReference(prior);
            location = "本版草稿仍在 lean/。上一版证明草稿另放在 previous/lean/，只供对照。"
                    + "请先比较两版，保留本版进度，复用仍适用的证明。只收取 lean/ 下的交付文件。";
        }
        return location + "旧版结论和行号可能已变化。对照本版全文检查新增、修改和删除的结论，"
                + "核对声明、前提与论证位置，更新清单和证明并试编。上一版的通过记录不适用于本版。\n";
    }
}
