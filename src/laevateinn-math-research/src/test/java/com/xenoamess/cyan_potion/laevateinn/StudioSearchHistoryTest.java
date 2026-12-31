package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioSearchHistoryTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String SURVEY = "research/journal/search-sources.md";
    private static final String PRIVATE_REPLY = "请勿显示原始答复 viewer@example.org";
    private static final String DERIVATIVE = "判定树中每条边是否都是桥，用于识别断开连通性的单边故障";
    private static final Path HOME = Path.of(".");
    @TempDir Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void setup() throws IOException {
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        id = book.start(book.topics().add("Finite trees", "Is a path unique?").id(), "stable", 1).id();
    }

    private ResearchRun collide(List<String> sources) throws Exception {
        return collide(sources, false);
    }

    private ResearchRun collide(List<String> sources, boolean legacy) throws Exception {
        return collide(sources, legacy, 2, "已覆盖有限树");
    }

    private ResearchRun collide(List<String> sources, boolean legacy, int count, String comparison) throws Exception {
        String revision = Stage.revisionOf(book, id);
        var from = book.run(id).orElseThrow();
        var run = book.saveRun(id, from.dispatch(revision, "opening"));
        var context = new Stage.Context(book, HOME, profile, run, 0, 70, revision);
        var data = JSON.createObjectNode().put("channels", "合成期刊目录").put("terms", "path length")
                .put("limits", "尚未查阅非英文文献");
        if (from.history().stream().anyMatch(event -> event.action() == ResearchRun.Action.DERIVE)) {
            data.put("derivative", DERIVATIVE).put("terms", "bridges in trees");
            comparison = "删边后若两端仍连通，原树上两端之间就有两条不同的路径。";
        }
        var prior = data.putArray("prior");
        for (int n = 1; n <= count; n++) {
            prior.addObject().put("reference", "A. Example, Paths " + n + " (2024).")
                    .put("url", "https://example.org/path" + n + "#section")
                    .put("locator", "p. 3, Theorem " + n).put("assumptions", "简单无向图")
                    .put("result", "树上两点间的路径唯一").put("relation", n == 1 ? "covered" : "partial")
                    .put("comparison", comparison);
        }
        var answer = new Stage.Answer(data, "private-request", true, Instant.now(), Instant.now(),
                false, Meaning.COLLISION, sources);
        var evidence = new OpeningStage().apply(context, answer, null);
        assertEquals(1, evidence.receipts().size(), evidence.gaps().toString());
        var receipt = evidence.receipts().getFirst();
        String path = "research/opening/attempt-" + run.history().size() + "-prior.txt";
        assertTrue(receipt.location().startsWith(path + "#"));
        if (legacy) receipt = new StepReport.Receipt(receipt.check(), revision, receipt.source(), path);
        String quote = "前作定理一覆盖当前问题。";
        var report = new StepReport(revision, quote + PRIVATE_REPLY, Meaning.COLLISION, quote, List.of(),
                List.of(receipt));
        var finished = book.saveRun(id, run.finish(run.pending().id(), report));
        assertEquals(ResearchRun.Status.COLLISION, finished.status());
        return finished;
    }

    @Test void largeOpeningRemainsVerifiableInBothHistoryAndCareerReview() throws Exception {
        var sources = IntStream.rangeClosed(1, 200).mapToObj(i -> "https://example.org/path" + i).toList();
        String comparison = "树上唯一路径".repeat(1250) + "核对完毕";
        var run = collide(sources, false, 200, comparison);
        String path = run.history().getLast().report().receipts().getFirst().location().split("#")[0];
        assertTrue(book.store().readCommittedEvidence(id, path).orElseThrow().length > (4 << 20));
        String view = StudioSearchHistory.report(book, run);
        assertTrue(view.contains("[200] A. Example, Paths 200 (2024)."));
        assertTrue(view.contains("检索页对照 匹配（检索页 200）"));
        assertTrue(view.contains("与目标的比较 " + comparison));
        assertTrue(view.contains("未匹配编号 无"));
        book.saveRun(id, run.abandon());
        var career = new StudioCareer(profile);
        career.refresh(book);
        assertFalse(career.review(book, "career_review"));
        assertTrue(career.review(book, "career_review_done"));
    }

    @Test void largeJournalPageCountsAreComparedWithoutAFormatCutoff() throws Exception {
        var pages = IntStream.range(0, 10_000).mapToObj(i -> "https://synthetic.invalid/page-" + i).toList();
        String view = StudioSearchHistory.report(book, journal(pages));
        assertTrue(view.contains("本轮检索元数据共列出 10000 个可比对页面。"));
        assertTrue(view.contains("共 33 栏，其中 0 栏的网址在清单中"));
    }

    @Test void aLargeJournalFindingDoesNotHideTheTableOrExposeTheFinding() throws Exception {
        var data = sample();
        ((ObjectNode) data.at("/routes/1")).put("理由", "Tree lemma ".repeat(1_820_000));
        String view = StudioSearchHistory.report(book, journal(List.of(), data));
        assertTrue(view.contains("第 2 条【其他候选】冲刺"));
        assertFalse(view.contains("Tree lemma"));
    }

    @Test void actualOpeningReceiptShowsOnlyPublicFieldsAndDoesNotFollowTheOldTarget() throws Exception {
        var run = collide(List.of("https://example.org/path1?x=tracking#section", "http://localhost/internal"));
        String view = StudioSearchHistory.report(book, run);
        for (String field : List.of("撞题调查", "合成期刊目录", "path length", "尚未查阅非英文文献",
                "检索页 1  https://example.org/path1", "匹配（检索页 1）", "检索页对照 无匹配",
                "原文定位 p. 3, Theorem 1", "简单无向图", "树上两点间的路径唯一", "已覆盖有限树",
                "未匹配编号 [2]", "不等于核实全文")) assertTrue(view.contains(field), view);
        for (String field : List.of("tracking", "#section", "localhost", "viewer@", "private-request", id,
                "research/", profile.toString())) assertFalse(view.contains(field), view);
        var derived = book.saveRun(id, run.derive());
        var next = StudioSearchHistory.report(book, derived);
        assertTrue(next.contains("原题的调查不沿用"));
        assertFalse(next.contains("example.org"));
        assertThrows(IOException.class, () -> StudioSearchHistory.report(book, run));
        var newRun = collide(List.of());
        var fresh = StudioSearchHistory.report(book, newRun);
        assertTrue(fresh.contains(DERIVATIVE), fresh);
        assertTrue(fresh.contains("bridges in trees"));
        assertFalse(fresh.contains("path length"));
        assertTrue(fresh.contains("无可用回传"), fresh);
        assertTrue(fresh.contains("未匹配编号 [1]、[2]"));
        assertFalse(fresh.contains("匹配（检索页 1）"));
    }

    @Test void reCommittedLookalikeComparisonFailsItsDigestIncludingAfterDerivation() throws Exception {
        var run = collide(List.of("https://example.org/path1"));
        for (int i = 0; i < 2; i++) {
            String path = "research/opening/attempt-" + (run.history().size() - 1) + "-prior.txt";
            var bytes = book.store().readCommittedEvidence(id, path, 4 << 20).orElseThrow();
            String view = StudioSearchHistory.report(book, run);
            assertTrue(view.contains("匹配（检索页 1）"), view);
            assertEquals(i == 1, view.contains(DERIVATIVE));
            assertFalse(view.contains("旧回执"));
            // Change both the retrieved page and the citation. The table still matches itself.
            String changed = new String(bytes, UTF_8).replace("example.org/path1", "example.org/path7");
            assertTrue(changed.contains("检索页 1  https://example.org/path7"));
            book.store().saveEvidence(id, path, changed.getBytes(UTF_8));
            assertArrayEquals(changed.getBytes(UTF_8), book.store().readCommittedEvidence(id, path, 4 << 20).orElseThrow());
            String rejected = StudioSearchHistory.report(book, run);
            assertTrue(rejected.contains("开题回执与本机存档无法核对"), rejected);
            assertFalse(rejected.contains("example.org"));
            assertFalse(rejected.contains(DERIVATIVE));
            assertFalse(rejected.contains("旧回执"));
            if (i == 0) {
                book.saveRun(id, run.derive());
                run = collide(List.of("https://example.org/path1"));
            }
        }
    }

    @Test void uncommittedTextIsRejectedAndEvenArchivedPrivateFieldsStayHidden() throws Exception {
        var run = collide(List.of(), true);
        String path = run.history().getLast().report().receipts().getFirst().location();
        Path file = book.store().open(id).directory().resolve(path);
        String original = Files.readString(file);
        String dirty = original.replace("合成期刊目录", "合成目录".repeat(1500) + "viewer@example.org")
                .replace("path length", "F:\\local\\home").replace("简单无向图", "token: private-value")
                .replace("尚未查阅非英文文献", "文献".repeat(3000) + "local/path/private");
        book.store().saveEvidence(id, path, dirty.getBytes(UTF_8));
        String view = StudioSearchHistory.report(book, run);
        assertTrue(view.contains("旧回执未记录内容摘要"), view);
        assertTrue(view.contains("内容已隐藏"), view);
        assertTrue(view.contains("树上两点间的路径唯一"));
        for (String hidden : List.of("viewer@", "F:", "private-value", "合成目录", "local/path", "文献文献"))
            assertFalse(view.contains(hidden));
        Files.writeString(file, original);
        String uncommitted = StudioSearchHistory.report(book, run);
        assertTrue(uncommitted.contains("无法核对"), uncommitted);
        assertFalse(uncommitted.contains("合成期刊目录"));
    }

    @Test void skippedOpeningIsNotEvidence() throws Exception {
        String revision = Stage.revisionOf(book, id);
        var run = book.run(id).orElseThrow().dispatch(revision, "opening");
        var skipped = book.saveRun(id, run.finish(run.pending().id(), StepReport.unverified(revision, PRIVATE_REPLY)).skip());
        String view = StudioSearchHistory.report(book, skipped);
        assertTrue(view.contains("已人工跳过，本步未核验"));
        assertFalse(view.contains("viewer@"));
    }

    @Test void publicDocumentLocatorsAndNoMatchSurviveHistoryButScopeMustComeFromTheReceipt() throws Exception {
        String receipt = """
                # 检索与前作对照
                检索日期 2026-12-29
                检索范围（客户端回传） example.org
                ## 本轮检索页来源（客户端回传）
                网址比对保留公开文献参数和定位，隐藏私人查询。
                检索页 1  https://example.org/paper?id=14#page=2
                主笔在本轮检索范围内未发现匹配前作。检索有局限，不能据此断言首创。
                """;
        var view = StudioSearchHistory.opening(receipt.getBytes(UTF_8), false, true);
        assertTrue(view.contains("https://example.org/paper?id=14#page=2"));
        assertTrue(view.contains("未发现匹配前作"));
        assertThrows(IOException.class, () -> StudioSearchHistory.opening(receipt.getBytes(UTF_8), true, false));
        assertThrows(IOException.class, () -> StudioSearchHistory.opening(
                receipt.replace("） example.org", "） other.example.org").getBytes(UTF_8), false, true));
    }

    @Test void oldSurveyStillShowsTheComparisonButItsReceiptCannotBeReusedForADerivative() throws Exception {
        var run = collide(List.of(), true);
        var report = run.history().getLast().report();
        String path = report.receipts().getFirst().location();
        byte[] bytes = book.store().readCommittedEvidence(id, path, 4 << 20).orElseThrow();
        String truncated = new String(bytes, UTF_8).replace("\n无可用回传\n", "\n无可用回传\n仅核对前 128 条回传记录。\n");
        assertTrue(StudioSearchHistory.opening(truncated.getBytes(UTF_8), true, false)
                .contains("仅核对前 128 条回传记录。"));
        String oldPolicy = truncated.replace("网址比对保留公开文献参数和定位，隐藏私人查询。", "按去除查询参数和片段的公开网址比对。")
                .replace("https://example.org/path1#section", "https://example.org/path1#page=4");
        assertTrue(oldPolicy.contains("#page=4"));
        assertFalse(StudioSearchHistory.opening(oldPolicy.getBytes(UTF_8), true, false).contains("#page=4"));
        String legacy = new String(bytes, UTF_8)
                .replaceFirst("(?s)## 本轮检索页来源.*?以下前作信息与比较来自模型答复", "以下对照来自本轮联网检索答复")
                .replaceAll("(?m)^检索页对照 .*$|^未匹配编号 .*$", "");
        book.store().saveEvidence(id, path, legacy.getBytes(UTF_8));
        String old = StudioSearchHistory.report(book, run);
        assertTrue(old.contains("旧回执未记录内容摘要"), old);
        assertTrue(old.contains("旧记录未附检索页"), old);
        assertTrue(old.contains("无可用回传"));
        assertTrue(old.contains("树上两点间的路径唯一"));

        var derived = run.derive().dispatch(report.revision(), "opening");
        var forged = book.saveRun(id, derived.finish(derived.pending().id(), report));
        String rejected = StudioSearchHistory.report(book, forged);
        assertTrue(rejected.contains("开题回执与本机存档无法核对"), rejected);
        assertFalse(rejected.contains("树上两点间的路径唯一"));
    }

    @Test void workflowMustItselfAgreeWithGitButFailureIsLocalToTheViewer() throws Exception {
        var run = collide(List.of());
        Path workflow = book.store().open(id).directory().resolve("research/workflow/state.json");
        Files.writeString(workflow, Files.readString(workflow) + "\n");
        assertEquals(run, book.run(id).orElseThrow());
        String view = StudioSearchHistory.report(book, run);
        assertTrue(view.contains("可继续查看研究历程"), view);
        assertFalse(view.contains("合成期刊目录"));
        assertFalse(view.contains(profile.toString()));
    }

    private ResearchRun journal(List<String> pages) throws IOException {
        return journal(pages, sample());
    }

    @Test void singleWritingReferenceShowsMissingFieldsAndLinksWithoutSuggestingSubmission() throws Exception {
        var data = sample();
        data.withArray("routes").remove(2);
        data.withArray("routes").remove(1);
        var row = (ObjectNode) data.at("/routes/0");
        row.remove(List.of("AI署名", "AI署名来源", "名额来源"));
        row.put("可预留", "否");
        var run = journal(List.of("https://synthetic.invalid/evidence"), data);
        String view = StudioSearchHistory.report(book, run);
        for (String text : List.of("【写作参考】主投", "待补项目  AI署名、AI署名来源、名额来源", "未预留名额",
                "名额来源 · 待补来源", "费用来源 · 未列出此页", "https://synthetic.invalid/cost", "共 11 栏"))
            assertTrue(view.contains(text), view);
        assertFalse(view.contains("【当时首投】"));
        assertEquals("", StudioSubmissionExport.suggestedJournal(book, HOME, profile, run, id, 1));
    }

    private ResearchRun journal(List<String> pages, ObjectNode data) throws IOException {
        return journal(pages, data, false);
    }

    private ResearchRun journal(List<String> pages, ObjectNode data, boolean legacy) throws IOException {
        book.store().saveDraft(id, "A path in a tree.", null);
        String revision = Stage.revisionOf(book, id);
        var run = book.run(id).orElseThrow().dispatch(revision, "opening");
        var skipped = run.finish(run.pending().id(), StepReport.unverified(revision, PRIVATE_REPLY)).skip();
        String rules = new RuleLoader(HOME.resolve("math_research_public"))
                .snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, skipped.dispatch(revision, rules));
        var context = new Stage.Context(book, HOME, profile, pending, 1, 70, revision);
        var answer = new Stage.Answer(data, "journal-request", true, Instant.now(), Instant.now(),
                false, Meaning.COMPLETE, pages);
        var evidence = new JournalStage().apply(context, answer, null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var receipts = legacy ? evidence.receipts().stream().map(r -> new StepReport.Receipt(r.check(), r.revision(),
                r.source(), r.location().split("#sources=", 2)[0])).toList() : evidence.receipts();
        var report = new StepReport(revision, "选刊完成", Meaning.COMPLETE, "选刊完成", List.of(), receipts);
        var saved = book.saveRun(id, pending.finish(pending.pending().id(), report));
        assertEquals(3, saved.step());
        return saved;
    }

    static ObjectNode sample() {
        var data = JSON.createObjectNode();
        var routes = data.putArray("routes");
        for (String tier : List.of("主投", "冲刺", "备选")) {
            var row = routes.addObject().put("期刊", "Example " + routes.size()).put("路线", "regular")
                    .put("级别", tier).put("分区体系", "测试分区").put("学科", "图论").put("分区版本", "样本")
                    .put("分区", "三区").put("匹配", "是").put("理由", "该刊发表过类似有限树引理")
                    .put("AI研究", "允许").put("AI写作", "允许").put("AI披露", "要求").put("AI署名", "禁止")
                    .put("AI代投", "禁止").put("名额", "1").put("冷却天数", "0").put("冷却适用", "否")
                    .put("触发条件", "拒稿日").put("开放获取", "否").put("费用", "0").put("币种", "USD")
                    .put("条款支持", "是").put("费用有据", "是").put("可预留", "是")
                    .put("本稿录用区间", "21-39").put("不确定性", "小样本判断");
            for (String item : List.of("分区", "同类成果", "AI研究", "AI写作", "AI披露", "AI署名", "AI代投",
                    "名额", "冷却", "费用", "录用估计")) {
                row.put(item + "来源", "https://synthetic.invalid/" + (item.equals("费用") ? "cost" : "evidence")
                        + " | 合成检索依据 " + item + " | " + LocalDate.now() + " | " + LocalDate.now().plusDays(7));
            }
        }
        return data;
    }

    @Test void olderSurveyUsesItsOwnReceiptAndRejectsAnUnrelatedDigestEvenIfCommitted() throws Exception {
        var saved = journal(List.of("https://synthetic.invalid/cost?campaign=ignored"));
        book.store().saveDraft(id, "An extended argument.", null);
        String view = StudioSearchHistory.report(book, saved);
        for (String text : List.of("第 1 版（旧版，当前第 2 版）", "【当时首投】主投 · 期刊「Example 1」 · 路线「regular」",
                "费用来源 · 列出此页", "AI研究来源 · 未列出此页", "另有 30 栏需补核", "https://synthetic.invalid/cost"))
            assertTrue(view.contains(text), view);
        for (String text : List.of("合成检索依据", "campaign", "first-choice.json", "viewer@", "journal-request"))
            assertFalse(view.contains(text), view);

        String original = new String(book.store().readCommittedEvidence(id, SURVEY, 1 << 20).orElseThrow(), UTF_8);
        book.store().saveEvidence(id, SURVEY, original.replaceFirst("[0-9a-f]{64}", "0".repeat(64)).getBytes(UTF_8));
        String mismatch = StudioSearchHistory.report(book, saved);
        assertTrue(mismatch.contains("存档摘要或对照表无法核对"), mismatch);
        assertFalse(mismatch.contains("synthetic.invalid"));
    }

    @Test void emptyJournalMetadataNeverMeansNoSearch() throws Exception {
        String view = StudioSearchHistory.report(book, journal(List.of()));
        assertTrue(view.contains("无可用回传"), view);
        assertTrue(view.contains("无可用页面清单"), view);
        assertTrue(view.contains("另有 33 栏需补核"));
        assertTrue(view.contains("当时首投有 2 个不同的可比对登记页，无可用回传，均需补核。"), view);
        assertTrue(view.contains("未匹配也不能断定未检索"), view);
        assertFalse(view.contains("清单列出 0 个"), view);
        assertFalse(view.contains("旧回执"));
    }

    @Test void fivePagesCanMatchThirteenColumnsWithoutDisclosingSearchOrReplyText() throws Exception {
        var data = sample();
        var fields = List.of("分区来源", "同类成果来源", "AI研究来源", "AI写作来源", "AI披露来源",
                "AI署名来源", "AI代投来源", "名额来源", "冷却来源", "费用来源", "录用估计来源");
        for (int i = 0; i < 3; i++) {
            var row = (ObjectNode) data.at("/routes/" + i);
            row.put("理由", "不公开的中文正文 English manuscript body");
            for (int j = 0; j < fields.size(); j++) {
                String key = fields.get(j);
                String path = j < (i == 0 ? 5 : 4) ? "listed-" + j : "missing-" + i + "-" + j;
                row.put(key, "https://synthetic.invalid/" + path + "?catalog=" + i + "#section"
                        + row.path(key).asText().substring(row.path(key).asText().indexOf(" | ")));
            }
        }
        String view = StudioSearchHistory.report(book, journal(List.of(
                "https://synthetic.invalid/listed-0", "https://synthetic.invalid/listed-1",
                "https://synthetic.invalid/listed-2", "https://synthetic.invalid/listed-3",
                "https://synthetic.invalid/listed-4", "https://synthetic.invalid/listed-4?repeat=y",
                "http://localhost/internal", "https://viewer@example.org/private",
                "https://synthetic.invalid/missing-0-5?token=private-value"), data));
        for (String text : List.of("共列出 5 个可比对页面", "共 33 栏，其中 13 栏的网址在清单中，另有 20 栏需补核",
                "全表有 25 个不同的可比对登记页，清单列出 5 个，20 个待核。",
                "当时首投有 11 个不同的可比对登记页，清单列出 5 个，6 个待核。",
                "投稿前请核对当时首投的AI署名来源、AI代投来源、名额来源、冷却来源、费用来源、录用估计来源，确认原文和适用范围。",
                "页数不能说明搜索次数")) assertTrue(view.contains(text), view);
        for (String text : List.of("中文正文", "English manuscript", "合成检索依据", "catalog", "#section", "repeat=",
                "localhost", "viewer@", "private-value", "journal-request")) assertFalse(view.contains(text), view);
    }

    @Test void unrelatedPagesAndOtherRoutesCannotTriggerAFirstChoiceWarning() throws Exception {
        var data = sample();
        var other = (ObjectNode) data.at("/routes/1");
        other.put("费用来源", other.path("费用来源").asText().replace("/cost", "/other-cost"));
        String view = StudioSearchHistory.report(book, journal(List.of("https://synthetic.invalid/evidence",
                "https://synthetic.invalid/cost", "https://unrelated.invalid/visited"), data));
        assertTrue(view.contains("共列出 3 个可比对页面"), view);
        assertTrue(view.contains("全表有 3 个不同的可比对登记页，清单列出 2 个，1 个待核。"), view);
        assertTrue(view.contains("当时首投有 2 个不同的可比对登记页，清单列出 2 个，0 个待核。"), view);
        assertFalse(view.contains("投稿前请核对当时首投"), view);
        assertFalse(view.contains("unrelated.invalid"), view);
    }

    @Test void recommittedSelfConsistentReplacementIsRejectedWithoutChangingTheFirstChoice() throws Exception {
        var saved = journal(List.of());
        var context = new Stage.Context(book, HOME, profile, saved, 1, 70, Stage.revisionOf(book, id));
        var chosen = JournalStage.firstChoice(context);
        byte[] original = book.store().readCommittedEvidence(id, SURVEY, 1 << 20).orElseThrow();
        // Same archive hash, same rows and totals. This would be a valid report for an unrelated search page.
        String changed = new String(original, UTF_8).replace("本轮未回传检索来源网址。", "本轮检索元数据共列出 1 个可比对页面。")
                .replace("无可用页面清单", "未列出此页");
        assertEquals(33, changed.lines().filter(line -> line.endsWith("| 未列出此页 |")).count());
        book.store().saveEvidence(id, SURVEY, changed.getBytes(UTF_8));
        assertArrayEquals(changed.getBytes(UTF_8), book.store().readCommittedEvidence(id, SURVEY, 1 << 20).orElseThrow());
        String rejected = StudioSearchHistory.report(book, saved);
        assertTrue(rejected.contains("存档摘要或对照表无法核对"), rejected);
        assertFalse(rejected.contains("synthetic.invalid"));
        assertFalse(rejected.contains("旧回执"));
        assertEquals(chosen, JournalStage.firstChoice(context));
        book.store().saveEvidence(id, SURVEY, original);
        assertTrue(StudioSearchHistory.report(book, saved).contains("无可用页面清单"));
    }

    @Test void aSameNameRouteCannotImpersonateTheFirstChoiceWithItsLabel() throws Exception {
        var data = sample();
        var first = (ObjectNode) data.at("/routes/0");
        first.put("ISSN", "1234-5679");
        data.withArray("routes").add(first.deepCopy().put("路线", "regular（本轮首投）")
                .put("级别", "备选").put("ISSN", "2434-561X"));
        String view = StudioSearchHistory.report(book, journal(List.of(), data));
        assertEquals(1, view.lines().filter(line -> line.contains("【当时首投】")).count());
        assertTrue(view.contains("第 1 条【当时首投】主投 · 期刊「Example 1」 · 路线「regular」 · ISSN 1234-5679"));
        assertTrue(view.contains("第 4 条【其他候选】备选 · 期刊「Example 1」 · 路线「regular（本轮首投）」 · ISSN 2434-561X"));
    }

    @Test void largeSurveyRemainsReadableAndEditableAfterSelection() throws Exception {
        var data = sample();
        var rows = data.withArray("routes");
        var prototype = (ObjectNode) rows.get(2);
        while (rows.size() < 136) {
            rows.add(prototype.deepCopy().put("期刊", "Example " + (rows.size() + 1))
                    .put("理由", "数学演示".repeat(450)));
        }
        var saved = journal(List.of(), data);
        String report = StudioSearchHistory.report(book, saved);
        assertTrue(report.contains("第 136 条【其他候选】备选"));
        assertTrue(report.contains("共 1496 栏"));
        String form = VenueDesk.template(book, id, 1, HOME, profile);
        assertTrue(form.contains("期刊=Example 136"));
        assertTrue(VenueDesk.save(book, id, 1, HOME, profile, form).startsWith("已保存"));
    }

    @Test void rejectedComparisonsKeepTheirSourcesWithoutBecomingFallbacks() throws Exception {
        var data = sample();
        var routes = data.withArray("routes");
        for (int i : List.of(1, 2)) {
            ((ObjectNode) routes.get(i)).put("匹配", "否").put("条款支持", "否").put("可预留", "否")
                    .put("理由", "本轮只作对照");
        }
        ObjectNode alternative = routes.get(0).deepCopy();
        routes.add(alternative.put("期刊", "Example 4").put("级别", "备选").put("理由", "曾经暂停收稿，现已复收"));
        String view = StudioSearchHistory.report(book, journal(List.of(), data));
        assertTrue(view.contains("第 1 条【当时首投】主投"));
        assertTrue(view.contains("第 2 条【仅作比较，暂不推荐】冲刺"));
        assertTrue(view.contains("第 3 条【仅作比较，暂不推荐】备选"));
        assertTrue(view.contains("第 4 条【其他候选】备选"));
        assertEquals(1, view.lines().filter(line -> line.contains("【其他候选】")).count());
        assertTrue(view.contains("共 44 栏"));
        assertFalse(view.contains("曾经暂停收稿"));
    }

    @Test void anExplicitNoOutweighsMissingJudgmentsAndUnknownValuesNeverConfirmARoute() {
        for (String key : List.of("匹配", "条款支持", "费用有据", "可预留")) {
            var route = (ObjectNode) sample().at("/routes/1");
            route.remove(key);
            assertEquals("【待核实】", StudioSearchHistory.comparisonLabel(route));
            route.put(key, "未查明");
            assertEquals("【待核实】", StudioSearchHistory.comparisonLabel(route));
            route.put(key, " 是 ");
            assertEquals("【其他候选】", StudioSearchHistory.comparisonLabel(route));
            route.put(key, " 否 ");
            assertEquals("【仅作比较，暂不推荐】", StudioSearchHistory.comparisonLabel(route));
            assertEquals("【仅作比较，暂不推荐】",
                    StudioSearchHistory.comparisonLabel(JSON.createObjectNode().put(key, "否")));
        }
    }

    @Test void historicalChoiceSurvivesAReorderedTableAndManualSwitch() throws Exception {
        var saved = journal(List.of());
        var context = new Stage.Context(book, HOME, profile, saved, 1, 70, Stage.revisionOf(book, id));
        String history = StudioSearchHistory.report(book, saved);
        assertTrue(history.contains("第 1 条【当时首投】主投"));
        assertTrue(history.contains("第 2 条【其他候选】冲刺"));
        assertTrue(history.contains("当前首投请查看选刊表"));
        String form = VenueDesk.template(book, id, 1, HOME, profile);
        int first = form.indexOf("[期刊]");
        int second = form.indexOf("[期刊]", first + 1);
        int third = form.indexOf("[期刊]", second + 1);
        String reordered = form.substring(0, first) + form.substring(second, third)
                + form.substring(first, second) + form.substring(third);
        assertTrue(VenueDesk.save(book, id, 1, HOME, profile, reordered).contains("已保存"));
        assertEquals("Example 2", JournalStage.firstChoice(context).journal());
        assertEquals(history, StudioSearchHistory.report(book, saved));
        var manual = VenueDesk.template(book, id, 1, HOME, profile).replace("首投=自动", "首投=Example 3 | regular");
        assertTrue(VenueDesk.save(book, id, 1, HOME, profile, manual).contains("玩家指定"));
        assertEquals("Example 3", JournalStage.firstChoice(context).journal());
        assertEquals(history, StudioSearchHistory.report(book, saved));
    }

    @Test void switchingPageStatesAcrossRoutesCannotBeHiddenByKeepingTheTotals() throws Exception {
        var saved = journal(List.of("https://synthetic.invalid/cost"), sample(), true);
        var context = new Stage.Context(book, HOME, profile, saved, 1, 70, Stage.revisionOf(book, id));
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        String legacy = StudioSearchHistory.report(book, saved);
        assertTrue(legacy.contains("旧回执仅绑定选刊记录，未保存附表摘要"), legacy);
        assertTrue(legacy.contains("费用来源 · 列出此页"));
        String original = new String(book.store().readCommittedEvidence(id, SURVEY, 1 << 20).orElseThrow(), UTF_8);
        String altered = original.replaceFirst("cost` \\| 列出此页", "cost` | 未列出此页")
                .replaceFirst("evidence` \\| 未列出此页", "evidence` | 列出此页");
        assertNotEquals(original, altered);
        book.store().saveEvidence(id, SURVEY, altered.getBytes(UTF_8));
        var view = StudioSearchHistory.report(book, saved);
        assertTrue(view.contains("存档摘要或对照表无法核对"));
        assertFalse(view.contains("synthetic.invalid"));
    }
}
