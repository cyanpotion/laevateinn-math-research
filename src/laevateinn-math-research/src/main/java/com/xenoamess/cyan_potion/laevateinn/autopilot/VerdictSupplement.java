package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdict.Protocol;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdict.Verdict;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;

import java.io.IOException;
import java.util.UUID;

/** One independent opinion and its own read-only corrections. Never share rows between requests. */
final class VerdictSupplement {
    private final Protocol protocol;
    private final UUID request;
    private final String digest;
    private final ObjectNode checked = JsonNodeFactory.instance.objectNode();
    private boolean objection;
    private ObjectNode combined;

    private VerdictSupplement(Protocol protocol, UUID request, String evidence) throws IOException {
        this.protocol = protocol;
        this.request = request;
        this.digest = ProofVerdict.digest(evidence);
    }

    static FormatRepair.Parsed<Verdict> read(Protocol protocol, UUID request, Message original, String first,
                                              String evidence, FormatRepair.Corrector corrector)
            throws IOException, InterruptedException {
        var session = new VerdictSupplement(protocol, request, evidence);
        var result = FormatRepair.readVerdict(original, first, session::parse,
                (id, message, attempt) -> corrector.send(id, session.focus(message), attempt));
        if (result.value() == null || session.combined == null) return result;
        // Save the complete, revalidated envelope in stage history, not just the last fragment.
        return new FormatRepair.Parsed<>(result.value(), session.combined.toString(), result.corrections());
    }

    private Verdict parse(String text) throws StageReply.Invalid {
        try {
            var verdict = protocol.read(text, digest, this);
            return verdict.passed() && objection ? null : verdict;
        } catch (StageReply.Invalid format) {
            throw format;
        } catch (IOException unsafe) {
            // Wrong evidence, a privacy failure or conflicting judgments cannot trigger a format retry.
            return null;
        }
    }

    boolean started() { return !checked.isEmpty(); }

    void merge(ObjectNode root, ObjectNode part) throws IOException {
        for (var row : part.properties()) {
            var previous = checked.get(row.getKey());
            if (previous != null && !previous.equals(row.getValue()))
                throw new IOException("补交判定与本轮已有判定冲突。");
        }
        checked.setAll(part);
        if (!started()) return;
        // A prior objection cannot disappear merely because a later fragment omitted it.
        String status = root.path("status").textValue();
        objection |= "FAIL".equals(status) || "UNKNOWN".equals(status) || !root.path("problem").asText("").isBlank();
        // The reviewer must supply the digest, overall status and problem in the final answer.
        root.set("checks", checked);
        combined = root;
    }

    private Message focus(Message message) {
        if (!started()) return message;
        var missing = protocol.checks().stream().filter(key -> !checked.has(key)).toList();
        String task = missing.isEmpty() ? "分项已齐，checks 填空对象 {}"
                : "本次只补审 " + String.join("、", missing) + "，checks 仅填写这些项";
        return new Message(message.instructions() + """

                继续原独立复核请求 %s，依据相同的冻结材料。已记录的 checks 为 %s。
                %s。仍须回显原 executionSha256，status 和 problem 按合并后的全部分项填写。
                逐项核对原始证据。已有疑点必须保留，缺乏依据时填 UNKNOWN，不能把缺项视为通过。
                """.formatted(request, checked, task), message.input());
    }
}
