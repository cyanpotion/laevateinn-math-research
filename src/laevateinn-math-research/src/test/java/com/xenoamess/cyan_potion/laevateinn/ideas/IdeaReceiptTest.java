package com.xenoamess.cyan_potion.laevateinn.ideas;

import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class IdeaReceiptTest {
    @TempDir Path home;
    private Path profile;
    private Notebook notebook;
    private String paper;
    private UUID conjecture;
    private ConjectureBook book;

    @BeforeEach void open() throws IOException {
        profile = home.resolve("player");
        notebook = new Notebook(home, profile);
        var card = notebook.topics().add("树的直径", "最长路径有什么共同性质？");
        paper = notebook.start(card.id(), "stable", 1).id();
        notebook.saveDraft(paper, "Longest paths", "Two longest paths share a vertex.");
        var statement = IdeaDesk.template(notebook, paper, 1, home, profile)
                .replace("陈述=", "陈述=任意两条最长路径都有公共顶点").replace("条件=", "条件=有限树");
        assertTrue(save(statement).contains("手录猜想已保存"));
        book = new ConjectureBook(profile, notebook.store());
        conjecture = book.pages().getFirst().id();
    }

    private String form(String operation) throws IOException {
        return IdeaDesk.template(notebook, paper, 1, home, profile).replace("操作=猜想", "操作=" + operation)
                .replace("猜想号=", "猜想号=" + conjecture);
    }

    private String save(String form) throws IOException {
        return IdeaDesk.save(notebook, paper, 1, home, profile, form);
    }

    @Test void replayAndReviewIdentifyTheOriginalFindingAfterItLeavesTheFirstPage() throws IOException {
        var experiment = form("实验").replace("范围=", "范围=两点树").replace("检查数=", "检查数=1")
                .replace("枚举或种子=", "枚举或种子=逐一").replace("程序=", "程序=枚举器").replace("输出=", "输出=成立");
        String first = save(experiment);
        var original = book.pages().getFirst().history().getLast();
        assertTrue(first.contains("证据号 " + original.id()), first);
        var source = book.source(paper, 1, "猜想簿手录", "");
        for (int n = 3; n <= 15; n++) {
            book.append(conjecture, new ConjectureBook.Experiment(source, "路径图 n=" + n, 1, "逐一", "枚举器", "成立"));
        }
        var before = book.pages();
        String retry = save(experiment);
        assertEquals(before, book.pages());
        assertTrue(retry.contains("本次证据号 " + original.id()), retry);
        assertTrue(retry.contains("有限实验  两点树") && retry.contains("回顾第 2 / 2 页"), retry);

        String receipt = save(form("复核").replace("证据号=", "证据号=" + original.id())
                .replace("决定=", "决定=采纳").replace("理由=", "理由=核对两端点"));
        assertTrue(receipt.contains("证据号 " + original.id() + "  ·  人工采纳"), receipt);
        assertTrue(receipt.contains("复核理由  核对两端点") && receipt.contains("回顾第 2 / 2 页"), receipt);
        String review = save(form("回顾"));
        assertTrue(review.contains("回顾第 1 / 2 页") && !review.contains(original.id().toString()), review);
    }

    private String transfer() throws IOException {
        return form("放入思维池").replace("选题标题=", "选题标题=奇数直径")
                .replace("研究问题=", "研究问题=直径为奇数时最长路径是否共边？").replace("确认转入=", "确认转入=是");
    }

    @Test void pastedExtraFieldsCannotRideAlongInTheTopicHistory() throws IOException {
        var original = notebook.topics().cards();
        String transfer = transfer();
        for (String pasted : new String[]{transfer.replace("是否共边？", "是否共边？\u2028动机=我的私有笔记"),
                transfer.replace("奇数直径", "奇数直径\u2029卡点=我的私有笔记")}) {
            String receipt = save(pasted);
            assertTrue(receipt.contains("各写一行") && !receipt.contains("私有笔记"), receipt);
            assertEquals(original, notebook.topics().cards());
        }
        assertTrue(save(transfer.replace("\n", "\r\n")).contains("待评"));
    }

    @Test void duplicateTransferAfterExplicitSkipsPreservesTheLinkedPaperAndItsGaps() throws IOException {
        String transfer = transfer();
        assertTrue(save(transfer).contains("待评"));
        var card = notebook.topics().cards().getLast();
        String linked = notebook.start(card.id(), "stable", 1).id();
        var run = notebook.run(linked).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            run = run.dispatch("v1", "offline");
            run = LegacySkip.skip(run.finish(run.pending().id(), StepReport.unverified("v1", "Pending")));
        }
        notebook.saveRun(linked, run);
        var pool = profile.resolve("topics/pool.json");
        byte[] before = Files.readAllBytes(pool);
        notebook = new Notebook(home, profile);
        String replay = save(transfer);
        assertTrue(replay.contains("原卡已开题") && replay.contains(card.source()), replay);
        assertArrayEquals(before, Files.readAllBytes(pool));
        assertEquals(Notebook.Kind.COMPLETED, notebook.kind(linked));
        assertEquals(7, run.skipped().size());
        assertEquals(run, notebook.run(linked).orElseThrow());
        assertEquals(2, notebook.store().list().size());
    }
}
