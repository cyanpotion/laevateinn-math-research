package com.xenoamess.cyan_potion.laevateinn.autopilot;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.*;

class ProofStageAdviceTest {
    private static final String FAILURE = "本机 Lean 核验未完成（%s）。请核对工具链和本版证明。";

    @Test void eachRecordedStageProvidesItsOwnLocalCheck() {
        var expected = Map.ofEntries(entry("prepare", "可写"), entry("leanVersion", "Lean 版本"),
                entry("lakeVersion", "Lake 版本"), entry("audit", "公理审计"), entry("challenge", "题面编译"),
                entry("solution", "解答编译"), entry("exportChallenge", "题面导出"), entry("exportSolution", "解答导出"),
                entry("replay", "内核重放"), entry("compare", "题面与解答比对"), entry("cleanup", "文件清理"));
        expected.forEach((stage, check) -> {
            var hint = ProofStage.nativeFailureAdvice(FAILURE.formatted(stage));
            assertTrue(hint.contains("研究记录 → 形式化准备"), stage);
            assertTrue(hint.contains(check), stage);
            assertFalse(hint.contains(stage) || hint.contains("/") || hint.contains("\\") || hint.contains("--"));
        });
    }

    @Test void onlyAnExactLocalDiagnosticIsRecognized() {
        String audit = FAILURE.formatted("audit");
        for (String text : List.of("", "audit", FAILURE.formatted("unknown"), FAILURE.formatted("Audit"),
                FAILURE.formatted("audit --private"), FAILURE.formatted("audit\nPrivate manuscript"),
                audit + " C:\\private", "private " + audit, audit + "\n", audit + audit)) {
            assertEquals("", ProofStage.nativeFailureAdvice(text));
        }
    }
}
