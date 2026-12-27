package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement;
import com.xenoamess.cyan_potion.laevateinn.career.FailureReviews;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Painting uses a single, redacted snapshot. Only explicit actions read or confirm a comparison. */
final class StudioCareer {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x925C1B);
    private static final Color FOIL = new Color(0xFFDC90);
    private static final Color PAPER = new Color(0xFFF7E2);
    private static final Color RULE = new Color(0xCFBC94);
    private static final Color MUTED = new Color(0x58685D);
    private static final Achievement[] AWARDS = Achievement.values();

    private record View(String affection, int milestone, int completed, long skipped, Set<Achievement> awards,
                        int unreadable, int accepted, int published, int zoneOne, Set<Achievement> pending,
                        Decisions decisions, List<FailureReviews.Pending> reviews) {}

    private record Review(int index, List<String> comparison) {}

    private final Career career;
    private volatile View view;
    private Review review;

    StudioCareer(Path profile) {
        career = new Career(profile);
    }

    void refresh(Notebook notebook) throws IOException {
        refresh(notebook, InstantSource.system());
    }

    void refresh(Notebook notebook, InstantSource journalClock) throws IOException {
        review = null;
        try {
            var snapshot = career.snapshot(notebook, journalClock);
            var summary = snapshot.summary();
            var attempts = snapshot.submitted();
            view = new View(BigDecimal.valueOf(summary.affection()).stripTrailingZeros().toPlainString(),
                    summary.milestone(), summary.completed(), summary.skipped(), summary.achievements(),
                    summary.unreadable().size(), summary.accepted().size(), summary.published().size(),
                    summary.zoneOne().size(), pendingEvidence(summary.achievements(), attempts), decisions(attempts),
                    snapshot.pendingReviews());
        } catch (IOException failed) {
            view = null;
            throw failed;
        }
    }

    /** True only after a confirmed local review, so the session can refresh its shared affection value. */
    boolean review(Notebook notebook, String id) throws IOException {
        if (view == null || view.reviews().isEmpty()) throw new IllegalStateException();
        if (review == null) {
            if (!id.equals("career_review")) throw new IllegalStateException();
            openReview(notebook, 0);
        } else switch (id) {
            case "career_review_back" -> review = null;
            case "career_review_prev" -> openReview(notebook, review.index() - 1);
            case "career_review_next" -> openReview(notebook, review.index() + 1);
            case "career_review_done" -> {
                if (review.comparison().isEmpty()) throw new IllegalStateException();
                var selected = view.reviews().get(review.index());
                review = null;
                career.confirmReview(notebook, selected);
                return true;
            }
            default -> throw new IllegalStateException();
        }
        return false;
    }

    private void openReview(Notebook notebook, int index) {
        if (index < 0 || index >= view.reviews().size()) throw new IllegalStateException();
        review = new Review(index, List.of());
        try {
            byte[] comparison = view.reviews().get(index).comparison(notebook);
            // Use only a complete covered reference from the same redacted viewer as research history.
            var lines = StudioSearchHistory.opening(comparison, true, false).lines().toList();
            for (int i = 6; i + 1 < lines.size(); i++) {
                if (!lines.get(i).equals("覆盖关系 覆盖核心问题")) continue;
                var entry = lines.subList(i - 6, i + 2);
                if (entry.stream().noneMatch(line -> line.contains("（内容已隐藏）"))) {
                    review = new Review(index, List.copyOf(entry));
                    return;
                }
            }
        } catch (IOException | RuntimeException invalid) {
            // Keep the other targets available. An unverifiable comparison has no confirmation button.
        }
    }

    // Only effective journal entries can request evidence. Career remains the sole source of awards.
    private static Set<Achievement> pendingEvidence(Set<Achievement> awards, List<Timeline> attempts) {
        var pending = EnumSet.noneOf(Achievement.class);
        for (var attempt : attempts) {
            for (var event : attempt.events()) {
                if (event.type() == Type.ACCEPTED && !event.confirmed()) {
                    pending.add(Achievement.ACCEPTED);
                }
                if (event.type() == Type.PUBLISHED) {
                    var rank = event.article() == null ? null : event.article().ranking();
                    if (rank == null || rank.quartile() == 1 && (!event.confirmed() || !rank.source().confirmedByPlayer()
                            || event.at() == null || rank.year() != event.at().getYear())) {
                        pending.add(Achievement.ZONE_ONE);
                    }
                }
            }
        }
        pending.removeAll(awards);
        return Set.copyOf(pending);
    }

    // A first decision can be a request for revision. Only a terminal decision affects the acceptance rate.
    record Decisions(String rate, String elapsed) {}

    static Decisions decisions(List<Timeline> timelines, Instant now) {
        return decisions(Career.submittedAsOf(timelines, now));
    }

    private static Decisions decisions(List<Timeline> attempts) {
        int accepted = 0, rejected = 0, pending = 0, withdrawn = 0, unknown = 0;
        int samples = 0, missing = 0;
        double seconds = 0;
        for (var attempt : attempts) {
            var events = attempt.events();
            boolean sawDecision = false, terminal = false;
            Instant sent = null;
            for (var event : events) {
                Instant at = event.at() == null ? null : event.at().toInstant();
                if (event.type() == Type.SUBMITTED) sent = at;
                boolean finalDecision = event.type() == Type.ACCEPTED || event.type() == Type.REJECTED;
                if (!finalDecision && event.type() != Type.MINOR_REVISION && event.type() != Type.MAJOR_REVISION) continue;
                boolean checked = event.confirmed();
                if (!sawDecision) {
                    sawDecision = true;
                    if (checked && sent != null && at != null && !at.isBefore(sent)) {
                        seconds += Duration.between(sent, at).getSeconds();
                        samples++;
                    } else missing++;
                }
                if (finalDecision) {
                    terminal = true;
                    if (!checked) unknown++;
                    else if (event.type() == Type.ACCEPTED) accepted++;
                    else rejected++;
                    break;
                }
            }
            if (!terminal) {
                if (events.getLast().type() == Type.WITHDRAWN) withdrawn++;
                else pending++;
            }
        }
        int known = accepted + rejected;
        String fraction = known == 0 ? "暂无数据"
                : accepted + "/" + known + "（" + rounded(100.0 * accepted / known) + "%）";
        String days = samples == 0 ? "暂无数据" : rounded(seconds / samples / 86400.0) + " 天";
        return new Decisions("按投稿次数  ·  实际录用率 " + fraction + "    待审 " + pending + "    撤回 " + withdrawn
                + "    待核 " + unknown, "首次决定平均 " + days + "  ·  " + samples + " 次，缺 " + missing + " 次");
    }

    private static String rounded(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    void decorate(java.awt.Graphics2D g) {
        View snapshot = view;
        if (snapshot != null) {
            StudioDecorations.paint(g, snapshot.completed(), snapshot.accepted(), snapshot.published(), snapshot.zoneOne());
        }
    }

    int completed() {
        View snapshot = view;
        return snapshot == null ? 0 : snapshot.completed();
    }

    double affection() {
        View snapshot = view;
        return snapshot == null ? 0 : Double.parseDouble(snapshot.affection());
    }

    void paint(StudioCanvas c) {
        View current = view;
        if (review != null) {
            paintReview(c, current.reviews().size());
            return;
        }
        c.title("学术生涯", 86, 166, 36, INK);
        c.text("本机档案", 253, 163, 18, GOLD);
        if (current != null && !current.reviews().isEmpty()) {
            c.button("career_review", "失败复盘 · " + current.reviews().size(), 502, 130, 167, 44, true, false);
        } else if (current != null) c.lines(current.decisions.elapsed, 351, 162, 325, 16, 1, MUTED);
        c.button("career_refresh", "刷新档案", 687, 130, 147, 44, true, false);

        var g = c.g;
        g.setPaint(new GradientPaint(87, 193, new Color(0x265A4F), 834, 295, INK));
        g.fillRoundRect(87, 193, 747, 102, 16, 16);
        g.setColor(new Color(0xB69B62));
        g.drawRoundRect(92, 198, 737, 92, 12, 12);
        for (int i = 1; i <= 3; i++) g.drawLine(87 + i * 187, 215, 87 + i * 187, 273);
        String affection = current != null && current.milestone > 0 ? "好感度 · 已达 " + current.milestone : "好感度";
        metric(c, 117, affection, current == null ? "—" : current.affection);
        metric(c, 303, "首次上架", current == null ? "—" : current.completed + " 篇");
        metric(c, 490, "含人工跳过", current == null ? "—" : current.skipped + " 篇");
        metric(c, 677, "已解锁成就", current == null ? "—" : current.awards.size() + " / " + AWARDS.length);

        g.setColor(RULE);
        g.drawLine(460, 328, 460, 615);
        for (int y : new int[]{416, 523, 630}) g.drawLine(87, y, 834, y);
        for (int i = 0; i < AWARDS.length; i++) {
            var award = AWARDS[i];
            int x = i % 2 == 0 ? 88 : 481;
            int y = 363 + i / 2 * 107;
            boolean unlocked = current != null && current.awards.contains(award);
            emblem(g, x + 30, y, award, unlocked);
            c.title(award.label(), x + 74, y - 6, 23, INK);
            boolean pending = current != null && current.pending.contains(award);
            String status = current == null ? "待刷新" : unlocked ? "已解锁" : pending ? "待补证" : "未解锁";
            c.text(status, x + 287, y - 8, 16, unlocked ? GOLD : pending ? new Color(0x98442C) : MUTED);
            String detail = award == Achievement.HUNDRED_PAPERS && current != null
                    ? shelfProgress(current.completed) : condition(award);
            c.lines(detail, x + 75, y + 24, 280, 17, 1, MUTED);
        }

        if (current != null) {
            c.lines("已核对的期刊记录    录用 " + current.accepted + " 篇    ·    正式发表 "
                    + current.published + " 篇    ·    其中一区 " + current.zoneOne + " 篇",
                    88, 653, 745, 18, 1, INK);
            c.lines(current.decisions.rate, 88, 679, 745, 17, 1, INK);
        }
        String note = current == null ? "刷新档案后，可查看本机上架记录与成就。"
                : !current.reviews().isEmpty() ? current.decisions.elapsed
                : current.unreadable > 0 ? "有 " + current.unreadable + " 篇论文暂时无法读取，请核对工作区后再刷新。"
                : !current.pending.isEmpty() ? "请在投稿记录补证。更正或撤回依据后，成就会重新计算，好感度不变。"
                : "每篇论文首次上架增加 1 点好感。人工跳过仍计入，导入阅读不计。";
        c.lines(note, 88, 705, 745, 17, 1, current == null || current.unreadable > 0 ? GOLD : MUTED);
    }

    private void paintReview(StudioCanvas c, int count) {
        c.title("一起复盘", 86, 164, 33, INK);
        c.text("撞题后选 C 结束的研究    " + (review.index() + 1) + " / " + count, 256, 162, 19, GOLD);
        c.button("career_review_back", "回学术生涯", 679, 125, 155, 45, false, false);
        var lines = review.comparison();
        if (lines.isEmpty()) {
            c.lines("未能核对本机存档，或对照内容须隐藏。请在「研究历程」核对开题依据，再刷新档案。"
                    + "本次没有计分。", 87, 240, 738, 21, 4, MUTED);
        } else {
            c.lines("博士　我们把前作的条件和结论并排看一遍。下次换题前，先找出哪一条假设真的变了。",
                    87, 211, 737, 21, 2, INK);
            c.lines(lines.get(0), 87, 282, 737, 20, 1, GOLD);
            c.lines(lines.get(3), 87, 313, 737, 19, 1, MUTED);
            c.lines(lines.get(4), 87, 353, 737, 19, 2, INK);
            c.lines(lines.get(5), 87, 415, 737, 19, 2, INK);
            c.lines(lines.get(7), 87, 478, 737, 19, 3, INK);
            c.lines("以上节选自模型的前作对照，完整内容见「研究历程」。请自行核对原文。", 87, 577, 737, 18, 1, MUTED);
            c.lines("同一目标只记一次好感，增加 0.25 点。不上架，不增加完成篇数。", 87, 609, 737, 18, 1, MUTED);
            c.button("career_review_done", "已核对原文，一起记下", 556, 649, 276, 48, true, false);
        }
        if (review.index() > 0) c.button("career_review_prev", "上一项", 87, 649, 144, 48, false, false);
        if (review.index() + 1 < count) c.button("career_review_next", "下一项", 249, 649, 144, 48, false, false);
    }

    static String shelfProgress(int completed) {
        return completed >= 100 ? "已达百篇，累计上架 " + completed + " 篇"
                : "已上架 " + completed + " 篇，还差 " + (100 - completed) + " 篇";
    }

    private static void metric(StudioCanvas c, int x, String label, String value) {
        c.text(label, x, 230, 17, FOIL);
        c.title(value, x, 270, value.length() > 7 ? 21 : 29, PAPER);
    }

    private static String condition(Achievement award) {
        return switch (award) {
            case FIRST_PAPER -> "第一篇论文完成流程并上架";
            case GOLD_CARD -> "抽到经审核的 A 级黄金卡";
            case LOCAL_PROOFS -> "全篇通过 Lean 与本机 Comparator";
            case ACCEPTED -> "核实期刊的正式录用决定";
            case ZONE_ONE -> "正式发表并核实当年一区依据";
            case HUNDRED_PAPERS -> "首次上架达到 100 篇";
        };
    }

    private static void emblem(Graphics2D parent, int x, int y, Achievement award, boolean unlocked) {
        Graphics2D g = (Graphics2D) parent.create();
        try {
            g.translate(x, y);
            g.setColor(unlocked ? INK : new Color(0xEBE1C8));
            g.fillOval(-29, -29, 58, 58);
            g.setColor(unlocked ? GOLD : RULE);
            g.drawOval(-30, -30, 60, 60);
            g.setColor(unlocked ? FOIL : new Color(0x7D745C));
            g.drawOval(-25, -25, 50, 50);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (award) {
                case FIRST_PAPER -> {
                    g.drawPolygon(new int[]{-14, 0, 14, 14, 0, -14}, new int[]{-10, -7, -10, 8, 11, 8}, 6);
                    g.drawLine(0, -7, 0, 11);
                }
                case GOLD_CARD -> {
                    g.drawRoundRect(-10, -14, 20, 28, 4, 4);
                    g.drawPolygon(new int[]{0, 5, 0, -5}, new int[]{-8, 0, 8, 0}, 4);
                }
                case LOCAL_PROOFS -> {
                    g.drawOval(-16, -10, 20, 20);
                    g.drawOval(-4, -10, 20, 20);
                }
                case ACCEPTED -> {
                    g.drawRoundRect(-14, -10, 28, 20, 4, 4);
                    g.drawPolyline(new int[]{-13, 0, 13}, new int[]{-8, 2, -8}, 3);
                }
                case ZONE_ONE -> {
                    g.drawOval(-10, -15, 20, 20);
                    g.drawPolyline(new int[]{-7, -8, 0, 8, 7}, new int[]{3, 14, 9, 14, 3}, 5);
                    g.drawLine(-3, -7, 0, -10);
                    g.drawLine(0, -10, 0, 0);
                }
                case HUNDRED_PAPERS -> {
                    for (int i = 0; i < 3; i++) {
                        g.drawRoundRect(-12 + i * 8, -12, 7, 24, 3, 3);
                        g.drawLine(-10 + i * 8, 6, -7 + i * 8, 6);
                    }
                }
            }
        } finally {
            g.dispose();
        }
    }
}
