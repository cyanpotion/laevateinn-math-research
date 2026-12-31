package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Local desktop decisions. Opening or cancelling a dialog never advances a paper or sends a request. */
final class StudioDecisions {
    private StudioDecisions() {}

    @FunctionalInterface
    interface Dialog {
        void edit(String title, String initial, ResearchSession.Edit onConfirm);

        default void editPath(String title, String initial, StudioPathPicker.Kind kind, ResearchSession.Edit onConfirm) {
            edit(title, initial, onConfirm);
        }
    }

    static class SessionDialog implements Dialog {
        final ResearchSession session;

        SessionDialog(ResearchSession session) {
            this.session = session;
        }

        @Override public void edit(String title, String initial, ResearchSession.Edit onConfirm) {
            session.edit(title, initial, onConfirm);
        }

        @Override public void editPath(String title, String initial, StudioPathPicker.Kind kind, ResearchSession.Edit onConfirm) {
            session.editPath(title, initial, kind, onConfirm);
        }
    }

    static void handle(ResearchSession s, Path profile, String id) throws IOException {
        handle(s, profile, id, new SessionDialog(s));
    }

    static void handle(ResearchSession s, Path profile, String id, Dialog dialog) throws IOException {
        if (s.paper == null) {
            s.message = "请先从书架打开论文。";
            return;
        }
        var task = new Task(s, s.screen, s.notebook, s.paper, s.edition, s.run, s.kind);
        if (!task.current()) return;
        if ("prepare_submission".equals(id)) {
            if (task.edition < 1) s.message = "请先保存稿件，再准备投稿包。";
            else StudioSubmissionExport.latest(s, profile, dialog, task::current);
            return;
        }
        if ("record_submission".equals(id)) {
            task.submission(dialog, profile);
            return;
        }
        if (task.kind != Notebook.Kind.NOTES || task.run == null) {
            s.message = "请选择有研究记录的本机笔记。";
            return;
        }
        switch (id) {
            case "target_rate" -> task.target(dialog, profile);
            case "manual_review" -> task.review(dialog);
            case "reconcile" -> task.reconcile(dialog);
            case "pin_lean" -> task.pin(dialog);
            default -> throw new IllegalArgumentException("未知研究操作");
        }
    }

    // Report the persisted transition. Clearing a blocker may still leave the group exhausted.
    static String decisionMessage(ResearchRun next) {
        boolean twoPossible = StudioReview.mayHaveTwoRequests(next);
        if (next.status() == ResearchRun.Status.UNKNOWN) {
            return twoPossible ? "已保留本轮编号和名额。未计次，未重发。请逐一核对独立与协调请求。"
                    : "已保留原请求编号和名额。未计次，未重发。";
        }
        var decision = next.history().getLast();
        return switch (decision.action()) {
            case REJECT -> (twoPossible ? "已确认本轮全部请求均未受理" : "已确认未受理")
                    + "，释放预留，不计次。未重发。可回研究对话重试本轮。";
            case INTERRUPT -> (twoPossible ? "至少一次请求已受理，本轮中断计 1 次" : "已记录受理后中断")
                    + "，本组已用 " + StudioResearch.roundUsage(next, "/", " 次") + "。未重发。重试可能重复消耗用量。";
            case EXTEND -> "第 " + decision.step() + " 步已续至第 " + (decision.group() + 1) + " 组，"
                    + (decision.nextLimit() != null ? "可用 " + decision.nextLimit() + " 轮。"
                    : next.limit() == ResearchRun.UNLIMITED ? "轮次不限。" : "可用 " + next.limitText() + " 次。")
                    + (next.step() == decision.step() ? "" : "先回第 4 步核验修订稿。") + "未自动发送请求。";
            case PAUSE -> next.phase() == ResearchRun.Status.LIMIT
                    ? "研究已暂停。恢复后仍需处理本组上限，未增加次数。" : "研究已暂停，保留当前进度。";
            case STOP -> next.phase() == ResearchRun.Status.LIMIT
                    ? "研究已停下。恢复后仍需处理本组上限，未增加次数。"
                    : "研究已停下。恢复后仍需核对阻碍。";
            case RECOVER -> next.status() == ResearchRun.Status.LIMIT
                    ? "本组已用完 " + next.groupLimitText() + " 次，未发送请求。请点「调整轮次」选择是否续组。"
                    : (next.unlimited() ? "本组轮次不限，已计 " + next.used() + " 轮。"
                            : "本组还可用 " + (next.groupLimit() - next.used()) + " 次。")
                            + "未自动发送请求。点「继续研究」重试本轮。";
            case SKIP -> switch (next.status()) {
                case SHELVED -> "已跳过第 7 步并上架。人工跳过的步骤仍列为未核验。";
                case POOL -> "已保留本次收录的题卡，回到思维池。";
                default -> "已跳过第 " + decision.step() + " 步，缺口仍未核验。已进入第 " + next.step()
                        + " 步，未自动发送请求。";
            };
            case RECHECK -> "未上架。请选择「重核引用」，原记录和本组次数已保留。";
            case REPROVE -> StudioReview.LOCAL_REPROOF + "。"
                    + (next.phase() == ResearchRun.Status.LIMIT ? "第 4 步本组次数已用完，请点「调整轮次」。" : "");
            case REAUDIT -> "已回到第 6 步，原记录已保留。点「继续研究」从初核重新开始。";
            case DERIVE -> "已选 A，保留原稿，回到第 1 步。衍生目标仍需另存并重新查重，未自动发送请求。";
            case ABANDON -> "已选 C，本次研究记为失败。保留原稿和证据，未上架。";
            default -> "已保存本次研究记录。";
        };
    }

    // Keep a copy of the selected edition and checkpoint while the asynchronous editor is open.
    private record Task(ResearchSession s, ResearchSession.Screen screen, Notebook notebook,
                        Paper paper, int edition, ResearchRun run, Notebook.Kind kind) {
        private boolean selected() {
            return s.screen == screen && s.notebook == notebook && s.paper == paper && s.edition == edition
                    && s.run == run && s.kind == kind && edition == paper.versions().size();
        }

        boolean current() throws IOException {
            if (selected() && notebook.store().open(paper.id()).equals(paper)
                    && Objects.equals(notebook.run(paper.id()).orElse(null), run)) return true;
            s.message = "稿件或进度已变化，请重新打开最新版本。";
            return false;
        }

        void target(Dialog dialog, Path profile) throws IOException {
            int old = StudioGoal.target(profile, paper.id());
            dialog.edit("本篇优化目标  ·  0 到 100 的整数百分比，实际录用由期刊决定", old + "%", input -> {
                if (!current()) return;
                int value;
                try {
                    // Compare the value shown in this dialog under the profile's write lock.
                    value = StudioGoal.save(profile, paper.id(), input, old);
                } catch (IOException failure) {
                    if (StudioGoal.target(profile, paper.id()) == old) throw failure;
                    s.message = "本篇优化目标已更新，请重新核对。";
                    return;
                }
                s.message = "本篇第 3 步优化目标已设为 " + value + "%。这只是目标，实际录用率仍需评估。";
            });
        }

        private boolean canReconcile() {
            if (screen == ResearchSession.Screen.RESEARCH && StudioReview.awaitingReceipt(run)
                    && !s.automating() && s.progress.isEmpty()) return true;
            s.message = "只能在研究停止后核对尚未结算的请求。请重新打开研究记录。";
            return false;
        }

        void reconcile(Dialog dialog) {
            if (!canReconcile()) return;
            var status = StudioReceiptStatus.read(s.profile, notebook.collection(), run);
            String template = StudioReview.receiptTemplate(run, status);
            requestDecision(dialog, template, template, "核对请求  ·  请先确认其他窗口和后台都已停止处理本篇");
        }

        void review(Dialog dialog) {
            if (run.pending() != null) {
                s.message = "原请求待核对，未重发。请在后台停止处理本篇后核对请求。";
                return;
            }
            switch (run.status()) {
                case LIMIT, BLOCKED, COLLISION -> { }
                case READY -> {
                    if (!run.canReaudit() || s.automating() || !s.progress.isEmpty()) {
                        s.message = "当前没有等待处理的研究决定。";
                        return;
                    }
                }
                default -> {
                    s.message = "当前没有等待处理的研究决定。";
                    return;
                }
            }
            String template = StudioReview.template(run);
            String action = run.status() == ResearchRun.Status.READY ? "重核引用" : StudioResearch.decisionLabel(run);
            String title = action + "  ·  只填写首行，仅更新本机记录";
            if (StudioReview.budgetPause(run)) {
                if (!s.progress.isEmpty() || s.automating()) {
                    s.message = "请等当前任务结束后再核对本机预算。";
                    return;
                }
                s.async("正在核对本机研究预算…", () -> {
                    String summary = s.budget.decisionSummary(paper.id());
                    return () -> {
                        if (selected()) requestDecision(dialog, template, template, title, "\n" + summary);
                    };
                });
            } else if (run.step() == 4 && !s.automating() && s.progress.isEmpty()
                    && ProofStage.needsCurrentProofPosition(StudioReview.guidance(run))) {
                s.async("正在核对本机暂存证明…", () -> {
                    String position = proofPosition();
                    return () -> {
                        if (selected()) requestDecision(dialog, template, template, title + position);
                    };
                });
            } else requestDecision(dialog, template, template, title);
        }

        // A previous report can belong to another library. Only quote a freshly checked local prefix.
        private String proofPosition() {
            var event = run.history().reversed().stream().filter(e -> e.report() != null).findFirst().orElse(null);
            if (event == null || event.attempt() == null || event.attempt().step() != 4
                    || event.attempt().group() != run.group()
                    || event.attempt().instructionCount() != run.instructions().size()) return "";
            try {
                String revision = Stage.revisionOf(notebook, paper.id());
                String policy = notebook.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
                if (!revision.equals(event.report().revision()) || !revision.equals(event.attempt().revision())
                        || !policy.equals(event.attempt().rulesVersion())) return "";
                int saved = s.stagedProofCount(notebook, paper.id(), edition);
                if (saved < 1 || !run.equals(notebook.run(paper.id()).orElse(null))) return "";
                return "\n本机已暂存 " + saved + " 项声明，尚未验证。下轮从第 " + (saved + 1L) + " 项继续。";
            } catch (IOException | IllegalArgumentException unavailable) {
                return "";
            }
        }

        private void requestDecision(Dialog dialog, String template, String initial, String title) {
            requestDecision(dialog, template, initial, title, "");
        }

        private void requestDecision(Dialog dialog, String template, String initial, String title, String budget) {
            dialog.edit(title + budget, initial, input -> {
                if (input == null) return;
                if (!current()) return;
                boolean receipt = StudioReview.awaitingReceipt(run);
                if (receipt && !canReconcile()) return;
                var status = receipt ? StudioReceiptStatus.read(s.profile, notebook.collection(), run) : null;
                if (receipt && !template.equals(StudioReview.receiptTemplate(run, status))) {
                    s.message = "本轮预算回执已变化，名额仍保留。请重新点「核对请求」。";
                    return;
                }
                ResearchRun next;
                try {
                    next = receipt ? StudioReview.reconcile(run, input, status) : StudioReview.apply(run, input);
                } catch (IllegalArgumentException invalid) {
                    String text = input.replace("\r\n", "\n");
                    int first = text.indexOf('\n');
                    // Keep a short typo for correction only if the entire original context is intact.
                    // Never resurrect a valid choice from a pasted, duplicated or altered form.
                    boolean intact = text.startsWith("选择=") && first >= 0
                            && text.substring(first).equals(template.substring(template.indexOf('\n')));
                    String prompt = !intact ? "已恢复说明，请只在首行等号后重新选择" : switch (run.status()) {
                        case READY -> "如要返回第 6 步，请在首行填「重核引用」";
                        case LIMIT -> !run.skipBlock().isEmpty() ? run.skipBlock() + "首行请填「续组」「暂停」或「停下」"
                                : run.canReaudit() ? "请填「续组」「停下」「跳过」或「重核引用」"
                                : "首行请填「续组」「停下」或「跳过」其中一项";
                        case BLOCKED -> "首行请填「重试本轮」「停下」" + (run.canReaudit() ? "或「重核引用」" : "");
                        case COLLISION -> "首行只填 A 或 C，取消可保留待决定状态";
                        case PENDING, UNKNOWN -> status.releaseBlock().isEmpty()
                                ? "首行请填「保持未知」「确认未受理」或「确认结果丢失」"
                                : status.releaseBlock() + "。请填「保持未知」或「确认结果丢失」";
                        default -> throw new IllegalStateException();
                    };
                    s.message = "决定未保存。" + prompt + "。";
                    requestDecision(dialog, template, intact && first <= 32 ? text : template, s.message, budget);
                    return;
                }
                if (next != run) {
                    if (next.history().getLast().action() == ResearchRun.Action.REAUDIT
                            && (s.automating() || !s.progress.isEmpty())) {
                        s.message = "请先暂停研究，待本轮结束后再重核引用。";
                        return;
                    }
                    if (receipt && next.history().getLast().action() == ResearchRun.Action.REJECT) {
                        if (!release(next, status)) {
                            s.message = "预算记录正在使用、已变化或无法核对。未释放名额，请稍后重新核对。";
                            return;
                        }
                    } else {
                        s.checkpoint(next);
                    }
                    next = s.run;
                    s.kind = notebook.kind(paper.id());
                }
                // A deliberate "keep unknown" also withdraws any scheduled check after restart.
                if (receipt && next.status() == ResearchRun.Status.UNKNOWN) s.forgetStart(next.id());
                s.message = decisionMessage(next);
            });
        }

        private boolean release(ResearchRun next, StudioReceiptStatus expected) throws IOException {
            return s.budget.tryConfirmRelease(log -> {
                var current = StudioReceiptStatus.match(s.profile, notebook.collection(), run, log);
                if (!current.equals(expected) || !current.releaseBlock().isEmpty()) return false;
                s.checkpoint(next);
                return true;
            });
        }

        void submission(Dialog dialog, Path profile) throws IOException {
            if (edition < 1) {
                s.message = "请先保存稿件，再登记投稿进展。";
                return;
            }
            String form = "# 最新稿为第 " + edition + " 版。请按实际投出的版本登记。修回时如收到新稿号，请填新稿号。\n"
                    + StudioSubmissions.template(profile, paper.id());
            dialog.editPath("登记投稿或准备投稿包  ·  仅在本机操作，不会递交稿件", form,
                    StudioPathPicker.Kind.SUBMISSION_ATTACHMENTS, input -> {
                if (input == null || !current()) return;
                for (String line : input.lines().toList()) {
                    String[] parts = line.split("=", 2);
                    if (parts.length == 2 && parts[0].strip().equals("版本")
                            && parts[1].strip().matches("[1-9][0-9]{0,8}") && Integer.parseInt(parts[1].strip()) > edition) {
                        s.message = "本篇只保存到第 " + edition + " 版，请核对实际投出的版本。";
                        return;
                    }
                }
                StudioSubmissionExport.handle(s, profile, dialog, input, this::current);
            });
        }

        void pin(Dialog dialog) throws IOException {
            var existing = LeanToolchains.readLock(paper.directory());
            if (existing.isPresent()) {
                if (s.automating() || !s.progress.isEmpty() || run.pending() != null) {
                    s.message = "请先暂停自动研究，等本轮结束并核对未结算的请求。";
                    return;
                }
                if (!notebook.unusedLeanPin(paper, run, existing.get())) {
                    s.message = "本篇已固定 " + existing.get() + "。已有证明材料或进入后续阶段，须在副本中重放，保留原锁。";
                    return;
                }
            }
            String suggested = existing.orElseGet(() -> LeanToolchains.resolve(s.lean, s.releases).orElse("stable"));
            String title = existing.isPresent() ? "更正本篇 Lean 版本  ·  填写确切版本或已自动核对的 stable"
                    : "仅本篇  ·  填写确切 Lean 版本或已自动核对的 stable";
            dialog.edit(title, suggested, input -> {
                if (!current()) return;
                LeanToolchains.Selection selected;
                try {
                    selected = LeanToolchains.choose(input);
                } catch (IllegalArgumentException invalid) {
                    s.message = "请填写正式版、明确的预发布版或 stable。";
                    return;
                }
                // Startup can finish while the first dialog is open. Freeze the version at confirmation.
                var catalog = s.releases;
                var exact = LeanToolchains.resolve(selected, catalog);
                if (exact.isEmpty()) {
                    s.message = "启动时自动核对的最新正式版尚未确认，请稍后再试或为本篇填写确切版本。";
                    return;
                }
                if (existing.equals(exact)) {
                    s.message = "本篇已固定 " + exact.get() + "，未更换版本。";
                    return;
                }
                String prompt = (selected.prerelease() ? "注意，本次选择的是预发布版。\n" : "")
                        + existing.map(old -> "原版本  " + old + "（保留在 Git 历史中）\n").orElse("")
                        + "固定版本  " + exact.get() + "\n写入本篇本地 Git，不安装工具或运行证明。"
                        + (selected.version().equals("stable") ? "" : "\n手填版本只核对格式，请确认版本存在并与本机工具兼容。");
                dialog.edit("确认版本锁  ·  保留以下内容并确认写入，或取消", prompt, confirmed -> {
                    if (!current()) return;
                    if (!prompt.equals(confirmed.replace("\r\n", "\n"))) {
                        s.message = "确认内容已变化，未固定版本。";
                        return;
                    }
                    if (existing.isPresent()) {
                        if (s.automating() || !s.progress.isEmpty()
                                || !notebook.unusedLeanPin(paper, run, existing.get())) {
                            s.message = "版本锁、证明材料或任务状态已变化，请重新核对。";
                            return;
                        }
                        notebook.correctLeanPin(paper, run, existing.get(), selected, catalog);
                        s.message = "本篇已更正为 " + exact.get() + "。旧锁已保留在 Git 历史中，尚未验证证明。";
                        return;
                    }
                    String pinned = LeanToolchains.pinPending(notebook.store(), paper.id(), selected, catalog);
                    s.message = exact.get().equals(pinned) ? "本篇已固定 " + pinned + "。尚未验证证明。"
                            : "本篇已有其他版本锁，已保留 " + pinned + "。";
                });
            });
        }
    }
}
