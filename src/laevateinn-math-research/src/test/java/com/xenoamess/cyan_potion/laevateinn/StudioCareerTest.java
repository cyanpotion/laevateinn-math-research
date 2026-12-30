package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCareerTest {
    private static final List<String> TABS = List.of("career_basics", "career_research", "career_results");
    @TempDir Path root;

    @Test void resubmissionsAndPublicationDoNotInflateTheDecisionRateOrResetTheFirstDecisionClock()
            throws IOException {
        var room = new Notebook(root, root);
        var page = new StudioCareer(root);
        var ledger = new SubmissionLedger(root);
        Instant now = Instant.parse("2025-11-01T00:00:00Z");
        assertTrue(StudioCareer.decisions(ledger.timelines(), now).rate().contains("暂无数据"));
        register("study", "投稿", "期刊=First", "版本=1", "时间=2025-05-01T08:00+08:00");
        register("study", "拒稿", "时间=2025-05-03T00:00Z", "依据=desk decision", "已核对=是");
        register("study", "投稿", "期刊=Next", "版本=1", "时间=2025-06-01T00:00Z");
        register("study", "大修", "时间=2025-06-06T00:00Z", "依据=check arguments", "已核对=是");
        register("study", "修回", "版本=2");
        register("study", "小修");
        register("study", "修回", "版本=3");
        register("study", "录用", "时间=2025-08-12T00:00Z", "依据=acceptance", "已核对=是");
        register("study", "发表", "依据=journal", "已核对=是", "文章页=https://example.invalid/study");
        page.refresh(room);
        int[] first = paint(page);
        register("waiting", "投稿", "期刊=Next", "版本=1");
        register("waiting", "申请撤回");
        register("ended", "投稿", "期刊=Next", "版本=2");
        register("ended", "确认撤回", "依据=withdrawal", "已核对=是");
        register("intent", "计划", "期刊=Next", "版本=3");
        register("unknown", "投稿", "期刊=First", "版本=1");
        register("unknown", "录用");
        var result = StudioCareer.decisions(ledger.timelines(), now);
        assertTrue(result.rate().contains("1/2（50%）"), result.rate());
        assertTrue(result.rate().contains("待审 1    撤回 1    待核 1"));
        assertEquals("首次决定平均 3.5 天  ·  2 次，缺 1 次", result.elapsed());
        assertArrayEquals(first, paint(page));
        page.refresh(room, () -> now);
        var changed = paint(page);
        assertFalse(Arrays.equals(first, changed));
        assertEquals(result, page.journal().decisions());
        register("study", "拒稿", "期刊=First", "更正序号=1.2", "原因=需重查拒稿信");
        var corrected = StudioCareer.decisions(ledger.timelines(), now);
        assertTrue(corrected.rate().contains("1/1（100%）"));
        assertEquals("首次决定平均 5 天  ·  1 次，缺 2 次", corrected.elapsed());
    }

    @Test void correctingTheSubmissionDateHidesPrematureStatistics() throws IOException {
        var page = new StudioCareer(root);
        var room = new Notebook(root, root);
        var ledger = new SubmissionLedger(root);
        page.refresh(room);
        var empty = paint(page);
        register("study", "投稿", "期刊=First", "版本=1", "时间=2025-04-01T08:00+08:00");
        register("study", "录用", "依据=decision", "已核对=是");
        register("study", "发表");
        page.refresh(room);
        var registered = paint(page);
        assertFalse(Arrays.equals(empty, registered));

        register("study", "投稿", "版本=1", "更正序号=1.1", "原因=更正日期", "时间=2098-04-01T08:00+08:00");
        page.refresh(room);
        var before = Instant.parse("2098-03-31T23:59:59Z");
        var hidden = StudioCareer.decisions(ledger.timelines(), before);
        assertTrue(hidden.rate().contains("暂无数据"), hidden.rate());
        assertArrayEquals(empty, paint(page));
        assertTrue(StudioCareer.decisions(ledger.timelines(), before.plusSeconds(1)).rate().contains("1/1（100%）"));

        register("study", "投稿", "版本=1", "更正序号=1.1", "原因=复核原始日期", "时间=2025-04-01T08:00+08:00");
        page.refresh(room);
        assertArrayEquals(registered, paint(page));
    }

    @Test void laterDecisionsAndWithdrawalsLeaveSentManuscriptsPendingUntilEffective() throws IOException {
        register("first", "投稿", "期刊=First", "版本=1", "时间=2025-04-01T00:00Z");
        register("first", "拒稿", "依据=rejected", "已核对=是", "时间=2025-04-10T00:00Z");
        register("first", "投稿", "期刊=Transfer", "版本=1");
        register("first", "录用", "依据=transferred", "已核对=是");
        register("second", "投稿", "期刊=Second", "版本=1");
        register("second", "确认撤回", "依据=withdrawn", "已核对=是", "时间=2025-04-10T00:00Z");
        var timelines = new SubmissionLedger(root).timelines();
        var at = Instant.parse("2025-04-10T00:00:00Z");
        var before = StudioCareer.decisions(timelines, at.minusSeconds(1));
        assertTrue(before.rate().contains("待审 2    撤回 0    待核 0"), before.rate());
        assertTrue(before.elapsed().contains("0 次，缺 0 次"), before.elapsed());
        assertTrue(before.rate().contains("暂无数据"), before.rate());
        var after = StudioCareer.decisions(timelines, at);
        assertTrue(after.rate().contains("待审 0    撤回 1    待核 0"), after.rate());
        assertTrue(after.elapsed().contains("9 天"), after.elapsed());
        assertTrue(after.rate().contains("1/2（50%）"), after.rate());
    }

    @Test void hundredPaperProgressUsesDistinctCompletionsEvenAboveTheThreshold() {
        assertEquals("已上架 0 篇，还差 100 篇", StudioCareer.shelfProgress(0));
        assertEquals("已上架 99 篇，还差 1 篇", StudioCareer.shelfProgress(99));
        assertEquals("已达百篇，累计上架 100 篇", StudioCareer.shelfProgress(100));
        assertEquals("已达百篇，累计上架 118 篇", StudioCareer.shelfProgress(118));
    }

    @Test void firstRecordsUseLocalMinutesAndIdentifyBackfilledAchievements() {
        var instant = Instant.parse("2025-12-31T16:05:49Z");
        var zone = ZoneId.of("Asia/Shanghai");
        assertEquals("首次记录  2026-01-01 00:05", StudioCareer.firstRecord(instant, false, zone));
        assertEquals("补登  2026-01-01 00:05", StudioCareer.firstRecord(instant, true, zone));
        assertEquals("首次记录时间未知", StudioCareer.firstRecord(null, false, zone));
        assertTrue(StudioCareer.firstRecord(Instant.MAX, true, zone).contains("超出"));
    }

    @Test void onlyRefreshReadsTheProfileAndUpdatesJournalCounts() throws IOException {
        var profile = root.resolve("profile");
        var page = new StudioCareer(profile);
        var pending = paint(page);
        assertFalse(Files.exists(profile));
        var notebook = new Notebook(root, profile);
        page.refresh(notebook);
        var empty = paint(page);
        assertFalse(Arrays.equals(pending, empty));

        var submission = new SubmissionLedger(profile);
        UUID id = UUID.randomUUID();
        var sent = new SubmissionLedger.Event(UUID.randomUUID(), SubmissionLedger.Type.SUBMITTED, null,
                new SubmissionLedger.Delivery(1, "", ""), null, null, null);
        submission.open(new SubmissionLedger.Registration(id, "p", "Test journal", "Article"), sent);
        var accepted = SubmissionLedger.Event.decision(UUID.randomUUID(), SubmissionLedger.Type.ACCEPTED, null,
                new SubmissionLedger.Evidence("local receipt", true));
        submission.record(id, accepted);
        assertArrayEquals(empty, paint(page));
        page.refresh(notebook);
        var registered = paint(page);
        assertFalse(Arrays.equals(empty, registered));
        assertEquals(1, page.journal().accepted());
        assertEquals("0 / 6", StudioCareer.count(page.visibleBadges()));

        Files.writeString(profile.resolve("submissions/ledger.json"), "broken");
        assertArrayEquals(registered, paint(page));
        assertThrows(IOException.class, () -> page.refresh(notebook));
        assertNull(page.journal());
        assertArrayEquals(pending, paint(page));
    }

    @Test void explicitSkipsUpdateAffectionShelfAndFirstAchievementOnlyOnce() throws IOException {
        var page = new StudioCareer(root);
        var notebook = new Notebook(root, root);
        var card = notebook.topics().add("Test", "Open question");
        String id = notebook.start(card.id(), "", 10).id();
        page.refresh(notebook);
        page.selectTab("career_results");
        var started = paint(page);
        assertTrue(page.visibleBadges().stream().noneMatch(StudioCareer.Badge::unlocked));
        shelveBySkipping(notebook, id);
        assertArrayEquals(started, paint(page));
        page.refresh(notebook);
        var finished = paint(page);
        assertFalse(Arrays.equals(started, finished));
        assertEquals(1, page.completed());
        assertEquals(1, page.affection());
        var earned = page.visibleBadges().stream().filter(StudioCareer.Badge::unlocked).toList();
        assertEquals(Achievement.FIRST_PAPER, earned.getFirst().award());
        assertTrue(earned.getFirst().detail().matches("(首次记录|补登)  \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"));
        assertEquals("1 / 6", StudioCareer.count(page.visibleBadges()));
        page.refresh(notebook);
        assertArrayEquals(finished, paint(page));
    }

    private static void shelveBySkipping(Notebook notebook, String id) throws IOException {
        var run = notebook.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            for (int i = 0; i < run.limit(); i++) {
                run = run.dispatch("v1", "rules");
                run = run.finish(run.pending().id(), StepReport.unverified("v1", "Open"));
            }
            run = LegacySkip.skip(run);
        }
        notebook.saveRun(id, run);
    }

    @Test void journalCorrectionsOnlyAffectPlayerStatistics() throws IOException {
        var notebook = new Notebook(root, root);
        var card = notebook.topics().add("A test topic", "A test question");
        String paper = notebook.start(card.id(), "stable", 10).id();
        notebook.saveDraft(paper, "Test manuscript", "The local edition.");
        shelveBySkipping(notebook, paper);
        var page = new StudioCareer(root);
        page.refresh(notebook);
        var before = allBadges(page);
        var firstPaper = paint(page);

        register(paper, "投稿", "期刊=Test Journal", "版本=1");
        register(paper, "录用", "依据=private decision");
        register(paper, "发表", "依据=private publication");
        page.refresh(notebook);
        assertJournal(page, 0, 0, 0, before);
        var pending = paint(page);
        assertFalse(Arrays.equals(firstPaper, pending));

        register(paper, "录用", "更正序号=1.2", "原因=核对决定", "依据=private decision", "已核对=是");
        page.refresh(notebook);
        assertJournal(page, 1, 0, 0, before);
        var accepted = paint(page);
        assertFalse(Arrays.equals(pending, accepted));

        registerArticle(paper, "2024", "是");
        page.refresh(notebook);
        assertJournal(page, 1, 1, 0, before);
        var published = paint(page);
        assertFalse(Arrays.equals(accepted, published));
        registerArticle(paper, "2025", "否");
        page.refresh(notebook);
        assertJournal(page, 1, 1, 0, before);
        assertArrayEquals(published, paint(page));

        registerArticle(paper, "2025", "是");
        var reopened = new StudioCareer(root);
        reopened.refresh(notebook);
        assertJournal(reopened, 1, 1, 1, before);
        assertFalse(Arrays.equals(published, paint(reopened)));

        register(paper, "录用", "更正序号=1.2", "原因=决定证据撤销");
        reopened.refresh(notebook);
        assertJournal(reopened, 0, 1, 1, before);
        register(paper, "发表", "更正序号=1.3", "原因=发表证据撤销");
        reopened.refresh(notebook);
        assertJournal(reopened, 0, 0, 0, before);
        assertArrayEquals(pending, paint(reopened));
    }

    private static List<StudioCareer.Badge> allBadges(StudioCareer page) {
        var all = new ArrayList<StudioCareer.Badge>();
        for (var id : TABS) {
            page.selectTab(id);
            all.addAll(page.visibleBadges());
        }
        return List.copyOf(all);
    }

    private static void assertJournal(StudioCareer page, int accepted, int published, int zoneOne,
                                      List<StudioCareer.Badge> badges) {
        var journal = page.journal();
        assertEquals(accepted, journal.accepted());
        assertEquals(published, journal.published());
        assertEquals(zoneOne, journal.zoneOne());
        assertEquals(1, page.affection());
        assertEquals(badges, allBadges(page));
    }

    @Test void threeClickableTabsShowAllConditionsWithoutReadingTheProfileAgain() throws IOException {
        var page = new StudioCareer(root);
        page.refresh(new Notebook(root, root));
        var basics = paint(page);
        assertEquals(Achievement.MANUAL_TOPIC, page.visibleBadges().getFirst().award());
        var badges = allBadges(page);
        assertEquals(List.of(Achievement.values()), badges.stream().map(StudioCareer.Badge::award).toList());
        assertEquals("0 / 18", StudioCareer.count(badges));
        for (var badge : badges) {
            assertFalse(badge.unlocked());
            assertFalse(badge.detail().isBlank());
            assertEquals(badge.award().condition(), badge.detail());
        }
        Files.createDirectories(root.resolve("submissions"));
        Files.writeString(root.resolve("submissions/ledger.json"), "broken");
        var previous = basics;
        for (var id : List.of("career_research", "career_results", "career_basics")) {
            page.selectTab(id);
            int start = TABS.indexOf(id) * 6;
            assertEquals(badges.subList(start, start + 6), page.visibleBadges());
            var current = paint(page);
            assertFalse(Arrays.equals(previous, current));
            previous = current;
        }
        assertArrayEquals(basics, previous);
        assertThrows(IllegalArgumentException.class, () -> page.selectTab("career_refresh"));
        assertThrows(IOException.class, () -> page.refresh(new Notebook(root, root)));
    }

    private void registerArticle(String paper, String year, String checked) throws IOException {
        register(paper, "发表", "更正序号=1.3", "原因=复查文章与分区", "时间=2025-06-01T10:00+08:00",
                "依据=private publication", "已核对=是", "文章页=https://example.invalid/article", "年份=" + year,
                "分区体系=Test", "学科=Math", "分区=1", "分区依据=private ranking", "分区已核对=" + checked);
    }

    private void register(String paper, String action, String... values) throws IOException {
        String form = StudioSubmissions.template(root, paper).replace("\n事件=", "\n事件=" + action);
        for (String value : values) {
            String key = "\n" + value.substring(0, value.indexOf('=') + 1);
            int start = form.indexOf(key);
            assertTrue(start >= 0);
            form = form.substring(0, start) + "\n" + value + form.substring(form.indexOf('\n', start + 1));
        }
        String result = StudioSubmissions.record(root, paper, form);
        assertTrue(result.startsWith("已在本机登记"), result);
    }

    private static int[] paint(StudioCareer page) throws IOException {
        var canvas = new StudioCanvas();
        BufferedImage image = canvas.frame;
        canvas.g = image.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            page.paint(canvas);
        } finally {
            canvas.g.dispose();
        }
        var panel = new Rectangle(58, 115, 808, 599);
        assertEquals(4, canvas.controls.size());
        assertNotNull(canvas.find("career_refresh"));
        for (String id : TABS) assertNotNull(canvas.find(id));
        for (var button : canvas.controls) {
            assertFalse(button.nativeOnly());
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
            assertTrue(panel.contains(button.x(), button.y(), button.w(), button.h()));
        }
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        for (int i = 0; i < pixels.length; i++) {
            if (pixels[i] != 0) assertTrue(panel.contains(i % image.getWidth(), i / image.getWidth()));
        }
        return pixels;
    }
}
