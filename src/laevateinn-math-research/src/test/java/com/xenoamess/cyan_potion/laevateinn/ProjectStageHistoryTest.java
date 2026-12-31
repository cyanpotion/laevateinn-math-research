package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ProjectStageHistoryTest {
    // A valid paper id whose binding must stay distinct from the topic picker.
    private static final String PAPER = "topics";
    private final UUID writer = UUID.randomUUID();
    @TempDir Path profile;

    private Path bind(UUID picker) throws IOException {
        return Files.writeString(profile.resolve("send-accounts.json"),
                "{\"paper:topics\":\"" + writer + "\",\"topics\":\"" + picker + "\"}");
    }

    private static ResearchBudget.Receipt request(UUID owner, String paper, int step, boolean independent) {
        return new ResearchBudget.Receipt(BudgetLog.request(owner, paper, step, independent, "fixture", UUID.randomUUID()),
                Instant.EPOCH, Instant.EPOCH, new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, 1, 2));
    }

    private void log(ResearchBudget.Receipt... receipts) throws IOException {
        new BudgetLog(UUID.randomUUID(), BudgetLog.UNLIMITED, Map.of(), List.of(receipts))
                .replace(profile, BudgetLog.load(profile));
    }

    private void save(String paper, int step, UUID owner, String mode, String answer, String diagnostics)
            throws IOException {
        StageHistory.append(profile, paper, step, owner.toString(), mode, UUID.randomUUID().toString(),
                "v1", answer, diagnostics);
    }

    private String render() throws IOException {
        return ProjectStageHistory.render(profile, PAPER, ResearchRun.start(PAPER, 6));
    }

    @Test void missingRecordsExplainScopeWithoutCreatingAProfileOrBinding() throws IOException {
        Path absent = profile.resolve("absent");
        var run = ResearchRun.start(PAPER, 4);
        String text = ProjectStageHistory.render(absent, PAPER, run);
        for (int step : List.of(1, 4, 5, 6)) assertTrue(text.contains("第 " + step + " 步"));
        assertTrue(text.contains("未找到"));
        assertFalse(Files.exists(absent));
        assertThrows(IOException.class, () -> ProjectStageHistory.render(profile, "other", run));
        try (var files = Files.list(profile)) {
            assertEquals(0, files.count());
        }
    }

    @Test void groupsEarlierAndCurrentWritersWithoutSearchingOtherPapersOrPrintingLocalKeys() throws IOException {
        UUID prior = UUID.randomUUID(), picker = UUID.randomUUID(), reviewer = UUID.randomUUID();
        var index = bind(picker);
        byte[] before = Files.readAllBytes(index);
        log(request(prior, PAPER, 4, false), request(prior, PAPER, 4, false),
                request(picker, "other", 4, false), request(picker, PAPER, 0, false),
                request(reviewer, PAPER, 5, true));
        String first = "  第一轮 𝔸\r\n~~~\n## 这是答复的一部分\n~~~\n  ";
        save(PAPER, 4, prior, "DIRECT", first, "旧稿意见");
        save(PAPER, 4, prior, "DIRECT", "第二轮补证", "补证诊断");
        save(PAPER, 4, writer, "CODEX", "换人后的证明", "本篇尚缺一条引理");
        save(PAPER, 5, writer, "CODEX", "署名稿联系 author@example.org", "修稿建议");
        save(PAPER, 6, writer, "CODEX", "", "只有核对意见");
        save("other", 4, writer, "CODEX", "别篇答复", "");
        save(PAPER, 4, picker, "CODEX", "选题账号记录", "");
        save(PAPER, 5, reviewer, "CODEX", "独立账号记录", "");

        String text = render();
        assertTrue(text.contains(first));
        assertEquals(text.indexOf(first), text.lastIndexOf(first));
        assertTrue(text.indexOf("旧稿意见") > text.indexOf(first));
        assertTrue(text.indexOf("第二轮补证") > text.indexOf("旧稿意见"));
        for (String expected : List.of("~~~~text", "直连", "Codex", "补证诊断", "换人后的证明",
                "本篇尚缺一条引理", "署名稿联系 author@example.org", "修稿建议", "只有核对意见"))
            assertTrue(text.contains(expected), expected);
        for (String hidden : List.of("别篇答复", "选题账号记录", "独立账号记录", writer.toString(),
                prior.toString(), picker.toString(), reviewer.toString(), profile.toString()))
            assertFalse(text.contains(hidden));
        assertEquals(text, render());
        assertArrayEquals(before, Files.readAllBytes(index));
        assertFalse(Files.exists(profile.resolve("send-accounts.lock")));
    }

    @Test void budgetAloneCanLocateAPreviousWriterWithoutRestoringABinding() throws IOException {
        log(request(writer, PAPER, 6, false));
        save(PAPER, 6, writer, "DIRECT", "旧版核对", "");
        assertTrue(render().contains("旧版核对"));
        assertFalse(Files.exists(profile.resolve("send-accounts.json")));
    }

    private ResearchRun opening(ResearchRun ready, String text, boolean answered) throws IOException {
        var opening = StageHistory.opening(profile, ready, "v1", "rules", writer.toString(), "CODEX");
        var pending = ready.dispatch("v1", "rules");
        UUID request = UUID.randomUUID();
        opening.append(pending, request, text, "还需核对");
        var report = new StepReport("v1", "仍有缺口。", StepReport.Meaning.INCOMPLETE, "仍有缺口。",
                List.of("待补证"), List.of());
        return pending.finish(pending.pending().id(), report).withInstructionReceipt(pending.pending(),
                new ResearchRun.InstructionReceipt(request, answered, List.of()));
    }

    @Test void openingUsesSettledInstructionScopesOnceAndRejectsUnansweredAndOrphanedRounds() throws IOException {
        bind(UUID.randomUUID());
        var run = opening(ResearchRun.start(PAPER, 1, 2), "首轮想法", true);
        run = opening(run, "第二轮想法", true).extend(3).instruct("new", "改查有根树");
        run = opening(run, "新条件下的回答", true);
        run = opening(run, "未答复记录", false);
        var pending = run.dispatch("v1", "rules");
        StageHistory.opening(profile, run, "v1", "rules", writer.toString(), "CODEX")
                .append(pending, UUID.randomUUID(), "未结算记录", "");
        String text = ProjectStageHistory.render(profile, PAPER, pending);
        assertTrue(text.contains("首轮想法"));
        assertEquals(text.indexOf("首轮想法"), text.lastIndexOf("首轮想法"));
        assertTrue(text.indexOf("第二轮想法") > text.indexOf("首轮想法"));
        assertTrue(text.indexOf("新条件下的回答") > text.indexOf("第二轮想法"));
        assertFalse(text.contains("未答复记录"));
        assertFalse(text.contains("未结算记录"));
    }

    @Test void corruptHistoryFailsOnlyWhenItBelongsToTheRequestedPaper() throws IOException {
        bind(UUID.randomUUID());
        save(PAPER, 4, writer, "CODEX", "原文", "诊断");
        Path record;
        try (var files = Files.list(profile.resolve("stage-history"))) {
            record = files.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow();
        }
        byte[] bytes = Files.readAllBytes(record);
        bytes[bytes.length - 1] ^= 1;
        Files.write(record, bytes);
        assertThrows(IOException.class, this::render);
        assertArrayEquals(bytes, Files.readAllBytes(record));
        log(request(writer, "other", 4, false));
        assertTrue(ProjectStageHistory.render(profile, "other", ResearchRun.start("other", 4)).contains("未找到"));
    }

    @Test void brokenBindingsAndLedgersAreNotMistakenForMissingData() throws IOException {
        Files.writeString(profile.resolve("send-accounts.json"), "{");
        assertThrows(IOException.class, this::render);
        bind(UUID.randomUUID());
        log(request(writer, PAPER, 5, false));
        Files.write(profile.resolve("research-budget/requests.bin"), new byte[]{1});
        assertThrows(IOException.class, this::render);
    }

    @Test void credentialLikeTextStopsExportWithoutEchoingIt() throws IOException {
        bind(UUID.randomUUID());
        save(PAPER, 4, writer, "CODEX", "安全段落", "Authorization: Bearer synthetic-example");
        var failure = assertThrows(IOException.class, this::render);
        assertFalse(failure.getMessage().contains("synthetic-example"));
    }
}
