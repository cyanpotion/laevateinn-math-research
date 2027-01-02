package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.StudioReviewScores;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.TextAttribute;
import java.awt.font.TextMeasurer;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** The open paper and its research journal share a desk, including for read-only editions. */
final class StudioDesk {
    private static final Color INK = new Color(0x143e37);
    private static final Color GOLD = new Color(0xa76e27);
    private static final Color MUTED = new Color(0x52665c);
    private static final Color RULE = new Color(0xd0bd95);
    private static final String[] STEPS = {"选题", "开题与初稿", "选刊", "迭代优化", "本机形式化",
            "审计与修稿", "核验参考文献", "梳理经验与上架"};

    private StudioDesk() { }

    static String paperChannel(StudioExecution.Mode mode) {
        if (mode == null) return "本篇通道待核对";
        return mode == StudioExecution.Mode.CODEX ? "本篇固定 · Codex" : "本篇固定 · Responses 直连";
    }

    static String manualPreview(StudioLanguage language, StudioExecution.Mode mode, boolean discussion, int step) {
        boolean codex = mode == StudioExecution.Mode.CODEX;
        var texts = language.texts();
        if (discussion) return texts.get(codex ? "caption.desk.paperDiscussionCodexReadOnly"
                : "caption.desk.paperDiscussionResponsesAreDirectly");
        return texts.get("caption.desk.askLaevateinn")
                + texts.get(codex ? "caption.desk.codexReservesThisOpportunityFor" : "caption.chat.responsesDirectConnection")
                + texts.get(ResearchPrompt.requiresAdviceSearch(step)
                ? "caption.desk.thisRoundRequiresOnlineRetrieval" : "caption.desk.thisRoundIsANon")
                + texts.get("caption.desk.doNotSteerInBetween");
    }

    private static void manualButtons(StudioCanvas c, StudioExecution.Mode mode, int discussionX) {
        String suffix = mode == null ? "" : "·" + (mode == StudioExecution.Mode.DIRECT
                ? c.tr("ui.executionPage.direct") : mode.label());
        c.button("discuss", c.tr("ui.desk.ask") + suffix, 1240, 578, 118, 52, false, true);
        c.button("codex", c.tr("ui.desk.discuss") + suffix, discussionX, 643, 179, 45, false, true);
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        if (s.paper == null) return;
        if (StudioConversationDesk.active(s)) {
            s.conversation.paint(c, s);
            return;
        }
        boolean latest = s.edition == s.paper.versions().size();
        boolean hasRecord = StudioResearch.hasRecord(s);
        boolean editable = latest && s.kind == Notebook.Kind.NOTES && hasRecord;
        readingPane(c, s, editable);
        c.g.setColor(RULE);
        c.g.drawLine(730, 128, 730, 710);

        String category = switch (s.kind) {
            case NOTES -> c.tr("caption.library.notes");
            case IMPORTED -> s.legacyText ? c.tr("ui.desk.theImportedOldDrafts") : c.tr("ui.desk.theImportedPdfFiles");
            case COMPLETED -> c.tr("ui.desk.shelvedPapers");
        };
        String edition = !latest ? c.tr("ui.desk.legacyVersionOfReadOnly") : !editable ? c.tr("ui.desk.readOnly") : s.formalArticle ? c.tr("ui.desk.finalDraftOfThisMachine") : c.tr("ui.desk.localDraft");
        c.text(category, 764, 139, 17, GOLD);
        c.text(edition, 764, 163, 16, MUTED);
        c.button("paper_tools", c.tr("ui.desk.tools"), s.pages > 0 ? 908 : 1104, 121, 98, 45, false, false);
        c.button("folder", c.tr("ui.desk.openTheDirectory"), 1220, 121, 138, 45, false, true);
        preview(c, s.displayTitle(s.paper), 762, 199, 500, 28, s.edition > 1 ? 1 : 2);
        c.button("paper_rename", c.tr("ui.accounts.rename"), 1278, 174, 80, 35, false, true);
        if (s.edition > 1) c.button("diff", c.tr("ui.desk.compareWithThePreviousVersion"), 1205, 218, 153, 38, false, false);
        c.g.setColor(RULE);
        c.g.drawLine(764, 266, 1358, 266);

        if (s.kind == Notebook.Kind.IMPORTED) {
            imported(c, s);
            return;
        }
        c.title(c.tr("ui.desk.researchQuestion"), 764, 303, 23, GOLD);
        if (s.kind == Notebook.Kind.NOTES) {
            String channel = c.caption(paperChannel(s.activePaperMode));
            c.text(channel, 1358 - c.width(channel, 16), 303, 16, INK);
        }
        preview(c, s.question.isBlank() ? c.tr("caption.deskGraph.thisArticleDoesNotHave") : s.question, 764, 342, 594, 20, 3);
        c.g.setColor(RULE);
        c.g.drawLine(764, 421, 1358, 421);
        c.title(c.tr("ui.desk.researchProgress"), 764, 461, 23, GOLD);
        if (!hasRecord) {
            c.lines(c.tr("ui.desk.thereIsALackOf"), 764, 505, 594, 19, 2, MUTED);
            return;
        }
        c.button("research_record", c.tr("ui.conversationDesk.researchLog"), 1048, 428, 154, 45, false, false);

        ResearchRun run = s.run;
        var status = run.status();
        if (s.progress.isEmpty()) {
            if (editable && status == ResearchRun.Status.READY) {
                c.button("step_rules", c.tr("ui.desk.thisStepSpecification"), 890, 428, 140, 45, false, false);
            } else {
                c.button("timeline", c.tr("caption.researchSession.researchProcess"), 890, 428, 140, 45, false, false);
            }
        }
        boolean active = editable && run.id().equals(s.paper.id()) && s.automating();
        String progress = c.caption(deskStatus(run, active));
        c.text(c.format("deskLog.step", "step", run.step()) + "   " + c.caption(STEPS[run.step()]) + "   ·   " + progress,
                764, 501, 21, INK);
        c.text(StudioResearch.attempts(c, run) + c.tr("ui.desk.researchRequirements") + run.requirementCount() + c.tr("caption.chat.entries"),
                764, 537, 17, MUTED);
        String notice = active && run.step() == 5
                ? reviewScores(s.notebook, s.profile, run, s.edition).getNow("") : "";
        if (notice.isEmpty() && latest) notice = ReportText.display(c.language, () -> StudioReview.stepNotice(run));
        if (!notice.isEmpty()) c.lines(notice, 764, 563, 594, 17, 1, INK);
        if (!editable) {
            if (latest && status == ResearchRun.Status.SHELVED) {
                c.lines(StudioResearch.displayGuidance(c.language, run, false, false), 764, 595, 594, 19, 2, INK);
                c.text(c.tr("ui.desk.shelvingOnlyIndicatesThatThe"), 764, 673, 17, MUTED);
            } else {
                c.lines(StudioResearch.displayGuidance(c.language, run, !latest, false), 764, 617, 594, 19, 2, MUTED);
            }
            return;
        }
        if (active) {
            activeControls(c, run, s.edition, s.automationLine());
            return;
        }
        if (run.pending() == null && s.progress.isEmpty()) {
            c.button("edit", s.formalArticle ? c.tr("ui.desk.editTheFinalDraft") : c.tr("ui.desk.quickNoteTaking"), 764, 578, 170, 52, true, true);
            if (!s.formalArticle) c.button("compile_article", c.tr("ui.desk.finalLayoutPreparation"), 945, 578, 151, 52, false, true);
        }
        if (status == ResearchRun.Status.READY && s.progress.isEmpty()) {
            c.button("target_rate", c.tr("ui.desk.optimizationObjectives"), 1108, 578, 120, 52, false, true);
            manualButtons(c, s.activePaperMode, 1179);
        }
        c.button("manuscript_back", c.tr("ui.desk.researchChat"), 764, 643, 154, 45, true, false);
        c.text(c.tr("ui.desk.localEditsDoNotStart"), 764, 716, 17, MUTED);
    }

    static void activeControls(StudioCanvas c, ResearchRun run, int edition, String activity) {
        if (run.status() == ResearchRun.Status.READY || run.status() == ResearchRun.Status.PENDING)
            c.button("pause", c.tr("ui.desk.suspendTheResearch"), 1220, 428, 138, 45, false, false);
        c.button("manuscript_back", c.tr("ui.chatActivity.returnToTheConversation"), 764, 578, 180, 52, true, false);
        String previous;
        if (run.step() == 5 || run.step() == 6) {
            activity = reviewActivity(run, activity);
            previous = reviewProgress(run, edition);
        } else {
            previous = ReportText.display(c.language, () -> proofProgress(run));
            if (previous.isEmpty() || run.gaps().equals(List.of(ResearchRun.REVISION_PROOF_GAP))) {
                String caption = ReportText.display(c.language, () -> StudioResearch.proofCaption(run, edition));
                if (!caption.isEmpty()) previous = caption;
            }
        }
        activity = StudioActivityStyle.round(c, run, activity);
        if (previous.isEmpty()) {
            c.lines(activity, 764, 671, 585, 18, 2, INK);
        } else {
            c.lines(activity, 964, 598, 394, 17, 2, INK);
            c.lines(wrapPositions(c, previous), 764, 660, 594, 17, 3, MUTED);
        }
    }

    private static final String POSITIONS = "\n提及位置  ·  ";

    static String wrapPositions(StudioCanvas c, String previous) {
        int offset = previous.indexOf(POSITIONS);
        if (offset < 0) return previous;
        int start = offset + 1;
        // Match the desk caption's 594 px column and the canvas's 6 px wrap margin.
        if (c.width(previous.substring(start), 17) <= 588) return previous;
        int split = previous.lastIndexOf('、');
        while (split >= start && c.width(previous.substring(start, split), 17) > 588) {
            split = previous.lastIndexOf('、', split - 1);
        }
        return split < start ? previous : previous.substring(0, split) + "\n" + previous.substring(split + 1);
    }

    static String deskStatus(ResearchRun run, boolean active) {
        if (active && (run.step() == 4 || run.step() == 5)) {
            if (run.status() == ResearchRun.Status.PENDING) return run.step() == 4 ? proofStatus(run) : "本轮审稿中";
            if (run.status() == ResearchRun.Status.READY) return "已委托，等待派发";
        }
        if (!active && StudioReview.awaitingReceipt(run)) return "原请求待核对";
        return label(run.status());
    }

    // Activity arrives separately from the checkpoint. A stale message may still describe proof work.
    static String reviewActivity(ResearchRun run, String activity) {
        if ((run.step() != 5 && run.step() != 6) || run.status() != ResearchRun.Status.PENDING
                && run.status() != ResearchRun.Status.READY) return "";
        String turn = "第 " + run.step() + " 步 · 第 " + run.group() + " 组 · 第 " + (run.used() + 1) + " 轮 · ";
        if (!activity.startsWith(turn)) return run.pending() == null ? "等待调度" : "等待本轮活动更新";
        if (run.pending() == null) return turn + (run.step() == 5 ? "准备审稿" : "准备核验");
        if (run.step() == 6) return activity;
        return switch (activity.substring(turn.length())) {
            case "独立只读复核与公开检索" -> turn + "独审进行中 · 只读复核与公开检索";
            case "主笔复核审稿意见" -> turn + "主笔正在复核审稿意见";
            default -> activity;
        };
    }

    private static WeakReference<ResearchRun> lastReview = new WeakReference<>(null);
    private static int reviewEdition;
    private static String reviewText;

    // A frame must neither wait on Git nor repeat a failed archive read. Keep only this desk's
    // immutable workflow snapshot and discard late completions when the player changes papers.
    private record Scores(WeakReference<Notebook> book, Path profile, WeakReference<ResearchRun> run,
                          int edition, CompletableFuture<String> result) { }
    private static Scores scores;

    static synchronized CompletableFuture<String> reviewScores(Notebook book, Path profile, ResearchRun run, int edition) {
        if (scores == null || !scores.book().refersTo(book) || !scores.profile().equals(profile)
                || !scores.run().refersTo(run) || scores.edition() != edition) {
            var result = CompletableFuture.supplyAsync(() -> StudioReviewScores.comparison(book, profile, run, edition),
                    Thread::startVirtualThread).exceptionally(unavailable -> "");
            scores = new Scores(new WeakReference<>(book), profile, new WeakReference<>(run), edition, result);
        }
        return scores.result();
    }

    static synchronized String reviewProgress(ResearchRun run, int edition) {
        if ((run.step() != 5 && run.step() != 6) || edition < 1 || run.status() != ResearchRun.Status.PENDING
                && run.status() != ResearchRun.Status.READY) return "";
        if (!lastReview.refersTo(run) || edition != reviewEdition) {
            String proof = StudioResearch.proofCaption(run, edition);
            if (run.step() == 6) {
                var history = StudioTimeline.proofHistory(run);
                if (history != null && history.revised() == 0 && history.passed() == edition)
                    proof = "第 " + edition + " 版已通过第 4 步，当前为第 6 步。";
            }
            String caption = proof.isEmpty() ? "当前稿件 · 第 " + edition + " 版" : proof;
            reviewText = caption + previousReview(run, edition);
            lastReview = new WeakReference<>(run);
            reviewEdition = edition;
        }
        return reviewText;
    }

    // Only local, unique receipts on the same frozen manuscript establish a review result.
    private static String previousReview(ResearchRun run, int edition) {
        var event = StudioReview.recentReview(run);
        if (event == null || event.action() != ResearchRun.Action.RETRY) return "";
        var report = event.report();
        var attempt = event.attempt();
        if (attempt.step() != run.step() || attempt.group() != event.group()
                || !report.revision().equals(attempt.revision())
                || !report.revision().matches("v" + edition + "-[0-9a-f]{64}")) return "";
        if (ResearchPilot.missingSourceRetry(event)) return "\n" + StudioReview.SOURCE_NOTICE;
        String supplement = StudioReview.supplementaryReview(run, event);
        if (!supplement.isEmpty()) return "\n" + supplement;
        return run.step() == 5 ? reviewReceipts(report) : "";
    }

    private static String reviewReceipts(StepReport report) {
        var seen = EnumSet.noneOf(Check.class);
        var invalid = EnumSet.noneOf(Check.class);
        for (var receipt : report.receipts()) {
            if (!seen.add(receipt.check()) || !report.revision().equals(receipt.revision())) invalid.add(receipt.check());
        }
        seen.removeAll(invalid);
        var missing = EnumSet.copyOf(StepReport.required(5));
        missing.removeAll(seen);
        String reason = StudioReviewScores.match(report) == StudioReviewScores.Match.ADJUDICATED
                ? "\n上轮" + StudioReview.ADJUDICATED + "。"
                : seen.contains(Check.REVIEW) && seen.contains(Check.NO_IMPROVEMENTS)
                && missing.contains(Check.EQUAL_REVIEWS)
                ? "\n上轮无待修项。两轮评分可以不同，主笔会逐项复核差异。" : "";
        if (missing.isEmpty()) return reason;
        var names = new java.util.StringJoiner("、");
        if (missing.contains(Check.REVIEW)) names.add("独审原分");
        if (missing.contains(Check.EQUAL_REVIEWS)) names.add("两轮独审及分歧复核");
        if (missing.contains(Check.NO_IMPROVEMENTS)) names.add("无待修项");
        if (missing.contains(Check.RECHECKED)) names.add("改动补验");
        return reason + "\n上轮待核回执 · " + names;
    }

    // Show references to manuscript locations only. The author and independent reviewer
    // decide what was proved. A line mentioned in a note is not a completion marker.
    private static final String POSITION = "(?:L[1-9][0-9]*+(?:[-–至]L?[1-9][0-9]*+)?"
            + "|第 ?[1-9][0-9]*+(?:[-–至][1-9][0-9]*+)? ?[行项]"
            + "|(?:引理|定理|命题|推论) ?[1-9][0-9]*+(?:\\.[0-9]++)*+)";
    private static final Pattern PROOF_LOCATION = Pattern.compile("(?<![A-Za-z0-9_/\\\\-])" + POSITION
            + "(?![A-Za-z0-9_/\\\\-]|\\.[0-9])");
    private static final Pattern HIDDEN = Pattern.compile("[\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}\\p{Cc}&&[^\\n\\r\\t]]");
    private static WeakReference<ResearchRun> lastProof = new WeakReference<>(null);
    private static boolean proofEnglish;
    private static String lastProgress = "";
    private static String lastStatus = "";

    private static synchronized String proofStatus(ResearchRun run) {
        proofProgress(run);
        return lastStatus;
    }

    // A checkpoint is immutable. Reuse its display text between frames without retaining the journal.
    static synchronized String proofProgress(ResearchRun run) {
        if (run.step() != 4 || run.status() != ResearchRun.Status.PENDING
                && run.status() != ResearchRun.Status.READY) return "";
        if (!lastProof.refersTo(run) || proofEnglish != ReportText.english()) {
            lastProgress = previousProof(run);
            lastStatus = pendingProofStatus(run);
            lastProof = new WeakReference<>(run);
            proofEnglish = ReportText.english();
        }
        return lastProgress;
    }

    private static String pendingProofStatus(ResearchRun run) {
        int step = run.proofRevisionStep();
        if (step == 0) return "本轮进行中";
        // A local check only knows that the version changed, not who edited it or why.
        for (var event : run.history().reversed()) {
            if (event.step() == 4) continue;
            if (event.action() == ResearchRun.Action.REPROVE) return "换版后补证中";
            break;
        }
        return step == 5 ? "审稿改版后补证中" : "引用修订后补证中";
    }

    private static String previousProof(ResearchRun run) {
        boolean revised = run.gaps().equals(List.of(ResearchRun.REVISION_PROOF_GAP));
        for (var event : run.history().reversed()) {
            // Both the editing group and the proof group can be renewed before the first new proof.
            boolean intervening = switch (event.action()) {
                case DISPATCH -> event.step() == 4;
                case EXTEND -> event.step() == 4 || revised;
                case SKIP, PAUSE, STOP, RESUME, INSTRUCT -> revised;
                default -> false;
            };
            if (intervening) continue;
            if (revised && event.action() == ResearchRun.Action.REPROVE) {
                if (run.pending() != null && !event.proofRevision().equals(run.pending().revision())) return "";
                return ReportText.format(run.pending() == null ? "deskLog.reproofPending" : "deskLog.reproofRunning",
                        "第 " + event.step() + " 步发现稿件已换版，" + (run.pending() == null ? "新版待补证。" : "正在为新版补证。"),
                        "step", event.step());
            }
            var report = event.report();
            if (event.action() != ResearchRun.Action.RETRY || report == null || event.attempt() == null
                    || run.pending() != null && !report.revision().equals(run.pending().revision())) return "";
            if (event.step() != 4) {
                if (!revised || !ResearchRun.requiresRevisionProof(event)) return "";
                String reason = event.step() == 5 ? "第 5 步审稿时修改了正文" : "第 6 步核验引用时修订了稿件";
                return ReportText.format(run.pending() == null ? "deskLog.editPending" : "deskLog.editRunning",
                        reason + (run.pending() == null ? "，新版待补证。" : "，正在为新版补证。"), "step", event.step());
            }
            var local = report.localGaps();
            String opinion = ProofStage.previousOpinion(report);
            if (!opinion.isEmpty()) return ReportText.reportText(opinion) + proofNotes(local);
            if (report.receipts().isEmpty()) {
                if (local.size() == 1) {
                    String batch = ProofStage.batchHint(local.getFirst());
                    if (!batch.isEmpty()) return batch.startsWith("上轮") ? batch : "上轮本机检查 · " + batch;
                } else if (local.size() == 2) {
                    var partial = ProofStage.partialBatchAdvice(local.getFirst(), local.getLast());
                    if (!partial.isEmpty()) return partial.getFirst();
                }
            }
            int notes = report.unresolved().size() - local.size();
            if (notes > 0) {
                String source = local.isEmpty() ? "上轮反馈 " : "上轮模型反馈 ";
                return ReportText.format(local.isEmpty() ? "deskLog.feedback" : "deskLog.modelFeedback",
                        source + notes + " 条，尚未通过全文核验。", "count", notes)
                        + proofNotes(report.unresolved().subList(0, notes));
            }
            for (String gap : local) {
                String advice = ProofStage.nativeFailureAdvice(gap);
                if (!advice.isEmpty()) return "上轮本机检查 · " + advice;
            }
            return ReportText.format("deskLog.failedProof", "上轮未通过全文核验，待核记录 " + event.gaps().size() + " 条。",
                    "count", event.gaps().size());
        }
        return "";
    }

    private static String proofNotes(List<String> notes) {
        var positions = new LinkedHashSet<String>();
        int length = 0;
        for (String note : notes) {
            if (HIDDEN.matcher(note).find()) continue;
            try {
                OutboundMaterial.check(note, true);
            } catch (IOException sensitive) {
                continue;
            }
            var location = PROOF_LOCATION.matcher(note);
            while (location.find()) {
                if (positions.add(location.group())) length += location.group().length() + 1;
                // The desk preview is two lines; the saved note stays intact.
                if (length >= 64) break;
            }
            if (length >= 64) break;
        }
        return positions.isEmpty() ? "" : ReportText.reportText(POSITIONS) + String.join(ReportText.reportText("、"), positions);
    }

    // Use the same composite font to measure and draw fallback glyphs. Keep tall combining
    // marks inside the field so they cannot cover the surrounding buttons.
    private static void preview(StudioCanvas c, String value, int x, int baseline, int width, int size, int rows) {
        String text = StudioPool.preview(value);
        if (text.isEmpty()) return;
        Graphics2D g = (Graphics2D) c.g.create();
        try {
            g.clipRect(x, baseline - size, width, rows * (size + 8) + 2);
            g.setColor(INK);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, size));
            var styled = new AttributedString(text);
            styled.addAttribute(TextAttribute.FONT, g.getFont());
            var measure = new TextMeasurer(styled.getIterator(), g.getFontRenderContext());
            var characters = BreakIterator.getCharacterInstance(Locale.ROOT);
            characters.setText(text);
            int start = 0;
            for (int row = 0; row < rows && start < text.length(); row++) {
                int end = measure.getLineBreakIndex(start, width);
                boolean truncate = row == rows - 1 && end < text.length();
                if (truncate) end = measure.getLineBreakIndex(start, width - g.getFontMetrics().stringWidth("…"));
                if (!characters.isBoundary(end)) end = characters.preceding(end);
                if (end <= start) {
                    g.drawString("…", x, baseline);
                    return;
                }
                g.drawString(text.substring(start, end) + (truncate ? "…" : ""), x, baseline);
                start = end;
                baseline += size + 8;
            }
        } finally {
            g.dispose();
        }
    }

    private static void readingPane(StudioCanvas c, ResearchSession s, boolean editable) {
        Graphics2D g = (Graphics2D) c.g.create();
        try {
            g.setColor(new Color(0xe9e0ca));
            g.fillRoundRect(74, 120, 628, 536, 14, 14);
            int w = 372, h = 514;
            if (s.pdf != null) {
                double scale = Math.min(604.0 / s.pdf.getWidth(), 514.0 / s.pdf.getHeight());
                w = Math.max(1, (int) Math.round(s.pdf.getWidth() * scale));
                h = Math.max(1, (int) Math.round(s.pdf.getHeight() * scale));
            }
            int x = 388 - w / 2, y = 388 - h / 2;
            g.setColor(new Color(0x273e271e, true));
            g.fillRect(x + 3, y + 4, w, h);
            if (s.pdf != null) {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.drawImage(s.pdf, x, y, w, h, null);
            } else {
                g.setColor(new Color(0xfffcf0));
                g.fillRect(x, y, w, h);
                g.setColor(INK);
                g.fillPolygon(new int[]{234, 264, 264, 249, 234}, new int[]{131, 131, 202, 190, 202}, 5);
                g.setColor(RULE);
                for (int line = 402; line < 610; line += 34) g.drawLine(236, line, 540, line);
                if (s.legacyText) {
                    c.title(c.tr("ui.desk.theOriginalManuscriptHasBeen"), 236, 266, 29, INK);
                    c.lines(c.tr("ui.desk.thisVersionDoesNotInclude"), 236, 321, 302, 19, 3, MUTED);
                } else if (s.kind == Notebook.Kind.IMPORTED) {
                    c.title(c.tr("ui.desk.noPdfCopyFound"), 236, 266, 29, INK);
                    c.lines(c.tr("ui.desk.onlyPdfFilesWereSaved"), 236, 321, 302, 19, 3, MUTED);
                } else {
                    c.title(s.edition > 0 ? c.tr("ui.desk.thisVersionOnlyContainsThe") : editable ? c.tr("ui.desk.theFirstDraft") : c.tr("ui.desk.noBookPagesAvailable"), 236, 266, 29, INK);
                    c.lines(editable && s.edition == 0 ? c.tr("ui.desk.youCanWriteYourIdeas")
                            : c.tr("ui.desk.youCanOpenTheDirectory"), 236, 321, 302, 19, 3, MUTED);
                }
            }
        } finally {
            g.dispose();
        }
        if (s.pages > 0) {
            c.area("reader_page", 74, 120, 628, 536, false);
            c.button("reader", c.tr("ui.desk.zoomInForBetterReadability"), 1018, 121, 174, 45, true, false);
            if (s.page > 0) c.button("previous", c.tr("ui.accounts.prev"), 74, 670, 96, 44, false, false);
            if (s.page + 1 < s.pages) c.button("next", c.tr("ui.accounts.next"), 268, 670, 96, 44, false, false);
            String page = (s.page + 1) + " / " + s.pages;
            c.text(page, 219 - 4 * page.length(), 698, 16, INK);
        }
        int versions = s.paper.versions().size();
        if (versions > 0) {
            if (s.edition > 1) c.button("older", c.tr("ui.desk.previousVersion"), 412, 670, 96, 44, false, false);
            if (s.edition < versions) c.button("newer", c.tr("ui.desk.nextVersion"), 606, 670, 96, 44, false, false);
            String version = c.tr("caption.accountActions.line") + s.edition + c.tr("caption.desk.ed");
            c.text(version, 549 - 4 * version.length(), 698, 16, GOLD);
        }
    }

    private static void imported(StudioCanvas c, ResearchSession s) {
        c.title(c.tr("ui.desk.readTheTextOnThis"), 764, 321, 26, INK);
        if (s.pages == 0 && s.legacyText) {
            c.lines(c.tr("ui.desk.thisIsTheReadOnly"), 764, 377, 594, 20, 3, INK);
            c.lines(c.tr("ui.desk.oldMaterialsAreOnlyFor"), 764, 512, 594, 18, 2, MUTED);
            if (s.progress.isEmpty()) {
                c.button("legacy_source", c.tr("ui.desk.viewTheOriginalText"), 764, 597, 170, 48, true, true);
                c.button("legacy_topic", c.tr("ui.desk.alsoPlannedForFutureTopics"), 964, 597, 182, 48, false, true);
            }
            return;
        }
        if (s.pages == 0) {
            c.text(c.tr("ui.desk.unableToReadTheContent"), 764, 364, 20, MUTED);
            String archive = s.edition > 0 ? String.format(Locale.ROOT, "editions/v%03d/main.pdf", s.edition)
                    : c.tr("ui.desk.thereAreNoSavedVersions");
            c.text(archive, 764, 405, 20, INK);
            if (s.progress.isEmpty()) c.button("check_library", c.tr("ui.desk.checkThePaperDatabase"), 764, 458, 176, 46, true, false);
            c.lines(c.tr("ui.desk.thisCheckOnlyReadsThe"), 764, 546, 594, 18, 2, MUTED);
            return;
        }
        c.text(c.tr("caption.accountActions.line") + (s.page + 1) + c.tr("ui.desk.pageTotalOf") + s.pages + c.tr("caption.chat.pages"), 764, 364, 20, MUTED);
        c.g.setColor(RULE);
        c.g.fillRect(764, 394, 594, 3);
        c.g.setColor(GOLD);
        c.g.fillRect(764, 394, Math.round(594f * (s.page + 1) / s.pages), 3);
        c.text(s.pages > 1 ? c.tr("ui.desk.pressTheLeftAndRight") : c.tr("ui.desk.clickOnThePageOn"), 764, 438, 19, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(764, 477, 1358, 477);
        c.title(c.tr("ui.desk.chatWithMe"), 764, 526, 26, INK);
        c.text(c.tr("ui.desk.bringItToTheCurrent"), 764, 566, 18, MUTED);
        if (s.progress.isEmpty()) {
            int width = s.legacyText ? 188 : 289;
            c.button("chat", StudioCanvas.chatLabel(s), 764, 597, width, 52, true, true);
            c.button("legacy_topic", c.tr("ui.desk.alsoPlannedForFutureTopics"), 764 + width + 16, 597, width, 52, false, true);
            if (s.legacyText) c.button("legacy_source", c.tr("ui.desk.viewTheOriginalText"), 1172, 597, 186, 52, false, true);
        }
    }

    private static String label(ResearchRun.Status status) {
        return switch (status) {
            case READY -> "就绪";
            case PENDING -> "等待回复";
            case UNKNOWN -> "等待核对";
            case BLOCKED -> "等待处理";
            case PAUSED -> "已暂停";
            case STOPPED -> "已停止";
            case LIMIT -> "达到本组上限";
            case COLLISION -> "发现撞题";
            case SHELVED -> "已上架";
            case POOL -> "已收入思维池";
            case FAILED -> "已终止";
        };
    }
}
