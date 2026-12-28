package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk.Row;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class ProofBatchTest {
    private static final String A = "Example.first";
    private static final String B = "Example.second";
    private static final String C = "Example.third";
    private static final List<String> TARGETS = List.of(A, B, C);

    private static ArrayNode rows(String... names) {
        var result = JsonNodeFactory.instance.arrayNode();
        for (String name : names) {
            result.addObject().put("target", name).put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        }
        return result;
    }

    private static ObjectNode row(ArrayNode rows, int index) {
        return (ObjectNode) rows.get(index);
    }

    @Test void laterBatchesCanUseEarlierLemmasAndCopiesAreIndependent() throws IOException {
        var first = ProofBatch.append(TARGETS, rows(), rows(A));
        var next = rows(B, C);
        row(next, 0).put("proof", "exact Example.first n");
        row(next, 1).put("proof", "exact Example.second n");
        var all = ProofBatch.append(TARGETS, first, next);
        assertEquals(rows(A), first);
        assertEquals(next.get(0), all.get(1));
        assertEquals(next.get(1), all.get(2));
        row(first, 0).put("proof", "changed");
        row(next, 0).put("proof", "changed");
        assertEquals("rfl", all.at("/0/proof").textValue());
        assertEquals("exact Example.first n", all.at("/1/proof").textValue());
        row(all, 2).put("proof", "changed");
        assertEquals("exact Example.second n", next.at("/1/proof").textValue());
    }

    private static Row claim(String name) {
        return new Row("C1", List.of(1), "Claim", "None", "Proof", name);
    }

    private static String resolve(String proof, List<Row> rows, int position) throws IOException {
        return ProofBatch.resolve(proof, rows, position, Formalization.readBudget());
    }

    @Test void numberedReferencesAreAbsoluteAndScopedToPriorQualifiedTargets() throws IOException {
        var items = List.of(claim(A), claim(B), claim(C));
        assertEquals("rw [← Example.first n, Example.second]\nexact Example.second (Example.first n)",
                resolve("rw [← #1 n, #2]\nexact #2 (#1 n)", items, 2));
        assertEquals("simp [Example.first, Example.second]",
                resolve("simp [#1, #2]", items, 2));
        assertEquals("apply Example.first", resolve("apply #1", items, 1));
        assertEquals("exact h", resolve("exact h", items, 0));
        var combined = rows(B, C);
        row(combined, 0).put("proof", resolve("exact #1 n", items, 1));
        row(combined, 1).put("proof", resolve("exact #2 n", items, 2));
        assertEquals("exact Example.second n", ProofBatch.append(TARGETS, rows(A), combined).at("/2/proof").textValue());
        for (String bad : List.of("#", "#0", "#01", "#2", "#3", "#999", "#1000", "#-1", "#1foo",
                "##1", "#1.lemma", "A.#1", "x#1", "#1#1", "(#3)", "Example.first#1", "#1 #01")) {
            assertThrows(IOException.class, () -> resolve("exact " + bad, items, 1));
        }
        for (String bad : List.of("Single", "local", "lower.name"))
            assertThrows(IOException.class, () -> resolve("exact #1", List.of(claim(bad)), 1));
    }

    @Test void longProofsUseTheRemainingDraftBudgetAfterExpandingReferences() throws IOException {
        var items = List.of(claim(A), claim(B));
        String tactics = "symm\n".repeat(1700);
        String raw = tactics + "exact #1 n";
        String expanded = tactics + "exact Example.first n";
        var next = rows(B);
        row(next, 0).put("proof", ProofBatch.resolve(raw, items, 1, expanded.length()));
        assertEquals(expanded, ProofBatch.append(TARGETS, rows(A), next).at("/1/proof").textValue());
        for (int remaining : List.of(raw.length(), expanded.length() - 1)) {
            assertThrows(ProofBatch.TooLarge.class, () -> ProofBatch.resolve(raw, items, 1, remaining));
            assertThrows(ProofBatch.TooLarge.class, () -> ProofBatch.resolve(expanded, items, 1, remaining));
        }
        assertThrows(IOException.class, () -> resolve(raw + " #2", items, 1));
    }

    @Test void requiresAnOrderedPrefixAndTheNextContiguousSlice() {
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(B, A), rows(C)));
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(A, C), rows(B)));
        var prior = rows(A);
        for (var next : List.of(rows(A), rows(C), rows(C, B), rows(B, B), rows(B, C, C))) {
            assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, prior, next));
            assertEquals(rows(A), prior);
        }
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(A, B, C), rows(A)));
    }

    @Test void rejectsMissingAndEmptyInputsAndNonArrayBatches() {
        assertThrows(IOException.class, () -> ProofBatch.append(null, rows(), rows(A)));
        assertThrows(IOException.class, () -> ProofBatch.append(List.of(), rows(), rows(A)));
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, null, rows(A)));
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(), null));
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(), rows()));
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(), rows(A).get(0)));
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(), rows().addNull()));
    }

    @Test void longNamesSurviveSubmissionAndReferencesWithoutRenaming() throws IOException {
        String name = "Example." + "item".repeat(200);
        var data = JsonNodeFactory.instance.objectNode();
        data.putArray("claims").addObject().put("target", name).put("line", 1).put("statement", "Claim");
        ProofSubmission.validate(data, false);
        var claims = ProofBatch.draftRows(List.of(claim(name)));
        assertEquals(name, claims.getFirst().target());
        assertEquals("exact " + name + " n", resolve("exact #1 n", claims, 1));
        assertEquals(rows(name), ProofBatch.append(List.of(name), rows(), rows(name)));
        ((ObjectNode) data.at("/claims/0")).put("target", "Example.".repeat(10_000) + "bad..target");
        assertThrows(IOException.class, () -> ProofSubmission.validate(data, false));
    }

    @Test void checksEvenUnsubmittedTargetsAgainstTheDraftRules() {
        for (String invalid : Arrays.asList(null, "", A, "Example..third", "Example.sorry", "Nat.add",
                "Classical.choice", "x".repeat(241) + ".")) {
            var inventory = Arrays.asList(A, B, invalid);
            assertThrows(IOException.class, () -> ProofBatch.append(inventory, rows(), rows(A)));
        }
        var targets = IntStream.rangeClosed(1, 20_001).mapToObj(i -> "Example.item" + i).toList();
        var next = rows(targets.getFirst());
        assertDoesNotThrow(() -> ProofBatch.append(targets.subList(0, 1000), rows(), next));
        assertDoesNotThrow(() -> ProofBatch.append(targets, rows(), next));
        assertEquals("exact Example.item20000 n", assertDoesNotThrow(() ->
                resolve("exact #20000 n", targets.stream().map(ProofBatchTest::claim).toList(), 20_000)));
    }

    @Test void rechecksPriorProofsAndRejectsForwardReferencesOrExcessFields() {
        var prior = rows(A);
        row(prior, 0).put("proof", "exact Example.second n");
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, prior, rows(B)));
        var next = rows(B);
        row(next, 0).put("proof", "exact Example.third n");
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(A), next));
        row(next, 0).put("proof", "rfl").put("verified", true);
        assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(A), next));
    }

    @Test void errorsNeverEchoUntrustedFields() {
        for (String field : List.of("target", "statement", "proof")) {
            var next = rows(B);
            row(next, 0).put(field, "untrusted_private_marker");
            var error = assertThrows(IOException.class, () -> ProofBatch.append(TARGETS, rows(A), next));
            assertFalse(error.toString().contains("untrusted_private_marker"));
        }
    }
}
