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
        check("字符", ": [1, 2] = z91", ": True\nPrivate");
        check("不配对", "(z91 : Nat : z91", ": True) (");
        check("不配对", ": " + "(".repeat(600) + "True" + ")".repeat(599));
        check("常量", ": 1234567890123456789 = z91", ": 0" + " + 0".repeat(600) + " + z91");
        check("参数名无效", "(Private : Nat) : True");
        check("参数名重复", "(z91 z91 : Nat) : True", "(z91 : Bool) (z91 : Nat) : True");
        check("类型或前提", "(z91 : Private.Type) : True", "(h : z91 = 1) : True");
        check("缺少冒号", "(z91 : Nat)", "(z91 Nat) : True", "True", ":");
    }

    @Test void historicalFailuresAreReadWithoutAskingForOldLimits() {
        for (String message : List.of(
                "statement 的圆括号超过 32 层。请减少多余嵌套。",
                "statement 超过 512 个词法单元。请精简重复表达，不能删去数学条件。",
                "statement 含不支持的字符或数字。请使用单行、普通空格和允许的记号，整数最多 18 位。",
                "statement 的参数名无效。用单个小写字母或 h 后接一两个小写字母，可加一两位数字。",
                "proof 展开后第 1 行的 intro 名称无效。用单个小写字母或 h 后接一两个小写字母，末尾可加一两位数字。",
                "proof 展开后第 1 行的 rw 参数无效。rw 后加空格和方括号，用逗号分隔有效引用，可前置 ←。只有获准引理和清单前项可带一至三个局部名称或非负整数。")) {
            String previous = "declarations " + PREFIX + message;
            String advice = ProofStage.nativeFailureAdvice(previous);
            assertTrue(advice.contains(PREFIX), message);
            assertFalse(advice.matches(".*(32 层|512|18 位|一两位|一至三个).*"), advice);
            assertEquals("", ProofStage.nativeFailureAdvice(previous + " Private"));
        }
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
