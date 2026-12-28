package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.InvalidDeclaration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ProofDraftAdviceTest {
    private static final String TARGET = "Private.test";
    private static final String ADD = "(q77 : Nat) : q77 + 0 = q77";
    private static final String INTRO = "(q77 : Nat) : True → True";
    private static final String REJECTED = "第 1 项未通过检查。";

    private static ProofDraft assemble(String statement, String proof) throws IOException {
        var row = new ProofDraft.Declaration(TARGET, statement, proof);
        return ProofDraft.assemble(List.of(TARGET), JSON.valueToTree(List.of(row)));
    }

    private static String detail(String statement, String proof, int line) {
        var error = assertThrows(InvalidDeclaration.class, () -> assemble(statement, proof));
        var message = error.getMessage();
        assertTrue(message.startsWith(REJECTED + "proof 展开后第 " + line + " 行"));
        assertFalse(message.contains("Private") || message.contains("q77") || message.contains("z88"));
        var detail = message.substring(REJECTED.length());
        assertTrue(InvalidDeclaration.knownDetail(detail));
        var gap = "declarations " + message;
        assertEquals(gap, ProofStage.nativeFailureAdvice(gap));
        assertEquals("", ProofStage.nativeFailureAdvice(gap + " Private"));
        return detail;
    }

    private static void repair(String statement, String category, String correction, String... bad) throws IOException {
        var expected = detail(statement, bad[0], 1);
        assertTrue(expected.contains(category), expected);
        for (int i = 1; i < bad.length; i++) assertEquals(expected, detail(statement, bad[i], 1));
        assertEquals(correction, assemble(statement, correction).declarations().getFirst().proof());
    }

    @Test void diagnosesTheFirstFailureWithoutQuotingAnyInput() throws IOException {
        repair(ADD, "策略或行格式不受支持", "rfl", "cases q77", "Private.command", "· rfl", "", "rfl -- Private");
        repair(INTRO, "intro 名称无效", "intro h\nexact h", "intro", "intro Private", "intro hhhh", "intro q777");
        repair(INTRO, "intro 名称重复", "intro h\nexact h", "intro q77", "intro z88 z88");
        repair(ADD, "首项引用无效", "exact Nat.add_zero q77", "exact Private.unknown q77", "apply z88", "exact");
        repair(ADD, "表达式无效", "apply Nat.add_zero", "exact Nat.add_zero z88", "apply Nat.add_zero (q77",
                "exact Nat.add_zero q77 -- Private", "exact Nat.add_zero (Private.secret q77)");
        repair(ADD, "simp 参数无效", "simp only [Nat.add_zero]", "simp [Private.secret]", "simp only [Nat.add_zero q77]",
                "simp [← Nat.add_zero]", "simp [Nat.add_zero,]", "simp[Nat.add_zero]", "simp only");
        repair(ADD, "rw 参数无效", "rw [Nat.add_zero q77]", "rw [Private.secret]", "rw [Nat.add_zero z88]",
                "rw [Nat.add_zero q77 1 2 3]", "rw [Nat.add_zero (q77)]", "rw [q77 1]", "rw[Nat.add_zero]", "rw");
    }

    @Test void reportsExpandedLineAndUsesTheCurrentInductionBranch() {
        var start = "induction n with\n| zero => rfl\n| succ k ih => rfl\nrfl\n";
        var statement = "(n : Nat) : n = n";
        assertTrue(detail(statement, start + "intro k", 7).contains("intro 名称重复"));
        assertTrue(detail(statement, start + "exact n", 7).contains("首项引用无效"));
        assertTrue(detail(statement, start + "rw [Nat.add_zero n]", 7).contains("rw 参数无效"));
        assertTrue(detail(statement, "induction n with\n| zero => exact ih\n| succ k ih => rfl", 3)
                .contains("首项引用无效"));
    }

    @Test void acceptsOnlyExactHistoricalAndCurrentDetailsOnExpandedLinesOneToThirtyTwo() {
        var legacy = "proof 展开后第 1 行的策略或局部名称无效。请核对允许的策略和当前分支可用的名称。";
        var current = detail(ADD, "cases q77", 1);
        assertNotEquals(legacy, current);
        for (String template : List.of(legacy, current)) {
            for (int i = 1; i <= 32; i++) {
                String text = template.replace("第 1 行", "第 " + i + " 行");
                assertTrue(InvalidDeclaration.knownDetail(text));
                String gap = "declarations " + REJECTED + text;
                assertEquals(gap, ProofStage.nativeFailureAdvice(gap));
            }
            for (String line : List.of("0", "01", "-1", "33", "Private", "１", "1\n")) {
                assertFalse(InvalidDeclaration.knownDetail(template.replace("第 1 行", "第 " + line + " 行")));
            }
            for (String extra : List.of(" Private", "\u200d", "\n", "。")) {
                assertFalse(InvalidDeclaration.knownDetail(template + extra));
            }
        }
        assertFalse(InvalidDeclaration.knownDetail(null));
        assertEquals(current.replace("第 1 行", "第 32 行"), detail(ADD, "rfl\n".repeat(31) + "cases q77", 32));
        String over = assertThrows(InvalidDeclaration.class, () -> assemble(ADD, "rfl\n".repeat(32) + "cases q77"))
                .getMessage();
        assertEquals(REJECTED + "proof 展开分支后最多 32 行。", over);
        assertTrue(InvalidDeclaration.knownDetail(over.substring(REJECTED.length())));
    }

    @Test void boolExampleIsAcceptedWithoutAddingBranchSyntax() throws IOException {
        var statement = "(b : Bool) : b = false ∨ b = true";
        var proof = "apply Or.elim (Bool.eq_false_or_eq_true b)\nintro ht\nright\nexact ht\nintro hf\nleft\nexact hf";
        assertTrue(ProofDraft.instructions().contains(statement));
        assertTrue(ProofDraft.instructions().contains("先得到 b = true，再得到 b = false"));
        assertTrue(ProofDraft.instructions().contains(JSON.writeValueAsString(proof)));
        assertEquals(proof, assemble(statement, proof).declarations().getFirst().proof());
        assertTrue(detail(statement, proof.replace("intro hf", "intro ht"), 5).contains("intro 名称重复"));
        assertTrue(detail(statement, "cases b", 1).contains("策略或行格式不受支持"));
    }
}
