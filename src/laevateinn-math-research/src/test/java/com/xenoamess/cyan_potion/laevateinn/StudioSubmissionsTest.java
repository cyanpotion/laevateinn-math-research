package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class StudioSubmissionsTest {
    @TempDir Path profile;

    private String form(String event) throws IOException {
        return StudioSubmissions.template(profile, "book").replace("\n事件=", "\n事件=" + event);
    }

    private String opening() throws IOException {
        return form("投稿").replace("期刊=", "期刊=测试刊").replace("版本=", "版本=2").replace("稿号=", "稿号=private-id");
    }

    private void save(String form) throws IOException {
        String result = StudioSubmissions.record(profile, "book", form);
        assertTrue(result.startsWith("已在本机登记"), result);
    }

    private void invalid(String form, String field) throws IOException {
        var ledger = new SubmissionLedger(profile);
        var before = ledger.timelines();
        String result = StudioSubmissions.record(profile, "book", form);
        assertTrue(result.startsWith("未登记") && result.contains(field), result);
        assertFalse(result.contains("private-"));
        assertFalse(result.contains("fixture-"));
        assertEquals(before, ledger.timelines());
    }

    @Test void journalNameThatMatchesALabelStaysLiteralWhenTheInterfaceIsEnglish() throws IOException {
        save(opening().replace("测试刊", "猜想簿"));
        var language = new StudioLanguage();
        String original = StudioSubmissions.report(profile, "book");
        assertEquals(original, ReportText.display(language, () -> StudioSubmissions.report(profile, "book")));
        language.texts().setLanguage("en");
        String report = ReportText.display(language, () -> StudioSubmissions.report(profile, "book"));
        assertTrue(report.contains("猜想簿"), report);
        assertFalse(report.contains("Conjectures"), report);
        assertTrue(report.contains("Submitted") && report.contains("v2"), report);
        assertFalse(report.contains("private-id"));
        assertEquals(original, StudioSubmissions.report(profile, "book"));
    }

    @Test void journalAndLocalDeadlinesFollowTheEffectiveRevisionAcrossDaylightSaving() throws Exception {
        var now = Clock.fixed(Instant.parse("2026-03-08T06:30:30Z"), ZoneId.of("Asia/Shanghai"));
        save(opening().replace("事件=投稿", "事件=计划"));
        String plan = StudioSubmissions.report(profile, "book", now);
        assertTrue(plan.contains("计划稿第 2 版"));
        assertFalse(plan.contains("最近投出"));
        save(form("投稿").replace("版本=", "版本=3"));
        save(form("大修"));
        assertTrue(StudioSubmissions.report(profile, "book", now).contains("截止时间未知"));
        save(form("延期").replace("截止=", "截止=2026-03-08T03:30-04:00[America/New_York]"));
        String report = StudioSubmissions.report(profile, "book", now);
        assertTrue(report.contains("最近投出第 3 版"));
        assertTrue(report.contains("返修第 1 轮"));
        assertTrue(report.contains("当前截止时间  2026-03-08T03:30-04:00[America/New_York]"));
        assertTrue(report.contains("本地时间  2026-03-08T15:30+08:00[Asia/Shanghai]"));
        assertTrue(report.contains("距截止 59 分钟"));
        save(form("延期").replace("更正序号=", "更正序号=1.4").replace("原因=", "原因=更正时区")
                .replace("截止=", "截止=2026-03-08T06:31Z"));
        assertTrue(StudioSubmissions.report(profile, "book", now).contains("距截止不足 1 分钟"));
        assertTrue(StudioSubmissions.report(profile, "book", Clock.offset(now, Duration.ofSeconds(30)))
                .contains("已到期"));
        save(form("修回").replace("版本=", "版本=4"));
        var resumed = StudioSubmissions.report(profile, "book", now);
        assertTrue(resumed.contains("最近投出第 4 版"));
        assertTrue(resumed.contains("当次截止 2026-03-08T06:31Z"));
        assertFalse(resumed.contains("距截止") || resumed.contains("当前截止时间"));
        save(form("小修"));
        assertTrue(StudioSubmissions.report(profile, "book", now).contains("返修第 2 轮"));
    }

    @Test void multilingualJournalAndOffsetTimesSurviveCorrection() throws Exception {
        String name = "数学研究 = Théorie · Θεωρία";
        save(opening().replace("测试刊", name).replace("\n时间=", "\n时间=2026-03-13T10:00Z"));
        save(form("小修").replace("Théorie", "The\u0301orie")
                .replace("\n时间=", "\n时间=2026-03-14T00:00+08:00[Asia/Shanghai]")
                .replace("截止=", "截止=2026-03-13T22:00Z"));
        String report = StudioSubmissions.report(profile, "book");
        assertTrue(report.contains(name));
        assertTrue(report.contains("+08:00[Asia/Shanghai]"));
        String correction = form("投稿").replace("版本=", "版本=1")
                .replace("更正序号=", "更正序号=1.1").replace("原因=", "原因=private-note");
        invalid(correction.replace("1.1", "8.2"), "更正序号");
        invalid(correction.replace("1.1", "1.9"), "更正序号");
        invalid(correction.replace("private-note", ""), "原因");
        invalid(correction.replace(name, "private-journal"), "期刊");
        invalid(correction.replace("Article", "private-article"), "稿型");
        invalid(correction.replace("\n时间=", "\n时间=2026-03-13T16:01Z"), "时间");
        save(correction.replace("\n时间=", "\n时间=2026-03-13T16:00Z"));
        assertTrue(StudioSubmissions.report(profile, "book").contains("已更正 1 次"));
    }

    @Test void invalidAndInconsistentZonesAreNeverSilentlyAdjusted() throws Exception {
        for (String time : new String[]{"2026-02-29T10:00Z", "2026-03-12T09:14", "private-date",
                "2026-04-03T12:00+01:00[Asia/Shanghai]", "2026-03-08T02:30-05:00[America/New_York]"}) {
            invalid(opening().replace("\n时间=", "\n时间=" + time), "时间");
        }
        save(opening().replace("\n时间=", "\n时间=2026-03-10T00:00Z"));
        invalid(form("大修").replace("截止=", "截止=2026-03-09T00:00Z"), "截止");
        String revision = form("大修").replace("\n时间=", "\n时间=2026-03-10T08:01+08:00");
        invalid(revision.replace("截止=", "截止=2026-03-10T00:00Z"), "截止");
        invalid(revision.replace("截止=", "截止=private-date"), "截止");
        save(revision.replace("截止=", "截止=2026-04-10T00:00Z"));
        invalid(form("延期"), "截止");
        invalid(form("延期").replace("截止=", "截止=2026-04-10T08:00+08:00"), "截止");
    }

    @Test void validationNamesTheFieldWithoutEchoingPrivateValues() throws Exception {
        invalid(opening() + "稿号=private-number", "稿号");
        invalid(opening() + "private-unknown=secret", "行");
        invalid(opening().replace("\n已核对=否", "\n已核对=是"), "依据");
        invalid(opening().replace("期刊DOI=", "期刊DOI=private-doi"), "期刊DOI");
        save(opening());
        save(form("录用"));
        invalid(form("发表").replace("文章页=", "文章页=http://example.org/private-item"), "文章页");
        invalid(form("发表").replace("期刊DOI=", "期刊DOI=private-doi"), "期刊DOI");
        String ranked = form("发表").replace("分区体系=", "分区体系=测试").replace("学科=", "学科=数学")
                .replace("年份=", "年份=2026").replace("分区=", "分区=3");
        invalid(ranked.replace("年份=2026", "年份=private-year"), "年份");
        invalid(ranked.replace("分区=3", "分区=9"), "分区");
        invalid(ranked, "分区依据");
        invalid(ranked.replace("分区已核对=否", "分区已核对=private-check"), "分区已核对");
    }

    @Test void submissionToPublicationWithIndependentEvidence() throws Exception {
        assertTrue(StudioSubmissions.report(profile, "book").contains("暂无"));
        save(opening());
        save(form("大修").replace("截止=", "截止=2026-03-14T16:30+08:00"));
        assertTrue(StudioSubmissions.report(profile, "book").contains("16:30+08:00"));
        save(form("修回").replace("版本=", "版本=3"));
        save(form("录用"));
        var ledger = new SubmissionLedger(profile);
        assertEquals(1, ledger.statistics().unconfirmed());
        save(form("录用").replace("更正序号=", "更正序号=1.4").replace("原因=", "原因=补证")
                .replace("\n依据=", "\n依据=private-letter").replace("\n已核对=否", "\n已核对=是"));
        save(form("发表").replace("\n依据=", "\n依据=private-page").replace("\n已核对=否", "\n已核对=是")
                .replace("\n时间=", "\n时间=2026-05-04T12:15+08:00")
                .replace("文章页=", "文章页=https://journal.example/hidden-path")
                .replace("分区体系=", "分区体系=测试").replace("学科=", "学科=数学").replace("年份=", "年份=2026")
                .replace("分区=", "分区=1").replace("分区依据=", "分区依据=private-source").replace("分区已核对=否", "分区已核对=是"));
        String report = StudioSubmissions.report(profile, "book");
        assertTrue(report.contains("2026 年 1 区"));
        assertTrue(report.contains("已更正 1 次"));
        assertTrue(report.contains("第 3 版"));
        assertFalse(report.contains("private-"));
        assertFalse(report.contains("hidden-path"));
        assertEquals(1, ledger.statistics().acceptedPapers());
        assertEquals(1, ledger.statistics().publishedPapers());
    }

    @Test void longArticleAndEvidenceLinksSurviveCorrectionAndStayOutOfReports() throws IOException {
        save(opening());
        save(form("录用"));
        String page = "https://journal.example/" + "section/".repeat(5_000) + "fixture-result?lang=en&part=2#proof";
        String source = "https://ranking.example/" + "a".repeat(3_000) + "/fixture-reference";
        String publication = form("发表").replace("文章页=", "文章页=" + page)
                .replace("\n依据=", "\n依据=" + source).replace("\n已核对=否", "\n已核对=是")
                .replace("分区体系=", "分区体系=测试").replace("学科=", "学科=数学")
                .replace("年份=", "年份=2026").replace("分区=", "分区=1")
                .replace("分区依据=", "分区依据=" + source).replace("分区已核对=否", "分区已核对=是");
        save(publication);
        var posted = new SubmissionLedger(profile).timelines().getFirst().events().getLast();
        assertEquals(page, posted.article().articlePage());
        assertEquals(source, posted.evidence().reference());
        assertEquals(source, posted.article().ranking().source().reference());
        String corrected = page.replace("part=2", "part=3");
        save(form("发表").replace("文章页=", "文章页=" + corrected)
                .replace("\n依据=", "\n依据=" + source).replace("\n已核对=否", "\n已核对=是")
                .replace("更正序号=", "更正序号=1.3").replace("原因=", "原因=核对文章页"));
        var ledger = new SubmissionLedger(profile);
        var timeline = ledger.timelines().getFirst();
        assertEquals(posted, timeline.history().get(2).event());
        assertEquals(corrected, timeline.events().getLast().article().articlePage());
        assertEquals(1, ledger.statistics().publishedPapers());
        String report = StudioSubmissions.report(profile, "book");
        assertFalse(report.contains("private-"));
        assertFalse(report.contains("fixture-"));
    }

    @Test void aLongPrefixCannotHideAnUnsafeArticlePageOrPrivateParameter() throws IOException {
        save(opening());
        save(form("录用"));
        String suffix = "article/".repeat(500) + "fixture-item";
        String form = form("发表");
        for (String unsafe : new String[]{"http://journal.example/" + suffix,
                "https://journal.example/" + suffix + "/private-result",
                "https://private-name@journal.example/" + suffix, "https://127.0.0.1/" + suffix,
                "https://journal.example/" + suffix + "?section=3&access_token=private-token",
                "https://journal.example/" + suffix + "#signature=private-secret",
                "https://journal.example/" + suffix + "\tprivate-detail",
                "https://arxiv.org/abs/" + suffix, "https://doi.org/10.5281/zenodo." + suffix}) {
            invalid(form.replace("文章页=", "文章页=" + unsafe), "文章页");
        }
        invalid(form.replace("\n依据=", "\n依据=" + suffix + "\tprivate-detail"), "依据");
    }

    @Test void concurrentOrMisaddressedFormsCannotAmendTheWrongPaper() throws Exception {
        String opening = opening();
        assertTrue(StudioSubmissions.record(profile, "another", opening).startsWith("未登记"));
        save(opening);
        String stale = form("录用");
        save(form("拒稿"));
        save(opening().replace("测试刊", "新刊"));
        assertTrue(StudioSubmissions.record(profile, "book", stale).startsWith("未登记"));
        assertFalse(StudioSubmissions.report(profile, "book").contains("1.2  录用"));
        assertTrue(StudioSubmissions.report(profile, "another").contains("暂无"));
        assertEquals(2, new SubmissionLedger(profile).statistics().submissions());
    }

    @Test void transferKeepsTheCurrentRevisionFirstAndAddressesTheOriginalJournalByNumber() throws Exception {
        var clock = Clock.fixed(Instant.parse("2026-04-10T12:00:00Z"), ZoneId.of("UTC"));
        save(opening());
        save(form("小修").replace("截止=", "截止=2026-05-20T12:00Z"));
        save(form("拒稿").replace("\n时间=", "\n时间=2026-04-10T13:00+02:00"));
        save(opening().replace("测试刊", "新刊"));
        invalid(form("大修").replace("截止=", "截止=2026-04-10T10:59Z"), "截止");
        save(form("大修").replace("截止=", "截止=2026-04-10T13:00Z"));
        save(form("延期").replace("截止=", "截止=2026-04-10T14:00Z"));
        save(form("申请撤回"));
        invalid(form("投稿").replace("版本=", "版本=3").replace("新刊", "第三刊"), "撤回");
        String correction = form("拒稿").replace("新刊", "测试刊").replace("更正序号=", "更正序号=1.3")
                .replace("原因=", "原因=核对时区");
        invalid(correction.replace("\n时间=", "\n时间=2026-04-10T13:01Z"), "截止");
        save(correction.replace("\n时间=", "\n时间=2026-04-10T12:01Z"));
        var before = StudioSubmissions.report(profile, "book", clock);
        assertTrue(before.contains("当前截止时间  2026-05-20T12:00Z"));
        assertFalse(before.contains("当前截止时间  2026-04-10"));
        assertTrue(before.contains("1.3") && before.contains("未来"));
        assertFalse(before.contains("已申请撤回"));
        var report = StudioSubmissions.report(profile, "book", Clock.offset(clock, Duration.ofMinutes(1)));
        assertTrue(report.contains("当前截止时间  2026-04-10T14:00Z"));
        assertFalse(report.contains("当前截止时间  2026-05-20"));
        assertTrue(report.contains("1.3  拒稿  ·  2026-04-10T12:01Z"));
        assertTrue(report.indexOf("已申请撤回") < report.indexOf("第 2 次"));
        assertTrue(report.indexOf("2.3  延期") < report.indexOf("1.1  投稿"));
        assertTrue(report.contains("2.4  申请撤回"));
    }

    @Test void simultaneousWaitingPapersHaveIndependentDeadlinesAndEndStates() throws Exception {
        save(opening());
        save(form("小修").replace("截止=", "截止=2026-04-10T12:00Z"));
        String second = StudioSubmissions.template(profile, "second").replace("\n事件=", "\n事件=投稿")
                .replace("版本=", "版本=1").replace("期刊=", "期刊=另一刊");
        assertTrue(StudioSubmissions.record(profile, "second", second).startsWith("已在本机登记"));
        String revise = StudioSubmissions.template(profile, "second").replace("\n事件=", "\n事件=大修")
                .replace("截止=", "截止=2026-05-10T12:00Z");
        assertTrue(StudioSubmissions.record(profile, "second", revise).startsWith("已在本机登记"));
        assertFalse(StudioSubmissions.report(profile, "book").contains("另一刊"));
        save(form("录用"));
        invalid(form("投稿").replace("版本=", "版本=3").replace("测试刊", "第三刊"), "录用");
        assertFalse(StudioSubmissions.report(profile, "book").contains("当前截止时间"));
        var other = StudioSubmissions.report(profile, "second");
        assertTrue(other.contains("当前截止时间  2026-05-10T12:00Z"));
        assertFalse(other.contains("2026-04-10"));
    }

    @Test void missingDetailsAreReportedWithoutSavingOrEchoingInput() throws Exception {
        for (String invalid : new String[]{opening().replace("版本=2", "版本="), opening() + "稿号=private-id",
                opening().replace("\n时间=", "\n时间=2026-01-30"), opening().replace("\n已核对=否", "\n已核对=是"),
                opening().replace("期刊DOI=", "期刊DOI=10.5281/zenodo.123")}) {
            String result = StudioSubmissions.record(profile, "book", invalid);
            assertTrue(result.startsWith("未登记"));
            assertFalse(result.contains("private-id"));
        }
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }
}
