package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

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
                || s.run.status() != ResearchRun.Status.READY) return false;
        var editions = s.paper.versions();
        return s.edition == editions.size() && (editions.isEmpty() || editions.getLast().number() == s.edition);
    }

    static void paint(StudioCanvas c, ResearchSession s, boolean automating, String automationLine) {
        if (!hasRecord(s)) {
            c.text(c.tr("ui.research.pleaseOpenTheResearchPaper"), 83, 208, 20, MUTED);
            return;
        }
        c.title(c.tr("ui.conversationDesk.researchLog"), 78, 159, 36, INK);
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
        String version = saved ? c.format("library.edition", "edition", s.edition) + (latest ? c.tr("ui.assistants.latestVersion") : c.tr("ui.research.historicalVersionsReadOnly"))
                : opening ? c.tr("ui.research.theFirstVersionHasNot") : c.tr("ui.research.noValidVersionIsSelected");
        int metadataX = c.language.english() ? 294 : 256;
        c.lines(version, metadataX, 140, 473 - metadataX, 18, 1, GOLD);
        String channel = s.activePaperMode == null ? c.tr("caption.desk.thisChannelStillNeedsTo")
                : c.tr("ui.research.backend") + (s.activePaperMode == StudioExecution.Mode.DIRECT
                        ? c.tr("ui.executionPage.direct") : s.activePaperMode.label());
        c.boundedText(channel, metadataX, 165, 17, 473 - metadataX, INK);
        if (saved) c.button("assistants", c.tr("ui.assistants.researchAssistant"), 652, 123, 180, 48, false, false);
        boundedLines(c, s.paper.title(), 81, 194, 738, 19);

        boolean current = editable && s.run.step() > 0;
        boolean ready = current && s.run.status() == ResearchRun.Status.READY;
        boolean idle = current && !automating && s.progress.isEmpty();
        boolean canStart = canStart(s, automating);
        boolean reconcile = idle && StudioReview.awaitingReceipt(s.run);
        boolean live = automating && !currentActivity(s.run, automationLine).isEmpty();
        boolean transfer = idle && s.handoff.available(s);
        boolean discussionTransfer = transfer && s.handoff.discussion(s);
        String progress = "";
        if (current && StudioReview.awaitingReceipt(s.run) && (!live || s.run.phase() == ResearchRun.Status.UNKNOWN)) {
            // A completion notice can carry additional usage details, unlike the last live activity.
            if (reconcile && !automationLine.startsWith("第 ")) progress = automationLine;
            if (progress.isBlank()) progress = ReportText.display(c.language, () -> StudioReview.interruptionNotice(s.run));
            if (progress.isEmpty()) progress = c.tr("ui.research.noReceiptHasBeenReceived");
        } else if (current && automating && (ready || s.run.status() == ResearchRun.Status.PENDING)) {
            progress = c.tr("ui.research.inAutoResearch") + (live
                    ? StudioActivityStyle.round(c, s.run, automationLine) : c.tr("caption.desk.waitingForScheduling"));
        } else if (s.awaitingOpening()) {
            progress = automationLine;
        } else if (discussionTransfer) {
            progress = c.tr("ui.research.thePreviousPaperDiscussionHas");
        } else if (transfer) {
            progress = c.tr("ui.research.thisRoundHasBeenAborted");
        } else if (canStart) {
            progress = c.tr("ui.research.clickContinueResearchAndLaevateinn");
        }
        if (current && latest && (automating || canStart)) {
            String caption = ReportText.display(c.language, () -> proofCaption(s.run, s.edition));
            if (!caption.isEmpty()) progress = caption + "  " + progress;
        }
        section(c, c.tr("ui.desk.researchProgress"), 259, progress);
        progressTools(c, s.run, live);

        section(c, c.tr("ui.research.researchAndDecisionMaking"), 412, ReportText.display(c.language, () -> notice(s.run)),
                transfer && canStart ? 478 : canStart || reconcile || transfer ? 625 : 833);
        if (idle && s.advisor.planEnabled() && !s.advisor.listModels().isEmpty()) {
            c.button("paper_models", c.tr("ui.research.thisModel"), 479, 123, 158, 48, false, true);
        }
        if (transfer) c.button("transfer_open", discussionTransfer ? c.tr("ui.room.discussionOnHandover") : c.tr("ui.research.transferringResearchResponsibilities"),
                652, 375, 180, 48, true, true);
        if (canStart) c.button("auto_start", c.tr("ui.paperHeader.continueToStudy"), transfer ? 500 : 652, 375, transfer ? 138 : 180, 48, true, true);
        if (reconcile) c.button("reconcile", c.tr("ui.research.verifyTheRequest"), 652, 375, 180, 48, true, true);
        if (editable) {
            c.button("target_rate", c.tr("ui.desk.optimizationObjectives"), 82, 438, 228, 48, false, true);
            if (ready && idle && s.run.canReaudit()) {
                c.button("manual_review", c.tr("ui.research.recheckCitations"), 604, 438, 228, 48, false, true);
            } else c.button("pin_lean", c.tr("ui.research.fixedLean"), 604, 438, 228, 48, false, true);
            switch (s.run.status()) {
                case READY, PENDING, UNKNOWN -> c.button("pause", c.tr("ui.desk.suspendTheResearch"), 343, 438, 228, 48, false, false);
                case PAUSED, STOPPED -> c.button("resume", c.tr("ui.research.restorationResearch"), 343, 438, 228, 48, true, false);
                default -> { }
            }
        }
        if (s.run.awaitingReferenceChoice()) {
            c.button("reader_close", c.tr("ui.research.backToTheResearchDiscussion"), 343, 438, 228, 48, true, false);
        } else if (editable) {
            String decision = decisionLabel(s.run);
            if (!decision.isEmpty()) c.button("manual_review", c.caption(decision), 343, 438, 228, 48, true, true);
        }
        String hint = transfer ? c.tr("ui.research.youCanFirstCheckThe")
                : s.handoff.needsUsageCheck(s) ? c.caption(StudioHandoff.CHECK_USAGE)
                : reconcile ? c.caption(receiptGuidance(s.run))
                : displayGuidance(c.language, s.run, saved && !latest, editable);
        var hintColor = c.find("manual_review") == null ? MUTED : GOLD;
        if (editable && s.run.status() == ResearchRun.Status.LIMIT) {
            c.lines(hint, 83, 504, 743, 15, 3, hintColor);
        } else c.lines(hint, 83, editable ? 512 : 462, 743, 18, 2, hintColor);

        section(c, c.tr("ui.research.submissionAndPreprint"), 574);
        if (saved) {
            boolean signed = s.articleArchive && !automating && s.progress.isEmpty();
            int width = latest && signed ? 174 : 228;
            int stride = latest && signed ? 192 : 261;
            c.button("submissions", c.tr("ui.research.submissionRecords"), 82, 600, width, 48, false, false);
            if (latest) {
                c.button("record_submission", c.tr("ui.research.registerForSubmission"), 82 + stride, 600, width, 48, false, true);
                c.button("prepare_submission", c.tr("ui.research.prepareTheSubmissionPackage"), 82 + 2 * stride, 600, width, 48, true, true);
            }
            if (signed) c.button("signed_copy", c.tr("ui.research.exportTheBylineDraft"), 832 - width, 600, width, 48, false, true);
            if (latest) {
                if (editions.getLast().pdf().isPresent())
                    c.button("preprint_open", c.tr("ui.preprintDesk.publishAPreprint"), 343, 662, 228, 48, false, true);
                c.button("help_submit", c.tr("ui.research.helpMeSubmitTheSubmission"), 82, 662, 228, 48, true, true);
                c.text(c.tr("ui.research.verifyBeforeSubmittingToOthers"), 639, 693, 18, MUTED);
            } else c.text(c.tr("ui.research.historicalVersionsCanBeViewed"), 84, 685, 18, MUTED);
        } else {
            c.text(c.tr("ui.research.afterSavingTheSubmissionYou"), 83, 637, 19, MUTED);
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
        String status = c.caption(StudioResources.status(run, live));
        c.lines(c.format("research.step", "number", run.step(), "state", status), 83, 293, 318, 18, 1, INK);
        c.lines(attempts(c, run), 405, 293, 430, 16, 1, GOLD);
        boolean draft = StudioOpeningDraft.available(run);
        boolean journal = StudioJournalDraft.available(run);
        int count = 3 + (draft ? 1 : 0) + (journal ? 1 : 0);
        int width = count == 5 ? 138 : count == 4 ? 174 : 228;
        int stride = (750 - width) / (count - 1);
        int last = 832 - width;
        c.button("timeline", c.tr("caption.researchSession.researchProcess"), 82, 311, width, 48, false, false);
        if (draft) c.button("opening_draft", c.tr("ui.research.draftVersionReadOnly"), 82 + stride, 311, width, 48, false, true);
        if (journal) c.button("journal_draft", c.tr("ui.research.draftOfTheSelectedPublications"), last - 2 * stride, 311, width, 48, false, true);
        c.button("step_rules", c.tr("ui.desk.thisStepSpecification"), last - stride, 311, width, 48, false, false);
        c.button("proof_status", c.tr("ui.research.formalPreparation"), last, 311, width, 48, false, false);
    }

    static String attempts(StudioCanvas c, ResearchRun run) {
        String rounds = run.unlimited() ? c.format("research.unlimited", "count", run.used())
                : c.format("research.capped", "count", run.used(), "limit", run.groupLimitText());
        return c.format("research.group", "number", run.group(), "rounds", rounds);
    }

    static String attempts(ResearchRun run) {
        return reportText("第") + run.group() + reportText("组　已计 ") + roundUsage(run, "/", reportText(" 轮"));
    }

    static String roundUsage(ResearchRun run, String separator, String unit) {
        if (run.unlimited()) return run.used() + reportText(" 轮，轮次不限");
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
            return ReportText.format(lastProof.localChange() ? "deskLog.changed" : "deskLog.revised",
                    "第 " + lastProof.revisionStep() + (lastProof.localChange() ? " 步发现稿件已换为第 " : " 步修订为第 ")
                            + edition + " 版，回到第 4 步补证。", "step", lastProof.revisionStep(), "version", "v" + edition);
        // A pass establishes the edition under review, not whether the last compile was reused.
        if (run.step() == 5 && lastProof.revised() == 0 && edition == lastProof.passed())
            return ReportText.format("deskLog.reviewVersion", "第 " + edition + " 版已通过第 4 步，第 5 步同版审稿。",
                    "edition", edition);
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
        if (run.pending() != null) parts.add(ReportText.format("deskLog.reserved",
                "第 " + run.pending().number() + " 轮已预留，未计入", "round", run.pending().number()));
        if (heldReply(run)) parts.add(reportText("本轮已计入，提案未采纳"));
        // Retained gaps describe the previous settlement, never the delivery of this reservation.
        if (unknownCitation(run)) {
            parts.add(reportText(UNKNOWN_CITATION));
        } else if (!run.gaps().isEmpty()) {
            String notice = StudioReview.stepNotice(run);
            parts.add(notice.isEmpty() ? ReportText.format("deskLog.remaining", "本步待核 " + run.gaps().size() + " 项",
                    "count", run.gaps().size()) : notice);
        }
        String skipped = skippedSteps(run);
        if (!skipped.isEmpty()) parts.add(ReportText.format("deskLog.skipped", "跳过第 " + skipped + " 步，仍未核验", "steps", skipped));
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
        return run.skipped().stream().sorted().map(String::valueOf).collect(Collectors.joining(reportText("、")));
    }

    static String limitMessage(ResearchRun run) {
        return ReportText.format("deskLog.limit", "本组轮次已用完。点「调整轮次」选择" + StudioReview.limitOptions(run) + "。",
                "choices", reportText(StudioReview.limitOptions(run)))
                + extensionHint(run)
                + (run.skipBlock().isEmpty() ? "" : "\n" + reportText(run.skipBlock()));
    }

    static String extensionHint(ResearchRun run) {
        if (run.step() == 0 || run.status() != ResearchRun.Status.LIMIT) return "";
        return ReportText.format("deskLog.nextLimit", "\n首行填「选择=续组 3」只给下一组 3 轮，「选择=续组」沿用开题的 "
                + run.limitText() + " 轮。", "rounds", roundLimit(run.limit()));
    }

    private static String roundLimit(int limit) {
        return limit == ResearchRun.UNLIMITED ? ReportText.format("deskLog.unlimited", ResearchRun.limitText(limit))
                : ResearchRun.limitText(limit);
    }

    static String displayGuidance(StudioLanguage language, ResearchRun run, boolean historical, boolean editable) {
        return ReportText.display(language, () -> reportText(guidance(run, historical, editable)));
    }

    static String guidance(ResearchRun run, boolean historical, boolean editable) {
        String prefix = historical ? reportText("历史稿只读。") : "";
        if (run == null) return prefix + reportText("没有可调整的本机研究任务。");
        if (run.status() == ResearchRun.Status.SHELVED) {
            String skipped = skippedSteps(run);
            return prefix + reportText("本篇已上架。") + (skipped.isEmpty() ? "" : ReportText.format("deskLog.skipped",
                    "人工跳过的第 " + skipped + " 步仍未核验。", "steps", skipped))
                    + reportText("\nPalomar 官方核验未执行。请在「研究历程」核对结论和引用。");
        }
        if (run.status() == ResearchRun.Status.FAILED) return prefix + reportText("本篇研究已终止，未上架。可在「研究历程」查看记录。");
        if (run.status() == ResearchRun.Status.POOL) return prefix + reportText("本次选题已结束。请在思维池查看题卡。");
        if (run.awaitingReferenceChoice()) return prefix + reportText("本篇仍有引用未核实。点「回到研究对话」重试、保留缺口进入第 7 步，或告诉莱雯婷其他做法。");
        if (historical) return "历史稿只供查阅，进展显示本篇的当前状态。\n回到研究桌切换到最新版，才能处理当前任务。";
        if (!editable) return "只有进行中的研究笔记可以调整目标。";
        return switch (run.status()) {
            case LIMIT -> limitMessage(run) + (run.skipBlock().isEmpty() ? reportText("\n跳过的环节仍记为未核验。") : "");
            case BLOCKED -> reportText(StudioReview.budgetPause(run)
                    ? "本机预算暂停。点「查看用量」核对本篇和全室的请求用量与上限。"
                    : "点「查看阻碍」核对本轮记录，再决定是否继续。")
                    + (exhausted(run) ? ReportText.format("deskLog.limitBefore",
                    "\n本组已达上限。继续前需决定" + StudioReview.limitOptions(run) + "。",
                    "choices", reportText(StudioReview.limitOptions(run))) : "");
            case COLLISION -> "点「处理撞题」选择 A 另找衍生问题并重新查重，或 C 结束本篇。\n两种选择都保留原稿和记录。";
            case PENDING, UNKNOWN -> unknownCitation(run)
                    ? UNKNOWN_CITATION + "。\n确认后台已停止后，到「研究记录 → 核对请求」逐项核对。"
                    : "本次请求已预留。暂停只阻止后续派发，原请求的结果仍需核对。";
            case PAUSED, STOPPED -> switch (run.phase()) {
                case LIMIT -> ReportText.format("deskLog.limitAfter",
                        "本组已达上限。恢复研究后，仍需决定" + StudioReview.limitOptions(run) + "。",
                        "choices", reportText(StudioReview.limitOptions(run)))
                        + (run.skipBlock().isEmpty() ? "" : "\n" + reportText(run.skipBlock()));
                case BLOCKED -> "恢复研究后，先核对本轮遇到的阻碍。";
                case COLLISION -> "恢复研究后，点「处理撞题」选择 A 或 C。";
                case PENDING, UNKNOWN -> "恢复研究后保留原请求，不会重发。请先核对受理情况和回执。";
                case PAUSED -> run.needsNewPass() ? reportText("原回执须重新核验，恢复后留在本步。\n") + reportText(run.skipBlock())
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
                return ReportText.format("deskLog.extended", "第 " + last.step() + " 步已续组 " + ResearchRun.limitText(rounds)
                        + " 轮，未发送请求。", "step", last.step(), "rounds", roundLimit(rounds))
                        + reportText(run.step() == last.step() ? "请按「研究历程」中的待核项继续本步。" : "请先在第 4 步补验新版。");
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
        int start = Math.max(210, 102 + c.g.getFontMetrics().stringWidth(label));
        if (!notice.isEmpty()) boundedLines(c, c.caption(notice), start, y - 12, end - start - 15, 16);
        c.g.setColor(RULE);
        if (notice.isEmpty()) c.g.drawLine(start, y - 8, end - 2, y - 8);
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
