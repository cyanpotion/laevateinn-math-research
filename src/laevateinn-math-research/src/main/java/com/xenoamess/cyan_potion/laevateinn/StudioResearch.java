package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.awt.Color;
import java.lang.ref.WeakReference;
import java.util.stream.Collectors;

/** The paper's live research checkpoint and the edition selected for submission records. */
final class StudioResearch {
    static final String PRINCIPLE = "研究原则　正常情况下，玩家应该可以从开题一直放手到论文完成。";
    static final String SOURCE_CONSENT = "引用初核时，可向 arxiv.org 或 dmtcs.episciences.org 发送对应的公开编号，核对版本并下载登记原文。"
            + "自动修稿后，书目和原件未变时，沿用本篇上版已登记的页码。仅在本机核对，不上传来源 PDF。";
    private static final String UNKNOWN_CITATION = "受理未知，不能判定本轮失败，请勿重发";
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x97601e);
    private static final Color RULE = new Color(0xccb487), MUTED = new Color(0x57685f);

    private StudioResearch() { }

    // Probe fixed local resources once per preview, never on each frame or once per queued paper.
    static String authorizationHeading(int step) {
        if (step >= 7 || TexCompiler.available()) return PRINCIPLE;
        return PRINCIPLE + "\n本机尚未找到可用的 pdfLaTeX。请先检查排版工具、宏包、格式文件和字体映射。"
                + "\n继续研究仍会消耗订阅用量，保存新稿或修订稿时可能暂停。";
    }

    // History belongs to the local research project, including its earlier and shelved editions.
    static boolean hasRecord(ResearchSession s) {
        return s.paper != null && (s.kind == Notebook.Kind.NOTES || s.kind == Notebook.Kind.COMPLETED)
                && s.run != null && s.paper.id().equals(s.run.id());
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        boolean hasRun = hasRecord(s);
        paint(c, s, hasRun && s.automating(), hasRun ? s.automationLine() : "");
    }

    // A saved reservation, a queued paper or a progress line from another turn is not a live reply.
    static String currentActivity(ResearchRun run, String live) {
        String prefix = "第 " + run.step() + " 步 · 第 " + run.group() + " 组 · 第 " + (run.used() + 1) + " 轮 · ";
        return live.startsWith(prefix) ? live.substring(prefix.length()).strip() : "";
    }

    static boolean canStart(ResearchSession s, boolean automating) {
        if (automating || s.awaitingOpening() || !s.progress.isEmpty() || !hasRecord(s) || s.kind != Notebook.Kind.NOTES || s.run.step() < 1
                || s.run.status() != ResearchRun.Status.READY || s.execution.legacy(s.activePaperMode)) return false;
        var editions = s.paper.versions();
        return s.edition == editions.size() && (editions.isEmpty() || editions.getLast().number() == s.edition);
    }

    static void paint(StudioCanvas c, ResearchSession s, boolean automating, String automationLine) {
        if (!hasRecord(s)) {
            c.text("请从书架打开本机研究稿，或在思维池选题。", 83, 208, 20, MUTED);
            return;
        }
        c.title("研究记录", 78, 159, 36, INK);
        var editions = s.paper.versions();
        boolean saved = s.edition > 0 && s.edition <= editions.size()
                && editions.get(s.edition - 1).number() == s.edition;
        boolean latest = saved && s.edition == editions.size();
        boolean opening = editions.isEmpty() && s.edition == 0;
        boolean editable = (opening || latest) && s.kind == Notebook.Kind.NOTES
                && switch (s.run.phase()) {
                    case FAILED, SHELVED, POOL -> false;
                    default -> true;
                };
        String version = saved ? "第 " + s.edition + " 版   ·   " + (latest ? "最新版" : "历史版本，只读")
                : opening ? "尚未保存第一版" : "未选中有效版本";
        c.lines(version, 256, 140, 217, 18, 1, GOLD);
        boolean legacy = s.execution.legacy(s.activePaperMode);
        String channel = legacy ? "旧版研究通道" : s.activePaperMode == null ? "本篇通道待核对"
                : "本篇通道  ·  " + s.activePaperMode.label();
        c.text(channel, 256, 165, 17, INK);
        if (saved) c.button("assistants", "研究助手", 652, 123, 180, 48, false, false);
        boundedLines(c, s.paper.title(), 81, 194, 738, 19);

        boolean current = editable && s.run.step() > 0;
        boolean ready = current && s.run.status() == ResearchRun.Status.READY;
        boolean idle = current && !automating && s.progress.isEmpty();
        boolean canStart = canStart(s, automating);
        boolean reconcile = idle && StudioReview.awaitingReceipt(s.run);
        boolean live = automating && !currentActivity(s.run, automationLine).isEmpty();
        boolean transfer = !legacy && idle && s.handoff.available(s);
        boolean discussionTransfer = transfer && s.handoff.discussion(s);
        String progress = "";
        if (current && StudioReview.awaitingReceipt(s.run) && (!live || s.run.phase() == ResearchRun.Status.UNKNOWN)) {
            // A completion notice can carry additional usage details, unlike the last live activity.
            if (reconcile && !automationLine.startsWith("第 ")) progress = automationLine;
            if (progress.isBlank()) progress = StudioReview.interruptionNotice(s.run);
            if (progress.isEmpty()) progress = "没有收到本轮结束回执。已保留原请求和本轮名额。";
        } else if (current && automating && (ready || s.run.status() == ResearchRun.Status.PENDING)) {
            progress = "自动研究中  ·  " + (live ? automationLine : "等待调度");
        } else if (s.awaitingOpening()) {
            progress = automationLine;
        } else if (discussionTransfer) {
            progress = "上次论文讨论已中止。可交接讨论，或点「继续研究」接着写。";
        } else if (transfer) {
            progress = "本轮已中止，等待你选择是否交接";
        } else if (canStart) {
            progress = "点「继续研究」，莱雯婷会从当前步骤接着写。你可以随时暂停。";
        }
        if (current && latest && (automating || canStart)) {
            String caption = proofCaption(s.run, s.edition);
            if (!caption.isEmpty()) progress = caption + "  " + progress;
        }
        section(c, "研究进展", 259, progress);
        progressTools(c, s.run, live);

        section(c, "研究决策", 412, notice(s.run),
                transfer && canStart ? 478 : canStart || reconcile || transfer ? 625 : 833);
        if (!legacy && idle && s.advisor.planEnabled() && !s.advisor.listModels().isEmpty()) {
            c.button("paper_models", "本篇模型", 479, 123, 158, 48, false, true);
        }
        if (transfer) c.button("transfer_open", discussionTransfer ? "交接讨论" : "交接研究",
                652, 375, 180, 48, true, true);
        if (canStart) c.button("auto_start", "继续研究", transfer ? 500 : 652, 375, transfer ? 138 : 180, 48, true, true);
        if (reconcile) c.button("reconcile", "核对请求", 652, 375, 180, 48, true, true);
        boolean heldReceipt = legacy && idle && s.run.pending() != null && s.run.hold() != ResearchRun.Hold.NONE;
        if (heldReceipt) {
            // Only release the local hold so the original reservation can be reconciled.
            c.button("resume", "准备核对", 343, 438, 228, 48, true, false);
        }
        if (editable && !legacy) {
            c.button("target_rate", "优化目标", 82, 438, 228, 48, false, true);
            if (ready && idle && s.run.canReaudit()) {
                c.button("manual_review", "重核引用", 604, 438, 228, 48, false, true);
            } else c.button("pin_lean", "固定 Lean", 604, 438, 228, 48, false, true);
            switch (s.run.status()) {
                case READY, PENDING, UNKNOWN -> c.button("pause", "暂停研究", 343, 438, 228, 48, false, false);
                case PAUSED, STOPPED -> c.button("resume", "恢复研究", 343, 438, 228, 48, true, false);
                default -> { }
            }
        }
        if (s.run.awaitingReferenceChoice()) {
            c.button("reader_close", "回到研究对话", 343, 438, 228, 48, true, false);
        } else if (editable && (!legacy || idle)) {
            String decision = decisionLabel(s.run);
            if (!decision.isEmpty()) c.button("manual_review", decision, 343, 438, 228, 48, true, true);
        }
        String hint = transfer ? "可先核对用量，或预览交接给首选账号的内容。确认前不发送。"
                : !legacy && s.handoff.needsUsageCheck(s) ? StudioHandoff.CHECK_USAGE
                : reconcile ? receiptGuidance(s.run)
                : heldReceipt ? "点「准备核对」解除暂停，再核对原请求。只更新本机记录，不会重发。"
                : legacy && editable ? StudioExecution.LEGACY_CHANNEL_NOTICE
                : guidance(s.run, saved && !latest, editable);
        var hintColor = c.find("manual_review") == null ? MUTED : GOLD;
        if (editable && s.run.status() == ResearchRun.Status.LIMIT) {
            c.lines(hint, 83, 504, 743, 15, 3, hintColor);
        } else c.lines(hint, 83, editable ? 512 : 462, 743, 18, 2, hintColor);

        section(c, "投稿与预印本", 574);
        if (saved) {
            boolean signed = s.articleArchive && !automating && s.progress.isEmpty();
            int width = latest && signed ? 174 : 228;
            int stride = latest && signed ? 192 : 261;
            c.button("submissions", "投稿记录", 82, 600, width, 48, false, false);
            if (latest) {
                c.button("record_submission", "登记投稿", 82 + stride, 600, width, 48, false, true);
                c.button("prepare_submission", "准备投稿包", 82 + 2 * stride, 600, width, 48, true, true);
            }
            if (signed) c.button("signed_copy", "导出署名稿", 832 - width, 600, width, 48, false, true);
            if (latest) {
                if (editions.getLast().pdf().isPresent())
                    c.button("preprint_open", "发布预印本", 343, 662, 228, 48, false, true);
                c.button("help_submit", "帮我投稿", 82, 662, 228, 48, true, true);
                c.text("核对后再向外递交", 639, 693, 18, MUTED);
            } else c.text("历史版本可查阅记录。登记投稿请打开最新版本。", 84, 685, 18, MUTED);
        } else {
            c.text("保存稿件后可准备投稿包、查阅或登记投稿记录。", 83, 637, 19, MUTED);
        }
    }

    static String decisionLabel(ResearchRun run) {
        return switch (run.status()) {
            case LIMIT -> "调整轮次";
            case BLOCKED -> StudioReview.budgetPause(run) ? "查看用量" : "查看阻碍";
            case COLLISION -> "处理撞题";
            default -> "";
        };
    }

    private static void progressTools(StudioCanvas c, ResearchRun run, boolean live) {
        String status = StudioResources.status(run, live);
        c.lines("第 " + run.step() + " 步  ·  " + status, 83, 293, 318, 18, 1, INK);
        c.lines(attempts(run), 405, 293, 430, 16, 1, GOLD);
        boolean draft = StudioOpeningDraft.available(run);
        boolean journal = StudioJournalDraft.available(run);
        int count = 3 + (draft ? 1 : 0) + (journal ? 1 : 0);
        int width = count == 5 ? 138 : count == 4 ? 174 : 228;
        int stride = (750 - width) / (count - 1);
        int last = 832 - width;
        c.button("timeline", "研究历程", 82, 311, width, 48, false, false);
        if (draft) c.button("opening_draft", "阶段稿 · 只读", 82 + stride, 311, width, 48, false, true);
        if (journal) c.button("journal_draft", "选刊草案", last - 2 * stride, 311, width, 48, false, true);
        c.button("step_rules", "本步规范", last - stride, 311, width, 48, false, false);
        c.button("proof_status", "形式化准备", last, 311, width, 48, false, false);
    }

    static String attempts(ResearchRun run) {
        return "第" + run.group() + "组　已计 " + roundUsage(run, "/", " 轮");
    }

    static String roundUsage(ResearchRun run, String separator, String unit) {
        if (run.unlimited()) return run.used() + " 轮，轮次不限";
        return run.used() + separator + run.groupLimitText() + unit;
    }

    static boolean exhausted(ResearchRun run) {
        int rounds = run.groupLimit();
        return rounds != ResearchRun.UNLIMITED && run.used() >= rounds;
    }

    // Recheck the immutable checkpoint once per change, never reread the manuscript on the paint thread.
    private static WeakReference<ResearchRun> lastRun = new WeakReference<>(null);
    private static StudioTimeline.ProofHistory lastProof;

    static synchronized String proofCaption(ResearchRun run, int edition) {
        if (edition < 1 || run.step() != 4 && run.step() != 5
                || run.status() != ResearchRun.Status.READY && run.status() != ResearchRun.Status.PENDING) return "";
        if (!lastRun.refersTo(run)) {
            lastProof = StudioTimeline.proofHistory(run);
            lastRun = new WeakReference<>(run);
        }
        if (lastProof == null) return "";
        if (run.step() == 4 && edition == lastProof.revised())
            return "第 " + lastProof.revisionStep() + (lastProof.localChange() ? " 步发现稿件已换为第 " : " 步修订为第 ")
                    + edition + " 版，回到第 4 步补证。";
        // A pass establishes the edition under review, not whether the last compile was reused.
        if (run.step() == 5 && lastProof.revised() == 0 && edition == lastProof.passed())
            return "第 " + edition + " 版已通过第 4 步，第 5 步同版审稿。";
        return "";
    }

    static String receiptGuidance(ResearchRun run) {
        if (unknownCitation(run)) {
            return "确认其他窗口和后台已停止处理本篇，再点「核对请求」。无法判断时选「保持未知」。\n"
                    + "仅当本轮有请求已受理且结果无法恢复时，才选「确认结果丢失」。";
        }
        return "先确认其他窗口和后台都已停止处理本篇，再点「核对请求」。\n无法判断是否受理时，请保持未知。原编号仍保留，不会重发。";
    }

    private static boolean unknownCitation(ResearchRun run) {
        return run.step() == 6 && run.status() == ResearchRun.Status.UNKNOWN;
    }

    // The journal may contain unpublished text. Only local counts and validated labels are safe.
    static String notice(ResearchRun run) {
        if (run.status() == ResearchRun.Status.SHELVED) return "";
        var parts = new java.util.StringJoiner("   ·   ");
        if (run.pending() != null) parts.add("第 " + run.pending().number() + " 轮已预留，未计入");
        if (heldReply(run)) parts.add("本轮已计入，提案未采纳");
        // Retained gaps describe the previous settlement, never the delivery of this reservation.
        if (unknownCitation(run)) {
            parts.add(UNKNOWN_CITATION);
        } else if (!run.gaps().isEmpty()) {
            String notice = StudioReview.stepNotice(run);
            parts.add(notice.isEmpty() ? "本步待核 " + run.gaps().size() + " 项" : notice);
        }
        String skipped = skippedSteps(run);
        if (!skipped.isEmpty()) parts.add("跳过第 " + skipped + " 步，仍未核验");
        return parts.toString();
    }

    private static boolean heldReply(ResearchRun run) {
        if (run.step() == 0 || run.phase() != ResearchRun.Status.BLOCKED && run.phase() != ResearchRun.Status.LIMIT) {
            return false;
        }
        for (var event : run.history().reversed()) {
            switch (event.action()) {
                case PAUSE, STOP, RESUME -> { }
                case BLOCK -> {
                    return event.report() != null && event.report().localGaps().contains(StudioReview.HELD_REPLY);
                }
                default -> { return false; }
            }
        }
        return false;
    }

    private static String skippedSteps(ResearchRun run) {
        return run.skipped().stream().sorted().map(String::valueOf).collect(Collectors.joining("、"));
    }

    static String limitMessage(ResearchRun run) {
        return "本组轮次已用完。点「调整轮次」选择" + StudioReview.limitOptions(run) + "。"
                + extensionHint(run)
                + (run.skipBlock().isEmpty() ? "" : "\n" + run.skipBlock());
    }

    static String extensionHint(ResearchRun run) {
        if (run.step() == 0 || run.status() != ResearchRun.Status.LIMIT) return "";
        return "\n首行填「选择=续组 3」只给下一组 3 轮，「选择=续组」沿用开题的 "
                + run.limitText() + " 轮。";
    }

    static String guidance(ResearchRun run, boolean historical, boolean editable) {
        String prefix = historical ? "历史稿只读。" : "";
        if (run == null) return prefix + "没有可调整的本机研究任务。";
        if (run.status() == ResearchRun.Status.SHELVED) {
            String skipped = skippedSteps(run);
            return prefix + "本篇已上架。" + (skipped.isEmpty() ? "" : "人工跳过的第 " + skipped + " 步仍未核验。")
                    + "\nPalomar 官方核验未执行。请在「研究历程」核对结论和引用。";
        }
        if (run.status() == ResearchRun.Status.FAILED) return prefix + "本篇研究已终止，未上架。可在「研究历程」查看记录。";
        if (run.status() == ResearchRun.Status.POOL) return prefix + "本次选题已结束。请在思维池查看题卡。";
        if (run.awaitingReferenceChoice()) return prefix + "本篇仍有引用未核实。点「回到研究对话」重试、保留缺口进入第 7 步，或告诉莱雯婷其他做法。";
        if (historical) return "历史稿只供查阅，进展显示本篇的当前状态。\n回到研究桌切换到最新版，才能处理当前任务。";
        if (!editable) return "只有进行中的研究笔记可以调整目标。";
        return switch (run.status()) {
            case LIMIT -> limitMessage(run) + (run.skipBlock().isEmpty() ? "\n跳过的环节仍记为未核验。" : "");
            case BLOCKED -> (StudioReview.budgetPause(run)
                    ? "本机预算暂停。点「查看用量」核对本篇和全室的请求用量与上限。"
                    : "点「查看阻碍」核对本轮记录，再决定是否继续。")
                    + (exhausted(run) ? "\n本组已达上限。继续前需决定" + StudioReview.limitOptions(run) + "。" : "");
            case COLLISION -> "点「处理撞题」选择 A 另找衍生问题并重新查重，或 C 结束本篇。\n两种选择都保留原稿和记录。";
            case PENDING, UNKNOWN -> unknownCitation(run)
                    ? UNKNOWN_CITATION + "。\n确认后台已停止后，到「研究记录 → 核对请求」逐项核对。"
                    : "本次请求已预留。暂停只阻止后续派发，原请求的结果仍需核对。";
            case PAUSED, STOPPED -> switch (run.phase()) {
                case LIMIT -> "本组已达上限。恢复研究后，仍需决定" + StudioReview.limitOptions(run) + "。"
                        + (run.skipBlock().isEmpty() ? "" : "\n" + run.skipBlock());
                case BLOCKED -> "恢复研究后，先核对本轮遇到的阻碍。";
                case COLLISION -> "恢复研究后，点「处理撞题」选择 A 或 C。";
                case PENDING, UNKNOWN -> "恢复研究后保留原请求，不会重发。请先核对受理情况和回执。";
                case PAUSED -> run.needsNewPass() ? "原回执须重新核验，恢复后留在本步。\n" + run.skipBlock()
                        : run.step() == 7 ? "本步已通过。恢复研究后将上架本篇。"
                        : "本步已通过。恢复研究后将进入下一步。";
                default -> "进度和计数已保留。此处点「恢复研究」只恢复本机进度，不会发送请求。\n"
                        + "点「继续研究」从当前步骤接着写。";
            };
            default -> readyHint(run);
        };
    }

    private static String readyHint(ResearchRun run) {
        if (!run.history().isEmpty()) {
            var last = run.history().getLast();
            if (last.action() == ResearchRun.Action.DERIVE) return "已选 A。请先另存衍生问题，再从第 1 步重新查重。";
            if (last.action() == ResearchRun.Action.EXTEND) {
                int rounds = run.groupLimit(last.step(), last.group() + 1);
                return "第 " + last.step() + " 步已续组 " + ResearchRun.limitText(rounds) + " 轮，未发送请求。"
                        + (run.step() == last.step() ? "请按「研究历程」中的待核项继续本步。" : "请先在第 4 步补验新版。");
            }
        }
        return switch (run.step()) {
            case 4 -> run.skipBlock() + "\nPalomar 官方核验未执行。";
            case 6 -> run.skipBlock();
            default -> "目标录用率只用于指导优化。实际录用由期刊决定。";
        };
    }

    private static void section(StudioCanvas c, String label, int y) {
        section(c, label, y, "");
    }

    private static void section(StudioCanvas c, String label, int y, String notice) {
        section(c, label, y, notice, 833);
    }

    private static void section(StudioCanvas c, String label, int y, String notice, int end) {
        c.title(label, 82, y, 23, GOLD);
        if (!notice.isEmpty()) boundedLines(c, notice, 210, y - 12, end - 225, 16);
        c.g.setColor(RULE);
        if (notice.isEmpty()) c.g.drawLine(209, y - 8, end - 2, y - 8);
        c.g.fillPolygon(new int[]{end - 6, end, end + 6, end}, new int[]{y - 8, y - 14, y - 8, y - 2}, 4);
    }

    // Keep long titles and progress messages within their rows, including fallback glyphs.
    private static void boundedLines(StudioCanvas c, String value, int x, int y, int width, int size) {
        var clip = c.g.getClip();
        try {
            c.g.clipRect(x, y - size, width, 2 * (size + 8));
            c.lines(StudioPool.preview(value), x, y, width, size, 2, INK);
        } finally {
            c.g.setClip(clip);
        }
    }
}
