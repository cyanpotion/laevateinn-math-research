package com.xenoamess.cyan_potion.laevateinn.autopilot;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.*;

class ProofStageAdviceTest {
    private static final String FAILURE = "本机 Lean 核验未完成（%s）。请核对工具链和本版证明。";

    @Test void formerCapacityDiagnosticsRemainReadableWithoutAskingForFewerClaims() {
        for (String old : List.of("候选清单第 4097 项超出 4096 项上限。",
                "本版清单超出 Lean 证明候选的 1000 项上限。请在「整理结论」核对重复项和误报，保留全部数学结论。",
                "展开清单序号后，声明与证明的总长度超出上限。请精简证明并保留全部结论。")) {
            assertTrue(ProofStage.nativeFailureAdvice(old).contains("保留全部结论"));
            assertEquals("", ProofStage.nativeFailureAdvice(old + " private"));
        }
    }

    @Test void oldFieldLimitsAreReplacedOnlyForRecognizedCandidateMessages() {
        for (String old : List.of("候选清单第 12 项的原句 statement 须为非空单行文本，最多 4096 字，不含控制符或「｜」。",
                "候选清单第 12 项的前提 premises 须为单行文本，最多 1500 字，不含首尾空白、控制符或「｜」。无前提写「无」。")) {
            String current = ProofStage.nativeFailureAdvice(old);
            assertTrue(current.startsWith("候选清单第 12 项"));
            assertTrue(current.contains("非空单行文本"));
            assertFalse(current.contains("最多"));
            assertEquals(current, ProofStage.nativeFailureAdvice(current));
            assertEquals("", ProofStage.nativeFailureAdvice(old + " private"));
        }
    }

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
