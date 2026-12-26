package com.xenoamess.cyan_potion.laevateinn.ideas;

import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
}
