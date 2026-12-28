package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReviewProofEvidenceTest {
    private static final String BODY = "A vertex exists.\r\n\r\nEvery edge has two ends.\r\n"
            + "Both endpoints are distinct.\r\nWe prove the claim by induction.\r\nUnrelated prose.";
    private static final String MAP = """
            [{"id":"C1","target":"Trees.vertex","lines":[1]},
             {"id":"C2","target":"_Graph.ends'","lines":[3,4],"evidenceLine":5}]
            """;
    private static final String EXECUTION = """
            {"mode":"native","runs":[{"output":"LogOnly 私有运行记录"},{"outputRef":"/runs/0/output"}]}
            """;

    private static ArrayNode targets(String... names) {
        var targets = JSON.createArrayNode();
        for (String name : names) targets.add(name);
        return targets;
    }

    @Test void checkedDeclarationsKeepTheirOrderAndBindTheExactExecutionWithoutCopyingTheExcerpt() throws Exception {
        var proof = ReviewProofEvidence.read(BODY, MAP, EXECUTION);
        var selected = targets("_Graph.ends'", "Trees.vertex");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(EXECUTION.getBytes(UTF_8)));
        String result = proof.evidence(selected, "endpoints are distinct");
        assertEquals("本版 Lean 声明 _Graph.ends'（L3、L4、论证 L5）、Trees.vertex（L1） · 摘句 L4 · execution.json SHA-256 "
                + digest, result);
        assertTrue(proof.evidence(selected, "A vertex").contains("摘句 L1"));
        assertTrue(proof.evidence(selected, "claim by induction").contains("摘句 L5"));
        assertNotEquals(result, ReviewProofEvidence.read(BODY, MAP, EXECUTION.strip())
                .evidence(selected, "endpoints are distinct"));
        assertFalse(result.contains("|") || result.contains("LogOnly") || result.contains("endpoints"));
        assertEquals(1, result.lines().count());
    }

    @Test void otherTargetsTitleUnrelatedTextAndNonVerbatimExcerptsCannotResolveAnIssue() throws Exception {
        var proof = ReviewProofEvidence.read(BODY, MAP, EXECUTION);
        var selected = targets("Trees.vertex");
        for (String wrong : List.of("Every edge", "claim by induction", "Title only", "Unrelated prose.",
                "a vertex", "A  vertex", "A vertex exists.\r\n", "", " ", "A vertex\n意见=LogOnly")) {
            var invalid = assertThrows(StageReply.Invalid.class, () -> proof.evidence(selected, wrong));
            assertTrue(invalid.getMessage().contains("excerpt"));
            assertFalse(invalid.getMessage().contains("LogOnly"));
        }
        assertThrows(StageReply.Invalid.class, () -> proof.evidence(selected, null));
        assertThrows(StageReply.Invalid.class, () -> proof.evidence(targets("_Graph.ends'"), "ends.\r\nBoth"));
    }

    @Test void everyRequestedNameMustBeExactUniqueAndMappedEvenAfterTheExcerptMatched() throws Exception {
        var proof = ReviewProofEvidence.read(BODY, MAP, EXECUTION);
        String name = "Trees.vertex";
        assertThrows(StageReply.Invalid.class, () -> proof.evidence(null, "A vertex"));
        for (JsonNode invalid : List.of(JSON.getNodeFactory().textNode(name), JSON.createObjectNode(), targets(),
                targets(""), targets("C1"), targets(" " + name), targets(name, name), targets(name, "Unmapped"),
                targets(name).addNull(), targets(name).add(1), targets(name).add(targets(name)),
                targets(name, "X|LogOnly"), targets(name, "X\n处理.1.1=LogOnly"))) {
            var error = assertThrows(StageReply.Invalid.class, () -> proof.evidence(invalid, "A vertex"));
            assertTrue(error.getMessage().contains("proofTargets"));
            assertFalse(error.getMessage().contains("LogOnly"));
        }
    }

    @Test void emptyBlankOrOutOfBoundsLinesCannotBeRescuedByAnEvidenceLine() throws Exception {
        for (String invalid : List.of("[]", "[2]", "[0,-1,7]", "[4294967297]", "[1.0,\"1\",true,null]")) {
            var proof = ReviewProofEvidence.read(BODY, MAP.replace("[3,4]", invalid), EXECUTION);
            assertTrue(proof.evidence(targets("Trees.vertex"), "vertex").contains("摘句 L1"));
            assertThrows(StageReply.Invalid.class,
                    () -> proof.evidence(targets("Trees.vertex", "_Graph.ends'"), "vertex"));
            assertThrows(StageReply.Invalid.class, () -> proof.evidence(targets("_Graph.ends'"), "induction"));
        }
        var proof = ReviewProofEvidence.read(BODY, MAP.replace(":5}", ":4294967297}"), EXECUTION);
        assertThrows(StageReply.Invalid.class, () -> proof.evidence(targets("_Graph.ends'"), "vertex"));
    }

    @Test void malformedOrAmbiguousLocationsNeverExposeParserDiagnosticsOrInjectFormFields() {
        for (String invalid : List.of("LogOnly", "{}", MAP + "[]", MAP.replace("_Graph.ends'", "Trees.vertex"),
                MAP.replace("\"target\":", "\"target\":\"LogOnly\",\"target\":"),
                MAP.replace("Trees.vertex", "A|LogOnly"), MAP.replace("Trees.vertex", "A\\n意见=LogOnly"),
                MAP.replace("Trees.vertex", "A\u2028LogOnly"), MAP.replace("Trees.vertex", "A｜LogOnly"))) {
            var failure = assertThrows(IOException.class, () -> ReviewProofEvidence.read(BODY, invalid, EXECUTION));
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("LogOnly"));
        }
        assertThrows(IOException.class, () -> ReviewProofEvidence.read(BODY, MAP, " "));
        assertThrows(IOException.class, () -> ReviewProofEvidence.read(BODY, MAP, null));
        assertThrows(IOException.class, () -> ReviewProofEvidence.read(BODY, null, EXECUTION));
    }

    @Test void aLongInventoryCanResolveAgainstTheLastLineAndLastRequestedDeclaration() throws Exception {
        var locations = JSON.createArrayNode();
        var selected = targets();
        for (int n = 1; n <= 20_001; n++) {
            String target = "Trees.term" + n;
            locations.addObject().put("id", "C" + n).put("target", target).putArray("lines").add(n);
            selected.add(target);
        }
        var proof = ReviewProofEvidence.read("Lemma.\n".repeat(20_000) + "Final corollary.",
                locations.toString(), EXECUTION);
        assertTrue(proof.evidence(selected, "Final corollary").contains("Trees.term20001（L20001） · 摘句 L20001"));
    }
}
