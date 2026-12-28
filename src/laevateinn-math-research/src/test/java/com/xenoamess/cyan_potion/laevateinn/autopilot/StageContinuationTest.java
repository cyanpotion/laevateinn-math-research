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
