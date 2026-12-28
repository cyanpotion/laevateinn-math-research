package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofTrialTest {
    private static ProofDraft draft(boolean prelude) throws IOException {
        String term = prelude ? "Prod.fst (MathCoreV1.fib n)" : "n";
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", "Trial.identity").put("statement", "(n : Nat) : " + term + " = " + term)
                .put("proof", "rfl");
        rows.addObject().put("target", "Trial.implies").put("statement", ": True → True").put("proof", "intro h\nexact h");
        return ProofDraft.assemble(List.of("Trial.identity", "Trial.implies"), rows);
    }

    private static String event(int line, String message) {
        var data = JSON.createObjectNode().put("fileName", "Solution.lean").put("severity", "error")
                .put("data", message + "\nPRIVATE");
        data.putObject("pos").put("line", line);
        return data + "\n";
    }

    private static String describe(ProofDraft draft, int code, String data) {
        String result = ProofTrial.describe(draft, new Observation(code, false, data));
        assertFalse(result.contains("PRIVATE") || result.contains("Trial.") || result.contains("Solution.lean"));
        return result;
    }

    @Test void earliestDiagnosticLocatesTheDeclarationInTheActualPreview() throws IOException {
        for (boolean prelude : List.of(false, true)) {
            var draft = draft(prelude);
            int end = (int) new String(draft.files().get("lean/Solution.lean"), UTF_8).lines().count();
            String last = event(end, "unsolved goals");
            String header = event(end - 2, "Type mismatch");
            String result = describe(draft, 1, last + header);
            assertTrue(result.contains("第 2 项") && result.contains("预览第 " + (end - 2) + " 行")
                    && result.contains("命题行") && result.contains("类型不匹配"), result);
            assertTrue(describe(draft, 1, last).contains("证明第 2 行"));
            assertTrue(describe(draft, 1, last + event(end - 3, "anything")).contains("第 1 项"));
            String remaining = event(end - 2, "unsolved goals");
            String badStep = event(end, "Tactic `rewrite` failed");
            for (String order : List.of(remaining + badStep, badStep + remaining)) {
                assertTrue(describe(draft, 1, order).contains("证明第 2 行"));
                assertTrue(describe(draft, 1, order + event(end - 3, "unsolved goals")).contains("第 1 项"));
            }
            if (prelude) assertTrue(describe(draft, 1, event(1, "other")).contains("未完成"));
        }
    }

    @Test void partialContradictoryOrUnrecognizedReportsCannotLookSuccessful() throws IOException {
        var draft = draft(false);
        String error = event(2, "unsolved goals");
        String warning = error.replace("error", "warning");
        for (String message : List.of(error + "{}", "PUBLIC PRIVATE", error.replace("Solution", "PRIVATE/Solution"),
                error.replace("error", "PRIVATE"), event(0, ""), event(6, ""), error.replace(":2", ":2.5"))) {
            for (int code = 0; code <= 1; code++) assertTrue(describe(draft, code, message).contains("未完成"));
        }
        assertTrue(describe(draft, 0, error).contains("未完成"));
        assertTrue(describe(draft, 1, "").contains("未完成"));
        assertTrue(describe(draft, 1, warning).contains("未完成"));
        assertTrue(describe(draft, 2, error).contains("未完成"));
        assertTrue(ProofTrial.describe(draft, new Observation(0, true, "")).contains("未完成"));
        assertTrue(describe(draft, 0, "").contains("前 2 项 Lean 试编通过"));
        assertTrue(describe(draft, 0, warning).contains("试编通过"));
    }
}
