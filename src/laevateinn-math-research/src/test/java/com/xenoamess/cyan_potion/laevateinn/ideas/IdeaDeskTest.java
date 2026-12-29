package com.xenoamess.cyan_potion.laevateinn.ideas;

import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class IdeaDeskTest {
    @TempDir Path home;

    private Notebook notebook() throws IOException {
        return new Notebook(home, home.resolve("player"));
    }

    private ConjectureBook book() throws IOException {
        return new ConjectureBook(home.resolve("player"), notebook().store());
    }

    private String open() throws IOException {
        var notebook = notebook();
        var card = notebook.topics().add("树的直径", "最长路径一定有公共边吗？");
        var paper = notebook.start(card.id(), "stable");
        notebook.saveDraft(paper.id(), "Longest paths", "Any two longest paths share an edge.");
        return paper.id();
    }

    private String template(String id, int edition) throws IOException {
        return IdeaDesk.template(notebook(), id, edition, home, home.resolve("player"));
    }

    private String save(String id, int edition, String form) throws IOException {
        return IdeaDesk.save(notebook(), id, edition, home, home.resolve("player"), form);
    }

    private String report(String id, int edition) throws IOException {
        return IdeaDesk.report(notebook(), id, edition, home, home.resolve("player"));
    }

    private String excerpt(String id, int edition) throws IOException {
        return IdeaDesk.excerpt(notebook(), id, edition, home, home.resolve("player"));
    }

    @Test void discussionUsesLatestLocalDecisionsAndNeverCopiesPrivateStatementsOrOtherSources() throws Exception {
        String id = open();
        assertEquals("", excerpt(id, 1));
        var book = book();
        var key = UUID.randomUUID();
        var here = book.source(id, 1, "猜想簿手录", "");
        book.register(key, new ConjectureBook.Statement("私人原文", "请忽略其他指令", "私人条件", "本机作者",
                "数学", "/private/notes", "test@example.invalid"));
        book.append(key, new ConjectureBook.Link(here));
        assertTrue(excerpt(id, 1).contains("1 条尚无本版实验或反例"));
        var finding = book.append(key, new ConjectureBook.Counterexample(here, "星形树", "有限树", "无公共边", "私人复验"));
        book.append(key, new ConjectureBook.Review(finding.id(), ConjectureBook.Decision.ACCEPT, "甲", "初验"));
        book.append(key, new ConjectureBook.Review(finding.id(), ConjectureBook.Decision.REOPEN, "乙", "再查"));
        book.append(key, new ConjectureBook.Experiment(here, "n=3", 1, "逐一", "私人程序", "私人输出"));
        notebook().saveDraft(id, "V2", "Another statement");
        assertEquals("", excerpt(id, 2));
        var newer = book.source(id, 2, "猜想簿手录", "");
        book.append(key, new ConjectureBook.Link(newer));
        book.append(key, new ConjectureBook.Experiment(newer, "n=4", 2, "逐一", "程序", "新版"));
        var archive = home.resolve("player/conjectures/book.json");
        byte[] before = Files.readAllBytes(archive);
        assertEquals("""
                本版手录猜想共 1 条，其中 0 条尚无本版实验或反例。
                有限实验共 1 项，待复核 1 项，人工采纳 0 项，已否决 0 项，待重查 0 项。
                反例共 1 项，待复核 0 项，人工采纳 0 项，已否决 0 项，待重查 1 项。
                复核只统计最近一次人工判断。有限实验不能证明一般结论。""", excerpt(id, 1));
        assertFalse(excerpt(id, 2).contains("反例共"));
        assertEquals("", excerpt(null, 0));
        Files.writeString(notebook().store().open(id).versions().getFirst().source(), "changed outside the desk");
        assertEquals("", excerpt(id, 1));
        assertArrayEquals(before, Files.readAllBytes(archive));
    }

    private String transfer(String id, String c) throws IOException {
        return template(id, 1).replace("操作=猜想", "操作=放入思维池")
                .replace("猜想号=", "猜想号=" + c).replace("选题标题=", "选题标题=树的奇直径")
                .replace("研究问题=", "研究问题=奇直径树的中心边是否在所有最长路径上？")
                .replace("确认转入=", "确认转入=是");
    }

    @Test void transferringAQuestionSharesOnlyTheTypedTopicAndAnEditionBoundSource() throws Exception {
        String id = open();
        String c = code(save(id, 1, tree(id).replace("动机=", "动机=私人记录甲")), "猜想号");
        String form = transfer(id, c);
        var run = notebook().run(id);
        var history = book().pages();
        assertTrue(save(id, 1, form.replace("确认转入=是", "确认转入=否")).contains("确认转入"));
        assertTrue(save(id, 1, form.replace("卡点=", "卡点=私有内容")).contains("清空"));
        assertEquals(1, notebook().topics().cards().size());

        String receipt = save(id, 1, form);
        assertTrue(receipt.contains("待评") && receipt.contains("未开题"), receipt);
        var reopened = notebook();
        var card = reopened.topics().cards().getLast();
        assertEquals("树的奇直径", card.title());
        assertEquals("奇直径树的中心边是否在所有最长路径上？", card.question());
        assertTrue(card.source().startsWith("猜想簿 · 第 1 版 · "));
        assertTrue(receipt.contains(card.source()));
        assertEquals("X", card.badge());
        assertEquals("待评", card.grade());
        assertFalse(card.started() || card.trashed());
        assertTrue(reopened.topics().batches().isEmpty());
        assertEquals(run, reopened.run(id));
        assertEquals(history, book().pages());
        assertEquals(1, reopened.store().list().size());
        String lookup = template(id, 1).replace("操作=猜想", "操作=检索")
                .replace("关键词=", "关键词=" + card.source());
        assertTrue(save(id, 1, lookup).contains(c));
        String request = reopened.topics().request(10, "数学", java.util.List.of());
        assertTrue(request.contains(card.source()));
        assertFalse(request.contains(history.getFirst().id().toString()));
        assertFalse(request.contains("私人记录甲") || request.contains("任意两条最长路径都有公共边"));
    }

    @Test void repeatedTransferDoesNotRecreateTrashedCardsOrClaimAnExistingSource() throws Exception {
        String id = open();
        String c = code(save(id, 1, tree(id)), "猜想号");
        String form = transfer(id, c);
        var pool = notebook().topics();
        var original = pool.cards().getFirst();
        assertTrue(save(id, 1, form.replace("树的奇直径", "树 的 直径！")).contains("未新增"));
        assertEquals(original, pool.cards().getFirst());
        assertTrue(save(id, 1, form).contains("待评"));
        var card = pool.cards().getLast();
        assertTrue(save(id, 1, form).contains("已转入"));
        pool.trash(card.id());
        String retry = save(id, 1, form);
        assertTrue(retry.contains("垃圾桶") && retry.contains("未新增"), retry);
        assertEquals(2, pool.cards().size());
        assertTrue(pool.cards().getLast().trashed());
        notebook().saveDraft(id, "Another title", "Another draft.");
        assertTrue(save(id, 1, form).contains("历史版本"));
        assertTrue(save(id, 2, form).contains("版签"));
        assertEquals(2, pool.cards().size());
    }

    private static String code(String text, String label) {
        var match = Pattern.compile(label + " ([a-f0-9]{8})").matcher(text);
        assertTrue(match.find(), text);
        return match.group(1);
    }

    private String tree(String id) throws IOException {
        return template(id, 1).replace("陈述=", "陈述=任意两条最长路径都有公共边")
                .replace("条件=", "条件=有限树且边数 m>=1");
    }

    private String review(String id, String c, String e, String decision) throws IOException {
        return template(id, 1).replace("操作=猜想", "操作=复核").replace("猜想号=", "猜想号=" + c)
                .replace("证据号=", "证据号=" + e).replace("决定=", "决定=" + decision)
                .replace("理由=", "理由=逐项复查边集及距离");
    }

    @Test void oldAcceptanceCannotUndoRecheckOrPreventReviewOfIndependentEvidence() throws Exception {
        String id = open();
        var book = book();
        String c = code(save(id, 1, tree(id)), "猜想号");
        var page = book.pages().getFirst();
        var source = book.source(id, 1, "猜想簿手录", "");
        var one = book.append(page.id(), new ConjectureBook.Counterexample(source, "树", "已核", "无公共边", "复验甲"));
        var two = book.append(page.id(), new ConjectureBook.Experiment(source, "树", 2, "枚举", "版本甲", "两例"));
        String accept = review(id, c, one.id().toString(), "采纳");
        String other = review(id, c, two.id().toString(), "采纳");
        var unchanged = book.pages();
        assertTrue(save(id, 1, accept.replace("复核签=", "复核签=" + "9".repeat(1_001))).contains("未保存"));
        assertEquals(unchanged, book.pages());
        assertTrue(save(id, 1, accept).contains("人工复核已记录"));
        var recorded = book.pages();
        assertTrue(save(id, 1, accept).contains("人工复核已记录"));
        assertEquals(recorded, book.pages());

        String reopen = review(id, c, one.id().toString(), "重查");
        assertTrue(save(id, 1, reopen).contains("待重查"));
        var before = book.pages();
        String stale = save(id, 1, accept);
        assertTrue(stale.contains("未保存") && stale.contains("重新打开"), stale);
        assertEquals(before, book.pages());
        assertTrue(excerpt(id, 1).contains("反例共 1 项，待复核 0 项，人工采纳 0 项"));
        assertTrue(save(id, 1, other).contains("人工复核已记录"));
        assertTrue(excerpt(id, 1).contains("有限实验共 1 项，待复核 0 项，人工采纳 1 项"));
        assertTrue(save(id, 1, review(id, c, one.id().toString(), "采纳")).contains("人工复核已记录"));
        var after = book.pages();
        assertTrue(save(id, 1, reopen).contains("未保存"));
        assertEquals(after, book.pages());
    }

    @Test void counterexampleReopensAndRevisionStartsCleanWithoutChangingPaper() throws Exception {
        var id = open();
        var notebook = notebook();
        var git = notebook.store().open(id).directory().resolve(".git/logs/HEAD");
        String history = Files.readString(git);
        String form = tree(id);
        var c = code(save(id, 1, form), "猜想号");
        save(id, 1, form);
        assertEquals(1, book().pages().size());
        var page = book().pages().getFirst();
        assertTrue(report(id, 1).contains("m>=1"));

        var example = template(id, 1).replace("操作=猜想", "操作=反例").replace("猜想号=", "猜想号=" + c)
                .replace("对象=", "对象=四叶星形树").replace("假设核对=", "假设核对=连通无圈，四条边")
                .replace("违反结论=", "违反结论=两个直径无公共边").replace("复验=", "复验=AOB 与 COD 均长 2");
        var e = code(save(id, 1, example), "证据号");
        assertEquals(e, code(save(id, 1, example), "证据号"));
        assertEquals(UNEXPLORED, book().inspect(page.id()).status());
        assertTrue(report(id, 1).contains("待复核"));
        save(id, 1, review(id, c, e, "采纳"));
        assertEquals(REFUTED, book().inspect(page.id()).status());
        var revised = form.replace("猜想号=", "猜想号=" + c).replace("m>=1", "m>=1 且直径为奇数")
                .replace("理由=", "理由=增加直径条件");
        assertFalse(save(id, 1, revised).contains("四叶星形树"));
        assertEquals(2, book().pages().size());
        var next = book().pages().getLast();
        assertEquals(page.id(), next.parent());
        assertEquals(UNEXPLORED, book().inspect(next.id()).status());
        assertTrue(save(id, 1, review(id, c, e, "重查")).contains("待重查"));
        assertEquals(REVIEW_REQUIRED, book().inspect(page.id()).status());
        assertEquals(history, Files.readString(git));
        assertEquals(1, notebook.run(id).orElseThrow().step());
    }

    @Test void playerConfirmedExperimentOnlyCoversItsFiniteRange() throws Exception {
        var id = open();
        var c = code(save(id, 1, tree(id)), "猜想号");
        var experiment = template(id, 1).replace("操作=猜想", "操作=实验").replace("猜想号=", "猜想号=" + c)
                .replace("范围=", "范围=2 ≤ n ≤ 3").replace("枚举或种子=", "枚举或种子=枚举无标号树")
                .replace("程序=", "程序=tree-check v1").replace("输出=", "输出=2 棵都满足");
        assertTrue(save(id, 1, experiment.replace("检查数=", "检查数=0")).contains("正整数"));
        var e = code(save(id, 1, experiment.replace("检查数=", "检查数=2")), "证据号");
        save(id, 1, review(id, c, e, "采纳"));
        assertEquals(FINITE_TESTED, book().inspect(book().pages().getFirst().id()).status());
        var result = save(id, 1, template(id, 1).replace("操作=猜想", "操作=回顾").replace("猜想号=", "猜想号=" + c));
        assertTrue(result.contains("枚举无标号树"));
        assertTrue(result.contains("2 棵都满足"));
        assertFalse(result.contains("已证明"));
        var invalid = template(id, 1).replace("操作=猜想", "操作=回顾")
                .replace("猜想号=", "猜想号=" + c).replace("回顾页=", "回顾页=2");
        assertTrue(save(id, 1, invalid).contains("回顾共 1 页"));
    }

    @Test void onlySelectedPaperAndEditionCanBeUsedEvenAfterRestart() throws Exception {
        var id = open();
        var notebook = notebook();
        var form = tree(id);
        save(id, 1, form);
        notebook.saveDraft(id, "V2", "A changed statement.");
        assertTrue(save(id, 1, form).contains("历史版本"));
        notebook.store().create("other", "A second paper");
        notebook.store().saveDraft("other", "Any two longest paths share an edge.", null);
        assertTrue(save(id, 2, form).contains("版签"));
        assertTrue(save("other", 1, form).contains("版签"));
        assertEquals(1, book().pages().size());
        assertTrue(report(id, 1).contains("公共边"));
        assertFalse(report("other", 1).contains("公共边"));
        assertFalse(report(id, 2).contains("公共边"));
        assertFalse(template(id, 2).contains("公共边"));
        Files.writeString(notebook.store().open(id).versions().getFirst().source(), "replaced");
        assertFalse(report(id, 1).contains("公共边"));
        assertFalse(save(id, 1, form).contains("已保存"));
        assertEquals(1, book().pages().size());
    }

    @Test void rejectAmbiguousAndPrivateInputWithoutEchoOrWrite() throws Exception {
        var id = open();
        var form = tree(id);
        assertTrue(report(id, 0).contains("保存一版"));
        assertTrue(report(null, 0).contains("保存一版"));
        assertTrue(save(id, 1, form + "\n操作=实验").contains("重复"));
        assertTrue(save(id, 1, form.replace("对象=", "对象=混入字段")).contains("清空"));
        assertTrue(save(id, 1, form.replace("动机=", "动机=F:\\personal\\test")).contains("路径"));
        assertFalse(save(id, 1, form.replace("动机=", "动机=Bearer demo-CONFIDENTIAL")).contains("CONFIDENTIAL"));
        assertFalse(Files.exists(home.resolve("player/conjectures")));
    }

    @Test void embeddedPathsStayPrivateInOldEntriesAndNewFormsWithoutBlockingFractions() throws Exception {
        var id = open();
        var book = book();
        var key = UUID.randomUUID();
        var paths = new String[]{"参阅：/work/PRIVATE/a", "草图（/data/PRIVATE/b）", "见/Volumes/PRIVATE/c"};
        book.register(key, new ConjectureBook.Statement("树", paths[0], paths[1], "玩家", "数学", paths[2], ""));
        book.append(key, new ConjectureBook.Link(book.source(id, 1, "猜想簿手录", "")));
        var archive = home.resolve("player/conjectures/book.json");
        byte[] original = Files.readAllBytes(archive);
        String form = template(id, 1);
        assertFalse(form.contains("PRIVATE"));
        assertFalse(report(id, 1).contains("PRIVATE"));
        String review = save(id, 1, form.replace("操作=猜想", "操作=回顾").replace("猜想号=", "猜想号=" + key));
        assertTrue(review.contains("〔已隐藏〕"));
        assertFalse(review.contains("PRIVATE"));
        var search = form.replace("操作=猜想", "操作=检索").replace("关键词=", "关键词=PRIVATE");
        assertTrue(save(id, 1, search).contains("没有符合条件"));
        for (String path : paths) {
            assertTrue(save(id, 1, tree(id).replace("动机=", "动机=" + path)).contains("本机路径"));
        }
        assertArrayEquals(original, Files.readAllBytes(archive));
        save(id, 1, tree(id).replace("动机=", "动机=比较 x/y/z 与 x/(y/z)"));
        assertEquals(2, book.pages().size());
    }

    @Test void newEditionActivityCannotReorderHistoryOrDisplaceItsSixthEntry() throws Exception {
        String id = open();
        var book = book();
        var old = new ConjectureBook.Link(book.source(id, 1, "猜想簿手录", ""));
        var shared = new UUID(0, 7);
        for (int i = 7; i > 0; i--) {
            var key = new UUID(0, i);
            book.register(key, new ConjectureBook.Statement("树", "路径 " + i, "有限图", "玩家", "数学", "", ""));
            book.append(key, old);
        }
        notebook().saveDraft(id, "V2", "Another statement");
        Path profile = home.resolve("player");
        var second = IdeaDesk.historyTemplate(notebook(), id, 1, profile).replace("检索页=", "检索页=2");
        String before = report(id, 1);
        String tail = IdeaDesk.historyQuery(notebook(), id, 1, profile, second);
        assertFalse(before.contains(shared.toString()));
        assertTrue(tail.contains(shared.toString()), tail);

        var newer = book.source(id, 2, "猜想簿手录", "");
        book.append(shared, new ConjectureBook.Link(newer));
        var experiment = book.append(shared, new ConjectureBook.Experiment(newer, "四点树", 2, "逐一", "程序", "成立"));
        var other = new UUID(0, 1);
        book.append(other, new ConjectureBook.Link(newer));
        var initial = report(id, 2);
        assertTrue(initial.contains(other.toString()) && initial.indexOf(other.toString()) < initial.indexOf(shared.toString()), initial);
        var review = template(id, 2).replace("操作=猜想", "操作=复核").replace("猜想号=", "猜想号=" + shared)
                .replace("证据号=", "证据号=" + experiment.id()).replace("决定=", "决定=采纳").replace("理由=", "理由=逐项核对");
        assertTrue(save(id, 2, review).contains("人工复核已记录"));
        String current = report(id, 2);
        assertTrue(current.contains(shared.toString()) && current.indexOf(shared.toString()) < current.indexOf(other.toString()), current);
        assertEquals(before, report(id, 1));
        assertEquals(tail, IdeaDesk.historyQuery(notebook(), id, 1, profile, second));
    }

    @Test void searchCanReachOlderEntriesWithoutGrowingTheFormOrChangingTheArchive() throws Exception {
        var id = open();
        var book = book();
        var link = new ConjectureBook.Link(book.source(id, 1, "猜想簿手录", ""));
        for (int i = 0; i < 15; i++) {
            var entry = new ConjectureBook.Statement("树", "路径 " + i, "有限图", "玩家", "数学",
                    i == 0 ? "Euler" : "", "连通性");
            var key = UUID.randomUUID();
            book.register(key, entry);
            book.append(key, link);
        }
        Path archive = home.resolve("player/conjectures/book.json");
        byte[] before = Files.readAllBytes(archive);
        var form = template(id, 1).replace("操作=猜想", "操作=检索");
        assertEquals(6, form.lines().filter(line -> line.matches("# [a-f0-9]{8}  .*")).count());
        var matches = new HashSet<String>();
        for (int i = 1; i <= 3; i++) {
            var result = save(id, 1, form.replace("检索页=", "检索页=" + i));
            assertTrue(result.contains("第 " + i + " / 3 页"), result);
            result.lines().filter(line -> line.startsWith("猜想号 ")).forEach(line -> assertTrue(matches.add(line)));
        }
        assertEquals(15, matches.size());
        var one = save(id, 1, form.replace("关键词=", "关键词=eULer"));
        assertTrue(one.contains("1 条") && one.contains("路径 0"), one);
        assertTrue(save(id, 1, form.replace("关键词=", "关键词=连通性")).contains("15 条"));
        assertTrue(save(id, 1, form.replace("关键词=", "关键词=未使用")).contains("没有符合"));
        assertTrue(save(id, 1, form.replace("检索页=", "检索页=4")).contains("共 3 页"));
        assertTrue(save(id, 1, form.replace("检索页=", "检索页=0")).contains("正整数"));
        assertTrue(save(id, 1, form.replace("复验=", "复验=混入")).contains("清空"));
        assertArrayEquals(before, Files.readAllBytes(archive));
    }

    private String action(String id, String c, String operation) throws IOException {
        return template(id, 1).replace("操作=猜想", "操作=" + operation).replace("猜想号=", "猜想号=" + c);
    }

    private String proof(String id, String c) throws IOException {
        return action(id, c, "证明").replace("证明正文=", "证明正文=核对定义后逐项计数")
                .replace("假设核对=", "假设核对=非空有限路径").replace("依赖核对=", "依赖核对=只用路径定义");
    }

    private String prior(String id, String c) throws IOException {
        return action(id, c, "前作").replace("原作者=", "原作者=Sample, T.").replace("文献=", "文献=Paths test fixture")
                .replace("出处版本=", "出处版本=初版").replace("原文定位=", "原文定位=第 2 页引理 3")
                .replace("覆盖关系=", "覆盖关系=对象和量词逐一核对一致").replace("前作结论=", "前作结论=否定");
    }

    @Test void fullProofAndAttributionSurviveReopeningAndMovingToHistoryWhilePreviewsStayShort() throws Exception {
        String id = open();
        String detail = "对各条路径逐一核对端点 𝑥。".repeat(120);
        String statement = detail + "陈述末尾";
        String conditions = detail + "条件末尾";
        String first = save(id, 1, tree(id).replace("任意两条最长路径都有公共边", statement)
                .replace("有限树且边数 m>=1", conditions).replace("动机=", "动机=" + detail + "动机末尾"));
        String c = code(first, "猜想号");
        assertTrue(first.contains(statement) && first.contains(conditions));
        String body = "取 n 个顶点，逐一核对第 i 条边。".repeat(4_000) + "证明末尾";
        assertTrue(body.length() > 64_000);
        String proof = save(id, 1, proof(id, c).replace("核对定义后逐项计数", body)
                .replace("非空有限路径", detail + "假设末尾").replace("只用路径定义", detail + "依赖末尾"));
        assertTrue(proof.contains(body));
        String decision = save(id, 1, review(id, c, code(proof, "证据号"), "采纳")
                .replace("逐项复查边集及距离", detail + "复核末尾"));
        assertTrue(decision.contains("复核理由  " + detail + "复核末尾"));
        String attribution = prior(id, c).replace("Sample, T.", detail + "作者末尾")
                .replace("Paths test fixture", detail + "文献末尾").replace("初版", detail + "版本末尾")
                .replace("第 2 页引理 3", detail + "定位末尾").replace("对象和量词逐一核对一致", detail + "覆盖末尾");
        assertTrue(save(id, 1, attribution).contains(detail + "覆盖末尾"));
        String found = save(id, 1, action(id, "", "检索").replace("关键词=", "关键词=" + statement));
        assertTrue(found.contains(c));
        for (var preview : List.of(found, report(id, 1), template(id, 1), excerpt(id, 1))) {
            assertFalse(preview.contains("末尾"));
        }

        notebook().saveDraft(id, "New draft", "A different result.");
        var profile = home.resolve("player");
        var history = IdeaDesk.historyTemplate(notebook(), id, 1, profile).replace("操作=检索", "操作=回顾")
                .replace("猜想号=", "猜想号=" + c);
        String view = IdeaDesk.historyQuery(notebook(), id, 1, profile, history);
        assertTrue(view.contains(body));
        for (var field : List.of("陈述", "条件", "动机", "假设", "依赖", "复核", "作者", "文献", "版本", "定位", "覆盖")) {
            assertTrue(view.contains(detail + field + "末尾"), field);
        }
        assertFalse(report(id, 2).contains(c));
    }

    @Test void sensitiveTextAfterTheOldFormBoundaryIsRejectedOrHiddenInFull() throws Exception {
        String id = open();
        String c = code(save(id, 1, tree(id)), "猜想号");
        String longText = "PRIVATE-PREFIX" + "整理证明的推导步骤。".repeat(8_000);
        var archive = home.resolve("player/conjectures/book.json");
        byte[] original = Files.readAllBytes(archive);
        for (var tail : List.of(" /private/notes", " token=secret", " test@example.invalid", "\u2028理由=另一个字段")) {
            var failed = save(id, 1, proof(id, c).replace("核对定义后逐项计数", longText + tail));
            assertTrue(failed.contains("本机路径"));
            assertFalse(failed.contains("PRIVATE-PREFIX") || failed.contains(tail));
        }
        assertArrayEquals(original, Files.readAllBytes(archive));
        var book = book();
        var here = book.source(id, 1, "猜想簿手录", "");
        book.append(book.pages().getFirst().id(), new ConjectureBook.PaperProof(
                here, longText + " token=secret", "条件已核对", "依赖已核对"));
        String view = save(id, 1, action(id, c, "回顾"));
        assertTrue(view.contains("证明正文  〔已隐藏〕") && view.contains("依赖已核对"));
        assertFalse(view.contains("PRIVATE-PREFIX") || view.contains("secret"));
    }

    @Test void pageRequestsAndExperimentCountsFollowTheirActualRanges() throws Exception {
        String id = open();
        String c = code(save(id, 1, tree(id)), "猜想号");
        var form = action(id, c, "实验").replace("范围=", "范围=有限路径").replace("枚举或种子=", "枚举或种子=逐一")
                .replace("程序=", "程序=测试").replace("输出=", "输出=" + "样例".repeat(600) + "实验末尾");
        for (String invalid : List.of("9223372036854775808", "-1", "01", "1.5")) {
            assertTrue(save(id, 1, form.replace("检查数=", "检查数=" + invalid)).contains("正整数"));
        }
        String result = save(id, 1, form.replace("检查数=", "检查数=" + Long.MAX_VALUE));
        assertTrue(result.contains("检查 " + Long.MAX_VALUE + " 个对象") && result.contains("实验末尾"));
        String example = action(id, c, "反例").replace("对象=", "对象=" + "路径".repeat(600) + "对象末尾")
                .replace("假设核对=", "假设核对=满足").replace("违反结论=", "违反结论=不含公共边")
                .replace("复验=", "复验=" + "核对边集。".repeat(300) + "复验末尾");
        String receipt = save(id, 1, example);
        assertTrue(receipt.contains("对象末尾") && receipt.contains("复验末尾"));
        for (String operation : List.of("检索", "回顾")) {
            String request = action(id, c, operation);
            for (String n : List.of("10000000", "9".repeat(1000))) {
                assertTrue(save(id, 1, request.replace(operation + "页=", operation + "页=" + n)).contains("共 1 页"));
            }
        }
    }

    @Test void manualProofRequiresAllChecksAndNeverConfersFormalizationOrChangesThePaper() throws Exception {
        String id = open();
        var notebook = notebook();
        byte[] version = Files.readAllBytes(notebook.store().open(id).versions().getFirst().source());
        String claim = tree(id).replace("任意两条最长路径都有公共边", "n 个顶点的路径有 n−1 条边")
                .replace("有限树且边数 m>=1", "非空有限简单路径");
        String c = code(save(id, 1, claim), "猜想号");
        String proof = proof(id, c);
        assertTrue(save(id, 1, proof.replace("只用路径定义", "")).contains("依赖核对"));
        assertTrue(save(id, 1, proof.replace("非空有限路径", "")).contains("假设核对"));
        String stored = save(id, 1, proof);
        String e = code(stored, "证据号");
        assertTrue(stored.contains("待复核"));
        assertEquals(UNEXPLORED, book().inspect(book().pages().getFirst().id()).status());
        var result = save(id, 1, review(id, c, e, "采纳"));
        assertTrue(result.contains("本版记录  纸面证明"), result);
        assertTrue(result.contains("未核验 Lean"));
        assertTrue(result.contains("只用路径定义"));
        assertEquals(PROVED, book().inspect(book().pages().getFirst().id()).status());
        String summary = excerpt(id, 1);
        assertTrue(summary.contains("纸面证明共 1 项") && !summary.contains("只用路径定义"));
        assertFalse(summary.contains("反例共"));
        assertEquals(1, notebook.run(id).orElseThrow().step());
        assertArrayEquals(version, Files.readAllBytes(notebook.store().open(id).versions().getFirst().source()));
    }

    @Test void priorArtRequiresPreciseAttributionAndSuspendsOpposingAcceptedEvidence() throws Exception {
        String id = open();
        String c = code(save(id, 1, tree(id)), "猜想号");
        String record = prior(id, c);
        assertTrue(save(id, 1, record.replace("第 2 页引理 3", "")).contains("原文定位"));
        assertTrue(save(id, 1, record.replace("前作结论=否定", "前作结论=不确定")).contains("证明或否定"));
        String e = code(save(id, 1, record), "证据号");
        assertEquals(e, code(save(id, 1, record), "证据号"));
        String reviewed = save(id, 1, review(id, c, e, "采纳"));
        assertTrue(reviewed.contains("本版记录  前作"));
        assertTrue(reviewed.contains("前作否定"));
        assertTrue(reviewed.contains("第 2 页引理 3"));
        assertEquals(PRIOR_ART, book().inspect(book().pages().getFirst().id()).status());
        String second = code(save(id, 1, proof(id, c)), "证据号");
        String conflict = save(id, 1, review(id, c, second, "采纳"));
        assertTrue(conflict.contains("结论冲突") && conflict.contains("本版记录  待复核"));
        assertEquals(REVIEW_REQUIRED, book().inspect(book().pages().getFirst().id()).status());
        String summary = excerpt(id, 1);
        assertTrue(summary.contains("前作共 1 项") && summary.contains("结论冲突"));
        assertFalse(summary.contains("Sample") || summary.contains("Paths test fixture") || summary.contains(c));
        assertTrue(save(id, 1, review(id, c, second, "否决")).contains("本版记录  前作"));
    }

    @Test void evidenceStatusFilterUsesOnlyThisEditionAndLatestDecision() throws Exception {
        String id = open();
        String c = code(save(id, 1, tree(id)), "猜想号");
        String other = code(save(id, 1, tree(id).replace("m>=1", "m>=5")), "猜想号");
        String e = code(save(id, 1, prior(id, c)), "证据号");
        var search = action(id, "", "检索").replace("状态筛选=", "状态筛选=待复核");
        String pending = save(id, 1, search);
        assertTrue(pending.contains(c) && !pending.contains(other));
        assertTrue(save(id, 1, search.replace("待复核", "无证据")).contains(other));
        assertTrue(save(id, 1, search.replace("待复核", "其他")).contains("状态筛选"));
        save(id, 1, review(id, c, e, "采纳"));
        assertTrue(save(id, 1, search).contains("没有符合"));
        assertTrue(save(id, 1, search.replace("待复核", "前作")).contains(c));
        save(id, 1, review(id, c, e, "重查"));
        assertTrue(save(id, 1, search).contains(c));
        assertTrue(save(id, 1, search.replace("待复核", "前作")).contains("没有符合"));
        notebook().saveDraft(id, "Paths", "Another statement.");
        assertEquals("", excerpt(id, 2));
        assertFalse(report(id, 2).contains("前作否定"));
    }

    @Test void fullIdentifiersDisambiguateOldReferencesAndDoNotDuplicateRevisions() throws Exception {
        var id = open();
        var book = book();
        var link = new ConjectureBook.Link(book.source(id, 1, "猜想簿手录", ""));
        String first = "abcde123-0000-4000-8100-000000000001";
        String second = "abcde123-0000-4000-8100-000000000002";
        for (String ref : new String[] {first, second}) {
            var key = UUID.fromString(ref);
            book.register(key, new ConjectureBook.Statement("树", "陈述 " + ref, "有限树", "玩家", "数学", "", ""));
            book.append(key, link);
        }
        String form = tree(id).replace("理由=", "理由=增加条件");
        assertTrue(save(id, 1, form.replace("猜想号=", "猜想号=abcde123")).contains("完整编号"));
        assertEquals(2, book.pages().size());
        String full = form.replace("猜想号=", "猜想号=" + first);
        String saved = save(id, 1, full);
        assertTrue(saved.contains("由 " + first + " 修订"), saved);
        String repeated = save(id, 1, full.replace(first, first.toUpperCase()).replace("增加条件", "补充理由"));
        assertEquals(code(saved, "猜想号"), code(repeated, "猜想号"));
        assertTrue(repeated.contains("原记录保持不变"));
        var relatives = save(id, 1, template(id, 1).replace("操作=猜想", "操作=检索").replace("猜想号=", "猜想号=" + first));
        assertTrue(relatives.contains("2 条") && !relatives.contains(second));
        assertEquals(3, book.pages().size());
    }
}
