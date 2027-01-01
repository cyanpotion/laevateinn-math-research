package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local step-five records. Manual entry grants no independent review or workflow receipt. */
public final class ReviewDesk {
    private static final String ID = "审稿编号=";
    private static final String DIVIDER = "\n【审稿意见与复核】\n";
    private static final String CROSS_EDITION =
            "跨版分数仅作历史数值对照。未取得本批前版独立重评，不能据此判断提升幅度或代替本版两轮独审。\n";

    private ReviewDesk() {}

    /** Only fixed local messages can be shown by the optional reassessment editor. */
    public static final class Unavailable extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        Unavailable(String message) { super(message); }
    }

    /** Checks local archives and rules only. Never launches a scoring process. */
    public static boolean canReassess(Notebook notebook, String id, int edition, Path home, Path profile) {
        try {
            ReviewReassessment.open(notebook, id, edition, home, profile);
            return true;
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    /** Empty scores for the preceding edition. Do not disclose historical scores to a reviewer. */
    public static String previousTemplate(Notebook notebook, String id, int edition, Path home, Path profile)
            throws IOException {
        return ReviewReassessment.open(notebook, id, edition, home, profile).template();
    }

    /** This side record is neither a review of the current draft nor a workflow receipt. */
    public static String savePrevious(Notebook notebook, String id, int edition, Path home, Path profile, String form)
            throws IOException {
        return ReviewReassessment.open(notebook, id, edition, home, profile).save(form);
    }

    /** Read the last review available at this edition. Never starts a scoring process. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return reportText("请先保存一版稿件，再登记第 5 步同行评审。");
        String revision = ReviewRevision.revision(notebook, paperId, edition);
        var archive = new ReviewHistory(profile, paperId).snapshot();
        var history = archive.entries().stream()
                .filter(e -> e.edition() <= edition).toList();
        boolean latest = edition == notebook.store().open(paperId).versions().size();
        boolean reviewed = !history.isEmpty() && history.getLast().edition() == edition
                && history.getLast().result().input().revision().equals(revision);
        String receipts = reviewed ? "" : ReviewRoundReceipts.summary(notebook, paperId, edition);
        var out = new StringBuilder(reportText("同行评审 · 第 ")).append(edition).append(reportText(" 版"));
        if (receipts.isEmpty() && !history.isEmpty()) out.append(reportText(" · 已登记 ")).append(history.size()).append(reportText(" 轮"));
        out.append('\n');
        if (!latest) out.append(reportText("历史版本只读，仅显示截至该版的记录。\n"));
        if (!receipts.isEmpty()) {
            out.append(receipts).append(reportText("\n本机没有本版的评分和意见明细。"));
            if (!history.isEmpty() && history.getLast().edition() < edition) {
                out.append(reportText("可切回第 ")).append(history.getLast().edition()).append(reportText(" 版查看上次登记的明细。"));
            }
            return out.append(reportText("\n可在「研究记录 → 研究历程」回看审稿进度。")).toString();
        }
        if (history.isEmpty()) {
            out.append(reportText("截至此版还没有审稿记录。"));
            if (latest) out.append(reportText("请先独立审阅最新保存稿，再登记原分、依据和意见。"));
            return out.toString();
        }
        var last = history.getLast();
        var result = last.result();
        var issues = ReviewIssues.evaluate(comments(history));
        boolean currentWork = latest;
        if (latest) {
            try {
                currentWork = revision.equals(ReviewRevision.current(notebook, paperId, edition));
            } catch (IOException changed) {
                currentWork = false;
            }
        }
        boolean currentRules;
        try {
            currentRules = new ReviewScorer(gameHome, profile).snapshot().digest().equals(result.rulesDigest());
        } catch (IOException unavailable) {
            currentRules = false;
        }
        if (latest && !currentWork) out.append(reportText("工作副本与归档不一致或无法核对，请保存并重新审阅。\n"));
        if (!reviewed) out.append(reportText("选中稿尚无匹配的审稿。下列记录不能用于判定本版已收敛。\n"));
        if (!currentRules) out.append(reportText("现行第 5 步规范有变或无法读取。请先核对规范并重新评审。\n"));
        int first = 0;
        while (first < history.size() && history.get(first).edition() < edition) first++;
        boolean archived = ReviewStageArchive.matches(notebook, paperId, last);
        if (archived) {
            out.append(reportText("本轮自动审稿的评分表与意见可在本篇 research/reviews 目录核对。\n"));
        }
        out.append(reportText("最近登记 · 第 ")).append(last.edition()).append(reportText(" 版\n"))
                .append(issues.summary()).append('\n').append(issues.followUp(first + 1)).append('\n');
        String gap = comparisonGap(notebook, paperId, edition, revision, history, gameHome, profile);
        boolean pair = gap.isEmpty();
        if (!pair) out.append(gap).append('\n');
        var currentSheet = Sheet.read(last.comments());
        int missing = missingReasons(out, reportText("末轮"), currentSheet);
        boolean fresh = false;
        boolean comparisonShown = false;
        if (history.size() >= 2) {
            var before = history.get(history.size() - 2);
            if (before.edition() != last.edition()
                    && archive.reassessments().stream().noneMatch(r -> r.currentRound() == history.size())) {
                out.append(CROSS_EDITION);
            }
            var priorSheet = Sheet.read(before.comments());
            missing += missingReasons(out, reportText("上轮"), priorSheet);
            // Keep archived differences in this local report, never in the discussion excerpt.
            comparisonShown = archived && reviewed && before.edition() == edition
                    && revision.equals(before.result().input().revision())
                    && !result.differences().isEmpty() && missing == 0
                    && result.missing().isEmpty() && before.result().missing().isEmpty()
                    && !currentSheet.unfinished() && !priorSheet.unfinished()
                    && previousCopyMatches(notebook, paperId, before);
            if (comparisonShown) {
                out.append(reportText("同版审稿对照 · 第 ")).append(history.size() - 1).append(reportText(" 轮 → 第 "))
                        .append(history.size()).append(reportText(" 轮\n"));
                result.differences().forEach(item -> out.append("· ").append(item).append('\n'));
            }
            if (pair && reviewed) {
                fresh = freshReview(before, edition, priorSheet, currentSheet);
                if (!fresh) out.append(recheckHint(before, edition)).append('\n');
            }
        }
        if (missing > 0) out.append(reportText("近两轮缺少 ")).append(missing).append(reportText(" 处评分理由或定位。\n"));
        if (!pair) out.append(reportText("待补同稿两轮可比审稿。原分有分歧时按证据逐项裁定。\n"));
        if (pair && !result.sameScores()) {
            out.append(reportText("原分不同，主笔已逐项复核。以下保留两份独立原分。\n"));
            ReviewAdjudication.read(currentSheet.comments()).differences().forEach((label, item) ->
                    out.append(label).append(reportText("　裁定 ")).append(item.previous()).append(" → ").append(item.current())
                            .append("　").append(item.reason()).append(reportText("\n原文　")).append(item.excerpt()).append('\n'));
        }
        if (currentWork && reviewed && currentRules && history.size() - first >= 2 && pair && fresh && missing == 0
                && issues.clear() && issues.improvementsExhausted()) {
            out.append(reportText("登记分数与意见满足初筛条件，仍需核实证据。\n"));
        }
        out.append(reportText("单凭登记不证明独立审阅或改动补验，不推进研究阶段。\n"));
        if (history.size() >= 2 || last.edition() != edition) {
            int previous = last.edition() != edition ? last.edition() : history.get(history.size() - 2).edition();
            try {
                out.append(ReviewRevision.compare(notebook, paperId, previous, edition)).append('\n');
            } catch (IOException unavailable) {
                out.append(reportText("无法核对两版归档材料，请先检查保存稿。\n"));
            }
        }
        if (edition > 1) {
            out.append('\n').append(ReviewReassessment.report(notebook, paperId, edition, revision, archive)).append('\n');
        }
        out.append(reportText("\n第 ")).append(last.edition()).append(reportText(" 版评分\n")).append(result.summary(!comparisonShown));
        if (history.size() > 1) {
            out.append(reportText("\n\n最近各轮综合分 · 依各轮登记时的量表显示，分差本身不影响通过"));
            for (int i = history.size() - 1; i >= 0; i--) {
                var entry = history.get(i);
                out.append(reportText("\n第 ")).append(i + 1).append(reportText(" 轮 · 第 ")).append(entry.edition()).append(reportText(" 版"));
                if (!Objects.equals(entry.result().rulesDigest(), result.rulesDigest())) out.append(reportText(" · 与末轮规范不同"));
                for (var score : entry.result().scores()) {
                    if ("composite".equals(score.source())) {
                        out.append("  ").append(score.label()).append(" ")
                                .append(score.display() == null ? reportText("缺分") : score.display().toPlainString());
                    }
                }
            }
        }
        return out.toString();
    }

    private static boolean previousCopyMatches(Notebook notebook, String paperId, Entry previous) {
        try {
            return ReviewStageArchive.matches(notebook, paperId, previous);
        } catch (IOException unavailable) {
            // Keep the latest score table readable if an older copy can no longer be verified.
            return false;
        }
    }

    /** Local discussion preview. No score, rubric label, review identifier or free text crosses this boundary. */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return "";
        try {
            var history = new ReviewHistory(profile, paperId).read();
            int first = 0;
            while (first < history.size() && history.get(first).edition() < edition) first++;
            if (first == history.size() || history.get(first).edition() != edition) return "";
            boolean latest = edition == notebook.store().open(paperId).versions().size();
            String revision = latest ? ReviewRevision.current(notebook, paperId, edition)
                    : ReviewRevision.revision(notebook, paperId, edition);
            int end = first;
            while (end < history.size() && history.get(end).edition() == edition) {
                if (!revision.equals(history.get(end).result().input().revision())) return "";
                end++;
            }
            var last = history.get(end - 1);
            var sheet = Sheet.read(last.comments());
            if (!sheet.id().equals(last.result().input().reviewId())) return "";
            var selected = history.subList(0, end);
            var issues = ReviewIssues.evaluate(comments(selected));
            String gap = comparisonGap(notebook, paperId, edition, revision, selected, gameHome, profile);
            String prior = "";
            if (end > 1) {
                var before = selected.get(end - 2);
                var priorSheet = Sheet.read(before.comments());
                int missing = ScoreForm.missingReasons(priorSheet.scores());
                if (missing > 0) prior = "上轮已评分项缺理由或定位 " + missing + " 处。\n";
                if (gap.isEmpty() && !freshReview(before, edition, priorSheet, sheet)) {
                    gap = recheckHint(before, edition);
                }
            }
            boolean automatic = history.subList(first, end).stream()
                    .anyMatch(e -> ReviewStageArchive.automatic(e.result().input().reviewId()));
            return "第 " + edition + (automatic ? " 版登记审稿共 " : " 版手录审稿共 ") + (end - first) + " 轮。\n"
                    + issues.summary() + "\n" + issues.followUp(first + 1) + "\n"
                    + (gap.isEmpty() ? "" : gap + "\n") + prior
                    + "末轮评分待补 " + last.result().missing().size() + " 项，已评分项缺理由或定位 "
                    + ScoreForm.missingReasons(sheet.scores()) + " 处。\n"
                    + "仅供协调者核对，未核实审阅独立性或修订效果。";
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            return "";
        }
    }

    // Fixed messages only. The stored score differences may include comments from a local rubric.
    private static String comparisonGap(Notebook notebook, String paperId, int edition, String revision,
                                        List<Entry> history, Path gameHome, Path profile) {
        int end = history.size();
        if (history.getLast().edition() != edition) return reportText("本版缺审稿，无法与旧版比较。");
        if (end < 2) return reportText("仅有一轮，尚无相邻两轮可比较。");
        var before = history.get(end - 2);
        var previous = before.result();
        var last = history.getLast().result();
        String rounds = reportText("第 ") + (end - 1) + reportText("、") + end + reportText(" 轮");
        if (Sheet.read(before.comments()).unfinished() || Sheet.read(history.getLast().comments()).unfinished()) {
            return rounds + reportText("中有尚未完成的审阅或修订，请处理后在同版重新独立复审。");
        }
        try {
            String earlier = before.edition() == edition ? revision
                    : ReviewRevision.revision(notebook, paperId, before.edition());
            if (!earlier.equals(previous.input().revision()) || !revision.equals(last.input().revision())) {
                return rounds + reportText("无法比较，冻结稿与归档不符，请重新审阅。");
            }
        } catch (IOException unavailable) {
            return rounds + reportText("无法比较，请核对上轮冻结稿。");
        }
        if (last.rulesDigest() == null || last.policyDigest() == null || last.toolDigest() == null
                || !last.rulesDigest().equals(previous.rulesDigest())
                || !last.policyDigest().equals(previous.policyDigest())
                || !last.toolDigest().equals(previous.toolDigest())) {
            return rounds + reportText("无法比较，评分规范或工具已变，请按同一口径复评。");
        }
        if (!previous.missing().isEmpty() || !last.missing().isEmpty()) {
            return rounds + reportText("无法比较，请补齐两轮缺少的评分或证据基准。");
        }
        if (!Objects.equals(last.input().evidenceBasis(), previous.input().evidenceBasis())) {
            return rounds + reportText("无法比较，请先统一证据基准。");
        }
        if (!dimensions(previous).equals(dimensions(last))) {
            return rounds + reportText("无法比较，请核对两轮适用维度。");
        }
        try {
            var sheet = Sheet.read(history.getLast().comments());
            var prior = Sheet.read(before.comments());
            boolean automaticPair = before.edition() == edition && prior.decision() != null && sheet.decision() != null;
            if (automaticPair && (!ReviewStageArchive.matches(notebook, paperId, before)
                    || !ReviewStageArchive.matches(notebook, paperId, history.getLast()))) {
                return rounds + reportText("未能复核两轮独审的 Git 记录，请检查本版证据。");
            }
            if (last.sameScores()) return "";
            var ruling = ReviewAdjudication.read(sheet.comments());
            if (ruling != null && automaticPair) {
                ruling.verifyExcerpt(notebook.draft(paperId, edition).orElseThrow(IOException::new).body());
                ReviewPairScorer.verify(new ReviewScorer(gameHome, profile), previous, last, ruling);
                return "";
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            return rounds + reportText("未能复核两份原表及裁定依据，请检查本版记录。");
        }
        return rounds + reportText("的原分差异尚未逐项复核，请核对原表和依据。");
    }

    private static Set<String> dimensions(ReviewScorer.Result result) {
        var dimensions = new HashSet<String>();
        for (var score : result.scores()) dimensions.add(score.source() + "/" + score.key());
        return dimensions;
    }

    /** All labels on this pinned scorecard, true only where the reviewer may answer 不适用. */
    public static Map<String, Boolean> optionalScores(Path gameHome, RuleLoader.Snapshot snapshot) throws IOException {
        return ScoreForm.optionalScores(gameHome.resolve("math_research_public"), snapshot);
    }

    /** Prepare a blank scorecard without copying prior scores into the new review. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var root = gameHome.resolve("math_research_public");
        String revision = ReviewRevision.current(notebook, paperId, edition);
        var snapshot = new ReviewHistory(profile, paperId).snapshot();
        var history = snapshot.entries();
        verifyPrevious(notebook, paperId, edition, history);
        var rules = new ReviewScorer(gameHome, profile).snapshot();
        return binding(profile, paperId, revision, rules.digest(), snapshot.digest()) + "\n"
                + ID + "\n# 每轮填写唯一的本机审稿编号。先独立审阅，再转录意见和依据。\n"
                + "# 确认后由内置评分器复算。档案保留原文，请勿填写账号、密钥或私人路径。\n"
                + ScoreForm.template(root, rules).stripTrailing() + DIVIDER + ReviewIssues.template(comments(history));
    }

    /** Validate a blind sheet before requesting a revision. No scoring or history write here. */
    public static void checkScores(Path gameHome, Path profile, String paperId, String revision, String form)
            throws IOException {
        var sheet = Sheet.read(form);
        var rules = new ReviewScorer(gameHome, profile).snapshot();
        ScoreForm.parse(gameHome.resolve("math_research_public"), rules, paperId, revision, sheet.id(), sheet.scores());
    }

    /** Recheck the frozen material and score the submitted sheet using the built-in scorer. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                              String form) throws IOException {
        return save(notebook, paperId, edition, gameHome, profile, form, false);
    }

    static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                       String form, boolean automatic) throws IOException {
        var sheet = Sheet.read(form);
        var ruling = ReviewAdjudication.read(sheet.comments());
        if (ruling != null && sheet.decision() == null) throw ReviewDecision.invalid();
        if (!automatic && sheet.decision() != null) {
            throw new IllegalArgumentException("手录表单不能填写自动审稿的判断记录。");
        }
        var root = gameHome.resolve("math_research_public");
        var store = new ReviewHistory(profile, paperId);
        var snapshot = store.snapshot();
        var history = snapshot.entries();
        String revision = ReviewRevision.current(notebook, paperId, edition);
        var scorer = new ReviewScorer(gameHome, profile);
        var rules = scorer.snapshot();
        if (!sheet.binding().equals(binding(profile, paperId, revision, rules.digest(), snapshot.digest()))) {
            throw new IOException("稿件、审稿记录或规范已变化，请重新打开表单。");
        }
        if (history.stream().anyMatch(e -> e.result().input().reviewId().equals(sheet.id()))
                || snapshot.reassessments().stream().anyMatch(r -> r.result().input().reviewId().equals(sheet.id()))) {
            throw new IllegalArgumentException("已登记过这个审稿编号。");
        }
        var issues = comments(history);
        issues.add(sheet.comments());
        ReviewIssues.evaluate(issues);
        var input = ScoreForm.parse(root, rules, paperId, revision, sheet.id(), sheet.scores());
        verifyPrevious(notebook, paperId, edition, history);
        var previous = history.isEmpty() ? null : history.getLast().result();
        if (previous != null && (sheet.incompleteDecision() || Sheet.read(history.getLast().comments()).incompleteDecision())) {
            // Preserve the scores for inspection without reporting this pair as two matching independent reviews.
            previous = null;
        }
        var result = scorer.evaluate(input, previous);
        if (ruling != null) {
            if (previous == null || Sheet.read(history.getLast().comments()).decision() == null)
                throw ReviewDecision.invalid();
            ruling.verifyExcerpt(notebook.draft(paperId, edition).orElseThrow(IOException::new).body());
            // A valid disagreement remains an archived review. Never replace the blind scorecard.
            ReviewPairScorer.verify(scorer, previous, result, ruling);
        }
        if (!rules.digest().equals(result.rulesDigest()) || !rules.digest().equals(scorer.snapshot().digest())
                || !revision.equals(ReviewRevision.current(notebook, paperId, edition))) {
            throw new IOException("评分期间稿件或规范发生变化，请核对后重试。");
        }
        store.append(snapshot, new Entry(edition, result, form.replace("\r\n", "\n")));
        String notice = ReviewIssues.hasDeferredDisposition(sheet.comments())
                ? "处理记录中仍有未完成的修改或复核，已保留对应的待修编号。\n" : "";
        if (!history.isEmpty() && history.getLast().edition() != edition) notice += CROSS_EDITION;
        if ((result.sameScores() || ruling != null) && !history.isEmpty()) {
            var prior = history.getLast();
            if (!freshReview(prior, edition, Sheet.read(prior.comments()), sheet))
                notice += recheckHint(prior, edition) + "\n";
        }
        return "已登记第 " + (history.size() + 1) + " 轮审稿。\n" + notice + result.summary();
    }

    private static int missingReasons(StringBuilder out, String label, Sheet sheet) {
        var gaps = ScoreForm.missingFields(sheet.scores());
        if (!gaps.isEmpty()) {
            out.append(label).append("待补评分理由和位置  ").append(String.join("、", gaps)).append('\n');
        }
        return gaps.size();
    }

    static boolean freshReview(Entry prior, int edition, Sheet previous, Sheet current) {
        // Two independent reads of the same manuscript can cite the same passage in the same words.
        // The automatic gate also checks both committed sheets and the associated dispatches.
        var first = previous.decision();
        var second = current.decision();
        if (prior.edition() == edition && first != null && second != null) {
            return first.complete() && second.complete()
                    && !first.reviewer().equals(second.reviewer()) && !first.reviewer().equals(second.coordinator())
                    && !first.coordinator().equals(second.reviewer()) && !first.coordinator().equals(second.coordinator());
        }
        // Manual and legacy sheets have no pair of request-bound decisions to check.
        return ScoreForm.freshEvidence(previous.scores(), current.scores())
                || prior.edition() < edition && ReviewIssues.hasDisposition(current.comments());
    }

    private static String recheckHint(Entry prior, int edition) {
        return prior.edition() == edition
                ? reportText("同版评分依据重复。请独立复审，在「本轮复核」登记本轮证据位置，仅换审稿编号不能确认收敛。")
                : reportText("跨版评分依据沿用上轮。请核对改动，在「本轮复核」补充新版证据位置，或登记待修意见的处理与补验。");
    }

    private static void verifyPrevious(Notebook notebook, String id, int edition, List<Entry> history) throws IOException {
        if (history.isEmpty()) return;
        var previous = history.getLast();
        if (previous.edition() > edition || !previous.result().input().revision().equals(
                ReviewRevision.revision(notebook, id, previous.edition()))) {
            throw new IOException("上轮冻结稿未能核对，请检查论文集合和归档。");
        }
    }

    static String binding(Path profile, String id, String revision, String rules, String historyDigest) {
        String material = profile.toAbsolutePath().normalize() + "\0" + id + "\0" + revision + "\0" + rules
                + "\0" + historyDigest;
        return "表单绑定=" + UUID.nameUUIDFromBytes(material.getBytes(UTF_8));
    }

    private static List<String> comments(List<Entry> history) {
        var sheets = new ArrayList<String>();
        for (var entry : history) sheets.add(Sheet.read(entry.comments()).comments());
        return sheets;
    }

    record Sheet(String binding, String id, String scores, String comments, ReviewDecision decision) {
        Sheet(String binding, String id, String scores, String comments) {
            this(binding, id, scores, comments, ReviewDecision.read(comments));
            if (decision != null && !decision.reviewer().equals(id)) throw ReviewDecision.invalid();
        }

        // A score row starts with the reviewer's own location, not a manuscript quote.
        private static final Pattern SCORE_SEPARATOR = Pattern.compile(" · (?:缺口 |把握度 )?");
        // Check the archived explanations too. The top-level summary may contradict them.
        // The manuscript quote, instructions and prior issues are not conclusions.
        private static final Pattern UNFINISHED = Pattern.compile(
                "(?:只|仅)(?:完成|做|查|审阅|核对|复核|处理|修改)了?(?:一半|部分|前半|摘要|提纲)"
                + "|(?:审|核|做|改|查)到一半|先到这里|下一轮再(?:复核|核对|修|改|审|继续)"
                + "|(?:审稿|审阅|复核|核对|修订|改稿|意见处理|评审)未(?:全部|完全)?(?:完成|结束|进行)"
                + "|(?:^|[。!?,;:])未(?:全部|完全)?完成(?:[。!?,;:]|$)"
                + "|(?:尚未|未能|还没(?:有)?|并未)(?:全部|完全|逐项)?(?:完成|审阅|审完|核对|复核|处理|修改|改完|解决)"
                + "|(?:仍需|还需|尚需|仍待|尚待|有待)要?(?:补|修|改|核对|复核|处理|解决|审阅|重审)"
                + "|(?:仍|还|尚)有[^。！？,;]{0,20}(?:建设性|提升空间|改进空间|提高空间|待修|待核|未解决)");

        private boolean incompleteDecision() {
            return decision != null && !decision.complete();
        }

        boolean unfinished() {
            if (decision != null) return !decision.complete();
            return ReviewIssues.hasDeferredDisposition(comments)
                    || ScoreForm.observations(scores).anyMatch(item -> item.getKey().equals("本轮复核")
                            ? unfinishedNote(item.getValue())
                            : SCORE_SEPARATOR.splitAsStream(item.getValue()).anyMatch(Sheet::unfinishedText))
                    || comments.lines().filter(line -> line.startsWith("# 协调者复核 ")).anyMatch(Sheet::unfinishedNote);
        }

        private static boolean unfinishedNote(String line) {
            int divider = line.indexOf(" · ");
            return unfinishedText(divider < 0 ? line : line.substring(divider + 3));
        }

        private static boolean unfinishedText(String note) {
            return UNFINISHED.matcher(Normalizer.normalize(note, Normalizer.Form.NFKC)
                    .replaceAll("[\\p{Z}\\p{Cf}\\s*_~]", "")).find();
        }

        static Sheet read(String form) {
            if (form == null) throw new IllegalArgumentException("请填写审稿表。");
            String[] sections = form.replace("\r\n", "\n").split(DIVIDER, -1);
            String[] header = sections[0].split("\n", 3);
            if (sections.length != 2 || header.length != 3 || !header[1].startsWith(ID)) {
                throw new IllegalArgumentException("请保留表单绑定、编号与意见分隔行。");
            }
            String id = header[1].substring(ID.length()).strip();
            if (!id.matches("[\\p{L}\\p{N}._-]{1,64}")) {
                throw new IllegalArgumentException("请填写审稿编号，限 64 个字母、数字、点、下划线或短横线。");
            }
            return new Sheet(header[0], id, header[2], sections[1]);
        }

        static Sheet scoresOnly(String form) {
            if (form == null) throw new IllegalArgumentException("请核对前版重评表。");
            return read(form + DIVIDER);
        }
    }
}
