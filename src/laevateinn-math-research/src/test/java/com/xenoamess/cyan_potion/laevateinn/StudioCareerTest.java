package com.xenoamess.cyan_potion.laevateinn;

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
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCareerTest {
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
        page.refresh(room);
        var changed = paint(page);
        assertFalse(Arrays.equals(first, 665 * 1440, 686 * 1440, changed, 665 * 1440, 686 * 1440));
        register("study", "拒稿", "期刊=First", "更正序号=1.2", "原因=需重查拒稿信");
        var corrected = StudioCareer.decisions(ledger.timelines(), now);
        assertTrue(corrected.rate().contains("1/1（100%）"));
        assertEquals("首次决定平均 5 天  ·  1 次，缺 2 次", corrected.elapsed());
    }

    @Test void correctingTheSubmissionDateRemovesPrematureAwardsRatesAndEvidenceRequests() throws IOException {
        var page = new StudioCareer(root);
        var room = new Notebook(root, root);
        var ledger = new SubmissionLedger(root);
        page.refresh(room);
        var empty = paint(page);
        register("study", "投稿", "期刊=First", "版本=1", "时间=2025-04-01T08:00+08:00");
        register("study", "录用", "依据=decision", "已核对=是");
        register("study", "发表");
        page.refresh(room);
        var awarded = paint(page);
        assertFalse(Arrays.equals(empty, awarded));

        register("study", "投稿", "版本=1", "更正序号=1.1", "原因=更正日期", "时间=2098-04-01T08:00+08:00");
        page.refresh(room);
        var before = Instant.parse("2098-03-31T23:59:59Z");
        var hidden = StudioCareer.decisions(ledger.timelines(), before);
        assertTrue(hidden.rate().contains("暂无数据"), hidden.rate());
        assertArrayEquals(empty, paint(page));
        assertTrue(StudioCareer.decisions(ledger.timelines(), before.plusSeconds(1)).rate().contains("1/1（100%）"));

        register("study", "投稿", "版本=1", "更正序号=1.1", "原因=复核原始日期", "时间=2025-04-01T08:00+08:00");
        page.refresh(room);
        assertArrayEquals(awarded, paint(page));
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

    @Test void onlyRefreshReadsTheProfileAndUpdatesTheBadges() throws IOException {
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
        var unlocked = paint(page);
        assertNotEquals(empty[470 * 1440 + 511], unlocked[470 * 1440 + 511]);

        Files.writeString(profile.resolve("submissions/ledger.json"), "broken");
        assertArrayEquals(unlocked, paint(page));
        assertThrows(IOException.class, () -> page.refresh(notebook));
        assertArrayEquals(pending, paint(page));
    }

    @Test void explicitSkipsUpdateAffectionShelfAndFirstAchievementOnlyOnce() throws IOException {
        var page = new StudioCareer(root);
        var notebook = new Notebook(root, root);
        var card = notebook.topics().add("Test", "Open question");
        String id = notebook.start(card.id(), "", 10).id();
        page.refresh(notebook);
        var started = paint(page);
        shelveBySkipping(notebook, id);
        assertArrayEquals(started, paint(page));
        page.refresh(notebook);
        var finished = paint(page);
        assertNotEquals(started[363 * 1440 + 106], finished[363 * 1440 + 106]);
        for (int left : new int[]{117, 303, 490, 677}) {
            boolean changed = false;
            for (int y = 240; y <= 280; y++) {
                int start = y * 1440 + left;
                changed |= !Arrays.equals(started, start, start + 140, finished, start, start + 140);
            }
            assertTrue(changed);
        }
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

    @Test void checkedJournalUpdatesAndCorrectionsReachTheRenderedShelfWithoutAffectingAffection() throws IOException {
        var notebook = new Notebook(root, root);
        var card = notebook.topics().add("A test topic", "A test question");
        String paper = notebook.start(card.id(), "stable", 10).id();
        notebook.saveDraft(paper, "Test manuscript", "The local edition.");
        shelveBySkipping(notebook, paper);
        var page = new StudioCareer(root);
        page.refresh(notebook);
        var firstPaper = paint(page);

        register(paper, "投稿", "期刊=Test Journal", "版本=1");
        register(paper, "录用", "依据=private decision");
        register(paper, "发表", "依据=private publication");
        page.refresh(notebook);
        var pending = paint(page);
        // The explanatory status changes without adding an award or affecting any count.
        assertTrue(Arrays.equals(firstPaper, 193 * 1440, 295 * 1440, pending, 193 * 1440, 295 * 1440));
        assertFalse(Arrays.equals(firstPaper, 433 * 1440, 472 * 1440, pending, 433 * 1440, 472 * 1440));
        assertFalse(Arrays.equals(firstPaper, 541 * 1440, 579 * 1440, pending, 541 * 1440, 579 * 1440));

        register(paper, "录用", "更正序号=1.2", "原因=核对决定", "依据=private decision", "已核对=是");
        page.refresh(notebook);
        var accepted = paint(page);
        int acceptanceBadge = 470 * 1440 + 511;
        int zoneBadge = 577 * 1440 + 106;
        assertEquals(firstPaper[acceptanceBadge], pending[acceptanceBadge]);
        assertEquals(firstPaper[zoneBadge], pending[zoneBadge]);
        assertNotEquals(firstPaper[acceptanceBadge], accepted[acceptanceBadge]);
        assertEquals(firstPaper[zoneBadge], accepted[zoneBadge]);

        registerArticle(paper, "2024", "是");
        page.refresh(notebook);
        var published = paint(page);
        assertEquals(firstPaper[zoneBadge], published[zoneBadge]);
        // The publication count changes even without a quartile award.
        assertFalse(Arrays.equals(accepted, 640 * 1440, 670 * 1440, published, 640 * 1440, 670 * 1440));
        registerArticle(paper, "2025", "否");
        page.refresh(notebook);
        assertArrayEquals(published, paint(page));

        registerArticle(paper, "2025", "是");
        var reopened = new StudioCareer(root);
        reopened.refresh(notebook);
        var both = paint(reopened);
        assertNotEquals(firstPaper[zoneBadge], both[zoneBadge]);
        assertEquals(accepted[acceptanceBadge], both[acceptanceBadge]);
        for (int y = 193; y < 295; y++) {
            int start = y * 1440 + 87;
            assertTrue(Arrays.equals(firstPaper, start, start + 560, both, start, start + 560));
        }

        register(paper, "录用", "更正序号=1.2", "原因=决定证据撤销");
        reopened.refresh(notebook);
        var articleOnly = paint(reopened);
        assertEquals(firstPaper[acceptanceBadge], articleOnly[acceptanceBadge]);
        assertEquals(both[zoneBadge], articleOnly[zoneBadge]);
        register(paper, "发表", "更正序号=1.3", "原因=发表证据撤销");
        reopened.refresh(notebook);
        assertArrayEquals(pending, paint(reopened));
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
        assertEquals(1, canvas.controls.size());
        var button = canvas.find("career_refresh");
        assertNotNull(button);
        assertFalse(button.nativeOnly());
        assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        var panel = new Rectangle(58, 115, 808, 599);
        assertTrue(panel.contains(button.x(), button.y(), button.w(), button.h()));
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        for (int i = 0; i < pixels.length; i++) {
            if (pixels[i] != 0) assertTrue(panel.contains(i % image.getWidth(), i / image.getWidth()));
        }
        return pixels;
    }
}
