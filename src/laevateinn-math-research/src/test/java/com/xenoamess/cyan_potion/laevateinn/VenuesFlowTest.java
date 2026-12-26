package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.*;

class VenuesFlowTest {
    @TempDir Path root;
    private final Path home = Files.isDirectory(Path.of("math_research_public"))
            ? Path.of(".") : Path.of("src/laevateinn-math-research");

    private Notebook reopen() throws IOException {
        return new Notebook(home, root.resolve("profile"), root.resolve("papers"));
    }

    private String start(Notebook notebook, String topic, String question) throws IOException {
        var card = notebook.topics().add(topic, question);
        var paper = notebook.start(card.id(), "stable");
        notebook.saveDraft(paper.id(), 0, "Paths", "Each edge joins two consecutive vertices.");
        return paper.id();
    }

    private String edit(Notebook notebook, String id) throws IOException {
        return StudioAssistantActions.template("venues", notebook, id, 1, home, root.resolve("profile"));
    }

    private String save(Notebook notebook, String id, String form) throws IOException {
        return StudioAssistantActions.save("venues", notebook, id, 1, home, root.resolve("profile"), form);
    }

    private String report(Notebook notebook, String id) throws IOException {
        return StudioAssistantActions.report("venues", notebook, id, 1, home, root.resolve("profile"));
    }

    // Fill the actual editor, including its paper-specific binding, with synthetic policy evidence.
    private static String fill(String form, String route, String evidence) {
        var values = Map.ofEntries(
                entry("首投", "Synthetic Paths | " + route), entry("实际AI辅助", "仅写作"),
                entry("费用偏好", "设上限"), entry("已付", "30"), entry("预算上限", "150"),
                entry("预算币种", "USD"), entry("期刊", "Synthetic Paths"), entry("路线", route),
                entry("级别", "主投"), entry("分区体系", "样例"), entry("学科", "数学"),
                entry("分区版本", "样例年"), entry("分区", "三区"), entry("匹配", "是"),
                entry("理由", "近期同类选题"), entry("AI研究", "允许"), entry("AI写作", "允许"),
                entry("AI披露", "要求"), entry("AI署名", "禁止"), entry("AI代投", "禁止"),
                entry("名额", "1"), entry("冷却天数", "0"), entry("冷却适用", "否"),
                entry("触发条件", "决定日"), entry("开放获取", "否"), entry("费用", "120"),
                entry("币种", "USD"), entry("来源", "https://synthetic.invalid/policy | "
                        + evidence + " | 2000-01-01 | 2099-12-31"));
        return form.lines().map(line -> {
            int equals = line.indexOf('=');
            String key = equals < 0 ? "" : line.substring(0, equals);
            return values.containsKey(key) ? key + "=" + values.get(key) : line;
        }).collect(Collectors.joining("\n"));
    }

    @Test void twoIdenticalManuscriptsShareCapacityButNeverEditEachOthersPlan() throws IOException {
        var initial = reopen();
        String first = start(initial, "Edges", "Count edges on a path.");
        String second = start(initial, "Endpoints", "Count endpoints on a path.");
        String firstForm = fill(edit(initial, first), "regular", "甲篇核查依据");
        String secondForm = fill(edit(initial, second), "short", "乙篇核查依据");
        String saved = save(initial, first, firstForm);
        assertTrue(saved.contains("本篇已占计划名额  Synthetic Paths"), saved);
        assertTrue(saved.contains("上限 150 USD（含已付 30）"), saved);
        assertTrue(save(initial, second, firstForm).startsWith("未保存"));
        assertEquals(secondForm, fill(edit(initial, second), "short", "乙篇核查依据"));

        var restarted = reopen();
        String firstReport = report(restarted, first);
        assertTrue(firstReport.contains("玩家指定  Synthetic Paths"), firstReport);
        assertTrue(firstReport.contains("本篇已占计划名额  Synthetic Paths"));
        assertFalse(firstReport.contains("甲篇核查依据"));
        assertTrue(edit(restarted, first).contains("甲篇核查依据"));
        String blocked = save(restarted, second, secondForm);
        assertTrue(blocked.contains("期刊等待名额已满"), blocked);
        assertFalse(blocked.contains("本篇已占计划名额"));
        assertTrue(edit(restarted, second).contains("乙篇核查依据"));
        assertFalse(edit(restarted, second).contains("甲篇核查依据"));

        String cancellation = edit(restarted, first).replace("首投=Synthetic Paths | regular", "首投=取消计划");
        assertTrue(save(restarted, first, cancellation).contains("已释放"));
        var afterRelease = reopen();
        assertTrue(save(afterRelease, second, edit(afterRelease, second))
                .contains("本篇已占计划名额  Synthetic Paths"));
        assertTrue(report(afterRelease, first).contains("本表选择取消计划"));
        assertFalse(report(afterRelease, first).contains("本篇已占计划名额"));
        assertTrue(new SubmissionLedger(root.resolve("profile")).timelines().isEmpty());
    }
}
