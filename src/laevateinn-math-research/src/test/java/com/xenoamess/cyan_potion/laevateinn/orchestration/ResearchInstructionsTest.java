package com.xenoamess.cyan_potion.laevateinn.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Batch;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Paper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResearchInstructionsTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final Paper PAPER = new Paper("p", "rev-1", "本篇题目", "本篇原问题",
            "初核意见和历史分数", "Anonymous frozen manuscript");
    private final ResearchInstructions assembly = new ResearchInstructions(new RuleLoader(PUBLIC));

    private static ResearchRun early(ResearchRun ready) {
        var pending = ready.dispatch("rev-1", "earlier");
        return pending.finish(pending.pending().id(), StepReport.unverified("rev-1", "全部通过。"));
    }

    @Test
    void everyIntentIncludesTheActualSelectedRulesAndApprovedMaterial() throws Exception {
        var expected = List.of("二区、三区、四区", "公开论文、预印本", "冷却期起算点", "70% 录用目标",
                "按编号交集", "连续两次独立可比", "持续循环直到全部验收标准通过", "paper_lessons_learned/<paper_id>.md");
        for (int step = 0; step <= 7; step++) {
            var round = assembly.prepare(ResearchRun.start("p", step),
                    step == 0 ? new Batch("p", "b", 30, 21, "本批领域及输出约束") : PAPER);
            var message = round.coordinator();
            assertTrue(message.instructions().contains(expected.get(step)));
            assertTrue(message.instructions().contains(round.rules().text()));
            assertTrue(message.instructions().contains("计入本次后剩余 9 次"));
            assertTrue(round.summary().contains(round.rules().digest()));
            assertTrue(round.inputDigest().matches("[a-f0-9]{64}"));
            assertFalse(round.toString().contains("本篇原问题"));
            assertFalse(message.instructions().contains("本篇原问题"));
            assertEquals(step == 5 || step == 6, round.independent().isPresent());
            if (step == 0) {
                assertTrue(message.instructions().contains("只补 9 张"));
                assertTrue(message.input().contains("本批领域及输出约束"));
                assertTrue(round.rules().paths().contains("analysis/review_topics.py"));
            } else {
                assertTrue(message.input().contains("本篇原问题"));
                assertTrue(message.input().contains(PAPER.frozen()));
            }
        }
    }

    @Test
    void targetIsPerPaperAndWrongSelectionsAreNeverSent() throws Exception {
        var ready = ResearchRun.start("p", 3);
        var adjusted = new Paper("p", "rev-1", "title", "What?", "context", "", 82);
        assertTrue(assembly.prepare(ready, adjusted).coordinator().instructions().contains("82% 录用目标"));
        assertTrue(assembly.prepare(ready, PAPER).coordinator().instructions().contains("70% 录用目标"));
        assertThrows(IllegalStateException.class, () -> assembly.prepare(ready.pause(), PAPER));
        assertThrows(IllegalArgumentException.class, () -> assembly.prepare(ResearchRun.start("q", 3), PAPER));
        assertThrows(IllegalArgumentException.class, () -> assembly.prepare(ResearchRun.start("p", 0), PAPER));
        assertThrows(IllegalArgumentException.class, () -> assembly.prepare(ready, new Batch("p", "r", 10, 0, "draw")));
        assertThrows(IllegalArgumentException.class, () -> new Batch("p", "r", 100, 100, "draw"));
        assertThrows(IllegalArgumentException.class, () -> new Paper("p", "r", "title", "?", "", "", 70));
        assertThrows(IllegalArgumentException.class, () -> new Paper("p", "r", "title", "?", "source", "", 101));
    }

    @Test
    void auditContinuationRetainsOriginalLoopButSeparatesBlindInputAndRespectsLastSlot() throws Exception {
        var reviewed = early(early(ResearchRun.start("p", 5, 2))).skip();
        var next = early(reviewed).instruct("message", "只给协调者的插话");
        var round = assembly.prepare(next, PAPER);
        var main = round.coordinator();
        assertTrue(main.instructions().contains("自动修订并复核至通过"));
        assertTrue(main.instructions().contains("持续循环直到全部验收标准通过"));
        assertTrue(main.instructions().contains("无需等待我的确认，持续推进直至完成"));
        assertTrue(main.instructions().contains("每轮交回结果，由调度器核对同版证据并续发"));
        assertTrue(main.instructions().contains("第 2/2 次发送，计入本次后剩余 0 次"));
        assertTrue(main.instructions().contains("等待玩家决定"));
        var data = new ObjectMapper().readTree(main.input());
        assertTrue(data.path("人工跳过步骤与缺口").has("5"));
        assertTrue(data.path("本步待处理项").toString().contains("独立只读全量盲核表"));
        assertEquals("只给协调者的插话", data.path("玩家补充指令").get(0).textValue());

        var blind = round.independent().orElseThrow();
        assertEquals(PAPER.frozen(), blind.input());
        assertTrue(blind.instructions().contains("## 仅核验"));
        for (String forbidden : List.of("自动修订并复核至通过", PAPER.title(), PAPER.context(), "只给协调者的插话",
                "独立只读全量盲核表", "人工跳过步骤与缺口", "剩余 0 次")) {
            assertFalse(blind.instructions().contains(forbidden));
        }
    }

    @Test
    void reviewHasNoJudgmentHistoryAndMissingFrozenMaterialIsAnExplicitGap() throws Exception {
        var ready = ResearchRun.start("p", 5);
        var review = assembly.prepare(ready, PAPER).independent().orElseThrow();
        assertEquals(PAPER.frozen(), review.input());
        assertFalse(review.instructions().contains(PAPER.context()));
        var missing = assembly.prepare(ready, new Paper("p", "r", "title", "?", "approved notes", ""));
        assertTrue(missing.independent().isEmpty());
        assertTrue(missing.coordinator().instructions().contains("尚缺可供独立复核的冻结材料"));
    }

    @Test
    void plannerRefreshesBothRolesAndNeverFallsBackWhenRequiredRulesDisappear(@TempDir Path root) throws Exception {
        var source = new RuleLoader(PUBLIC).snapshot(6, RuleLoader.Role.COORDINATOR);
        for (String file : source.paths()) {
            Files.createDirectories(root.resolve(file).getParent());
            Files.copy(PUBLIC.resolve(file), root.resolve(file));
        }
        var selections = new AtomicInteger();
        var sends = new AtomicInteger();
        var planner = new ResearchInstructions(new RuleLoader(root)).planner(ready -> {
            selections.incrementAndGet();
            return PAPER;
        }, (reserved, round) -> {
            sends.incrementAndGet();
            assertEquals(round.rules().digest(), reserved.pending().rulesVersion());
            assertEquals(PAPER.revision(), reserved.pending().revision());
            assertTrue(round.coordinator().instructions().contains("新增原文定位要求"));
            assertTrue(round.coordinator().instructions().contains("规范已更新"));
            assertTrue(round.independent().orElseThrow().instructions().contains("新增原文定位要求"));
            return ResearchScheduler.Result.unknown();
        });
        var ready = ResearchRun.start("p", 6);
        var before = planner.prepare(ready);
        var template = root.resolve("docs/research/REFERENCE_AUDIT_TEMPLATE.md");
        Files.writeString(template, "新增原文定位要求");
        var retry = early(ready);
        var after = planner.prepare(retry);
        assertNotEquals(before.rulesVersion(), after.rulesVersion());
        assertEquals(0, sends.get());
        var reserved = retry.dispatch(after.revision(), after.rulesVersion());
        assertThrows(IllegalStateException.class, () -> after.worker().send(reserved.pause(), ""));
        after.worker().send(reserved, "");
        assertThrows(IllegalStateException.class, () -> after.worker().send(reserved, ""));
        Files.delete(template);
        assertThrows(IOException.class, () -> planner.prepare(retry));
        assertEquals(3, selections.get());
        assertEquals(1, sends.get());
    }

    @Test
    void privateRulesContributeOnlyApprovedExcerpts(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"2":["local.md"]}}
                """);
        Files.writeString(root.resolve("local.md"), "私有署名\n刊物核验摘录");
        var privateRules = RuleLoader.privateLibrary(root, Map.of("local.md", List.of("刊物核验摘录")));
        var turn = new ResearchInstructions(privateRules).prepare(ResearchRun.start("p", 2), PAPER);
        assertTrue(turn.coordinator().instructions().contains("刊物核验摘录"));
        assertFalse(turn.coordinator().instructions().contains("私有署名"));
        assertFalse(turn.coordinator().instructions().contains("local.md"));
        assertFalse(turn.coordinator().instructions().contains(root.toString()));
        assertEquals(List.of("rules.json", "local.md"), turn.rules().paths());
    }
}
