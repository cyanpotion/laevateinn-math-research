package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the same paper selection and form dispatch as the desktop conjecture book. */
final class IdeasFlowTest {
    @TempDir Path game;

    private Path profile() { return game.resolve("profile"); }

    private static String draft(Notebook notebook, String subject) throws IOException {
        var card = notebook.topics().add(subject, "Study simple paths in " + subject);
        String id = notebook.start(card.id(), "stable").id();
        notebook.saveDraft(id, 0, "Paths", "Conjecture. Every two longest paths share an edge.");
        return id;
    }

    private String form(Notebook notebook, String id, String action) throws IOException {
        return StudioAssistantActions.template("ideas", notebook, id, 1, game, profile())
                .replace("操作=猜想", "操作=" + action);
    }

    private String submit(Notebook notebook, String id, String form) throws IOException {
        return StudioAssistantActions.save("ideas", notebook, id, 1, game, profile(), form);
    }

    private String history(Notebook notebook, String id, String form) throws IOException {
        return StudioAssistantActions.save("ideashistory", notebook, id, 1, game, profile(), form);
    }

    private static String reference(String response) {
        var match = Pattern.compile("猜想号 ([a-f0-9-]{36})").matcher(response);
        assertTrue(match.find(), response);
        return match.group(1);
    }

    @Test void previousEditionAllowsPagedSearchAndEvidenceReviewButNoEditsOrTransfers() throws IOException {
        var notebook = new Notebook(game, profile());
        String id = draft(notebook, "Trees");
        String original = form(notebook, id, "猜想").replace("陈述=", "陈述=最长路径有公共边")
                .replace("条件=", "条件=有限树").replace("动机=", "动机=考察中心边").replace("卡点=", "卡点=偶直径");
        String ref = reference(submit(notebook, id, original));
        String counterexample = form(notebook, id, "反例").replace("猜想号=", "猜想号=" + ref)
                .replace("对象=", "对象=四叶星形树").replace("假设核对=", "假设核对=连通无圈")
                .replace("违反结论=", "违反结论=只交于中心").replace("复验=", "复验=叶间距离均为二");
        String receipt = submit(notebook, id, counterexample);
        var match = Pattern.compile("证据号 ([a-f0-9-]{36})").matcher(receipt);
        assertTrue(match.find(), receipt);
        String evidence = match.group(1);
        String review = form(notebook, id, "复核").replace("猜想号=", "猜想号=" + ref)
                .replace("证据号=", "证据号=" + evidence).replace("决定=", "决定=采纳").replace("理由=", "理由=核实两条直径");
        assertTrue(submit(notebook, id, review).contains("人工采纳"));
        String experiment = form(notebook, id, "实验").replace("猜想号=", "猜想号=" + ref)
                .replace("检查数=", "检查数=1").replace("枚举或种子=", "枚举或种子=逐一")
                .replace("程序=", "程序=枚举器").replace("输出=", "输出=成立");
        for (int n = 2; n <= 13; n++) {
            assertTrue(submit(notebook, id, experiment.replace("范围=", "范围=路径图 n=" + n)).contains("手录证据已保存"));
        }
        for (int n = 1; n <= 6; n++) {
            reference(submit(notebook, id, original.replace("有限树", "有限树且直径为 " + n)));
        }
        String transfer = form(notebook, id, "放入思维池").replace("猜想号=", "猜想号=" + ref)
                .replace("选题标题=", "选题标题=奇直径").replace("研究问题=", "研究问题=中心边是否唯一")
                .replace("确认转入=", "确认转入=是");
        notebook.saveDraft(id, 1, "Updated paths", "The diameter is odd.");

        var reopened = new Notebook(game, profile());
        Path archive = profile().resolve("conjectures/book.json");
        Path head = reopened.store().open(id).directory().resolve(".git/logs/HEAD");
        byte[] saved = Files.readAllBytes(archive);
        String log = Files.readString(head);
        var cards = reopened.topics().cards();
        assertFalse(StudioAssistantActions.report("ideas", reopened, id, 1, game, profile()).contains(ref));
        String search = StudioAssistantActions.template("ideashistory", reopened, id, 1, game, profile());
        assertTrue(search.contains("操作=检索") && !search.contains("复核签="), search);
        String found = history(reopened, id, search.replace("检索页=", "检索页=2"));
        assertTrue(found.contains("第 2 / 2 页") && found.contains(ref), found);
        String recall = search.replace("操作=检索", "操作=回顾").replace("猜想号=", "猜想号=" + ref);
        assertFalse(history(reopened, id, recall).contains(evidence));
        String detail = history(reopened, id, recall.replace("回顾页=", "回顾页=2"));
        assertTrue(detail.contains("回顾第 2 / 2 页") && detail.contains(evidence), detail);
        assertTrue(detail.contains("四叶星形树") && detail.contains("核实两条直径"), detail);
        assertTrue(detail.contains("考察中心边") && detail.contains("偶直径"), detail);

        assertThrows(IOException.class, () -> submit(reopened, id, original));
        assertThrows(IOException.class, () -> StudioAssistantActions.excerpt("ideas", reopened, id, 1, game, profile()));
        assertThrows(IOException.class, () -> StudioAssistantActions.template("ideashistory", reopened, id, 2, game, profile()));
        for (String write : new String[]{original.replace("有限树", "无限树"), counterexample,
                review.replace("决定=采纳", "决定=重查"), transfer}) {
            assertTrue(history(reopened, id, write).contains("历史版本仅供检索和回顾"));
        }
        String latest = StudioAssistantActions.template("ideas", reopened, id, 2, game, profile());
        assertTrue(history(reopened, id, latest.replace("操作=猜想", "操作=检索")).contains("版签"));
        assertFalse(StudioAssistantActions.report("ideas", reopened, id, 2, game, profile()).contains(ref));
        assertArrayEquals(saved, Files.readAllBytes(archive));
        assertEquals(log, Files.readString(head));
        assertEquals(cards, reopened.topics().cards());
    }

    @Test void identicalDraftsKeepSeparateHypothesesAndReadOnlyRevisionSearchAfterRestart() throws IOException {
        var notebook = new Notebook(game, profile());
        String first = draft(notebook, "Trees");
        String second = draft(notebook, "Forests");
        assertEquals(notebook.store().readVersion(first, 1), notebook.store().readVersion(second, 1));
        Path head = notebook.store().open(first).directory().resolve(".git/logs/HEAD");
        String history = Files.readString(head);
        String statement = "任意两条最长路径都有公共边";
        String original = form(notebook, first, "猜想").replace("陈述=", "陈述=" + statement)
                .replace("条件=", "条件=有限树且边数 m>=1");
        String parent = reference(submit(notebook, first, original));
        String stale = submit(notebook, second, original);
        assertTrue(stale.contains("版签"), stale);
        String peer = reference(submit(notebook, second, form(notebook, second, "猜想")
                .replace("陈述=", "陈述=" + statement).replace("条件=", "条件=有限树且边数 m>=1")));
        assertNotEquals(parent, peer);
        String revision = submit(notebook, first, original.replace("猜想号=", "猜想号=" + parent)
                .replace("m>=1", "m>=1 且直径为奇数").replace("理由=", "理由=排除星形树反例"));
        String child = reference(revision);
        assertNotEquals(parent, child);

        var reopened = new Notebook(game, profile());
        Path archive = profile().resolve("conjectures/book.json");
        byte[] saved = Files.readAllBytes(archive);
        String report = StudioAssistantActions.report("ideas", reopened, first, 1, game, profile());
        assertTrue(report.contains(parent) && report.contains(child), report);
        assertFalse(report.contains(peer));

        String branch = form(reopened, first, "检索").replace("猜想号=", "猜想号=" + parent);
        String family = submit(reopened, first, branch);
        assertTrue(family.contains("2 条") && family.contains(parent) && family.contains(child), family);
        assertFalse(family.contains(peer));
        String filtered = submit(reopened, first, branch.replace("关键词=", "关键词=奇数"));
        assertTrue(filtered.contains("1 条") && filtered.contains(child), filtered);
        String peerSearch = form(reopened, second, "检索");
        assertTrue(submit(reopened, second, peerSearch.replace("关键词=", "关键词=奇数")).contains("没有符合"));
        String own = submit(reopened, second, peerSearch);
        assertTrue(own.contains(peer) && !own.contains(parent) && !own.contains(child), own);
        assertEquals(family, submit(reopened, first, branch));
        assertArrayEquals(saved, Files.readAllBytes(archive));
        assertEquals(history, Files.readString(head));
    }
}
