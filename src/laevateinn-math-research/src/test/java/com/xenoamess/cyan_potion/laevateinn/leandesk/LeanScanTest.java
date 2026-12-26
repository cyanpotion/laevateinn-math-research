package com.xenoamess.cyan_potion.laevateinn.leandesk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LeanScanTest {
    @Test void literalBackslashesAndQuoteCharactersCannotSwallowRealProofHoles() {
        String result = LeanScan.describe("""
                def path := r"folder\\"
                example : True := by sorry
                def angle : Char := '«'
                example : True := by admit
                def quote : Char := '\\"'
                example : True := by exact ?_
                """);
        assertTrue(result.contains("待补标记 3 处"), result);
        assertTrue(result.contains("第 2 行 sorry"));
        assertTrue(result.contains("第 4 行 admit"));
        assertTrue(result.contains("第 6 行 ?_"));
        assertFalse(result.contains("未闭合"));
    }

    @Test void quotedTextInInterpolationsIsNotCodeButAnActualExpressionHoleStillCounts() {
        String result = LeanScan.describe("""
                def note := s!"{{sorry}} {if true then "admit" else "sorryAx"}"
                def nested := s!"{s!"{ "sorry" }"}"
                def value := s!"a { /- } /- sorry -/ -/
                  (by sorry : Nat) } admit"
                example : True := by admit
                """);
        assertTrue(result.contains("待补标记 2 处"), result);
        assertTrue(result.contains("第 4 行 sorry"));
        assertTrue(result.contains("第 5 行 admit"));
        assertFalse(result.contains("未闭合"));
    }

    @Test void lostDeclarationsAndNewHolesAreVisibleButDoNotExposeEitherVersion() {
        String previous = "theorem privateA : True := by trivial\nlemma privateB : True := by trivial";
        String current = "theorem privateA : True := by sorry\n-- lemma privateB\naxiom privateC : True";
        String change = LeanScan.describe(current, previous);
        assertTrue(change.contains("从 2 处减少到 1 处"));
        assertTrue(change.contains("待补标记 0 → 1"));
        assertTrue(change.contains("公理或计算依赖提示 0 → 1"));
        assertFalse(change.contains("private"));
        assertFalse(LeanScan.describe(previous, current).contains("减少到"));
        assertEquals(LeanScan.describe(previous), LeanScan.describe(previous, previous));
    }

    @Test void namespaceChangesCannotHideBehindTheSameNumberOfDeclarations() {
        String old = """
                namespace PrivateSpace
                section
                lemma
                  /- why -/
                  privateName : True := by trivial
                end
                theorem inner.value : True := by trivial
                end PrivateSpace
                """;
        String next = old.replace("namespace PrivateSpace", "namespace\n  RenamedSpace")
                .replace("end PrivateSpace", "end RenamedSpace");
        String changed = LeanScan.describe(next, old);
        assertTrue(changed.contains("2 项声明名或命名空间"), changed);
        assertFalse(changed.contains("Private"));
        assertFalse(changed.contains("Renamed"));
        assertFalse(changed.contains("privateName"));
        assertFalse(LeanScan.describe("""
                theorem PrivateSpace.inner.value : True := by trivial
                lemma PrivateSpace.privateName : True := by trivial
                """, old).contains("声明名或命名空间"));
        assertTrue(LeanScan.describe(old.replace("inner.value", "inner.replacement"), old)
                .contains("1 项声明名或命名空间"));
        String quoted = old.replace("inner.value", "inner.«a sorry declaration»");
        String quotedChange = LeanScan.describe(quoted.replace("sorry", "revised"), quoted);
        assertTrue(quotedChange.contains("1 项声明名或命名空间"), quotedChange);
        assertFalse(quotedChange.contains("revised"));
        assertFalse(quotedChange.contains("sorry"));
    }

    @Test void explicitPlaceholdersAndNamedHolesAreCountedWithoutExposingNames() {
        String report = LeanScan.describe("""
                example : True := /- skipped -/
                  _
                example : True := by exact _
                example : True := ?privateHole
                example : True := by refine ?_
                def f (_ : Nat) := 1
                def g := fun _ => "ignored ?privateHole"
                example : True := by exact?
                def «admit» := "sorry"
                """);
        assertTrue(report.contains("待补标记 4 处"), report);
        assertTrue(report.contains("第 2 行 _"));
        assertTrue(report.contains("第 3 行 _"));
        assertTrue(report.contains("第 4 行 命名占位"));
        assertFalse(report.contains("privateHole"));
    }

    @Test void mixedLineEndingsPreserveLocationsAcrossNestedCommentsAndRawStringDelimiters() {
        String result = LeanScan.describe("-- /- sorry \r\n/-! axiom /- \n \"sorry\" -/\r"
                + "admit -/ example : True := by sorry -- /-\n"
                + "def text := r##\" \"# admit /- \r\n axiom -/ \"##\n"
                + "example : True := by admit");
        assertTrue(result.contains("待补标记 2 处"), result);
        assertTrue(result.contains("计算依赖提示 0 处"));
        assertTrue(result.contains("第 4 行 sorry"));
        assertTrue(result.contains("第 7 行 admit"));
        assertFalse(result.contains("未闭合"));
    }
}
