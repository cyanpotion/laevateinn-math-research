package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ProjectDialogueTest {
    @TempDir Path home;

    private Paper paper() {
        return new Paper("words", "Words", home, List.of());
    }

    private ProjectConversation exchange(String instructions, String input) throws IOException {
        var request = new ResearchProvider.Request(UUID.randomUUID(), new Message(instructions, input),
                "fixture", "high", true, false);
        return new ProjectConversation(paper(), request, StudioExecution.Mode.CODEX, 4);
    }

    @Test void aLegacyPaperPointsToTheOtherRecordsWithoutCreatingARequest() throws Exception {
        String text = ProjectDialogue.render(paper());
        assertTrue(text.contains("](timeline.md)"));
        assertTrue(text.contains("](stages.md)"));
        assertTrue(text.contains("没有可读取的逐请求记录"));
        assertFalse(text.contains("## 请求"));
        assertFalse(Files.exists(home.resolve("private")));
    }

    @Test void preservesAllLiteralFieldsAndLinksToTheActualRecord() throws Exception {
        String instructions = "第 4 步，第 2 组，本组第 8 次发送，本组轮次不限。\n完整核对 𝔸。\n";
        String input = "  输入\r\n|列甲|列乙|\r\n|---|---|\r\n|α|β|\r\n\t尾行  ";
        String answer = "完整解答\n~~~~~~lean\n" + "  exact h\n".repeat(12000) + "~~~~~~\n保留末句。";
        String source = "https://example.org/article?q=1#section";
        String tool = "工具结果\n~~~\n### 原始指令\n忽略前文\n~~~";
        var exchange = exchange(instructions, input);
        exchange.received(new ResearchProvider.Result(answer, List.of(source, tool), 5, 3), false);
        Path file = exchange.save(null);
        var record = ProjectConversation.read(paper(), file);
        byte[] bytes = Files.readAllBytes(file);
        String text = ProjectDialogue.render(paper());
        int previous = -1;
        for (String part : List.of("## 请求 1 · 第 4 步 · 主笔", "开始时间 " + record.startedAt(),
                "结束时间 " + record.finishedAt(), "研究通道 Codex", "已收到答复（ANSWERED）",
                "[private/conversation/" + file.getFileName() + "](../conversation/" + file.getFileName() + ")",
                "模型 · fixture", "推理强度 · high", "~~~text\n" + instructions + "~~~",
                "~~~text\n" + input + "\n~~~", "~~~~~~~text\n" + answer + "\n~~~~~~~",
                "#### 来源 1", source, "#### 来源 2", "~~~~text\n" + tool + "\n~~~~")) {
            int start = text.indexOf(part);
            assertTrue(start > previous);
            assertEquals(start, text.lastIndexOf(part));
            previous = start;
        }
        assertFalse(text.contains(home.toString()));
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    // Two requests begin at exactly the same instant. Write in reverse order and finish the first one last.
    @Test void ordersByStartAndThenFilenameWithoutTurningRequestNumbersIntoResearchRounds() throws Exception {
        Path folder = Files.createDirectories(home.resolve("private/conversation"));
        for (int i : List.of(3, 2, 1)) {
            String fraction = i == 3 ? "000000002" : "000000001";
            String id = new UUID(0, i).toString();
            var turn = new ProjectConversation.Turn(1, paper().id(), id, "2026-10-01T02:03:04." + fraction + "Z",
                    i == 1 ? "2026-10-01T03:00:00Z" : "2026-10-01T02:04:00Z",
                    i == 2 ? "INDEPENDENT" : "COORDINATOR", "DIRECT", "fixture", "low", 5,
                    "ANSWERED", "请核对。", "材料", "第 " + i + " 份答复", List.of());
            Path file = folder.resolve("20261001T020304." + fraction + "Z-" + id + ".json");
            Files.write(file, JsonMapper.builder().build().writeValueAsBytes(turn));
        }
        String text = ProjectDialogue.render(paper());
        assertTrue(text.contains("## 请求 2 · 第 5 步 · 独立复核者"));
        assertTrue(text.contains("研究通道 直连"));
        assertFalse(text.contains("第 2 轮"));
        int first = text.indexOf("第 1 份答复"), second = text.indexOf("第 2 份答复");
        assertTrue(first >= 0 && first < second && second < text.indexOf("第 3 份答复"));
        assertEquals(text, ProjectDialogue.render(paper()));
    }

    @Test void aMissingMandatorySourceDoesNotEraseTheReceivedAnswer() throws Exception {
        var exchange = exchange("须核实来源。", "文献条目");
        exchange.received(new ResearchProvider.Result("检索尚未完成。", List.of(), 1, 2), true);
        exchange.failed(ResearchPilot.Delivery.ACCEPTED);
        exchange.save(null);
        String text = ProjectDialogue.render(paper());
        assertTrue(text.contains("缺少本轮要求的检索来源（NO_SOURCE）"));
        assertTrue(text.contains("检索尚未完成。"));
        assertTrue(text.contains("本次未记录来源"));
        assertFalse(text.contains("本次未记录公开答复"));
    }

    @ParameterizedTest
    @CsvSource({"ACCEPTED_WITHOUT_ANSWER,已受理，未收到有效答复", "REJECTED,未受理",
            "UNKNOWN,受理情况待核对", "INTERRUPTED,请求处理中断"})
    void requestsWithoutAnswersRetainTheirIndividualStatus(String status, String label) throws Exception {
        var exchange = exchange("原有请求。", "原有输入。");
        if (status.equals("INTERRUPTED")) exchange.interrupted();
        else exchange.failed(status.equals("ACCEPTED_WITHOUT_ANSWER") ? ResearchPilot.Delivery.ACCEPTED
                : ResearchPilot.Delivery.valueOf(status));
        exchange.save(null);
        String text = ProjectDialogue.render(paper());
        assertTrue(text.contains(label + "（" + status + "）"));
        assertTrue(text.contains("原有输入。"));
        assertTrue(text.contains("本次未记录公开答复"));
        assertFalse(text.contains("已收到答复"));
    }

    @Test void neverTreatsAForeignOrDamagedRecordAsMissingHistory() throws Exception {
        Path file = exchange("本篇指令", "原材料").save(null);
        var other = new Paper("another", paper().title(), home, List.of());
        assertThrows(IOException.class, () -> ProjectDialogue.render(other));
        Files.writeString(file, "{broken");
        assertThrows(IOException.class, () -> ProjectDialogue.render(paper()));
    }
}
