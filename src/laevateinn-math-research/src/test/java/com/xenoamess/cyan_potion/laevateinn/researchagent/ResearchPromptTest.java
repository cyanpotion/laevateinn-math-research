package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ResearchPromptTest {
    private final RuleLoader rules = new RuleLoader(Path.of("math_research_public"));

    @Test
    void draftingAndRevisionShareOneOptionalPlainTextFormat() throws IOException {
        for (int step : List.of(1, 3)) {
            var source = rules.snapshot(step, RuleLoader.Role.COORDINATOR);
            for (boolean search : step == 1 ? List.of(false, true) : List.of(false)) {
                var prompt = ResearchPrompt.prepare(rules, step, search);
                String instructions = prompt.instructions();
                assertTrue(instructions.endsWith(source.text()));
                assertTrue(prompt.header().contains(source.digest()));
                var lines = instructions.lines().toList();
                int start = lines.indexOf("<<<DRAFT>>>");
                assertTrue(start >= 0);
                assertEquals(start, lines.lastIndexOf("<<<DRAFT>>>"));
                assertEquals(start + 3, lines.indexOf("<<<END_DRAFT>>>"));
                assertEquals(start + 3, lines.lastIndexOf("<<<END_DRAFT>>>"));
                assertTrue(instructions.contains("逐字审阅、手动采纳"));
                assertTrue(instructions.contains("省略整组标记"));
                assertTrue(instructions.contains("风险和待核事项均写在标记之外"));
                assertTrue(instructions.contains("不得修改游戏或文件"));
                assertTrue(instructions.contains("不得冒充工具操作"));
                assertTrue(instructions.contains(search ? "必须使用 web_search" : "本轮不能联网"));
            }
        }
    }

    @Test
    void otherStepsKeepTheirExistingOutputContract() throws IOException {
        for (int step : List.of(0, 2, 4, 5, 6, 7)) {
            var prompt = ResearchPrompt.prepare(rules, step, step == 0);
            assertFalse(prompt.instructions().contains("<<<DRAFT>>>"));
            assertFalse(prompt.instructions().contains("<<<END_DRAFT>>>"));
            if (step == 0) {
                assertTrue(prompt.instructions().contains("只输出请求约定的一个 JSON 对象"));
                assertTrue(prompt.header().isEmpty());
            }
        }
        assertThrows(IllegalArgumentException.class, () -> ResearchPrompt.prepare(rules, 3, true));
    }
}
