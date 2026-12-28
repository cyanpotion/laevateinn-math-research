package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

    @Test void checksEvenUnsubmittedTargetsAgainstTheDraftRules() {
        for (String invalid : Arrays.asList(null, "", A, "Example..third", "Example.sorry", "Nat.add",
                "Classical.choice", "x".repeat(241))) {
            var inventory = Arrays.asList(A, B, invalid);
            assertThrows(IOException.class, () -> ProofBatch.append(inventory, rows(), rows(A)));
        }
        var targets = IntStream.rangeClosed(1, 1001).mapToObj(i -> "Example.item" + i).toList();
        var next = rows(targets.getFirst());
        assertDoesNotThrow(() -> ProofBatch.append(targets.subList(0, 1000), rows(), next));
        assertThrows(IOException.class, () -> ProofBatch.append(targets, rows(), next));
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
