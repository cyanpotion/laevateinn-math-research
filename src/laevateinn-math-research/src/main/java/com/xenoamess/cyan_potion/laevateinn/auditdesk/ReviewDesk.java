package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local step-five records. Manual entry grants no independent review or workflow receipt. */
public final class ReviewDesk {
    private static final String ID = "审稿编号=";
    private static final String DIVIDER = "\n【审稿意见与复核】\n";

    private ReviewDesk() {}

    /** Read the last review available at this edition. Never starts a scoring process. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return "请先保存一版稿件，再登记第 5 步同行评审。";
        String revision = ReviewRevision.revision(notebook, paperId, edition);
        var history = new ReviewHistory(profile, paperId).read().stream()
                .filter(e -> e.edition() <= edition).toList();
        String title = "同行评审 · 第 " + edition + " 版";
        if (history.isEmpty()) {
            return title + "\n截至此版还没有审稿记录。请先独立审阅最新保存稿，再登记原分、依据和意见。";
        }
        var last = history.getLast();
        var result = last.result();
        var issues = ReviewIssues.evaluate(comments(history));
        boolean latest = edition == notebook.store().open(paperId).versions().size();
        boolean reviewed = last.edition() == edition && result.input().revision().equals(revision);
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
            currentRules = digest(gameHome.resolve("math_research_public")).equals(result.rulesDigest());
        } catch (IOException unavailable) {
            currentRules = false;
        }
        var out = new StringBuilder(title).append(" · 已登记 ").append(history.size()).append(" 轮\n");
        if (!latest) out.append("历史版本只读，仅显示截至该版的记录。\n");
        if (latest && !currentWork) out.append("工作副本与归档不一致或无法核对，请保存并重新审阅。\n");
        if (!reviewed) out.append("选中稿尚无匹配的审稿。下列记录不能用于判定本版已收敛。\n");
        if (!currentRules) out.append("现行第 5 步规范有变或无法读取。请先核对规范并重新评审。\n");
        out.append("最近登记 · 第 ").append(last.edition()).append(" 版\n")
                .append(issues.summary()).append('\n');
        boolean pair = history.size() >= 2 && result.sameScores() && result.missing().isEmpty();
        var currentSheet = Sheet.read(last.comments());
        int missing = missingReasons(out, "末轮", currentSheet);
        boolean fresh = false;
        if (history.size() >= 2) {
            var before = history.get(history.size() - 2);
            pair &= before.result().missing().isEmpty() && before.result().rulesDigest().equals(result.rulesDigest());
            var priorSheet = Sheet.read(before.comments());
            missing += missingReasons(out, "上轮", priorSheet);
            if (pair && reviewed) {
                String earlier = before.edition() == edition ? revision
                        : ReviewRevision.revision(notebook, paperId, before.edition());
                if (!earlier.equals(before.result().input().revision())) {
                    out.append("上轮冻结稿与当前归档不符，请先核对两版材料并重新审阅。\n");
                } else {
                    fresh = freshReview(before, edition, priorSheet, currentSheet);
                    if (!fresh) out.append(recheckHint(before, edition)).append('\n');
                }
            }
        }
        if (missing > 0) out.append("近两轮缺少 ").append(missing).append(" 处评分理由或定位。\n");
        if (!pair) out.append("待补两轮相同口径、原分与精确综合分逐项相等的审稿。\n");
        if (currentWork && reviewed && currentRules && pair && fresh && missing == 0
                && issues.clear() && issues.improvementsExhausted()) {
            out.append("手录分数与意见满足初筛条件，仍需核实证据。\n");
        }
        out.append("本机登记不证明独立审阅或改动补验，不推进研究阶段。\n");
        if (history.size() >= 2 || last.edition() != edition) {
            int previous = last.edition() != edition ? last.edition() : history.get(history.size() - 2).edition();
            out.append(ReviewRevision.compare(notebook, paperId, previous, edition)).append('\n');
        }
        out.append("\n第 ").append(last.edition()).append(" 版评分\n").append(result.summary());
        if (history.size() > 1) {
            out.append("\n\n最近各轮综合分 · 依各轮登记时的量表显示，不能按舍入值判定同分");
            for (int i = history.size() - 1; i >= Math.max(0, history.size() - 10); i--) {
                var entry = history.get(i);
                out.append("\n第 ").append(i + 1).append(" 轮 · 第 ").append(entry.edition()).append(" 版");
                if (!entry.result().rulesDigest().equals(result.rulesDigest())) out.append(" · 与末轮规范不同");
                for (var score : entry.result().scores()) {
                    if ("composite".equals(score.source())) {
                        out.append("  ").append(score.label()).append(" ")
                                .append(score.display() == null ? "缺分" : score.display().toPlainString());
                    }
                }
            }
        }
        return out.toString();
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
            String revision = ReviewRevision.revision(notebook, paperId, edition);
            int end = first;
            while (end < history.size() && history.get(end).edition() == edition) {
                if (!revision.equals(history.get(end).result().input().revision())) return "";
                end++;
            }
            var last = history.get(end - 1);
            var sheet = Sheet.read(last.comments());
            if (!sheet.id().equals(last.result().input().reviewId())) return "";
            long pending = ReviewIssues.pendingSince(comments(history.subList(0, end)), first + 1);
            return "第 " + edition + " 版手录审稿共 " + (end - first) + " 轮。\n"
                    + "截至本版末轮，本版新增意见中待修 " + pending + " 条。\n"
                    + "末轮评分待补 " + last.result().missing().size() + " 项，已评分项缺理由或定位 "
                    + ScoreForm.missingReasons(sheet.scores()) + " 处。\n"
                    + "仅统计本版登记情况，未核实审阅独立性或修订效果。";
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            return "";
        }
    }

    /** Prepare a blank scorecard without copying prior scores into the new review. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var root = gameHome.resolve("math_research_public");
        String revision = ReviewRevision.current(notebook, paperId, edition);
        var snapshot = new ReviewHistory(profile, paperId).snapshot();
        var history = snapshot.entries();
        verifyPrevious(notebook, paperId, edition, history);
        return binding(profile, paperId, revision, digest(root), snapshot.digest()) + "\n"
                + ID + "\n# 每轮填写唯一的本机审稿编号。先独立审阅，再转录意见和依据。\n"
                + "# 确认后使用本机公共 Python 评分器。档案保留原文，请勿填写账号、密钥或私人路径。\n"
                + ScoreForm.template(root).stripTrailing() + DIVIDER + ReviewIssues.template(comments(history));
    }

    /** Recheck the frozen material and score the submitted sheet using the approved public tool. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                              String form) throws IOException {
        var sheet = Sheet.read(form);
        var root = gameHome.resolve("math_research_public");
        var store = new ReviewHistory(profile, paperId);
        var snapshot = store.snapshot();
        var history = snapshot.entries();
        String revision = ReviewRevision.current(notebook, paperId, edition);
        String rules = digest(root);
        if (!sheet.binding().equals(binding(profile, paperId, revision, rules, snapshot.digest()))) {
            throw new IOException("稿件、审稿记录或规范已变化，请重新打开表单。");
        }
        if (history.stream().anyMatch(e -> e.result().input().reviewId().equals(sheet.id()))) {
            throw new IllegalArgumentException("已登记过这个审稿编号。");
        }
        var issues = comments(history);
        issues.add(sheet.comments());
        ReviewIssues.evaluate(issues);
        var input = ScoreForm.parse(root, paperId, revision, sheet.id(), sheet.scores());
        verifyPrevious(notebook, paperId, edition, history);
        var previous = history.isEmpty() ? null : history.getLast().result();
        var result = new ReviewScorer(root).evaluate(input, previous);
        if (!rules.equals(result.rulesDigest()) || !rules.equals(digest(root))
                || !revision.equals(ReviewRevision.current(notebook, paperId, edition))) {
            throw new IOException("评分期间稿件或规范发生变化，请核对后重试。");
        }
        store.append(snapshot, new Entry(edition, result, form.replace("\r\n", "\n")));
        String notice = "";
        if (result.sameScores() && !history.isEmpty()) {
            var prior = history.getLast();
            if (!freshReview(prior, edition, Sheet.read(prior.comments()), sheet))
                notice = recheckHint(prior, edition) + "\n";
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

    private static boolean freshReview(Entry prior, int edition, Sheet previous, Sheet current) {
        return ScoreForm.freshEvidence(previous.scores(), current.scores())
                || prior.edition() < edition && ReviewIssues.hasDisposition(current.comments());
    }

    private static String recheckHint(Entry prior, int edition) {
        return prior.edition() == edition
                ? "同版评分依据重复。请独立复审，在「本轮复核」登记本轮证据位置，仅换审稿编号不能确认收敛。"
                : "跨版评分依据沿用上轮。请核对改动，在「本轮复核」补充新版证据位置，或登记待修意见的处理与补验。";
    }

    private static void verifyPrevious(Notebook notebook, String id, int edition, List<Entry> history) throws IOException {
        if (history.isEmpty()) return;
        var previous = history.getLast();
        if (previous.edition() > edition || !previous.result().input().revision().equals(
                ReviewRevision.revision(notebook, id, previous.edition()))) {
            throw new IOException("上轮冻结稿未能核对，请检查论文集合和归档。");
        }
    }

    private static String digest(Path root) throws IOException {
        return new RuleLoader(root).snapshot(5, RuleLoader.Role.INDEPENDENT).digest();
    }

    private static String binding(Path profile, String id, String revision, String rules, String historyDigest) {
        String material = profile.toAbsolutePath().normalize() + "\0" + id + "\0" + revision + "\0" + rules
                + "\0" + historyDigest;
        return "表单绑定=" + UUID.nameUUIDFromBytes(material.getBytes(UTF_8));
    }

    private static List<String> comments(List<Entry> history) {
        var sheets = new ArrayList<String>();
        for (var entry : history) sheets.add(Sheet.read(entry.comments()).comments());
        return sheets;
    }

    private record Sheet(String binding, String id, String scores, String comments) {
        static Sheet read(String form) {
            if (form == null || form.length() > 65_536 || form.getBytes(UTF_8).length > 65_536) {
                throw new IllegalArgumentException("请填写不超过 64 KiB 的审稿表。");
            }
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
    }
}
