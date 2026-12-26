package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ReviewDeskTest {
    private static final Path HOME = Path.of("");
    @TempDir Path root;

    private String paper(Notebook notebook, String title) throws IOException {
        var card = notebook.topics().add(title, title + " · Which trees have exactly two leaves?");
        var paper = notebook.start(card.id(), "stable");
        notebook.saveDraft(paper.id(), title, "Consider a finite tree.");
        return paper.id();
    }

    private static String fill(String raw, String id) {
        return raw.replace("审稿编号=", "审稿编号=" + id)
                .replace("证据基准=", "证据基准=references-1")
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=4")
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=附件 B 第 3 行");
    }

    private static String clear(String filled) {
        return filled.replace("无建设性意见=", "无建设性意见=是")
                .replace("无实质改进空间=", "无实质改进空间=是");
    }

    @Test
    void tracksIssuesAndReviewsAcrossEditionsWithoutGrantingWorkflowCredit() throws Exception {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var id = paper(book, "Tree paths");
        var run = book.run(id);
        assertTrue(ReviewDesk.report(book, id, 1, HOME, profile).contains("没有审稿记录"));
        assertFalse(Files.exists(profile.resolve("reviews")));

        String first = fill(ReviewDesk.template(book, id, 1, HOME, profile), "round-1")
                .replaceFirst("(?m)^意见=", "意见=未注明有限性的位置");
        ReviewDesk.save(book, id, 1, HOME, profile, first.replace("\n", "\r\n"));
        String report = ReviewDesk.report(book, id, 1, HOME, profile);
        assertTrue(report.contains("待修 1 条"), report);
        assertFalse(report.contains("有限性"));
        assertFalse(report.contains("附件 B"));
        assertFalse(report.contains(root.toString()));

        String second = clear(fill(ReviewDesk.template(book, id, 1, HOME, profile), "round-2"));
        assertTrue(second.contains("处理.1.1="));
        ReviewDesk.save(book, id, 1, HOME, profile, second);
        String pending = ReviewDesk.report(book, id, 1, HOME, profile);
        assertTrue(pending.contains("两轮原分与精确综合分一致"), pending);
        assertFalse(pending.contains("满足初筛"));
        assertTrue(pending.contains("待修 1 条"));

        book.saveDraft(id, "Tree paths", "Let T be a finite tree with two leaves.");
        String stale = ReviewDesk.report(book, id, 2, HOME, profile);
        assertTrue(stale.contains("尚无匹配的审稿"));
        assertTrue(stale.contains("源码已变"));
        assertThrows(IOException.class, () -> ReviewDesk.template(book, id, 1, HOME, profile));
        String third = clear(fill(ReviewDesk.template(book, id, 2, HOME, profile), "round-3"))
                .replace("处理.1.1=", "处理.1.1=补充有限性 | 见第二版第 1 行");
        ReviewDesk.save(book, id, 2, HOME, profile, third);
        var restored = new Notebook(root, profile);
        String after = ReviewDesk.report(restored, id, 2, HOME, profile);
        assertTrue(after.contains("满足初筛"), after);
        assertTrue(after.contains("不推进研究阶段"));
        assertTrue(after.contains("第 3 轮 · 第 2 版"));
        assertTrue(after.contains("第 2 轮 · 第 1 版"));
        Files.writeString(book.store().open(id).directory().resolve("manuscript/main.tex"), "unsaved edit");
        String changed = ReviewDesk.report(restored, id, 2, HOME, profile);
        assertFalse(changed.contains("满足初筛"));
        assertTrue(changed.contains("工作副本"));
        assertEquals(run, restored.run(id));
        assertTrue(ReviewDesk.report(restored, id, 1, HOME, profile).contains("待修 1 条"));
    }

    @Test
    void rejectsForeignStaleAndReplayedForms() throws IOException {
        var book = new Notebook(root, root);
        var id = paper(book, "Bounds");
        var other = paper(book, "More bounds");
        String first = clear(fill(ReviewDesk.template(book, id, 1, HOME, root), "one"));
        assertThrows(IOException.class, () -> ReviewDesk.save(book, other, 1, HOME, root, first));
        assertThrows(IOException.class, () -> ReviewDesk.save(book, id, 1, HOME, root.resolve("other"), first));
        assertThrows(IllegalArgumentException.class, () -> ReviewDesk.save(book, id, 1, HOME, root,
                first.replace("审稿编号=one", "审稿编号=")));
        ReviewDesk.save(book, id, 1, HOME, root, first);
        assertThrows(IOException.class, () -> ReviewDesk.save(book, id, 1, HOME, root, first));
        var duplicate = clear(fill(ReviewDesk.template(book, id, 1, HOME, root), "one"));
        assertThrows(IllegalArgumentException.class, () -> ReviewDesk.save(book, id, 1, HOME, root, duplicate));
        assertEquals(1, new ReviewHistory(root, id).read().size());
        assertTrue(new ReviewHistory(root, other).read().isEmpty());
    }

    @Test
    void missingRationalesAndChangedRulesBlockTheComparison() throws IOException {
        var book = new Notebook(root, root);
        var id = paper(book, "Intervals");
        var pub = Path.of("math_research_public");
        var local = root.resolve(pub);
        for (var name : new RuleLoader(pub).snapshot(5, RuleLoader.Role.INDEPENDENT).paths()) {
            Files.createDirectories(local.resolve(name).getParent());
            Files.copy(pub.resolve(name), local.resolve(name));
        }
        for (int i = 1; i <= 2; i++) {
            String filled = clear(fill(ReviewDesk.template(book, id, 1, root, root), "r" + i));
            ReviewDesk.save(book, id, 1, root, root, filled.replace("附件 B 第 3 行", ""));
        }
        String report = ReviewDesk.report(book, id, 1, root, root);
        assertTrue(report.contains("处评分理由"));
        assertFalse(report.contains("满足初筛"));
        String stale = clear(fill(ReviewDesk.template(book, id, 1, root, root), "next"));
        Files.delete(local.resolve("analysis/render_review_zh.py"));
        assertTrue(ReviewDesk.report(book, id, 1, root, root).contains("规范有变"));
        assertThrows(IOException.class, () -> ReviewDesk.save(book, id, 1, root, root, stale));
    }
}
