package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Applicability;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.SelectionChanged;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class JournalStageTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path HOME = Path.of(".");
    private final JournalStage stage = new JournalStage();
    @TempDir Path profile;
    private Notebook book;
    private String id;
    private Stage.Context context;

    @BeforeEach void setup() throws IOException {
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        context = pendingSurvey("Finite trees", "Is a path unique?");
        id = context.id();
    }

    private Stage.Context pendingSurvey(String title, String question) throws IOException {
        return pendingSurvey(book.start(book.topics().add(title, question).id(), "stable").id());
    }

    private Stage.Context pendingSurvey(String id) throws IOException {
        book.store().saveDraft(id, "A tree has a unique path between any two vertices.", null);
        String revision = Stage.revisionOf(book, id);
        var run = book.run(id).orElseThrow().dispatch(revision, "opening");
        var receipts = StepReport.required(1).stream()
                .map(check -> new StepReport.Receipt(check, revision, "fixture", "synthetic")).toList();
        var next = run.finish(run.pending().id(), new StepReport(revision, "初稿完成", StepReport.Meaning.COMPLETE,
                "初稿完成", List.of(), receipts));
        String digest = new RuleLoader(HOME.resolve("math_research_public")).snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        run = next.dispatch(revision, digest);
        book.saveRun(id, run);
        return new Stage.Context(book, HOME, profile, run, 1, 70, revision);
    }

    static ObjectNode sample() {
        var data = JSON.createObjectNode();
        var routes = data.putArray("routes");
        int index = 0;
        for (String tier : List.of("主投", "冲刺", "备选")) {
            var row = routes.addObject().put("期刊", "Example " + ++index).put("路线", "regular")
                    .put("级别", tier).put("分区体系", "测试分区").put("学科", "图论").put("分区版本", "样本")
                    .put("分区", "三区").put("匹配", "是").put("理由", "该刊发表过类似有限树引理")
                    .put("AI研究", "允许").put("AI写作", "允许").put("AI披露", "要求").put("AI署名", "禁止")
                    .put("AI代投", "禁止").put("名额", "1").put("冷却天数", "0").put("冷却适用", "否")
                    .put("触发条件", "拒稿日").put("开放获取", "否").put("费用", "0").put("币种", "USD")
                    .put("条款支持", "是").put("费用有据", "是").put("可预留", "是")
                    .put("本稿录用区间", "21-39").put("不确定性", "小样本判断");
            for (String item : List.of("分区", "同类成果", "AI研究", "AI写作", "AI披露", "AI署名", "AI代投",
                    "名额", "冷却", "费用", "录用估计")) {
                row.put(item + "来源", "https://synthetic.invalid/evidence | 合成检索依据 " + item + " | "
                        + LocalDate.now() + " | " + LocalDate.now().plusDays(7));
            }
        }
        return data;
    }

    private static ObjectNode first(ObjectNode data) { return (ObjectNode) data.at("/routes/0"); }

    private Stage.Evidence apply(ObjectNode data) throws IOException {
        return stage.apply(context, new Stage.Answer(data, "local-run", true), null);
    }

    @Test void allThirtyThreeFindingsCanBeCheckedWithoutInventingAnExpiryDate() throws IOException {
        var data = sample();
        int rows = 0;
        for (var row : data.path("routes")) {
            for (var key : JournalStage.SOURCES) {
                String value = row.path(key).asText();
                ((ObjectNode) row).put(key, value.substring(0, value.lastIndexOf('|') + 1) + " 未注明");
                rows++;
            }
        }
        assertEquals(33, rows);
        JournalSubmission.validate(data);
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var reopened = new Notebook(HOME, profile, profile.resolve("collection"));
        var desk = new VenueAutomation(reopened, id, 1, HOME, profile);
        assertTrue(desk.registered().isPresent());
        var source = desk.deskPlan().selected().candidate().ranking().source();
        assertNull(source.validThrough());
        assertTrue(source.current(LocalDate.now()));
        assertTrue(source.current(LocalDate.now().plusDays(1)));
        assertFalse(source.checkedForSubmission(LocalDate.now().plusDays(1)));
    }

    @Test void midnightSurveyRetainsTheActualCheckDayAndCanReserve() throws IOException {
        var data = sample();
        var today = LocalDate.now();
        var yesterday = today.minusDays(1);
        var midnight = today.atStartOfDay(ZoneId.systemDefault()).toInstant();
        String source = "https://synthetic.invalid/division | 跨日核查分区 | " + yesterday + " | 未注明";
        first(data).put("分区来源", source);
        first(data).put("费用来源", "https://synthetic.invalid/fee | 跨日核查费用 | " + yesterday + " | 未注明");
        JournalSubmission.validate(data);
        var evidence = stage.apply(context, new Stage.Answer(data, "midnight", true,
                midnight.minusSeconds(1), midnight, false, StepReport.Meaning.COMPLETE), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var desk = new VenueAutomation(book, id, 1, HOME, profile);
        assertTrue(desk.registered().isPresent());
        assertEquals(yesterday, desk.deskPlan().selected().candidate().ranking().source().checked());
        assertEquals(today, desk.deskPlan().selected().candidate().comparableWork().checked());
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        assertThrows(IOException.class, () -> JournalStage.submissionChoice(context));
        first(data).put("费用来源", "https://synthetic.invalid/fee | 复查收费条款 | " + today + " | 未注明");
        var rechecked = stage.apply(context, new Stage.Answer(data, "rechecked", true,
                midnight.minusSeconds(1), midnight.plusSeconds(1), false, StepReport.Meaning.COMPLETE), null);
        assertTrue(rechecked.gaps().isEmpty(), rechecked.gaps()::toString);
        assertEquals("Example 1", JournalStage.submissionChoice(context).journal());
    }

    @Test void crossingMidnightCannotBackdateOrExtendACitation() throws IOException {
        var today = LocalDate.now();
        var midnight = today.atStartOfDay(ZoneId.systemDefault()).toInstant();
        var data = sample();
        for (String dates : List.of(today.minusDays(2) + " | " + today, today.plusDays(1) + " | " + today.plusDays(2),
                today.minusDays(1) + " | " + today.minusDays(1),
                "2026-02-29 | " + today)) {
            first(data).put("费用来源", "https://synthetic.invalid/fee | 核查费用 | " + dates);
            var evidence = stage.apply(context, new Stage.Answer(data, "old", true,
                    midnight.minusSeconds(1), midnight, false, StepReport.Meaning.COMPLETE), null);
            assertTrue(evidence.receipts().isEmpty());
            assertTrue(evidence.gaps().getFirst().contains("费用来源"), evidence.gaps().toString());
        }
        first(data).put("费用来源", "https://synthetic.invalid/fee | 核查费用 | " + today.minusDays(1) + " | " + today);
        assertTrue(apply(data).receipts().isEmpty());
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
    }

    private String template() throws IOException {
        return VenueDesk.template(book, id, 1, HOME, profile);
    }

    private String edit(String form) throws IOException {
        return VenueDesk.save(book, id, 1, HOME, profile, form);
    }

    @Test void allThreePublicLabelsSurviveValidationReservationAndReadbackAtFullLength() throws IOException {
        var data = sample();
        String journal = "Journal of " + "Discrete Mathematics ".repeat(16) + "and Applications";
        String route = "数学研究".repeat(80) + "普通投稿";
        String division = "数学大类".repeat(80) + "三区";
        first(data).put("期刊", journal).put("路线", route).put("分区", division);
        JournalSubmission.validate(data);
        assertEquals(data, JournalDraftFields.clean(data));
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var choice = JournalStage.firstChoice(context);
        assertEquals(journal, choice.journal());
        assertEquals(route, choice.route());
        assertEquals(division, choice.division());
        String report = edit(template());
        assertTrue(report.contains(journal + "（" + route + "）"), report);
    }

    @Test void largeSurveyCanBeReservedReopenedAndSavedManually() throws IOException {
        var data = sample();
        String reason = "论".repeat(700_000) + "尾段";
        first(data).put("理由", reason);
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        String saved = template();
        assertTrue(saved.contains(reason));
        assertTrue(edit(saved).startsWith("已保存"));
        assertTrue(template().contains(reason));
    }

    @Test void verifiedSearchCreatesAnEditablePlanAndOnlyTheFrozenSurveyFeedsLaterEditions() throws IOException {
        var evidence = apply(sample());
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals(StepReport.required(2), evidence.receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
        assertEquals(context.run(), book.run(id).orElseThrow());
        assertTrue(template().contains("期刊=Example 1"));
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
        var chosen = JournalStage.firstChoice(context);
        assertEquals("Example 1", chosen.journal());
        assertEquals(21, chosen.low());
        assertEquals(39, chosen.high());
        assertTrue(chosen.basis().contains("合成检索依据"));
        var finished = context.run().finish(context.run().pending().id(), new StepReport(context.revision(),
                "选刊完成", StepReport.Meaning.COMPLETE, "选刊完成", List.of(), evidence.receipts()));
        assertEquals(3, finished.step());
        book.saveRun(id, finished);
        book.store().saveDraft(id, "The same proof, with an extra case.", null);
        var next = new Stage.Context(book, HOME, profile, finished, 2, 70, Stage.revisionOf(book, id));
        assertEquals(chosen, JournalStage.firstChoice(next));
        Path comparison = book.store().open(id).directory().resolve(JournalSearchReport.FILE);
        var report = Files.readString(comparison);
        assertTrue(report.contains("本轮未回传检索来源网址"));
        assertTrue(report.contains("另有 33 栏需补核"));
        // The comparison is a reading aid. It cannot validate or invalidate the actual first choice.
        Files.delete(comparison);
        assertEquals(chosen, JournalStage.firstChoice(next));
        Path file = book.store().open(id).directory().resolve(JournalStage.FILE);
        Files.writeString(file, Files.readString(file).replace("合成检索依据", "擅改核查结果"));
        assertThrows(IOException.class, () -> JournalStage.firstChoice(next));
    }

    @Test void realSurveyReadbackComparesAllFieldsWithoutChangingAPlayerDecision() throws Exception {
        assertTrue(apply(sample()).gaps().isEmpty());
        assertTrue(edit(template().replace("首投=自动", "首投=Example 2 | regular")).contains("玩家指定"));
        var data = sample();
        var selected = (ObjectNode) data.at("/routes/1");
        String price = selected.get("费用来源").asText();
        selected.put("费用来源", price.replace("/evidence", "/other?lang=privateText#anchor"));
        first(data).put("AI署名来源", first(data).get("AI署名来源").asText()
                .replace("/evidence", "/evidence?lang=localText#clause"));
        var answer = new Stage.Answer(data, "round", true, Instant.now(), Instant.now(), false,
                StepReport.Meaning.COMPLETE, List.of("https://SYNTHETIC.invalid:443/evidence?query=ignored",
                "https://synthetic.invalid/evidence#other", "https://unrelated.invalid/unused"));
        var evidence = stage.apply(context, answer, null);
        assertTrue(evidence.gaps().isEmpty());
        assertEquals("Example 2", JournalStage.firstChoice(context).journal());
        String report = Files.readString(book.store().open(id).directory().resolve(JournalSearchReport.FILE));
        var sha = MessageDigest.getInstance("SHA-256");
        byte[] archive = book.store().readCommittedEvidence(id, JournalStage.FILE, 1 << 20).orElseThrow();
        String hash = HexFormat.of().formatHex(sha.digest(archive));
        String expected = HexFormat.of().formatHex(sha.digest(report.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertTrue(report.contains(hash));
        for (var receipt : evidence.receipts()) {
            assertEquals(expected, JournalStage.sourceDigest(receipt.location(), hash).orElseThrow());
        }
        String old = JournalStage.FILE + "#" + hash;
        assertTrue(JournalStage.sourceDigest(old, hash).isEmpty());
        for (String suffix : List.of("#sources=", "#sources=" + expected.substring(1),
                "#sources=" + expected + "#sources=" + expected, "#other=" + expected)) {
            assertThrows(IOException.class, () -> JournalStage.sourceDigest(old + suffix, hash));
        }
        assertTrue(report.contains("共 33 栏，其中 32 栏"));
        assertTrue(report.contains("第 2 条 · Example 2 · regular（本轮首投）"));
        assertTrue(report.contains("第 2 条 · Example 2 · regular，请打开登记页核对原文和适用范围。涉及费用来源"));
        assertEquals(32, report.lines().filter(line -> line.endsWith("| 列出此页 |")).count());
        assertTrue(report.contains("不能证明条款"));
        for (String key : JournalStage.SOURCES)
            assertEquals(3, report.lines().filter(line -> line.startsWith("| " + key + " |")).count());
        for (String hidden : List.of("privateText", "anchor", "localText", "clause", "ignored", "unrelated", "合成检索依据"))
            assertFalse(report.contains(hidden), hidden);
    }

    @Test void aSingleCheckedJournalCanContinueWithoutOtherTiers() throws IOException {
        var data = single();
        first(data).put("级别", "备选");
        JournalSubmission.validate(data);
        assertEquals(data, JournalDraftFields.clean(data));
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
        assertEquals("Example 1", JournalStage.submissionChoice(context).journal());
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isPresent());
        assertFalse(template().contains("Example 2"));
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    private static ObjectNode single() {
        var data = sample();
        data.withArray("routes").remove(2);
        data.withArray("routes").remove(1);
        return data;
    }

    @Test void missingNonessentialPoliciesLeaveAnEditableWritingReferenceAndNoFakeSources() throws IOException {
        var data = single();
        first(data).remove(JournalStage.DEFERRED);
        first(data).put("可预留", "否").put("AI披露", "要求").put("名额", "2").put("本稿录用区间", "80-95");
        JournalSubmission.validate(data);
        assertEquals(data, JournalDraftFields.clean(data));
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
        var choice = JournalStage.firstChoice(context);
        assertEquals("Example 1", choice.journal());
        assertEquals(-1, choice.low());
        assertThrows(IOException.class, () -> JournalStage.submissionChoice(context));
        var desk = new VenueAutomation(book, id, 1, HOME, profile);
        assertTrue(desk.registered().isEmpty());
        assertTrue(desk.deskPlan().decision().recommendation().isEmpty());
        assertFalse(template().contains("名额=2"));
        assertFalse(template().contains("80-95"));
        assertFalse(template().contains("AI披露=要求"));
        assertTrue(VenueDesk.report(book, id, 1, HOME, profile).contains("仅作写作参考"));
        var report = Files.readString(book.store().open(id).directory().resolve(JournalSearchReport.FILE));
        assertTrue(report.contains("写作参考，未预留"));
        assertTrue(report.contains("待补项目有AI署名"));
        assertTrue(report.contains("| AI披露来源 | 未显示 | 待补来源 |"));
        var finished = context.run().finish(context.run().pending().id(), new StepReport(context.revision(),
                "选刊完成", StepReport.Meaning.COMPLETE, "选刊完成", List.of(), evidence.receipts()));
        assertEquals(3, finished.step());
        book.saveRun(id, finished);
        var next = new Stage.Context(book, HOME, profile, finished, 1, 70, context.revision());
        assertTrue(new OptimizeStage().context(next).contains("\"journal\":\"Example 1\""));
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    @Test void feeAndCapacityConflictsStayVisibleWithoutClaimingAnAvailableSlot() throws IOException {
        var data = single();
        var row = first(data);
        row.put("名额", "未知").put("可预留", "否");
        var deferred = apply(data);
        assertTrue(deferred.gaps().isEmpty(), deferred.gaps()::toString);
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
        assertThrows(IOException.class, () -> JournalStage.submissionChoice(context));
        row.put("费用", "未知").put("币种", "未知").put("费用有据", "否").put("可预留", "否");
        assertTrue(apply(data).gaps().isEmpty());
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        assertThrows(IOException.class, () -> JournalStage.submissionChoice(context));
        assertTrue(VenueDesk.report(book, id, 1, HOME, profile).contains("必付费用未查明"));
        row.put("费用", "0").put("币种", "USD").put("费用有据", "是").put("名额", "0");
        assertTrue(apply(data).gaps().isEmpty());
        assertTrue(VenueDesk.report(book, id, 1, HOME, profile).contains("期刊等待名额已满"));
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
        assertThrows(IOException.class, () -> JournalStage.submissionChoice(context));
        row.put("名额", "1").put("可预留", "是");
        assertTrue(apply(data).gaps().isEmpty());
        assertEquals("Example 1", JournalStage.submissionChoice(context).journal());
    }

    @Test void multipleRoutesOfOneJournalStillReserveOnlyOneSlot() throws IOException {
        var data = sample();
        ((ObjectNode) data.at("/routes/1")).put("期刊", "Example 1").put("路线", "open");
        ((ObjectNode) data.at("/routes/2")).put("期刊", "Example 1").put("路线", "hybrid");
        assertTrue(apply(data).gaps().isEmpty());
        var desk = new VenueAutomation(book, id, 1, HOME, profile);
        assertEquals("regular", desk.registered().orElseThrow().target().routeId());
        assertEquals(3, desk.deskPlan().decision().comparison().size());
    }

    @Test void spellingAliasesAndCrossReferencedIssnsIdentifyOneJournal() throws IOException {
        var spelling = sample();
        ((ObjectNode) spelling.at("/routes/1")).put("期刊", "ＥＸＡＭＰＬＥ-１").put("路线", "open");
        assertSameJournal(spelling);

        var aliases = sample();
        first(aliases).put("别名", "Tree Review | Former Name");
        ((ObjectNode) aliases.at("/routes/1")).put("别名", "former.name").put("路线", "open");
        assertSameJournal(aliases);

        var issns = sample();
        first(issns).put("ISSN", "1234-5679 | 2434-561X");
        ((ObjectNode) issns.at("/routes/1")).put("ISSN", "2434561x").put("路线", "open");
        assertSameJournal(issns);

        var linked = sample();
        first(linked).put("ISSN", "1234-5679");
        ((ArrayNode) linked.path("routes")).add(first(linked).deepCopy().put("期刊", "Former Name")
                .put("别名", "EXAMPLE-2").put("路线", "open"));
        assertSameJournal(linked);
    }

    @Test void oneJournalCanRepresentTwoTiers() throws IOException {
        var data = sample();
        var routes = (ArrayNode) data.path("routes");
        ((ObjectNode) routes.get(1)).put("期刊", "Example 1").put("路线", "open");
        var other = first(data).deepCopy().put("级别", "备选").put("期刊", "Example 4");
        routes.add(other);
        assertTrue(apply(data).gaps().isEmpty());
        assertTrue(template().contains("路线=open"));
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
    }

    private void assertSameJournal(ObjectNode data) throws IOException {
        ((ObjectNode) data.at("/routes/1")).put("分区", "二区");
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
        var report = new String(book.store().readEvidence(id, JournalSearchReport.FILE).orElseThrow(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(report.contains("第 1 条与第 2 条的同刊分区记录不一致"));
    }

    @Test void reportedBlockIsDistinctFromMissingSearchOrIncompleteSurveyAndCannotReserve() throws IOException {
        var data = sample();
        var now = Instant.now();
        var blocked = stage.apply(context, new Stage.Answer(data, "blocked", true, now, now, false,
                StepReport.Meaning.BLOCKED, List.of("https://synthetic.invalid/evidence")), null);
        assertTrue(blocked.requiresPlayer());
        assertTrue(blocked.gaps().getFirst().contains("选刊受阻"));
        assertFalse(blocked.gaps().getFirst().contains("缺少成功检索"));
        var absent = stage.apply(context, new Stage.Answer(data, "no-search", false), null);
        assertTrue(absent.gaps().getFirst().contains("缺少成功检索记录"));
        var partial = stage.apply(context, new Stage.Answer(data, "partial", true, now, now, false,
                StepReport.Meaning.INCOMPLETE), null);
        assertTrue(partial.gaps().getFirst().contains("选刊答复尚未完成"));
        for (var result : List.of(blocked, absent, partial)) assertTrue(result.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
    }

    @Test void aDocumentedRecommendationCanExcludeIncompatibleJournalsWithoutAssumingSubmissionReadiness() throws IOException {
        var data = sample();
        first(data).put("名额", "未知").put("冷却天数", "未知").put("冷却适用", "未知")
                .put("触发条件", "未知").put("AI代投", "未知").put("本稿录用区间", "无法估计")
                .put("不确定性", "没有同类稿件的独立数据");
        for (int i : List.of(1, 2)) {
            ((ObjectNode) data.at("/routes/" + i)).put("AI写作", "禁止").put("费用", "未知");
        }
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        var slot = new VenueAutomation(book, id, 1, HOME, profile).registered().orElseThrow();
        assertFalse(slot.submitted());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    @Test void unknownChargeAndCurrencyStayInTheComparisonButCannotWinAReservation() throws IOException {
        var data = sample();
        first(data).put("费用", "未知").put("币种", "未知");
        JournalSubmission.validate(data);
        assertEquals(data, JournalDraftFields.clean(data));
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals("Example 2", JournalStage.firstChoice(context).journal());
        assertTrue(template().contains("币种=未知"));
        var plan = new VenueAutomation(book, id, 1, HOME, profile).deskPlan();
        var unknown = plan.decision().comparison().getFirst();
        assertNull(unknown.candidate().price().maximum());
        assertTrue(unknown.conflicts().contains("必付费用未查明"));
    }

    @Test void aFreeRouteDoesNotNeedTheOptionalOpenAccessPriceOrBorrowItsApproval() throws IOException {
        var data = sample();
        var regular = first(data);
        regular.put("费用来源", regular.path("费用来源").asText().replace("合成检索依据 费用",
                "普通路线免收所有作者费用，选择开放获取才另付费"));
        var optional = regular.deepCopy().put("路线", "open").put("开放获取", "是").put("费用", "100")
                .put("费用来源", regular.get("费用来源").asText().replace("选择开放获取才另付费", "开放获取另收 100 美元"));
        data.withArray("routes").insert(0, optional);
        for (String check : JournalStage.REVIEW_FIELDS) {
            regular.put(check, "否");
            var failed = apply(data);
            assertTrue(failed.receipts().isEmpty());
            assertTrue(failed.gaps().getFirst().startsWith("第 2 条的" + check));
            assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
            regular.put(check, "是");
        }
        optional.put("费用", "未知").put("费用有据", "否").put("可预留", "否")
                .put("费用来源", regular.get("费用来源").asText());
        assertTrue(apply(data).gaps().isEmpty());
        assertEquals("regular", JournalStage.firstChoice(context).route());
        String form = template();
        assertTrue(form.contains("路线=open"));
        for (String key : JournalStage.REVIEW_FIELDS) assertFalse(form.contains(key + "="));
        var archive = JSON.readTree(book.store().readEvidence(id, JournalStage.FILE).orElseThrow());
        assertEquals(data, archive.path("data"));
    }

    @Test void losingTheReviewedSlotRequiresANewDecisionForTheActualFallback() throws IOException {
        var data = sample();
        var second = (ObjectNode) data.at("/routes/1");
        second.put("费用有据", "否");
        var waiting = new VenueAutomation(book, id, 1, HOME, profile);
        var rows = JournalStage.routes(data, LocalDate.now());
        var reviewed = waiting.survey(JournalStage.deskRows(rows));
        assertEquals("Example 1", reviewed.selected().candidate().target().journal().name());
        var other = pendingSurvey("Other trees", "Can a tree have two roots?");
        assertTrue(stage.apply(other, new Stage.Answer(sample(), "other", true), null).gaps().isEmpty());
        assertThrows(SelectionChanged.class, () -> waiting.reserve(reviewed, context.run().pending().rulesVersion(), true));
        var rejected = apply(data);
        assertTrue(rejected.gaps().getFirst().startsWith("第 2 条的费用有据"));
        assertTrue(rejected.receipts().isEmpty());
        var after = new VenueAutomation(book, id, 1, HOME, profile);
        assertFalse(after.hasRecord());
        assertTrue(after.registered().isEmpty());
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        second.put("费用有据", "是").put("费用来源", second.path("费用来源").asText()
                .replace("合成检索依据 费用", "作者指南明确普通路线免收全部费用"));
        assertTrue(stage.apply(context, new Stage.Answer(data, "fresh", true), null).gaps().isEmpty());
        assertEquals("Example 2", JournalStage.firstChoice(context).journal());
        assertEquals("Example 1", JournalStage.firstChoice(other).journal());
    }

    @Test void historicalRowsRemainReadableButCannotAuthorizeANewReservation() throws Exception {
        var data = sample();
        assertTrue(apply(data).gaps().isEmpty());
        var first = JournalStage.firstChoice(context);
        var store = book.store();
        var archive = JSON.readTree(store.readEvidence(id, JournalStage.FILE).orElseThrow());
        var historical = (ObjectNode) archive.get("data");
        historical.get("routes").forEach(row -> ((ObjectNode) row).remove(JournalStage.REVIEW_FIELDS));
        assertEquals(historical, JournalDraftFields.clean(historical));
        byte[] bytes = JSON.writeValueAsBytes(archive);
        store.saveEvidence(id, JournalStage.FILE, bytes);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var receipts = StepReport.required(2).stream().map(check -> new StepReport.Receipt(check, context.revision(),
                "old", JournalStage.FILE + "#" + hash)).toList();
        var run = context.run().finish(context.run().pending().id(), new StepReport(context.revision(),
                "选刊完成", StepReport.Meaning.COMPLETE, "选刊完成", List.of(), receipts));
        assertEquals(3, run.step());
        assertEquals(first, JournalStage.firstChoice(new Stage.Context(book, HOME, profile, run, 1, 70, context.revision())));
        var other = pendingSurvey("More trees", "Are there leaves?");
        var rejected = stage.apply(other, new Stage.Answer(historical, "new", true), null);
        assertTrue(rejected.receipts().isEmpty());
        assertTrue(rejected.gaps().getFirst().contains("条款支持"));
        assertTrue(new VenueAutomation(book, other.id(), 1, HOME, profile).registered().isEmpty());
    }

    @Test void knownChargeStillRequiresACurrencyCode() throws IOException {
        var data = sample();
        first(data).put("费用", "25.50").put("币种", "未知");
        var error = assertThrows(IOException.class, () -> JournalSubmission.validate(data));
        assertTrue(error.getMessage().contains("data.routes[0].币种"));
        assertThrows(IOException.class, () -> JournalDraftFields.clean(data));
        assertTrue(apply(data).receipts().isEmpty());
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
    }

    private static ObjectNode outsidePoolSurvey(String journal) {
        var data = sample();
        var routes = (ArrayNode) data.get("routes");
        var today = LocalDate.now();
        String dates = " | " + today + " | " + today.plusDays(7);
        String source = "https://synthetic.invalid/trees | ";
        first(data).put("期刊", journal).put("分区", "四区").put("开放获取", "是").put("费用", "0")
                .put("分区来源", source + "样本分区表图论四区" + dates)
                .put("费用来源", source + "作者指南明确不收 APC、投稿费或其他必付费" + dates)
                .put("名额", "1").put("名额来源", source + "同一作者最多一篇在审" + dates)
                .put("冷却天数", "未知").put("冷却适用", "未知").put("触发条件", "未知")
                .put("冷却来源", source + "查阅作者指南及重投规则后仍未查明" + dates)
                .put("本稿录用区间", "无法估计").put("不确定性", "同类稿件样本不足")
                .put("录用估计来源", source + "没有同类稿件的独立统计" + dates);
        ((ObjectNode) routes.get(1)).put("期刊", "Synthetic Graph Advances").put("AI写作", "禁止")
                .put("AI写作来源", "https://synthetic.invalid/graphs | 禁止使用 AI 起草正文" + dates);
        ((ObjectNode) routes.get(2)).put("期刊", "Synthetic Forest Reports").put("费用", "950")
                .put("费用来源", "https://synthetic.invalid/forests | 录用后必付 950 美元" + dates);
        routes.add(routes.remove(0)); // Both alternatives precede the free, compatible journal.
        return data;
    }

    @Test void outsidePoolFourthZoneJournalKeepsItsSingleSlotAndUnresolvedRisks() throws IOException {
        String journal = "Synthetic Notes on Finite Trees";
        assertFalse(Files.readString(HOME.resolve("math_research_public/docs/research/JOURNAL_POOL.md")).contains(journal));
        var data = outsidePoolSurvey(journal);
        var evidence = apply(data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals(StepReport.required(2), evidence.receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
        var choice = JournalStage.firstChoice(context);
        assertEquals(journal, choice.journal());
        assertEquals("四区", choice.division());
        assertEquals(-1, choice.low());
        assertEquals(-1, choice.high());
        assertEquals("没有同类稿件的独立统计", choice.basis());
        assertEquals("同类稿件样本不足", choice.uncertainty());

        var plan = new VenueAutomation(book, id, 1, HOME, profile).deskPlan();
        var selected = plan.selected();
        assertEquals(1, selected.candidate().limits().waiting());
        assertNull(selected.candidate().limits().cooldownDays());
        assertEquals(Applicability.UNKNOWN, selected.candidate().limits().applies());
        assertEquals("未知", selected.candidate().limits().trigger());
        assertTrue(selected.eligibleFrom().isEmpty());
        assertTrue(selected.risks().contains("期刊冷却期或适用情形未查明"));
        assertTrue(selected.risks().contains("本稿录用概率无法估计"));
        assertTrue(selected.candidate().price().openAccess());
        assertEquals(0, selected.candidate().price().maximum().signum());
        assertFalse(plan.checkedSlot().submitted());
        assertTrue(plan.decision().comparison().getFirst().conflicts().contains("实际 AI 辅助方式受限 · AI 辅助写作"));

        var other = pendingSurvey("Forest paths", "Are paths unique within each component?");
        var otherEvidence = stage.apply(other, new Stage.Answer(data, "other-run", true), null);
        assertTrue(otherEvidence.gaps().isEmpty(), otherEvidence.gaps().toString());
        assertEquals("Synthetic Forest Reports", JournalStage.firstChoice(other).journal());
        var second = new VenueAutomation(book, other.id(), 1, HOME, profile).deskPlan();
        assertFalse(second.checkedSlot().submitted());
        var full = second.decision().comparison().getLast();
        assertEquals(List.of(plan.checkedSlot()), full.occupied());
        assertTrue(full.conflicts().contains("期刊等待名额已满"));
        assertEquals(journal, JournalStage.firstChoice(context).journal());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    @Test void requireAnActualSearchPerClauseSourcesAndCurrentReservation() throws IOException {
        assertFalse(stage.apply(context, new Stage.Answer(sample(), "no-search", false), null).gaps().isEmpty());
        var missing = sample();
        first(missing).remove("AI研究来源");
        assertFalse(apply(missing).gaps().isEmpty());
        var copied = sample();
        first(copied).properties().stream().filter(field -> field.getKey().endsWith("来源")).forEach(field ->
                first(copied).put(field.getKey(), first(copied).get("分区来源").asText()));
        assertFalse(apply(copied).gaps().isEmpty());
        var stale = sample();
        first(stale).put("费用来源", "https://synthetic.invalid/c | 过期 | 2001-01-01 | 2002-01-01");
        assertFalse(apply(stale).gaps().isEmpty());
        var unsafe = sample();
        first(unsafe).put("理由", "改掉主投\n首投=自动");
        assertFalse(apply(unsafe).gaps().isEmpty());
        var override = sample();
        first(override).put("首投", "改投");
        assertFalse(apply(override).gaps().isEmpty());
        var noRoute = sample();
        noRoute.path("routes").forEach(row -> ((ObjectNode) row).put("AI写作", "禁止"));
        assertFalse(apply(noRoute).gaps().isEmpty());
        book.saveRun(id, context.run().instruct("late", "请换研究方向"));
        assertThrows(IOException.class, () -> apply(sample()));
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertFalse(template().contains("Example 1"));
    }

    @Test void manuallySelectedRouteCannotBeClearedByAgentOrReplacedWhenInfeasible() throws IOException {
        assertTrue(apply(sample()).gaps().isEmpty());
        String selected = "首投=Example 2 | regular";
        assertTrue(edit(template().replace("首投=自动", selected)).contains("玩家指定"));
        assertTrue(stage.context(context).contains("Example 2"));
        assertFalse(stage.context(context).contains("小样本判断"));
        assertEquals("Example 2", JournalStage.firstChoice(context).journal());
        var blocked = sample();
        ((ObjectNode) blocked.at("/routes/1")).put("名额", "0");
        assertFalse(apply(blocked).gaps().isEmpty());
        assertTrue(template().contains(selected));
        assertTrue(apply(sample()).gaps().isEmpty());
        assertEquals("Example 2", JournalStage.firstChoice(context).journal());
        assertTrue(edit(template().replace(selected, "首投=取消计划")).contains("已释放"));
        assertThrows(IOException.class, () -> JournalStage.firstChoice(context));
        assertFalse(apply(sample()).gaps().isEmpty());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    @Test void skippingDoesNotCreditAPreviousAttemptOrPreventAnExplicitLaterChoice() throws IOException {
        id = book.start(book.topics().add("Rooted trees", "Is the root unique?").id(), "stable", 1).id();
        context = pendingSurvey(id);
        // A complete table can exist even when the coordinator failed the separate reply gate.
        assertTrue(apply(sample()).gaps().isEmpty());
        var progress = context.run();
        progress = progress.finish(progress.pending().id(), StepReport.unverified(context.revision(), "未确认"));
        var skipped = progress.skip();
        book.saveRun(id, skipped);
        var next = new Stage.Context(book, HOME, profile, skipped, 1, 70, context.revision());
        assertThrows(IOException.class, () -> JournalStage.firstChoice(next));
        assertTrue(JournalStage.skippedWithoutChoice(next));
        assertTrue(edit(template().replace("首投=自动", "首投=Example 3 | regular")).contains("玩家指定"));
        assertFalse(JournalStage.skippedWithoutChoice(next));
        assertEquals("Example 3", JournalStage.firstChoice(next).journal());
        assertTrue(edit(template().replace("AI写作=允许", "AI写作=禁止")).contains("指定路线不可用"));
        assertFalse(JournalStage.skippedWithoutChoice(next));
        assertThrows(IOException.class, () -> JournalStage.firstChoice(next));
        assertTrue(book.run(id).orElseThrow().skipped().contains(2));
    }

    @Test void aRetryRefreshesOnlyAnUntouchedAutomaticTable() throws IOException {
        assertTrue(apply(sample()).gaps().isEmpty());
        var next = sample();
        first(next).put("本稿录用区间", "12-24");
        assertTrue(apply(next).gaps().isEmpty());
        assertTrue(template().contains("本稿录用区间=12-24"));
        assertTrue(edit(template().replace("首投=自动", "首投=Example 1 | regular") + "\n# 玩家笔记").contains("玩家指定"));
        assertTrue(apply(sample()).gaps().isEmpty());
        assertTrue(template().contains("# 玩家笔记"));
        assertTrue(template().contains("本稿录用区间=12-24"));
    }

    @Test void editingTheSameTargetCanInvalidateAnExistingSlotEvenWithoutSwitching() throws IOException {
        assertTrue(apply(sample()).gaps().isEmpty());
        String manual = template().replace("首投=自动", "首投=Example 1 | regular");
        assertTrue(edit(manual.replace("21-39", "15-24")).contains("玩家指定"));
        assertEquals(15, JournalStage.firstChoice(context).low());
        assertTrue(edit(template().replace("AI研究=允许", "AI研究=禁止")).contains("指定路线不可用"));
        assertThrows(IOException.class, () -> JournalStage.firstChoice(context));
    }

    @Test void routeInstructionsDistinguishLanguageEditingFromResearchAndWriting() throws IOException {
        String prompt = StageReply.instruction(stage.format(context, false));
        assertTrue(prompt.contains("有一条适合本稿的写作路线即可继续"));
        assertTrue(prompt.contains("至少 1 个期刊路线对象"));
        assertTrue(prompt.contains("继续从全表和公开检索中寻找可投的替代刊"));
        assertTrue(prompt.contains("缺项可省略"));
        assertTrue(prompt.contains("仅作比较的路线不得预留"));
        assertTrue(prompt.contains("列入一区时注明例外理由"));
        assertTrue(prompt.contains("核对期刊及适用的出版商政策原文"));
        assertTrue(prompt.contains("「AI研究来源」和「AI写作来源」分别写明适用范围和限制"));
        assertTrue(prompt.contains("仅允许语言润色，不得推定允许 AI 辅助研究或实质写作"));
        assertTrue(prompt.contains("明文禁止本稿用法填「禁止」，未查明填「未知」"));
        assertTrue(prompt.contains("如何披露、署名限制及人类作者对核实内容和引用承担的责任"));
        assertTrue(prompt.contains("本轮选刊结论与将来投稿时的作者义务"));
        assertTrue(prompt.contains("如实报告选刊本身的障碍和缺口"));
        assertTrue(prompt.contains("以下来源逐项必填，不得以单个笼统来源替代"));
        assertTrue(prompt.contains("每条路线另必填「条款支持」「费用有据」「可预留」"));
        assertTrue(prompt.contains("可选开放获取另收费不影响本条"));
        assertTrue(prompt.contains("不得把另一条路线的证据用于本条"));
    }

    @Test void rollingSubmissionLimitsBelongInTheSourceWhenConcurrentCapacityIsUnknown() throws IOException {
        String prompt = StageReply.instruction(stage.format(context, false));
        assertTrue(prompt.contains("同刊同时在审的稿件数上限，不得用每位作者在滚动期内的投稿次数替代"));
        assertTrue(prompt.contains("仅有滚动限额时，「名额」填「未知」"));
        assertTrue(prompt.contains("「名额来源」写明适用对象、滚动周期和投稿次数上限"));
        assertTrue(prompt.contains("拒稿后不得重投，在「冷却来源」写明禁令及适用条件，不得折算为冷却天数"));

        var data = sample();
        String finding = "每位署名作者每 6 个月最多投稿 3 次，同时在审上限未查明";
        first(data).put("名额", "未知").put("名额来源", "https://synthetic.invalid/limits | " + finding
                + " | " + LocalDate.now() + " | " + LocalDate.now().plusDays(7));
        assertTrue(apply(data).gaps().isEmpty());
        String form = template();
        assertTrue(form.contains("名额=未知"));
        assertTrue(form.contains(finding));
        assertTrue(VenueDesk.report(book, id, 1, HOME, profile).contains("期刊等待上限未查明"));
    }

    @Test void unknownFindingsNeedTheFieldSpecificValueBeforeAReservation() throws IOException {
        for (String field : List.of("本稿录用区间", "名额", "冷却适用", "费用", "AI研究")) {
            var data = sample();
            first(data).put(field, "未查明");
            var rejected = apply(data);
            assertTrue(rejected.receipts().isEmpty(), field);
            assertFalse(rejected.gaps().isEmpty(), field);
        }
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
        String prompt = StageReply.instruction(stage.format(context, false));
        assertTrue(prompt.contains("「未查明」写在来源的核查结果中"));
        assertTrue(prompt.contains("本稿录用区间填「无法估计」"));
        assertTrue(prompt.contains("名额、冷却天数、冷却适用、触发条件和费用填「未知」"));
    }

    @Test void documentedUnknownLimitsAndUnsupportedEstimatesAreNotConvertedToZeros() throws IOException {
        var data = sample();
        first(data).put("本稿录用区间", "无法估计").put("不确定性", "没有同类稿件的独立数据")
                .put("名额", "未知").put("冷却天数", "未知").put("冷却适用", "未知");
        assertTrue(apply(data).gaps().isEmpty());
        var chosen = JournalStage.firstChoice(context);
        assertEquals(-1, chosen.low());
        assertEquals(-1, chosen.high());
        assertTrue(chosen.uncertainty().contains("没有同类"));
        var report = VenueDesk.report(book, id, 1, HOME, profile);
        assertTrue(report.contains("未查明"));
        assertTrue(template().contains("本稿录用区间=无法估计"));
    }
}
