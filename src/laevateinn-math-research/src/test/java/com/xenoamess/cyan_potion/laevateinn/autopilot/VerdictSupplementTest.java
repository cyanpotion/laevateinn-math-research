package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdict.Protocol;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

final class VerdictSupplementTest {
    private static final String EVIDENCE = "{\"revision\":\"v1\",\"result\":\"本机执行记录\"}";
    private final UUID original = UUID.randomUUID();

    private static Stream<Protocol> protocols() {
        return Stream.of(ProofVerdict.PROOF, ReferenceVerdict.REFERENCES);
    }

    private static Message prompt(Protocol protocol) throws IOException {
        return new Message("独立复核。", protocol == ProofVerdict.PROOF
                ? ProofVerdict.prompt("正文。", "本轮交付。", EVIDENCE)
                : ReferenceVerdict.prompt("正文。", "本轮交付。", "盲核交付。", EVIDENCE));
    }

    private static ObjectNode pass(Message prompt, Protocol protocol) {
        return ProofVerdictTest.positive(prompt.input(), protocol.checks());
    }

    @ParameterizedTest @MethodSource("protocols")
    void supplementsOnlyTheRemainingChecksAndRequiresAReviewerSummary(Protocol protocol) throws Exception {
        var message = prompt(protocol);
        var all = pass(message, protocol);
        var initial = all.deepCopy();
        String first = protocol.checks().getFirst(), last = protocol.checks().getLast();
        initial.withObject("checks").remove(List.of(first, last));
        initial.remove(List.of("status", "problem"));
        var requests = new HashSet<UUID>();
        var fixed = VerdictSupplement.read(protocol, original, message, initial.toString(), EVIDENCE,
                (id, correction, attempt) -> {
                    assertNotEquals(original, id);
                    assertTrue(requests.add(id));
                    assertTrue(correction.input().startsWith(message.input()));
                    assertTrue(correction.instructions().contains(original.toString()));
                    assertTrue(correction.instructions().contains("没有执行或搜索权限"));
                    var part = all.deepCopy();
                    var checks = part.putObject("checks");
                    switch (attempt) {
                        case 1 -> {
                            assertTrue(correction.instructions().contains("只补审 " + first + "、" + last));
                            checks.put(first, "PASS");
                            part.remove(List.of("status", "problem"));
                        }
                        case 2 -> {
                            assertTrue(correction.instructions().contains("只补审 " + last + "，"));
                            checks.put(last, "PASS");
                            part.remove("status");
                        }
                        case 3 -> assertTrue(correction.instructions().contains("分项已齐"));
                        default -> fail("All checks and final judgment have already arrived");
                    }
                    return part.toString();
                });
        assertEquals(3, fixed.corrections());
        assertEquals(3, requests.size());
        assertTrue(fixed.value().passed());
        assertEquals(all, new JsonMapper().readTree(fixed.text()));
        assertEquals(fixed.value(), protocol.read(fixed.text(), EVIDENCE));
    }

    @ParameterizedTest @MethodSource("protocols")
    void noCorrectionCanReplaceAnObjectionOrBorrowChecksFromAnotherRequest(Protocol protocol) throws Exception {
        var message = prompt(protocol);
        var answer = pass(message, protocol);
        String first = protocol.checks().getFirst(), last = protocol.checks().getLast();
        for (String concern : List.of("FAIL", "UNKNOWN")) {
            var partial = answer.deepCopy().put("status", concern).put("problem", "首项证据不全。");
            partial.withObject("checks").put(first, concern).remove(last);
            var conflict = VerdictSupplement.read(protocol, original, message, partial.toString(), EVIDENCE,
                    (id, correction, attempt) -> {
                        assertEquals(1, attempt);
                        return answer.toString();
                    });
            assertNull(conflict.value());
            var tail = answer.deepCopy().put("status", concern).put("problem", "首项证据不全。");
            tail.putObject("checks").put(last, "PASS");
            var negative = VerdictSupplement.read(protocol, original, message, partial.toString(), EVIDENCE,
                    (id, correction, attempt) -> tail.toString());
            assertFalse(negative.value().passed());
            assertTrue(negative.value().summary().contains("首项证据不全"));
            assertEquals(concern, new JsonMapper().readTree(negative.text()).path("checks").path(first).textValue());
            var other = UUID.randomUUID();
            assertThrows(FormatRepair.Exhausted.class, () ->
                    VerdictSupplement.read(protocol, other, message, tail.toString(), EVIDENCE,
                    (id, correction, attempt) -> {
                        assertTrue(correction.instructions().contains(other.toString()));
                        assertFalse(correction.instructions().contains(original.toString()));
                        assertTrue(correction.instructions().contains("只补审 " + first));
                        return "null";
                    }));
        }
    }

    @Test void unsafeOrStalePartsStopImmediatelyAndAnUnboundPartIsNotMerged() throws Exception {
        var protocol = ProofVerdict.PROOF;
        var message = prompt(protocol);
        var first = pass(message, protocol);
        first.withObject("checks").remove("coverage");
        var part = pass(message, protocol);
        part.putObject("checks").put("coverage", "PASS");
        for (var invalid : List.of(part.deepCopy().put("executionSha256", "1".repeat(64)),
                part.deepCopy().put("problem", "api_key=PRIVATE_MATERIAL"))) {
            var result = VerdictSupplement.read(protocol, original, message, first.toString(), EVIDENCE,
                    (id, correction, attempt) -> {
                        assertEquals(1, attempt);
                        return invalid.toString();
                    });
            assertNull(result.value());
        }
        var unbound = part.deepCopy();
        unbound.remove("executionSha256");
        var result = VerdictSupplement.read(protocol, original, message, first.toString(), EVIDENCE,
                (id, correction, attempt) -> {
                    if (attempt == 1) return unbound.toString();
                    assertTrue(correction.instructions().contains("只补审 coverage"));
                    return part.toString();
                });
        assertTrue(result.value().passed());
        assertEquals(2, result.corrections());
    }

    @Test void aPartialObjectionCannotBeErasedByAnOtherwisePositiveTail() throws Exception {
        var protocol = ProofVerdict.PROOF;
        var message = prompt(protocol);
        var first = pass(message, protocol).put("status", "UNKNOWN").put("problem", "原文还有未定位的断言。");
        first.withObject("checks").remove("coverage");
        var tail = pass(message, protocol);
        tail.putObject("checks").put("coverage", "PASS");
        var result = VerdictSupplement.read(protocol, original, message, first.toString(), EVIDENCE,
                (id, correction, attempt) -> tail.toString());
        assertNull(result.value());
    }

    @Test void anUnavailableSupplementStopsWithoutRetryOrApproval() throws Exception {
        var protocol = ReferenceVerdict.REFERENCES;
        var message = prompt(protocol);
        var first = pass(message, protocol);
        first.withObject("checks").remove("repairs");
        var budget = ResearchPilot.Unavailable.budget();
        var stopped = assertThrows(ResearchPilot.Unavailable.class, () -> VerdictSupplement.read(
                protocol, original, message, first.toString(), EVIDENCE, (id, correction, attempt) -> {
                    assertEquals(1, attempt);
                    throw budget;
                }));
        assertSame(budget, stopped);
    }
}
