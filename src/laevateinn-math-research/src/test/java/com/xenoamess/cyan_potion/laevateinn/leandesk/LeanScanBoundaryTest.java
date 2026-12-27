package com.xenoamess.cyan_potion.laevateinn.leandesk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LeanScanBoundaryTest {
    @Test void indexedIdentifiersAreNotMarkersAndTheirIndicesMatterForEditionComparison() {
        String draft = """
                theorem sorry₁ : True := by trivial
                lemma admit₂ : True := by trivial
                def native_decide₀ := 0
                example : True := by sorry /- admit₂ -/
                """;
        String report = LeanScan.describe(draft, draft.replace("sorry₁", "sorry₃"));
        assertTrue(report.contains("待补标记 1 处"), report);
        assertTrue(report.contains("公理或计算依赖提示 0 处"), report);
        assertTrue(report.contains("第 4 行 sorry"), report);
        assertTrue(report.contains("1 项声明名或命名空间"), report);
    }

    @Test void quotedNamedHoleIsCountedWithoutExposingItsNameOrTurningItIntoAComment() {
        String report = LeanScan.describe("""
                -- ?«private»
                /- ?«private» /- ?_ -/ -/
                def label := "?«private»"
                example : True := by refine ?«private /- sorry»
                example : True := by admit
                """);
        assertTrue(report.contains("待补标记 2 处"), report);
        assertTrue(report.contains("第 4 行 命名占位"), report);
        assertTrue(report.contains("第 5 行 admit"), report);
        assertFalse(report.contains("private") || report.contains("sorry") || report.contains("未闭合"), report);
    }
}
