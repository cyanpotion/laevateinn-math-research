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
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Painting uses a single, redacted snapshot. Only explicit actions read or confirm a comparison. */
final class StudioCareer {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x925C1B);
    private static final Color FOIL = new Color(0xFFDC90);
    private static final Color PAPER = new Color(0xFFF7E2);
    private static final Color RULE = new Color(0xCFBC94);
    private static final Color MUTED = new Color(0x58685D);
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);
    private static final List<Achievement> AWARDS = List.of(Achievement.values());
    private static final int PER_TAB = 6;
    private enum Tab {
        BASICS("career_basics", "起步"), RESEARCH("career_research", "研究"), RESULTS("career_results", "成果");

        final String id, title;
        Tab(String id, String title) {
            this.id = id;
            this.title = title;
        }

        List<Badge> badges(List<Badge> all) {
            int start = ordinal() * PER_TAB;
            return all.subList(start, start + PER_TAB);
        }
    }

    record Badge(Achievement award, boolean unlocked, String detail) {}
    record Journal(int accepted, int published, int zoneOne, Decisions decisions) {}
    private record View(String affection, int milestone, int completed, long skipped, List<Badge> badges,
                        int unreadable, Journal journal, List<FailureReviews.Pending> reviews) {}
    private static final List<Badge> EMPTY = AWARDS.stream().map(a -> new Badge(a, false, a.condition())).toList();

    private final Career career;
    private volatile View view;
    private StudioCareerReview review;
    private Tab tab = Tab.BASICS;

    StudioCareer(Path profile) {
        career = new Career(profile);
    }

    void observe(Notebook notebook) {
        career.observe(notebook);
    }

    void refresh(Notebook notebook) throws IOException {
        refresh(notebook, InstantSource.system());
    }

    void refresh(Notebook notebook, InstantSource journalClock) throws IOException {
        review = null;
        try {
            var snapshot = career.snapshot(notebook, journalClock);
            var summary = snapshot.summary();
            var journal = new Journal(summary.accepted().size(), summary.published().size(),
                    summary.zoneOne().size(), decisions(snapshot.submitted()));
            var unlocked = summary.achievements();
            var zone = ZoneId.systemDefault();
            var badges = AWARDS.stream().map(award -> unlocked.contains(award)
                    ? new Badge(award, true, firstRecord(summary.unlockedAt().get(award),
                            summary.backfilled().contains(award), zone))
                    : new Badge(award, false, award.condition())).toList();
            view = new View(BigDecimal.valueOf(summary.affection()).stripTrailingZeros().toPlainString(),
                    summary.milestone(), summary.completed(), summary.skipped(), badges,
                    summary.unreadable().size(), journal, snapshot.pendingReviews());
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
                if (!review.canConfirm()) throw new IllegalStateException();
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
        review = StudioCareerReview.open(career, notebook, view.reviews().get(index), index);
    }

    void selectTab(String id) {
        if (review != null) throw new IllegalStateException();
        for (var candidate : Tab.values()) {
            if (candidate.id.equals(id)) {
                tab = candidate;
                return;
            }
        }
        throw new IllegalArgumentException("未知的成就页");
    }

    static String firstRecord(Instant instant, boolean backfilled, ZoneId zone) {
        if (instant == null) return "首次记录时间未知";
        String prefix = backfilled ? "补登  " : "首次记录  ";
        try {
            return prefix + MINUTE.format(instant.atZone(zone));
        } catch (DateTimeException outOfRange) {
            return prefix + "时间超出显示范围";
        }
    }

    List<Badge> visibleBadges() {
        var current = view;
        return tab.badges(current == null ? EMPTY : current.badges);
    }

    Journal journal() {
        var current = view;
        return current == null ? null : current.journal;
    }

    // A first decision can be a request for revision. Only a terminal decision affects the acceptance rate.
    record Decisions(String rate, String elapsed, String fraction, int pending, int withdrawn, int unknown,
                     String days, int samples, int missing) {}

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
        return new Decisions("按投稿次数  ·  录用率 " + fraction + "    待审 " + pending + "    撤回 " + withdrawn
                + "    待核 " + unknown, "首次决定平均 " + days + "  ·  " + samples + " 次，缺 " + missing + " 次",
                fraction, pending, withdrawn, unknown, days, samples, missing);
    }

    private static String rounded(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    void decorate(java.awt.Graphics2D g) {
        View snapshot = view;
        if (snapshot != null) {
            var journal = snapshot.journal;
            StudioDecorations.paint(g, snapshot.completed(), journal.accepted, journal.published, journal.zoneOne);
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
            review.paint(c, current.reviews().size());
            return;
        }
        c.title(c.tr("ui.career.career"), 86, 157, 34, INK);
        c.text(c.tr("ui.career.localProfileLocalTime"), 246, 154, 17, GOLD);
        if (current != null && !current.reviews.isEmpty()) {
            c.button("career_review", c.tr("ui.career.failureAnalysis") + current.reviews.size(), 502, 121, 167, 44, true, false);
        }
        c.button("career_refresh", c.tr("ui.career.refreshTheFileInformation"), 687, 121, 147, 44, true, false);

        var g = c.g;
        g.setPaint(new GradientPaint(87, 179, new Color(0x265A4F), 834, 265, INK));
        g.fillRoundRect(87, 179, 747, 86, 16, 16);
        g.setColor(new Color(0xB69B62));
        g.drawRoundRect(92, 184, 737, 76, 12, 12);
        for (int i = 1; i <= 3; i++) g.drawLine(87 + i * 187, 198, 87 + i * 187, 246);
        String affection = current != null && current.milestone > 0 ? c.tr("ui.career.affinity") + current.milestone : c.tr("ui.career.affinity2");
        metric(c, 114, affection, current == null ? "—" : current.affection);
        metric(c, 301, c.tr("ui.career.papersShelved"), current == null ? "—" : current.completed + c.tr("caption.career.papers"));
        metric(c, 488, c.tr("ui.career.withSkips"), current == null ? "—" : current.skipped + c.tr("caption.career.papers"));
        metric(c, 675, c.tr("ui.career.unlocked"), current == null ? "—" : count(current.badges));

        var all = current == null ? EMPTY : current.badges;
        for (var group : Tab.values()) {
            String label = c.caption(group.title) + (current == null ? "" : "    " + count(group.badges(all)));
            c.button(group.id, label, 87 + 253 * group.ordinal(), 278, 241, 42, group == tab, false);
        }
        g.setColor(RULE);
        g.drawLine(460, 340, 460, 586);
        for (int y : new int[]{417, 509, 601}) g.drawLine(87, y, 834, y);
        var visible = tab.badges(all);
        for (int i = 0; i < visible.size(); i++) {
            int x = i % 2 == 0 ? 87 : 478;
            badge(c, x, 371 + i / 2 * 92, visible.get(i), current);
        }
        if (current == null) {
            c.text(c.tr("ui.career.afterRefreshingTheFilesYou"), 88, 648, 18, GOLD);
            return;
        }

        var journal = current.journal;
        c.text(c.tr("ui.career.playersCanRegisterThisDoes"), 88, 629, 17, GOLD);
        c.lines(c.tr("ui.career.accepted") + journal.accepted + c.tr("ui.career.chapterOfficialPublication")
                + journal.published + c.tr("ui.career.chapterOneOfTheRegions") + journal.zoneOne + c.tr("caption.career.papers"),
                307, 629, 527, 17, 1, INK);
        var d = journal.decisions;
        String rate = c.format("career.rate", "fraction", c.caption(d.fraction), "pending", d.pending,
                "withdrawn", d.withdrawn, "unknown", d.unknown);
        String elapsed = c.format("career.elapsed", "days", c.caption(d.days).replace(" 天", c.tr("career.days")),
                "samples", d.samples, "missing", d.missing);
        c.lines(rate, 88, 655, 745, 17, 1, INK);
        c.lines(elapsed, 88, 680, 745, 16, 1, MUTED);
        String note = current.unreadable > 0 ? c.tr("ui.career.thereIs") + current.unreadable + c.tr("ui.career.thePaperCannotBeRead")
                : c.tr("ui.career.eachPaperGetsAnAdditional");
        c.lines(note, 88, 705, 745, 16, 1, current.unreadable > 0 ? GOLD : MUTED);
    }

    static String count(List<Badge> badges) {
        return badges.stream().filter(Badge::unlocked).count() + " / " + badges.size();
    }

    static String shelfProgress(int completed) {
        return completed >= 100 ? "已达百篇，累计上架 " + completed + " 篇" : remaining(completed, 100);
    }

    private static String remaining(int completed, int goal) {
        return "已上架 " + completed + " 篇，还差 " + Math.max(0, goal - completed) + " 篇";
    }

    private static void metric(StudioCanvas c, int x, String label, String value) {
        c.text(label, x, 211, 17, FOIL);
        c.title(value, x, 245, value.length() > 7 ? 21 : 28, PAPER);
    }

    private static void badge(StudioCanvas c, int x, int y, Badge badge, View current) {
        emblem(c.g, x + 31, y, badge.award, badge.unlocked);
        String status = current == null ? c.tr("ui.career.toBeRefreshedLater") : badge.unlocked ? c.tr("ui.career.unlockedNow") : c.tr("ui.career.notUnlockedYet");
        c.title(c.caption(badge.award.label()), x + 75, y - 10, 22, INK);
        c.text(status, x + 297, y - 11, 16, badge.unlocked ? GOLD : MUTED);
        int goal = switch (badge.award) {
            case TEN_PAPERS -> 10;
            case HUNDRED_PAPERS -> 100;
            default -> 0;
        };
        boolean progress = goal > 0 && current != null && !badge.unlocked;
        int size = 17;
        while (size > 14 && c.width(c.caption(badge.detail), size) > 275) size--;
        boolean wrap = c.width(c.caption(badge.detail), size) > 275;
        c.lines(c.caption(badge.detail), x + 75, y + (progress || wrap ? 11 : 18), 281, size, 2, MUTED);
        if (progress && !wrap) {
            String label = goal == 100 ? shelfProgress(current.completed) : remaining(current.completed, goal);
            int width = 268 - c.width(label, 14);
            c.g.setColor(new Color(0xDBCEAD));
            c.g.fillRoundRect(x + 75, y + 25, width, 5, 5, 5);
            c.g.setColor(GOLD);
            c.g.fillRoundRect(x + 75, y + 25, width * Math.min(current.completed, goal) / goal, 5, 5, 5);
            c.text(label, x + 86 + width, y + 33, 14, GOLD);
        }
    }

    private static void emblem(Graphics2D parent, int x, int y, Achievement award, boolean unlocked) {
        Graphics2D g = (Graphics2D) parent.create();
        try {
            g.translate(x, y);
            g.setColor(new Color(70, 44, 12, 46));
            g.fillOval(-30, -28, 61, 61);
            g.setPaint(unlocked ? new GradientPaint(-20, -22, PAPER, 18, 25, GOLD)
                    : new GradientPaint(-20, -22, PAPER, 18, 25, RULE));
            g.fillOval(-30, -30, 60, 60);
            g.setColor(unlocked ? GOLD : RULE);
            g.drawOval(-30, -30, 60, 60);
            g.setPaint(unlocked ? new GradientPaint(-14, -20, new Color(0x387569), 14, 24, INK)
                    : new GradientPaint(-15, -20, PAPER, 14, 23, new Color(0xEBE1C8)));
            g.fillOval(-27, -27, 54, 54);
            g.setColor(unlocked ? FOIL : new Color(0x827352));
            g.drawOval(-24, -24, 48, 48);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            symbol(g, award);
        } finally {
            g.dispose();
        }
    }

    private static void symbol(Graphics2D g, Achievement award) {
        switch (award) {
            case MANUAL_TOPIC -> {
                g.drawPolygon(new int[]{-14, -11, 8, 14, -5}, new int[]{14, 5, -14, -8, 11}, 5);
                g.drawLine(4, -10, 10, -4);
                g.drawLine(0, 14, 14, 14);
            }
            case FIRST_DRAW, GOLD_CARD -> {
                if (award == Achievement.FIRST_DRAW) {
                    g.drawPolyline(new int[]{-14, -14, 4}, new int[]{8, -15, -15}, 3);
                    g.translate(2, 2);
                }
                g.drawRoundRect(-10, -14, 20, 28, 4, 4);
                if (award == Achievement.GOLD_CARD) {
                    g.fillPolygon(new int[]{0, 2, 7, 2, 0, -2, -7, -2}, new int[]{-10, -2, 0, 2, 10, 2, 0, -2}, 8);
                } else g.drawPolygon(new int[]{0, 5, 0, -5}, new int[]{-8, 0, 8, 0}, 4);
            }
            case FIRST_PROJECT -> {
                g.drawPolygon(new int[]{-15, -4, 0, 15, 15, -15}, new int[]{-11, -11, -7, -7, 11, 11}, 6);
                g.drawLine(-15, -3, 15, -3);
                g.drawLine(-4, 4, 4, 4);
                g.drawLine(0, 0, 0, 8);
            }
            case FIRST_DRAFT -> {
                g.drawPolygon(new int[]{-11, 3, 11, 11, -11}, new int[]{-14, -14, -6, 14, 14}, 5);
                g.drawPolyline(new int[]{3, 3, 11}, new int[]{-14, -6, -6}, 3);
                for (int y = -1; y <= 9; y += 5) g.drawLine(-6, y, y == 9 ? 1 : 6, y);
            }
            case THIRD_EDITION -> {
                g.drawPolyline(new int[]{-14, -14, 6}, new int[]{7, -15, -15}, 3);
                g.drawPolyline(new int[]{-10, -10, 10}, new int[]{11, -11, -11}, 3);
                g.drawRoundRect(-6, -7, 20, 22, 3, 3);
                for (int x = 0; x <= 8; x += 4) g.drawLine(x, 0, x, 8);
            }
            case OPENING -> {
                g.drawArc(-9, -8, 18, 18, 0, 180);
                g.drawLine(-16, 1, 16, 1);
                g.drawLine(-11, 7, 11, 7);
                g.drawLine(-5, 12, 5, 12);
                g.drawLine(0, -13, 0, -17);
                for (int side : new int[]{-1, 1}) g.drawLine(10 * side, -9, 13 * side, -12);
            }
            case JOURNAL_PLAN -> {
                g.drawOval(-15, -12, 27, 27);
                g.drawOval(-9, -6, 15, 15);
                g.drawLine(-2, 2, 14, -14);
                g.drawPolyline(new int[]{7, 14, 14}, new int[]{-14, -14, -7}, 3);
            }
            case REVISION -> {
                g.drawArc(-14, -14, 28, 28, 20, 145);
                g.drawArc(-14, -14, 28, 28, 200, 145);
                g.drawPolyline(new int[]{-15, -14, -7}, new int[]{-11, -3, -6}, 3);
                g.drawPolyline(new int[]{15, 14, 7}, new int[]{11, 3, 6}, 3);
            }
            case LOCAL_PROOFS -> {
                g.drawOval(-16, -10, 20, 20);
                g.drawOval(-4, -10, 20, 20);
            }
            case PEER_REVIEW -> {
                for (int x : new int[]{-8, 8}) {
                    g.drawOval(x - 5, -12, 10, 10);
                    g.drawArc(x - 7, 2, 14, 16, 0, 180);
                }
            }
            case CITATIONS -> {
                for (int x : new int[]{-13, 3}) {
                    g.drawRoundRect(x, -11, 10, 11, 3, 3);
                    g.drawArc(x - 6, -11, 16, 22, -85, 85);
                }
            }
            case STEERING -> {
                g.drawOval(-15, -15, 30, 30);
                g.drawPolygon(new int[]{-9, -4, 9, 4}, new int[]{9, -4, -9, 4}, 4);
                g.fillPolygon(new int[]{-4, 9, 4}, new int[]{-4, -9, 4}, 3);
            }
            case LESSON -> {
                g.drawArc(-10, -14, 20, 20, -60, 300);
                g.drawPolyline(new int[]{-5, -5, 5, 5}, new int[]{5, 10, 10, 5}, 4);
                g.drawLine(-3, 15, 3, 15);
                g.drawPolyline(new int[]{-4, 0, 4}, new int[]{-4, 0, -4}, 3);
                g.drawLine(0, 0, 0, 9);
            }
            case FIRST_PAPER -> {
                g.drawPolygon(new int[]{-14, 0, 14, 14, 0, -14}, new int[]{-10, -7, -10, 8, 11, 8}, 6);
                g.drawLine(0, -7, 0, 11);
            }
            case NO_SKIPS -> {
                g.drawPolygon(new int[]{-13, 0, 13, 11, 0, -11}, new int[]{-10, -15, -10, 6, 16, 6}, 6);
                g.drawPolyline(new int[]{-6, -2, 6}, new int[]{0, 4, -5}, 3);
            }
            case TEN_PAPERS -> {
                for (int i = 0; i < 3; i++) g.drawRoundRect(i == 1 ? -14 : -10, -12 + i * 8, 24, 7, 4, 4);
            }
            case HUNDRED_PAPERS -> {
                for (int i = 0; i < 3; i++) {
                    g.drawRoundRect(-12 + i * 8, -12, 7, 24, 3, 3);
                    g.drawLine(-10 + i * 8, 6, -7 + i * 8, 6);
                }
            }
        }
    }
}
