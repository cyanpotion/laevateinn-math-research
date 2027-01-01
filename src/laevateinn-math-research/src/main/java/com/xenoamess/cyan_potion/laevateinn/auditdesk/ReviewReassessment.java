package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk.Sheet;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Reassessment;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Result;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Score;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** An optional local assessment of the prior edition, never a workflow review or a source of advice. */
record ReviewReassessment(Notebook notebook, String id, int edition, Path home, Path profile,
                          ReviewHistory.Snapshot archive, int priorRound, RuleLoader.Snapshot rules) {
    private static final String MISSING = "前版重评未核。请先为本版和紧邻上一版分别登记完整评分和依据。";

    static ReviewReassessment open(Notebook notebook, String id, int edition, Path home, Path profile)
            throws IOException {
        if (edition < 2) throw new Unavailable(MISSING);
        var archive = new ReviewHistory(profile, id).snapshot();
        var entries = archive.entries();
        int round = entries.size();
        int prior = round;
        while (prior > 0 && entries.get(prior - 1).edition() == edition) prior--;
        if (prior == 0 || prior == round || entries.get(prior - 1).edition() != edition - 1) {
            throw new Unavailable(MISSING);
        }
        if (archive.reassessments().stream().anyMatch(r -> r.currentRound() == round)) {
            throw new Unavailable("本轮已登记前版重评，请到「审稿轮次」查看。");
        }
        var previous = entries.get(prior - 1);
        var latest = entries.getLast();
        if (!complete(previous) || !complete(latest)) throw new Unavailable(MISSING);
        if (!ReviewRevision.revision(notebook, id, edition - 1).equals(previous.result().input().revision())
                || !ReviewRevision.current(notebook, id, edition).equals(latest.result().input().revision())) {
            throw new Unavailable("前版重评未核。两份冻结稿与审稿记录不符，请核对存档。");
        }
        var scorer = new ReviewScorer(home, profile);
        var rules = scorer.snapshot();
        if (!rules.digest().equals(latest.result().rulesDigest())
                || !scorer.isCurrent(latest.result(), id, latest.result().input().revision())) {
            throw new Unavailable("前版重评未核。评分规范或工具已变，请先按现行口径审阅本版。");
        }
        return new ReviewReassessment(notebook, id, edition, home, profile, archive, prior, rules);
    }

    private static boolean complete(Entry entry) {
        var sheet = Sheet.read(entry.comments());
        return !sheet.unfinished() && entry.result().missing().isEmpty() && ScoreForm.missingReasons(sheet.scores()) == 0
                && sheet.id().equals(entry.result().input().reviewId());
    }

    private Entry previous() { return archive.entries().get(priorRound - 1); }
    private Entry current() { return archive.entries().getLast(); }

    private String binding() {
        String scope = "前版重评\0" + previous().result().input().revision() + "\0" + current().result().input().revision();
        return ReviewDesk.binding(profile, id, scope, rules.digest(), archive.digest());
    }

    private String caption() {
        return "# 重评第 " + (edition - 1) + " 版，按第 " + edition + " 版第 " + archive.entries().size() + " 轮的口径独立评分。";
    }

    String template() throws IOException {
        return binding() + "\n审稿编号=\n" + caption()
                + "\n# 先独立核对上一版存档。用新编号，在「本轮复核」记录实际复核位置与发现。"
                + "\n# 本表仅供本机对照，不能代替本版审稿。请勿填写身份、密钥或私人路径。\n"
                + ScoreForm.template(home.resolve("math_research_public"), rules);
    }

    String save(String form) throws IOException {
        var sheet = Sheet.scoresOnly(form);
        if (!sheet.binding().equals(binding()) || !sheet.scores().startsWith(caption() + "\n")) {
            throw new Unavailable("稿件、批次、版号或规范已变，请重新打开前版重评表。");
        }
        if (ReviewStageArchive.automatic(sheet.id())
                || archive.entries().stream().anyMatch(e -> e.result().input().reviewId().equals(sheet.id()))
                || archive.reassessments().stream().anyMatch(e -> e.result().input().reviewId().equals(sheet.id()))) {
            throw new Unavailable("请填写本篇未使用过的独立手录审稿编号。");
        }
        var input = ScoreForm.parse(home.resolve("math_research_public"), rules, id,
                previous().result().input().revision(), sheet.id(), sheet.scores());
        var now = current().result();
        if (!input.evidenceBasis().equals(now.input().evidenceBasis())
                || !input.applicable().equals(now.input().applicable())) {
            throw new Unavailable("请核对外部证据基准和适用维度，须与本版本轮一致。");
        }
        if (sheet.unfinished() || !ScoreForm.hasReviewNote(sheet.scores()) || ScoreForm.missingReasons(sheet.scores()) > 0
                || !ScoreForm.freshEvidence(Sheet.read(previous().comments()).scores(), sheet.scores())
                || !ScoreForm.freshEvidence(Sheet.read(current().comments()).scores(), sheet.scores())) {
            throw new Unavailable("请补齐各项评分依据，在「本轮复核」记录本次独立核对的位置与发现。");
        }
        var scorer = new ReviewScorer(home, profile);
        var reassessed = scorer.evaluate(input, null);
        if (!reassessed.missing().isEmpty() || !rules.digest().equals(reassessed.rulesDigest())) {
            throw new Unavailable("前版重评未核。请核对现行规范及全部适用项的原分。");
        }
        // Replay the current raw scores too. The old edition's original scores keep their own scale.
        var replay = scorer.evaluate(now.input(), reassessed);
        if (!rules.digest().equals(replay.rulesDigest()) || !rows(now).equals(rows(replay))
                || !rows(now).keySet().equals(rows(reassessed).keySet())
                || !open(notebook, id, edition, home, profile).binding().equals(binding())) {
            throw new Unavailable("本次复算与登记记录不符或资料有变，请重新核对。");
        }
        var value = new Reassessment(priorRound, archive.entries().size(), reassessed, form.replace("\r\n", "\n"));
        String display = table(previous(), current(), value);
        new ReviewHistory(profile, id).reassess(archive, value);
        return "已登记前版重评。\n" + display;
    }

    static String report(Notebook notebook, String id, int edition, String revision, ReviewHistory.Snapshot archive) {
        for (var value : archive.reassessments().reversed()) {
            var current = archive.entries().get(value.currentRound() - 1);
            if (current.edition() != edition) continue;
            var old = archive.entries().get(value.previousRound() - 1);
            try {
                if (current.result().input().revision().equals(revision)
                        && ReviewRevision.revision(notebook, id, edition - 1).equals(value.result().input().revision())) {
                    return table(old, current, value);
                }
            } catch (IOException invalid) {
                // Never attach a different archived version to a saved comparison.
            }
            return reportText("前版重评未核。请核对前版本文与本版存档。");
        }
        return reportText("前版重评未核。本版尚无可对照的副表。");
    }

    private static Map<String, Score> rows(Result result) throws IOException {
        var rows = new LinkedHashMap<String, Score>();
        for (var score : result.scores()) {
            if (score.exact() == null || rows.put(score.source() + "." + score.key(), score) != null) {
                throw new IOException("评分记录有缺项或重复。");
            }
        }
        return rows;
    }

    private static String table(Entry previous, Entry current, Reassessment value) throws IOException {
        var historical = rows(previous.result());
        var earlier = rows(value.result());
        var now = rows(current.result());
        if (!earlier.keySet().equals(now.keySet())) throw new IOException("两次适用的评分维度不一致。");
        var out = new StringBuilder("手录前版重评 · 第 ").append(previous.edition()).append(" 版第 ")
                .append(value.previousRound()).append(" 轮 → 第 ").append(current.edition()).append(" 版第 ")
                .append(value.currentRound()).append(" 轮\n历史分保留原口径。重评差为本版减前版重评，按精确分计算。")
                .append("\n维度 | 前版历史原分 | 前版重评 | 本版评分 | 重评差");
        for (var item : now.entrySet()) {
            var row = item.getValue();
            var old = historical.get(item.getKey());
            var score = earlier.get(item.getKey()).exact();
            var delta = row.exact().subtract(score);
            out.append('\n').append(row.label()).append(" | ").append(old == null ? "未核" : number(old.exact()))
                    .append(" | ").append(number(score)).append(" | ").append(number(row.exact()))
                    .append(" | ").append(delta.signum() > 0 ? "+" : "").append(number(delta));
        }
        return out.append("\n仅作本机对照，不计入本版审稿轮次。").toString();
    }

    private static String number(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    @Override public String toString() { return "ReviewReassessment[edition=" + edition + "]"; }
}
