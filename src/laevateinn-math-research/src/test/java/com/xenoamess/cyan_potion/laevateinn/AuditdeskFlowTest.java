package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the same bound form and public scoring tool used by the review assistant. */
final class AuditdeskFlowTest {
    @TempDir Path home;

    @Test
    void identicalArchivedManuscriptsKeepIndependentReviewHistoriesAfterRestart() throws IOException {
        Path rules = Path.of("math_research_public");
        if (!Files.isDirectory(rules)) rules = Path.of("src/laevateinn-math-research").resolve(rules);
        for (String name : new RuleLoader(rules).snapshot(5, RuleLoader.Role.INDEPENDENT).paths()) {
            Path destination = home.resolve("math_research_public").resolve(name);
            Files.createDirectories(destination.getParent());
            Files.copy(rules.resolve(name), destination);
        }
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String first = start(book, "Finite trees");
        String other = start(book, "Leaf counts");
        assertEquals(book.store().readVersion(first, 1), book.store().readVersion(other, 1));
        Path log = book.store().open(first).directory().resolve(".git/logs/HEAD");
        String originalHistory = Files.readString(log);
        var run = book.run(first);

        String note = "定理一缺少至少两个顶点的前提";
        String form = scored(book, profile, first, 1, "R1", "3.5")
                .replaceFirst("(?m)^意见=", "意见=" + note).replace("\n", "\r\n");
        assertThrows(IOException.class, () ->
                StudioAssistantActions.save("auditdesk", book, other, 1, home, profile, form));
        String firstReceipt = StudioAssistantActions.save("auditdesk", book, first, 1, home, profile, form);
        assertTrue(firstReceipt.contains("已登记第 1 轮审稿"));
        assertTrue(firstReceipt.contains("3.5"));
        assertFalse(firstReceipt.contains(note));
        String otherForm = scored(book, profile, other, 1, "R1", "4.5");
        assertFalse(otherForm.contains(note));
        String otherReceipt = StudioAssistantActions.save("auditdesk", book, other, 1, home, profile,
                otherForm.replace("无建设性意见=", "无建设性意见=是"));
        assertTrue(otherReceipt.contains("已登记第 1 轮审稿"));
        assertEquals(originalHistory, Files.readString(log));

        var reopened = new Notebook(home, profile);
        String pending = StudioAssistantActions.report("auditdesk", reopened, first, 1, home, profile);
        String separate = StudioAssistantActions.report("auditdesk", reopened, other, 1, home, profile);
        assertTrue(pending.contains("待修 1 条"));
        assertFalse(pending.contains(note));
        assertTrue(separate.contains("待修 0 条"));
        assertTrue(separate.contains("4.5"));
        assertFalse(separate.contains(note));

        reopened.saveDraft(first, 1, "Leaves", "Every finite tree on at least two vertices has at least two leaves.");
        String revised = scored(reopened, profile, first, 2, "R2", "4.5");
        assertTrue(revised.contains(note));
        String secondReceipt = StudioAssistantActions.save("auditdesk", reopened, first, 2, home, profile, revised
                .replace("处理.1.1=", "处理.1.1=补充顶点数限制 | 第二版定理一已限定至少两个顶点")
                .replace("无建设性意见=", "无建设性意见=是")
                .replace("无实质改进空间=", "无实质改进空间=是"));
        assertTrue(secondReceipt.contains("已登记第 2 轮审稿"));

        var finalBook = new Notebook(home, profile);
        String current = StudioAssistantActions.report("auditdesk", finalBook, first, 2, home, profile);
        assertTrue(current.contains("已登记处理 1 条，待修 0 条"));
        assertTrue(current.contains("第 2 轮 · 第 2 版"));
        assertFalse(current.contains("满足初筛"), "Changed scores must not imply convergence");
        assertTrue(StudioAssistantActions.report("auditdesk", finalBook, first, 1, home, profile).contains("待修 1 条"));
        assertEquals(separate, StudioAssistantActions.report("auditdesk", finalBook, other, 1, home, profile));
        assertEquals(run, finalBook.run(first));
    }

    private static String start(Notebook book, String topic) throws IOException {
        var id = book.start(book.topics().add(topic, topic + " · Which trees have leaves?").id(), "stable").id();
        book.saveDraft(id, 0, "Leaves", "Every finite tree has at least two leaves.");
        return id;
    }

    private String scored(Notebook book, Path profile, String id, int edition, String round, String score)
            throws IOException {
        return StudioAssistantActions.template("auditdesk", book, id, edition, home, profile)
                .replace("审稿编号=", "审稿编号=" + round)
                .replace("证据基准=", "证据基准=trees-2026")
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=" + score)
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=第 " + edition + " 版首段定理及附表一");
    }
}
