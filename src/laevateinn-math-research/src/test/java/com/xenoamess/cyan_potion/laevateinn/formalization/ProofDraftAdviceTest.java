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
    private static final String GENERIC = "的策略或行格式不受支持。每行只写一条允许的策略，去掉空行、注释和分支圆点。";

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
        repair(ADD, GENERIC, "rfl", "Private.command", "casesPrivate z88", "constructorPrivate", "inductionPrivate");
        repair(INTRO, "intro 名称无效", "intro h\nexact h", "intro", "intro Private", "intro sorry", "intro by");
        repair(INTRO, "intro 名称重复", "intro h\nexact h", "intro q77", "intro z88 z88");
        repair(ADD, "首项引用无效", "exact Nat.add_zero q77", "exact Private.unknown q77", "apply z88", "exact");
        repair(ADD, "表达式无效", "apply Nat.add_zero", "exact Nat.add_zero z88", "apply Nat.add_zero (q77",
                "exact Nat.add_zero q77 -- Private", "exact Nat.add_zero (Private.secret q77)");
        repair(ADD, "simp 参数无效", "simp only [Nat.add_zero]", "simp [Private.secret]", "simp only [Nat.add_zero q77]",
                "simp [← Nat.add_zero]", "simp [Nat.add_zero,]", "simp[Nat.add_zero]", "simp only");
        repair(ADD, "rw 参数无效", "rw [Nat.add_zero q77]", "rw [Private.secret]", "rw [Nat.add_zero z88]",
                "rw [Nat.add_zero q77 1 2 bad]", "rw [Nat.add_zero (q77)]", "rw [q77 1]", "rw[Nat.add_zero]", "rw");
    }

    @Test void rejectedWrappersAndLineFormatsHaveFixedAdvice() throws IOException {
        repair(ADD, "空行", "rfl", "", "    ");
        repair(ADD, "制表符", "rfl", "\tPrivate", "rfl\tz88");
        repair(ADD, "注释标记", "rfl", "rfl -- Private", "/- z88 -/");
        repair(ADD, "证明外层格式", "rfl", "```lean", "~~~", "theorem Private", "lemma Private", "by", "by rfl", ":= by");
        repair(ADD, "策略连接符", "rfl", "constructor <;> Private", "rfl; z88");
        repair(ADD, "分支圆点", "rfl", "· rfl", "• Private");
        repair(ADD, "case 标签", "rfl", "case Private => rfl", "case z88");
        repair(ADD, "不支持的 cases", "rfl", "cases q77", "cases z88 with");
        repair(ADD, "constructor 带有多余内容", "rfl", "constructor Private", "constructor 2");
        String proof = "constructor\ntrivial\ntrivial";
        assertEquals(proof, assemble(": True ∧ True", proof).declarations().getFirst().proof());
    }

    @Test void distinguishesMalformedInductionFromNestedInductionAndStrayBranches() throws IOException {
        String statement = "(w : List Bool) : w = w";
        String induction = "induction w with\n| nil => rfl\n| cons b t ih => rfl";
        assertTrue(detail(statement, "induction w", 1).contains("induction 格式无效"));
        assertTrue(detail(statement, "intro h\ninduction w with", 2).contains("induction 位置无效"));
        assertTrue(detail(statement, induction + "\ninduction t with", 6).contains("induction 位置无效"));
        assertTrue(detail(statement, induction + "\n| nil => Private", 6).contains("分支标记"));
        assertTrue(detail(statement, "constructor\ncons b t ih => Private", 2).contains("| cons b t ih =>"));
        assertTrue(detail(statement, "constructor\n\t| nil => rfl", 2).contains("制表符"));
        assertTrue(detail(ADD, "rfl\n| succ k ih => rfl", 2).contains("| succ k ih =>"));
        assertTrue(assemble(statement, induction).declarations().getFirst().proof().contains("| cons b t ih =>"));
        var shape = assertThrows(InvalidDeclaration.class, () -> assemble(statement, induction.replace("| nil", "| zero")));
        assertTrue(shape.getMessage().startsWith(REJECTED + "proof 归纳须指定"));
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

    @Test void acceptsOnlyExactHistoricalAndCurrentDetailsWithValidLineNumbers() {
        var legacy = "proof 展开后第 1 行的策略或局部名称无效。请核对允许的策略和当前分支可用的名称。";
        var current = detail(ADD, "cases q77", 1);
        assertNotEquals(legacy, current);
        for (String template : List.of(legacy, "proof 展开后第 1 行" + GENERIC, current)) {
            for (int i : List.of(1, 32, 33, 512, 9999, 10000, 20_001)) {
                String text = template.replace("第 1 行", "第 " + i + " 行");
                assertTrue(InvalidDeclaration.knownDetail(text));
                String gap = "declarations " + REJECTED + text;
                assertEquals(gap, ProofStage.nativeFailureAdvice(gap));
            }
            for (String line : List.of("0", "01", "-1", "2147483648", "999999999999", "Private", "１", "1\n")) {
                assertFalse(InvalidDeclaration.knownDetail(template.replace("第 1 行", "第 " + line + " 行")));
            }
            for (String extra : List.of(" Private", "\u200d", "\n", "。")) {
                assertFalse(InvalidDeclaration.knownDetail(template + extra));
            }
        }
        assertFalse(InvalidDeclaration.knownDetail(null));
        assertEquals(current.replace("第 1 行", "第 32 行"), detail(ADD, "rfl\n".repeat(31) + "cases q77", 32));
        assertEquals(current.replace("第 1 行", "第 9999 行"), detail(ADD, "rfl\n".repeat(9998) + "cases q77", 9999));
        for (String historical : List.of("proof 展开分支后最多 32 行。", "statement 限 4096 字，proof 限 8192 字。")) {
            assertTrue(InvalidDeclaration.knownDetail(historical));
            var advice = ProofStage.nativeFailureAdvice("declarations " + REJECTED + historical);
            assertTrue(advice.contains("旧版") && !advice.contains("32 行") && !advice.contains("8192"));
            assertFalse(InvalidDeclaration.knownDetail(historical + " Private"));
        }
    }

    @Test void boolExampleIsAcceptedWithoutAddingBranchSyntax() throws IOException {
        var statement = "(b : Bool) : b = false ∨ b = true";
        var proof = "apply Or.elim (Bool.eq_false_or_eq_true b)\nintro ht\nright\nexact ht\nintro hf\nleft\nexact hf";
        assertTrue(ProofDraft.instructions().contains(statement));
        assertTrue(ProofDraft.instructions().contains("先得到 b = true，再得到 b = false"));
        assertTrue(ProofDraft.instructions().contains(JSON.writeValueAsString(proof)));
        assertEquals(proof, assemble(statement, proof).declarations().getFirst().proof());
        assertTrue(detail(statement, proof.replace("intro hf", "intro ht"), 5).contains("intro 名称重复"));
        assertTrue(detail(statement, "cases b", 1).contains("apply Or.elim (Bool.eq_false_or_eq_true b)"));
    }

    @Test void finalInductionKeepsTheLeadingScopeButNeverLeaksBetweenBranches() throws IOException {
        String statement = "(a : List Nat) : True → True";
        String proof = "intro h\ninduction a with\n| nil => exact h\n| cons b t ih => exact h";
        var normalized = "intro h\ninduction a with\n| nil =>\n  exact h\n| cons b t ih =>\n  exact h";
        assertEquals(normalized, assemble(statement, proof).declarations().getFirst().proof());
        assertEquals(normalized, assemble(statement, normalized).declarations().getFirst().proof());
        for (String bad : List.of(
                proof.replace("intro h", "Private tactic"),
                proof.replace("induction a", "induction h"),
                proof.replace("cons b", "cons h"),
                proof.replace("nil => exact h", "nil => exact ih"),
                proof.replace("nil => exact h", "nil => exact a"),
                proof.replace("nil => exact h", "nil => intro c").replace("ih => exact h", "ih => exact c"))) {
            assertThrows(InvalidDeclaration.class, () -> assemble(statement, bad), bad);
        }
        assertTrue(detail(statement, proof + "\ninduction t with", 7).contains("完整写出两支"));
        assertTrue(detail(statement, proof + "\nexact a", 7).contains("引用无效"));
    }

    @Test void olderReportsDoNotTellTheNextAttemptToPutInductionOnTheFirstLine() {
        String prefix = "declarations 第 3 项未通过检查。proof 展开后第 2 行";
        for (String old : List.of("的 induction 位置无效。归纳只能用一次，须从 proof 第一行开始。",
                "的 induction 位置无效。归纳只可用一次，后面须完整写出两支，不可嵌套。")) {
            assertTrue(InvalidDeclaration.knownDetail("proof 展开后第 2 行" + old));
            String advice = ProofStage.nativeFailureAdvice(prefix + old);
            assertTrue(advice.startsWith(prefix) && advice.contains("多次或嵌套归纳"));
            assertFalse(advice.contains("第一行") || advice.contains("一次") || advice.contains("不可嵌套"));
            assertEquals("", ProofStage.nativeFailureAdvice(prefix + old + " Private"));
        }
    }
}
