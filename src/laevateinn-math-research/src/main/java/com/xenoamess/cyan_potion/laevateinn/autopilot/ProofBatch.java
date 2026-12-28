package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;

import java.io.IOException;
import java.util.List;

/** Validate a contiguous prefix of the inventory without changing either input. */
final class ProofBatch {
    private ProofBatch() {}

    static ArrayNode append(List<String> targets, ArrayNode prior, JsonNode next) throws IOException {
        var positions = ProofDraft.validateTargets(targets);
        if (prior == null || !(next instanceof ArrayNode batch) || batch.isEmpty()
                || batch.size() > positions.size() - prior.size()) {
            throw new IOException("本批须至少提交一项声明，且不能超过清单剩余项数。");
        }
        // assemble accepts shuffled rows, so check the saved and incoming order first.
        var merged = prior.arrayNode().addAll(prior).addAll(batch);
        for (int i = 0; i < merged.size(); i++) {
            Integer position = positions.get(merged.get(i).path("target").textValue());
            if (position == null || position != i) {
                throw new IOException("声明须按清单次序连续提交，不能跳过或覆盖已有项。");
            }
        }
        // Earlier lemmas are in scope for this batch. Recheck the entire prefix together.
        ProofDraft.assemble(targets.subList(0, merged.size()), merged);
        return merged.deepCopy();
    }
}
