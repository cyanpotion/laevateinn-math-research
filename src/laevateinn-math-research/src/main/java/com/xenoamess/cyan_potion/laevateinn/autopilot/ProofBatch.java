package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk.Row;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Validate a contiguous prefix of the inventory without changing either input. */
final class ProofBatch {
    private ProofBatch() {}

    private static final Pattern SUGGESTION = Pattern.compile("[A-Za-z_][A-Za-z0-9_']*(?:\\.[A-Za-z_][A-Za-z0-9_']*)*");

    // Only model-suggested, unsigned names may be replaced. Never rewrite submitted Lean code.
    static List<Row> draftRows(List<Row> original) throws IOException {
        var names = new HashSet<String>();
        for (var row : original) {
            String name = row.target();
            if (name == null || name.length() > 240 || !names.add(name) || !SUGGESTION.matcher(name).matches())
                throw new IOException("建议声明名缺失、重复或格式有误。");
        }
        var result = new ArrayList<Row>(original.size());
        for (var row : original) {
            try {
                ProofDraft.validateTargets(List.of(row.target()));
                result.add(row);
            } catch (IOException notUsable) {
                String base = "DraftClaim.c" + (result.size() + 1);
                String replacement = base;
                for (int n = 2; !names.add(replacement); n++) replacement = base + "_" + n;
                result.add(new Row(row.id(), row.lines(), row.statement(), row.premises(), row.evidence(),
                        replacement, row.dependencies()));
            }
        }
        ProofDraft.validateTargets(result.stream().map(Row::target).toList());
        return List.copyOf(result);
    }

    private static final Pattern REFERENCE = Pattern.compile("(?<=[ (\\[,←])#([1-9][0-9]{0,9})(?=[ ,)\\]\\r\\n]|$)");

    static final class TooLarge extends IOException {}

    // Resolve only whole tokens in an incoming tactic. Persist ordinary Lean, never a relative reference.
    static String resolve(String proof, List<Row> rows, int position, int remaining) throws IOException {
        if (proof.indexOf('#') < 0) {
            if (proof.length() > remaining) throw new TooLarge();
            return proof;
        }
        var matcher = REFERENCE.matcher(proof);
        var result = new StringBuilder();
        int start = 0;
        while (matcher.find()) {
            long index = Long.parseLong(matcher.group(1)) - 1;
            if (index >= position || index >= rows.size()) throw new IOException();
            String name = rows.get((int) index).target();
            if (name.indexOf('.') <= 0 || !Character.isUpperCase(name.charAt(0))) throw new IOException();
            // A short #1 can expand to a 240-character name many times within one batch.
            if (matcher.start() - start > remaining - result.length() - name.length()) throw new TooLarge();
            result.append(proof, start, matcher.start()).append(name);
            start = matcher.end();
        }
        if (proof.length() - start > remaining - result.length()) throw new TooLarge();
        result.append(proof, start, proof.length());
        if (result.indexOf("#") >= 0) throw new IOException();
        return result.toString();
    }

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
