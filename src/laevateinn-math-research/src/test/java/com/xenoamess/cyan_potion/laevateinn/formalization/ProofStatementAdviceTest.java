package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ProofStatementAdviceTest {
    private static final String PREFIX = "第 2 项未通过检查。";

    private static void check(String hint, String... cases) {
        for (String statement : cases) {
            var items = JSON.createArrayNode();
            items.addObject().put("target", "Private.good").put("statement", ": True").put("proof", "trivial");
            items.addObject().put("target", "Private.bad").put("statement", statement).put("proof", "Private tactic");
            var error = assertThrows(ProofDraft.InvalidDeclaration.class,
                    () -> ProofDraft.assemble(List.of("Private.good", "Private.bad"), items), statement);
            assertEquals(2, error.row());
            var message = error.getMessage();
            assertTrue(message.startsWith(PREFIX + "statement ") && message.contains(hint), message);
            assertFalse(message.contains("Private") || message.contains("z91"));
            String gap = "declarations " + message;
            assertEquals(gap, ProofStage.nativeFailureAdvice(gap));
            assertEquals("", ProofStage.nativeFailureAdvice(gap + " Private"));
        }
    }

    @Test void separateTokenAndBindingFailuresBeforeReadingProof() {
        check("注释", ": True -- Private", ": True := by Private", ": True /- Private -/");
        check("字符", ": [1, 2] = z91", ": 1234567890123456789 = z91", ": True\nPrivate");
        check("512", ": 0" + " + 0".repeat(256));
        check("不配对", "(z91 : Nat : z91", ": True) (");
        check("32 层", ": " + "(".repeat(33) + "True" + ")".repeat(33));
        check("参数名无效", "(Private : Nat) : True");
        check("参数名重复", "(z91 z91 : Nat) : True", "(z91 : Bool) (z91 : Nat) : True");
        check("类型或前提", "(z91 : Private.Type) : True", "(h : z91 = 1) : True");
        check("缺少冒号", "(z91 : Nat)", "(z91 Nat) : True", "True", ":");
    }

    @Test void distinguishSupportedFamiliesAndKeepReadingPreviousAdvice() {
        check("映射模板", ": z91 ⊆ z91", ": List.map Private.call z91 = z91");
        check("求和", ": Nat.rec z91", ": List.range z91");
        check("投影", ": Prod.fst (MathCoreV1.words z91) = 0", ": (∀ z91 : Nat, True)");
        check("常量", "(z91 : Nat) : Private.call z91 = z91");
        String old = "declarations " + PREFIX + "statement 的参数或命题超出支持的语法。请核对变量名、类型和运算。";
        assertEquals(old, ProofStage.nativeFailureAdvice(old));
    }
}
