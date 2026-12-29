package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ResearchToolsTest {
    private static final JsonMapper JSON = new JsonMapper();

    private static ResearchTools.Definition shell() {
        return new ResearchTools.Definition("run_shell", "Run in this copy.",
                JSON.createObjectNode().put("type", "object"));
    }

    private static ObjectNode evidence(String path) {
        return JSON.createObjectNode().put("path", path).putNull("offset").putNull("length");
    }

    @Test void independentReviewFreezesTheApprovedSubsetAndCannotBeForgedWithACustomHandler() throws Exception {
        var docs = new HashMap<>(Map.of("Challenge.lean", "old challenge", "claims.json", "[]"));
        var tools = ResearchTools.reviewEvidence(docs, () -> true);
        docs.clear();
        docs.put("Challenge.lean", "new challenge");
        docs.put("execution.json", "unapproved");
        assertTrue(tools.readOnlyReview());
        assertTrue(tools.reviewActive());
        assertFalse(tools.proofInventory());
        assertEquals(1, tools.definitions().size());
        var definition = tools.definitions().getFirst();
        assertEquals("read_evidence", definition.name());
        var schema = definition.inputSchema();
        assertFalse(schema.path("additionalProperties").asBoolean(true));
        assertEquals(JSON.valueToTree(List.of("path", "offset", "length")), schema.path("required"));
        assertEquals(JSON.valueToTree(List.of("Challenge.lean", "claims.json")), schema.at("/properties/path/enum"));
        assertEquals(Integer.MAX_VALUE, schema.at("/properties/offset/maximum").intValue());
        for (String field : List.of("offset", "length"))
            assertEquals(JSON.valueToTree(List.of("integer", "null")), schema.at("/properties/" + field + "/type"));
        assertFalse(definition.description().contains("old challenge"));
        assertEquals("old challenge", tools.call("a", "read_evidence", evidence("Challenge.lean")));
        assertEquals("[]", tools.call("b", "read_evidence", evidence("claims.json")));
        assertThrows(IOException.class, () -> tools.call("c", "read_evidence", evidence("execution.json")));
        for (String name : List.of("read_file", "read_files", "write_file", "apply_patch", "run_shell"))
            assertThrows(IOException.class, () -> tools.call(name, name, evidence("Challenge.lean")));
        var forged = new ResearchTools(tools.definitions(), (_, _) -> "side effects", true);
        assertFalse(forged.readOnlyReview());
        assertFalse(forged.reviewActive());
        assertThrows(IllegalArgumentException.class, () -> forged.withEvidence(docs, () -> true));
        assertThrows(IllegalArgumentException.class, () -> tools.withEvidence(docs, () -> true));
    }

    @Test void rejectUnknownDocumentsAndMalformedArgumentsWithoutEchoingThem() {
        var writer = new ResearchTools(List.of(shell()), (_, _) -> fail());
        var review = ResearchTools.reviewEvidence(Map.of("claims.json", "approved"), () -> true);
        assertThrows(IllegalArgumentException.class, () -> ResearchTools.reviewEvidence(Map.of(), () -> true));
        for (String path : List.of("../claims.json", "folder\\claims.json", "C:\\claims.json", "./claims.json",
                "/claims.json", "Claims.json", "claims.json ", "claims.json:data", "claims.json\0", "body.tex")) {
            var docs = Map.of(path, "invalid", "claims.json", "good");
            assertThrows(IllegalArgumentException.class, () -> ResearchTools.reviewEvidence(docs, () -> true));
            assertThrows(IllegalArgumentException.class, () -> writer.withEvidence(docs, () -> true));
            IOException error = assertThrows(IOException.class, () -> review.call(path, "read_evidence", evidence(path)));
            assertFalse(error.getMessage().contains(path));
        }
        for (String text : List.of("NUL\0byte", "\ud800", "\udf00"))
            assertThrows(IllegalArgumentException.class,
                    () -> ResearchTools.reviewEvidence(Map.of("claims.json", text), () -> true));
        var args = evidence("claims.json");
        int id = 0;
        for (var input : List.of(JSON.createObjectNode(), args.deepCopy().put("content", "change"),
                args.deepCopy().set("path", JSON.createArrayNode().add("claims.json")),
                args.deepCopy().put("offset", -1), args.deepCopy().put("offset", Long.MAX_VALUE),
                args.deepCopy().put("offset", (long) Integer.MAX_VALUE + 1),
                args.deepCopy().put("offset", 900).put("length", 0),
                args.deepCopy().put("offset", 900).put("path", "pages.txt"),
                args.deepCopy().put("length", 0), args.deepCopy().put("length", 1.5),
                args.deepCopy().put("length", BigInteger.ONE.shiftLeft(64)), args.deepCopy().put("length", "2"))) {
            String callId = "bad-" + ++id;
            assertThrows(IOException.class, () -> review.call(callId, "read_evidence", input));
        }
    }

    @Test void pastEndGivesOnlyTheApprovedCodePointRangeAndRequiresAFreshCallToRead() throws Exception {
        var docs = Map.of("pages.txt", "a🙂𝔸", "article.txt", "");
        var review = ResearchTools.reviewEvidence(docs, () -> true);
        var args = evidence("pages.txt").put("offset", 4);
        assertEquals("[Offset past end (3 Unicode code points). No content read. Retry with an offset from 0 to 2.]",
                review.call("a", "read_evidence", args));
        args.put("offset", 1);
        assertThrows(IOException.class, () -> review.call("a", "read_evidence", args));
        assertEquals("🙂𝔸", review.call("b", "read_evidence", args));
        assertEquals("[Offset past end. The document is empty. No content read.]",
                review.call("c", "read_evidence", evidence("article.txt").put("offset", 1)));

        var checks = new AtomicInteger();
        var revoked = ResearchTools.reviewEvidence(docs, () -> checks.incrementAndGet() == 1);
        assertThrows(IOException.class, () -> revoked.call("d", "read_evidence", args.put("offset", 4)));
        assertEquals(2, checks.get());
    }

    @Test void evidencePagesAreLosslessEvenWhenSurrogatePairsCrossUtf16Boundaries() throws Exception {
        String first = "x".repeat(12287) + "🙂";
        String second = "𝔸".repeat(12288);
        String last = "末\r\nZ";
        var tools = ResearchTools.reviewEvidence(Map.of("Solution.lean", first + second + last,
                "execution.json", ""), () -> true);
        var args = evidence("Solution.lean");
        assertEquals(first + "\n[next offset=12288]", tools.call("a", "read_evidence", args));
        assertEquals(second + "\n[next offset=24576]", tools.call("b", "read_evidence",
                args.put("offset", 12288).put("length", Long.MAX_VALUE)));
        assertEquals(last, tools.call("c", "read_evidence", args.put("offset", 24576)));
        assertEquals("", tools.call("d", "read_evidence", args.put("offset", 24580)));
        assertEquals("🙂𝔸\n[next offset=12289]", tools.call("e", "read_evidence",
                args.put("offset", 12287).put("length", 2)));
        assertEquals("", tools.call("f", "read_evidence", evidence("execution.json")));
    }

    @Test void coordinatorRetainsProofPermissionAndSharesCallHistoryWithItsEvidenceView() throws Exception {
        for (boolean proofs : List.of(false, true)) {
            var writer = new ResearchTools(List.of(shell()), (name, _) -> name, proofs);
            var active = new AtomicBoolean(true);
            var docs = Map.of("Challenge.lean", "challenge", "Solution.lean", "solution",
                    "claims.json", "[]", "execution.json", "{}");
            assertEquals("run_shell", writer.call("a", "run_shell", JSON.createObjectNode()));
            var combined = writer.withEvidence(docs, active::get);
            assertEquals(proofs, combined.proofInventory());
            assertFalse(combined.readOnlyReview());
            assertFalse(combined.reviewActive());
            assertEquals(1, writer.definitions().size());
            assertEquals(2, combined.definitions().size());
            assertThrows(IOException.class, () -> combined.call("a", "run_shell", JSON.createObjectNode()));
            assertEquals("run_shell", combined.call("b", "run_shell", JSON.createObjectNode()));
            assertThrows(IOException.class, () -> writer.call("b", "run_shell", JSON.createObjectNode()));
            for (var entry : docs.entrySet())
                assertEquals(entry.getValue(), combined.call(entry.getKey(), "read_evidence", evidence(entry.getKey())));
            active.set(false);
            assertThrows(IOException.class, () -> combined.call("c", "read_evidence", evidence("claims.json")));
        }
    }

    @Test void revocationBeforeOrDuringAReadAndFailureToCheckAuthorizationDenyDisclosure() {
        var docs = Map.of("execution.json", "private answer");
        var args = evidence("execution.json");
        var active = new AtomicBoolean(true);
        var review = ResearchTools.reviewEvidence(docs, active::get);
        active.set(false);
        assertTrue(review.readOnlyReview());
        assertFalse(review.reviewActive());
        assertThrows(IOException.class, () -> review.call("a", "read_evidence", args));
        var checks = new AtomicInteger();
        var revoked = ResearchTools.reviewEvidence(docs, () -> checks.incrementAndGet() == 1);
        assertThrows(IOException.class, () -> revoked.call("b", "read_evidence", args));
        assertEquals(2, checks.get());
        var failed = ResearchTools.reviewEvidence(docs, () -> { throw new IllegalStateException("private detail"); });
        assertFalse(failed.reviewActive());
        var error = assertThrows(IOException.class, () -> failed.call("c", "read_evidence", args));
        assertFalse(error.getMessage().contains("private"));
        assertNull(error.getCause());
    }

    @Test void registeredNamesAndSchemasAreNotControlledByTheModel() {
        var spec = JSON.createObjectNode().put("type", "object");
        var tool = new ResearchTools.Definition("run_shell", "Private input", spec);
        spec.removeAll();
        ((ObjectNode) tool.inputSchema()).removeAll();
        assertEquals("object", tool.inputSchema().path("type").asText());
        assertFalse(tool.toString().contains("Private input"));
        assertThrows(IllegalArgumentException.class, () -> new ResearchTools(List.of(tool, shell()), (_, _) -> ""));
        var tools = new ResearchTools(List.of(tool), (_, _) -> fail("unapproved call"));
        assertThrows(UnsupportedOperationException.class, () -> tools.definitions().clear());
        assertThrows(IOException.class, () -> tools.call("a", "other", spec));
        assertThrows(IOException.class, () -> tools.call("a", "run_shell", JSON.createArrayNode()));
        assertThrows(IOException.class, () -> tools.call("", "run_shell", spec));
    }

    @Test void duplicateInFlightAndFailedCallsNeverRerunTheCommand() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var tools = new ResearchTools(List.of(shell()), (name, args) -> {
            calls.incrementAndGet();
            entered.countDown();
            if (!finish.await(10, TimeUnit.SECONDS)) throw new AssertionError();
            throw new IOException();
        });
        var args = JSON.createObjectNode();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = pool.submit(() -> assertThrows(IOException.class, () -> tools.call("a", "run_shell", args)));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertThrows(IOException.class, () -> tools.call("a", "run_shell", args));
            } finally {
                finish.countDown();
            }
            result.get(10, TimeUnit.SECONDS);
            assertThrows(IOException.class, () -> tools.call("a", "run_shell", args));
            assertEquals(1, calls.get());
        }
        var other = new ResearchTools(List.of(shell()), (_, _) -> "separate");
        assertEquals("separate", other.call("a", "run_shell", args));
    }
}
