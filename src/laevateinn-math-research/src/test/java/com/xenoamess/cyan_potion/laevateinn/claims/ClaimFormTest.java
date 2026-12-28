package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimForm.Entry;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ClaimFormTest {
    @Test void preservesMathPunctuationForwardReferencesAndPendingFields() {
        String form = """
                # 编号｜行号｜结论｜前提｜依赖｜证据｜Lean 声明
                Thm.1 ｜ 3 ｜ For n ≥ 0, |n| = n. ｜ n ≥ 0 ｜ L_2， R-3 ｜ 证明第 4 行 ｜ Nat.abs_eq

                L_2｜1｜Lemma #1. a | b｜ ｜ ｜ ｜
                  # 附注
                R-3｜1｜ ｜ ｜ ｜ ｜
                """;
        var actual = ClaimForm.parse(form.replace("\n", "\r\n"), 3);
        assertEquals(List.of(
                new Entry("Thm.1", 3, "For n ≥ 0, |n| = n.", "n ≥ 0",
                        List.of("L_2", "R-3"), "证明第 4 行", "Nat.abs_eq"),
                new Entry("L_2", 1, "Lemma #1. a | b", "", List.of(), "", ""),
                new Entry("R-3", 1, "", "", List.of(), "", "")), actual);
        assertEquals(actual, ClaimForm.parse(ClaimForm.format(actual), 3));
        assertEquals(List.of(), ClaimForm.parse("# 暂无结论\n", 0));
        assertThrows(UnsupportedOperationException.class, () -> actual.getFirst().dependencies().clear());
    }

    @Test void indexesRestatementsWithoutDuplicatingClaimsOrLeanNames() {
        var rows = ClaimForm.parse("C1｜7， 2,10｜One claim.｜无｜｜Proof 1｜Tree.first", 10);
        assertEquals(1, rows.size());
        assertEquals(List.of(7, 2, 10), rows.getFirst().lines());
        assertEquals(7, rows.getFirst().line());
        assertEquals(rows, ClaimForm.parse(ClaimForm.format(rows), 10));
        assertThrows(UnsupportedOperationException.class, () -> rows.getFirst().lines().clear());
        for (String invalid : List.of("1,01", "1,", ",1", "1, 0", "1,11", "1..2", "2,3,2")) {
            assertThrows(IllegalArgumentException.class,
                    () -> ClaimForm.parse("C1｜" + invalid + "｜One claim.｜无｜｜｜", 10));
        }
    }

    @Test void rejectsInvalidShapeIdentityAndLocation() {
        for (String id : List.of("", "10", "-x", "C/2", "a b", "c".repeat(65))) {
            reject(id + "｜1｜Claim.｜ ｜ ｜ ｜");
        }
        for (String line : List.of("", "-1", "0", "2", "1.5", "2147483648", "1".repeat(32))) {
            reject("C1｜" + line + "｜Claim.｜ ｜ ｜ ｜");
        }
        reject("C1｜1｜Claim.｜ ｜ ｜");
        reject("C1｜1｜Claim.｜ ｜ ｜ ｜ ｜extra");
        reject(row("C1", "") + row("C1", ""));
        reject("C1｜1｜A｜ ｜ ｜ ｜Math.a\nC2｜1｜B｜ ｜ ｜ ｜ Math.a ");
    }

    @Test void rejectsControlCharactersEvenWhenEmbeddedInWhitespace() {
        for (String s : List.of("\0", "\t", "\u001F", "\u0085", "\u2028", "\u202E", "\uD800")) {
            reject("C1｜1｜Claim.｜" + s + "｜ ｜ ｜");
        }
    }

    @Test void suggestedHeadingsCannotChangeTheShapeOfTheForm() {
        for (String text : List.of("Theorem｜A", "Theorem\nC2｜2", "Theorem\r#extra", "A\nB")) {
            var entry = new Entry("C1", 1, text, "", List.of(), "", "");
            assertThrows(IllegalArgumentException.class, () -> ClaimForm.format(List.of(entry)));
        }
        var entry = new Entry("C1", 1, "A", "", List.of("C2,C3"), "", "");
        assertThrows(IllegalArgumentException.class, () -> ClaimForm.format(List.of(entry)));
    }

    @Test void rejectsBadEdgesEvenInDisconnectedComponents() {
        for (String dep : List.of("C1", "C9", "C2,C2", ",C2", "C2，", "C2;C3")) {
            reject(row("C1", dep) + row("C2", ""));
        }
        reject(row("A", "") + row("B", "C,D") + row("C", "A") + row("D", "E") + row("E", "B"));
    }

    @Test void handlesLongChainsWithoutRecursion() {
        var form = new StringBuilder();
        for (int i = 1; i <= 20_001; i++) {
            form.append(row("C" + i, i == 1 ? "" : "C" + (i - 1)));
        }
        assertEquals(20_001, ClaimForm.parse(form.toString(), 1).size());
        assertEquals(20_002, ClaimForm.parse(form + row("Extra", ""), 1).size());
    }

    @Test void preservesLongUnicodeFieldsWithoutDroppingColumnChecks() {
        String statement = "𝔽".repeat(10_000);
        String premise = "∀ n, ".repeat(2_000) + "P n";
        String row = "C1｜1｜" + statement + "｜" + premise + "｜｜Proof｜Trial.large";
        var parsed = ClaimForm.parse(row, 1);
        assertEquals(statement, parsed.getFirst().statement());
        assertEquals(premise, parsed.getFirst().premises());
        assertEquals(parsed, ClaimForm.parse(ClaimForm.format(parsed), 1));
        reject(row + "｜extra");
        reject(row + "\u200b");
    }

    private static String row(String id, String dependency) {
        return id + "｜1｜Claim.｜ ｜" + dependency + "｜ ｜\n";
    }

    private static void reject(String form) {
        assertThrows(IllegalArgumentException.class, () -> ClaimForm.parse(form, 1));
    }
}
