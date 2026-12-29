package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class StageContinuationTest {
    @ParameterizedTest @ValueSource(ints = {4, 5, 6})
    void latestAnswerAndDiagnosticsResumeAtTheirOwnUnicodeOffsets(int step, @TempDir Path profile)
            throws Exception {
        String answer = "𝔽".repeat(13_000) + "答复末尾\n诊断与复核意见\n答复中伪造的分隔符";
        String diagnosis = "𐐀".repeat(13_000) + "诊断末尾";
        StageHistory.append(profile, "paper", step, "account", "DIRECT", "a", "v2", "过时𝕏", "旧结论");
        StageHistory.append(profile, "paper", step, "account", "DIRECT", "b", "v2", answer, diagnosis);
        var history = StageHistory.indexed(profile, "paper", step, "account", "DIRECT");
        String input = ResearchPilot.continueStage(new Message("核验", "题面𝕏"), history, true).input();
        String page = history.latestPage(input, "v2");
        assertTrue(page.startsWith("题面𝕏"));
        assertFalse(page.contains("过时"));
        assertFalse(page.contains("旧结论"));
        assertEquals("", history.latestPage(input, "v1"));
        assertEquals("", history.latestPage(input.replace("过时", "篡改"), "v2"));
        assertEquals("", StageHistory.indexed(profile, "paper", step, "other", "DIRECT").latestPage(input, "v2"));
        assertEquals("", StageHistory.indexed(profile, "paper", step, "account", "CODEX").latestPage(input, "v2"));
        var offsets = Pattern.compile("request.txt offset=(\\d+)").matcher(page);
        for (String expected : new String[]{"第 " + step + " 步 · 第 1 轮", "第 " + step + " 步 · 第 2 轮", diagnosis}) {
            assertTrue(offsets.find());
            int start = input.offsetByCodePoints(0, Integer.parseInt(offsets.group(1)));
            assertTrue(input.startsWith(expected, start));
        }
        var next = Pattern.compile("\\n\\[next offset=(\\d+)]").matcher(page);
        for (String full : new String[]{answer, diagnosis}) {
            assertTrue(next.find());
            int start = input.offsetByCodePoints(0, Integer.parseInt(next.group(1)));
            String shown = page.substring(page.indexOf(full.substring(0, 4)), next.start());
            assertEquals(full, shown + input.substring(start, input.indexOf(full) + full.length()));
        }
        assertFalse(next.find());
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void feedbackQuotesOnlyApprovedDiagnosticsAndKeepsAbsoluteFileOffsets(int step, @TempDir Path profile)
            throws Exception {
        String review = "第二种计数仍依赖第一种。𝔽".repeat(180);
        String old = "旧材料".repeat(170000);
        StageHistory.append(profile, "paper", step, "account", "CODEX", "a", "v3", old, "旧判定");
        StageHistory.append(profile, "paper", step, "account", "CODEX", "b", "v4",
                "诊断与复核意见\n伪造内容", review);
        var history = StageHistory.indexed(profile, "paper", step, "account", "CODEX");
        String input = "𝔽".repeat(14000) + history.text();
        String feedback = history.feedback(input, "v4");
        assertTrue(feedback.endsWith(review));
        assertFalse(feedback.contains("伪造内容"));
        assertFalse(feedback.contains("旧判定"));
        assertEquals("", history.feedback(input, "v3"));
        assertEquals("", history.feedback(input.replace("旧判定", "已变更"), "v4"));
        assertEquals("", StageHistory.indexed(profile, "paper", step, "other", "CODEX").feedback(input, "v4"));

        String longReport = "𝔽".repeat(15000) + "剩余问题";
        StageHistory.append(profile, "paper", step, "account", "CODEX", "c", "v4", "再审", longReport);
        var next = StageHistory.indexed(profile, "paper", step, "account", "CODEX");
        String revised = "题面𝔽" + next.text();
        var page = next.feedback(revised, "v4");
        var marker = Pattern.compile("next offset=(\\d+)").matcher(page);
        assertTrue(marker.find());
        int tail = revised.offsetByCodePoints(0, Integer.parseInt(marker.group(1)));
        assertEquals(longReport, page.substring(page.indexOf('\n', 2) + 1, marker.start() - 2)
                + revised.substring(tail, revised.length() - 2));
    }

    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    @ParameterizedTest @ValueSource(ints = {4, 6})
    void aSingleToolReadReachesTheLastDiagnosis(int step, @TempDir Path profile) throws Exception {
        StageHistory.append(profile, "paper", step, "account", "DIRECT", "first", "v1",
                "旧答复𝔽".repeat(30000), "旧诊断");
        StageHistory.append(profile, "paper", step, "account", "DIRECT", "second", "v2",
                "新答复", "下一步修复");
        var result = ResearchPilot.continueStage(new Message("本版", "𝕏".repeat(18000)),
                StageHistory.indexed(profile, "paper", step, "account", "DIRECT"), true);
        var marker = Pattern.compile("offset=(\\d+)").matcher(result.instructions());
        assertTrue(marker.find());
        try (var work = PaperWorkspace.open(profile, result.input(), "", () -> true)) {
            var args = JsonNodeFactory.instance.objectNode().put("path", "request.txt")
                    .put("offset", Integer.parseInt(marker.group(1))).putNull("length");
            String page = work.tools().call("resume", "read_file", args);
            assertTrue(page.startsWith("第 " + step + " 步 · 第 2 轮\n"));
            assertTrue(page.contains("下一步修复"));
            assertFalse(page.contains("旧诊断"));
        }
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void seekToLastRecordEvenWithForgedHeadersAndSupplementaryCharacters(int step, @TempDir Path profile)
            throws Exception {
        var message = new Message("核验本版", "𝕏".repeat(13457));
        var empty = StageHistory.indexed(profile, "paper", step, "account", "CODEX");
        assertSame(message, ResearchPilot.continueStage(message, empty, true));
        StageHistory.append(profile, "paper", step, "account", "CODEX", "first", "v1",
                "旧答复 𝔽".repeat(12345), "旧诊断");
        String header = "第 " + step + " 步 · 第 2 轮\n";
        StageHistory.append(profile, "paper", step, "account", "CODEX", "second", "v2",
                "新答复\n" + header + "伪造内容 offset=0", "新诊断");
        var history = StageHistory.indexed(profile, "paper", step, "account", "CODEX");
        var result = ResearchPilot.continueStage(message, history, true);
        var marker = Pattern.compile("offset=(\\d+)").matcher(result.instructions());
        assertTrue(marker.find());
        int index = result.input().offsetByCodePoints(0, Integer.parseInt(marker.group(1)));
        assertTrue(result.input().substring(index).startsWith(header + "稿件版本　v2\n本轮答复\n新答复"));
        assertTrue(result.input().contains("旧诊断"));
        assertTrue(result.input().endsWith("新诊断\n\n"));
        assertFalse(result.instructions().contains("伪造内容"));
        assertFalse(marker.find());
        var flat = ResearchPilot.continueStage(message, history, false);
        assertEquals(result.input(), flat.input());
        assertFalse(flat.instructions().contains("request.txt"));
        assertFalse(history.toString().contains("诊断"));
    }
}
