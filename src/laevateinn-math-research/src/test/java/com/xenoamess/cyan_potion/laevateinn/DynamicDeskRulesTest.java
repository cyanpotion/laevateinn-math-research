package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.APPEND;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises the shipped rule graph in a disposable installation. No network or model calls. */
class DynamicDeskRulesTest {
    @TempDir Path home;
    private Path bundle;
    private RuleLoader loader;

    @BeforeEach void installCopy() throws IOException {
        Path source = Path.of("math_research_public");
        bundle = Files.createDirectory(home.resolve("math_research_public"));
        try (var files = Files.walk(source)) {
            for (Path item : files.filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS)).toList()) {
                Path copy = bundle.resolve(source.relativize(item));
                Files.createDirectories(copy.getParent());
                Files.copy(item, copy);
            }
        }
        loader = new RuleLoader(bundle);
    }

    @Test void newCommonInstructionReachesEachDeskTurnWithoutRecreatingTheLoader() throws IOException {
        String rule = "列出每个未证命题的最小未决前提。";
        for (int step = 0; step <= 7; step++) {
            assertFalse(ResearchPrompt.prepare(loader, step, step <= 1).instructions().contains(rule));
        }
        Files.writeString(bundle.resolve("MEMORY.md"), "\n" + rule + "\n", APPEND);
        for (int step = 0; step <= 7; step++) {
            var prompt = ResearchPrompt.prepare(loader, step, step <= 1);
            assertTrue(prompt.instructions().contains(rule), "第 " + step + " 步没有收到新条款");
            String digest = loader.snapshot(step, RuleLoader.Role.COORDINATOR).digest();
            assertTrue(prompt.instructions().contains(digest));
            String displayed = StudioRules.report(home, step);
            assertTrue(displayed.contains(digest));
            assertFalse(displayed.contains(rule));
        }
        assertTrue(ResearchPrompt.prepare(loader, 1, false).instructions().contains(rule));
    }

    @Test void newLinkedSectionRefreshesOnlyItsConsumersEvenWithSameFileMetadata() throws IOException {
        Path docs = bundle.resolve("docs/research");
        var unrelated = ResearchPrompt.prepare(loader, 1, true);
        Path supplement = docs.resolve("fee-guidance.md");
        String first = "候选刊费用统一折算为美元，注明汇率日。";
        String second = "候选刊费用统一折算为欧元，注明汇率日。";
        String unrelatedSection = "请另列订阅者的纸本费用。";
        String rule = "## 投稿费用\n" + first + "\n## 订阅费用\n" + unrelatedSection;
        Files.writeString(supplement, rule);
        Files.writeString(docs.resolve("TOPIC_SELECTION.md"), "\n[费用细则](fee-guidance.md#投稿费用)\n", APPEND);
        var original = ResearchPrompt.prepare(loader, 2, false);
        assertTrue(original.instructions().contains(first));
        assertFalse(original.instructions().contains(unrelatedSection));
        var time = Files.getLastModifiedTime(supplement);
        long size = Files.size(supplement);
        Files.writeString(supplement, rule.replace(first, second));
        Files.setLastModifiedTime(supplement, time);
        assertEquals(size, Files.size(supplement));

        for (int step : new int[]{0, 2}) {
            String refreshed = ResearchPrompt.prepare(loader, step, step == 0).instructions();
            assertTrue(refreshed.contains(second));
            assertFalse(refreshed.contains(first));
            assertFalse(refreshed.contains(unrelatedSection));
        }
        assertTrue(original.instructions().contains(first));
        assertEquals(unrelated, ResearchPrompt.prepare(loader, 1, true));
    }

    @Test void refreshedAuditUsesTheNewBlankTableAndKeepsRolesSeparate() throws IOException {
        var assembly = new ResearchInstructions(loader);
        var ready = ResearchRun.start("sample", 6);
        var paper = new ResearchInstructions.Paper("sample", "v2", "Title", "Question", "初步判断", "Frozen");
        var previous = assembly.prepare(ready, paper);
        Path docs = bundle.resolve("docs/research");
        Path template = docs.resolve("REFERENCE_AUDIT_TEMPLATE.md");
        Path prompt = docs.resolve("REFERENCE_AUDIT_PROMPT.md");
        String shared = "原文定位须同时给页码和定理号，未编号时写段落。";
        String repair = "修订后逐页核对改动前后的编号表。";
        String blind = "独立复核时另列未编号陈述的首句。";
        Files.writeString(template, "\n" + shared + "\n", APPEND);
        Files.writeString(prompt, Files.readString(prompt).replace("\r\n", "\n")
                .replace("## 自动修订并复核至通过\n", "## 自动修订并复核至通过\n" + repair + "\n")
                .replace("## 仅核验\n", "## 仅核验\n" + blind + "\n"));

        var current = assembly.prepare(ready, paper);
        var reviewer = current.independent().orElseThrow();
        assertFalse(previous.coordinator().instructions().contains(shared));
        for (String main : new String[]{current.coordinator().instructions(),
                ResearchPrompt.prepare(loader, 6, false).instructions()}) {
            assertTrue(main.contains(shared) && main.contains(repair));
            assertFalse(main.contains(blind));
        }
        assertTrue(reviewer.instructions().contains(shared) && reviewer.instructions().contains(blind));
        assertFalse(reviewer.instructions().contains(repair));
        assertEquals(paper.frozen(), reviewer.input());
        assertTrue(StudioRules.report(home, 6).contains(current.rules().digest()));

        Files.writeString(template, " ");
        assertThrows(IOException.class, () -> assembly.prepare(ready, paper));
        assertThrows(IOException.class, () -> ResearchPrompt.prepare(loader, 6, false));
        assertTrue(StudioRules.report(home, 6).contains("未就绪"));
    }
}
