package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofTrial;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** One optimistic edit of a proof in a local, unapproved prefix. Never an approval or an inference input. */
public final class ProofCorrection {
    private final Stage.Context context;
    private final String policy;
    private final List<ClaimDesk.Row> rows;
    private final ProofBatchStore.Snapshot snapshot;

    public static final class Unavailable extends IOException {
        private Unavailable(String guidance) { super(guidance); }
    }

    public static final class InvalidEdit extends IOException {
        private InvalidEdit(String guidance) { super(guidance); }
    }

    private ProofCorrection(Stage.Context context, String policy, List<ClaimDesk.Row> rows,
                            ProofBatchStore.Snapshot snapshot) {
        this.context = context;
        this.policy = policy;
        this.rows = List.copyOf(rows);
        this.snapshot = snapshot;
    }

    private static String policy(Stage.Context context) throws IOException {
        return RuleLoader.selected(context.home(), context.profile()).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
    }

    public static boolean editable(ResearchRun run) {
        return run != null && run.step() == 4 && run.pending() == null && switch (run.phase()) {
            case READY, LIMIT, PAUSED, BLOCKED -> true;
            default -> false;
        };
    }

    public static ProofCorrection open(Notebook notebook, String id, int edition, Path home, Path profile)
            throws IOException {
        var run = notebook.run(id).orElseThrow(() -> new Unavailable("请打开最新的研究笔记。"));
        if (!editable(run) || edition < 1 || notebook.kind(id) != Notebook.Kind.NOTES)
            throw new Unavailable("仅可在第 4 步两轮之间校对。请先核对上轮状态。");
        var c = new Stage.Context(notebook, home, profile, run, edition, 70, Stage.revisionOf(notebook, id));
        c.ensureCurrent();
        var rows = ClaimDesk.pendingCandidates(notebook, id, edition, profile);
        if (rows.isEmpty()) throw new Unavailable("本版没有可校对的分批证明。完整候选请在「整理结论」中核对。");
        String policy = policy(c);
        var snapshot = ProofBatchStore.load(c, policy, rows);
        if (snapshot.prefix().isEmpty()) throw new Unavailable("当前论文库和规范下还没有暂存的证明。");
        c.ensureCurrent();
        return new ProofCorrection(c, policy, rows, snapshot);
    }

    public int size() { return snapshot.prefix().size(); }

    private String header(int number) throws IOException {
        if (number < 1 || number > size()) throw new InvalidEdit("请选择已暂存的序号。");
        var item = snapshot.prefix().get(number - 1);
        return "-- 第 " + number + " 项 · 正文第 " + rows.get(number - 1).lines().getFirst()
                + " 行 · 只修改 by 下一行起的证明\n"
                + "theorem " + item.get("target").textValue() + " " + item.get("statement").textValue() + " := by\n";
    }

    public String template(int number) throws IOException {
        return header(number) + snapshot.prefix().get(number - 1).get("proof").textValue();
    }

    // Rebuild exactly the prefix the player selected. A declaration may depend on any earlier one.
    private ProofDraft prefix(int number) throws IOException {
        if (number < 1 || number > size()) throw new InvalidEdit("请选择已暂存的序号。");
        var declarations = ProofStageInventory.JSON.createArrayNode();
        for (int i = 0; i < number; i++) declarations.add(snapshot.prefix().get(i));
        return ProofDraft.assemble(snapshot.draft().subList(0, number).stream().map(ClaimDesk.Row::target).toList(),
                declarations);
    }

    private void checkTrial() throws IOException {
        context.ensureCurrent();
        if (!policy.equals(policy(context)) || !rows.equals(ClaimDesk.pendingCandidates(context.notebook(),
                context.id(), context.edition(), context.profile()))
                || !snapshot.equals(ProofBatchStore.load(context, policy, rows)))
            throw new Unavailable("暂存证明、清单或规范有变化，请重新预览。");
    }

    public String trialPreview(int number) throws IOException {
        checkTrial();
        return new String(prefix(number).files().get("lean/Solution.lean"), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** A manual, local check of displayed text. Never activates a candidate or updates the run. */
    public String trial(int number) throws IOException, InterruptedException {
        var draft = prefix(number);
        checkTrial();
        var paper = context.notebook().store().open(context.id()).directory();
        String result = ProofTrial.compile(context.profile(), paper, draft);
        checkTrial();
        return result;
    }

    public void save(int number, String form) throws IOException {
        String header = header(number);
        if (form == null || !form.startsWith(header)) throw new InvalidEdit("请保留前两行，只修改证明。");
        String proof = form.substring(header.length());
        if (proof.isBlank() || proof.length() > 8192) throw new InvalidEdit("请填写证明，长度不超过 8192。");
        var replacement = snapshot.prefix().deepCopy();
        ((ObjectNode) replacement.get(number - 1)).put("proof", proof);
        try {
            ProofDraft.assemble(snapshot.draft().subList(0, size()).stream().map(ClaimDesk.Row::target).toList(),
                    replacement);
        } catch (ProofDraft.InvalidDeclaration invalid) {
            throw new InvalidEdit(invalid.getMessage());
        } catch (IOException invalid) {
            throw new InvalidEdit("暂存证明超出限制或格式有误，请核对。");
        }
        context.ensureCurrent();
        if (!policy.equals(policy(context)) || !rows.equals(ClaimDesk.pendingCandidates(context.notebook(),
                context.id(), context.edition(), context.profile()))) throw new IOException("清单或规范已变化。");
        ProofBatchStore.repair(context, policy, rows, snapshot, replacement);
    }

    @Override public String toString() { return "ProofCorrection"; }
}
