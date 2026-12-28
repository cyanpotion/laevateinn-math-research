package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class ProofSubmissionTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    @Test void acceptsRecheckAndCompleteInventoryWithoutConsultingAManuscript() throws IOException {
        var data = inventory();
        accept(data, false);
        reject(data, true, "COMPLETE", "非空 claims", "INCOMPLETE");
        data.withArray("claims").addObject().put("line", 999).put("statement", "Private excerpt.").put("target", "");
        accept(data, false);
        reject(data, true, "premises", "evidenceLine");
        var source = inventory("Demo.left", "Demo.right");
        accept(source, false);
        accept(source, true);
        reject(source.put("path", "Private"), true, "claims", "工作区");
        reject(full(), true, "declarations");
        reject(batch(), true, "proofBatch");
    }

    @Test void explicitReferenceUsesOnlyCapturedClaimsAndLeavesInlineSubmissionsAlone() throws IOException {
        var inventory = inventory("Demo.a", "Demo.b");
        var files = new ProofSources("challenge", "solution", inventory.get("claims").toString());
        var delivery = JSON.objectNode().put("claims", "@lean/claims.json");
        ProofSubmission.validateDelivery(delivery, files);
        assertEquals(inventory, delivery);
        var inline = inventory("Demo.c");
        ProofSubmission.validateDelivery(inline, files);
        assertEquals(inventory("Demo.c"), inline);
        for (String path : new String[]{"@other", "@../lean/claims.json", "@lean/claims.json "}) {
            var other = JSON.objectNode().put("claims", path);
            assertThrows(IOException.class, () -> ProofSubmission.validateDelivery(other, files));
        }
        assertThrows(IOException.class, () -> ProofSubmission.validateDelivery(
                JSON.objectNode().put("claims", "@lean/claims.json"), null));
    }

    @Test void fileErrorsGiveActionableCorrectionsWithoutQuotingPrivateContent() {
        for (String invalid : new String[]{"", "[", "[]", "[{}]", "{}",
                "[{\"line\":1,\"line\":2}]", "[{\"receipt\":\"Private\"}]",
                "[{\"Private\":\"x\"}] true", inventory("Demo.a", "Demo.a").get("claims").toString()}) {
            var delivery = JSON.objectNode().put("claims", "@lean/claims.json");
            var failure = assertThrows(IOException.class, () -> ProofSubmission.validateDelivery(
                    delivery, new ProofSources("", "", invalid)));
            assertTrue(failure.getMessage().contains("lean/claims.json"));
            assertTrue(failure.getMessage().contains("INCOMPLETE"));
            assertFalse(failure.getMessage().contains("Private"));
        }
    }

    @Test void detectsMissingAndMixedContainersWithoutReflectingUnknownFields() {
        reject(null, false, "claims");
        reject(JSON.arrayNode(), true, "claims");
        reject(JSON.objectNode().putNull("claims"), false, "claims");
        reject(inventory().put("Private", "Private"), false, "claims");
        reject(inventory().putNull("declarations"), false, "declarations");
        reject(batch().set("declarations", JSON.arrayNode()), false, "proofBatch", "declarations");
        var mixed = batch();
        mixed.withArray("claims").addObject();
        reject(mixed, false, "claims", "[]");
    }

    @Test void checksExactFieldsPositiveIntegersAndSingleLineText() {
        var data = inventory("Demo.a", "Demo.b");
        var row = (ObjectNode) data.at("/claims/1");
        for (var field : new String[]{"line", "statement", "target", "premises", "evidenceLine"}) {
            var old = row.remove(field);
            reject(data, true, "第 2 项", field);
            row.set(field, old);
        }
        for (var field : new String[]{"line", "evidenceLine"}) {
            row.put(field, 0);
            reject(data, false, field);
            row.put(field, "Private");
            reject(data, false, field);
            row.put(field, 1.0);
            reject(data, false, field);
            row.put(field, 1);
        }
        for (var field : new String[]{"statement", "premises"}) {
            for (var value : new String[]{"", " ", "Private\nx", "Private｜x", "Private\u200b", "Private\u2028"}) {
                row.put(field, value);
                reject(data, false, field);
            }
            row.put(field, "Private");
        }
        row.put("premises", " Private");
        reject(data, false, "premises");
        row.remove("premises");
        reject(data, false, "premises", "evidenceLine");
    }

    @Test void flagsUnregistrablePremisesForFormatRepairWithoutEchoingTheText() throws IOException {
        for (boolean files : new boolean[]{false, true}) {
            var data = files ? inventory("Demo.a", "Demo.b") : full();
            var row = (ObjectNode) data.at("/claims/1");
            for (String value : new String[]{"Private；", "；Private", "A；　；Private", "Private；B；Private"}) {
                row.put("premises", value);
                reject(data, files, "第 2 项", "premises", "空项", "重复");
            }
            row.put("premises", "n 为自然数；n > 0；P(n; x)");
            accept(data, files);
            row.put("premises", "无");
            accept(data, files);
        }
    }

    @Test void requiresDistinctNamesAndACompleteBijectionButDoesNotRunProofs() throws IOException {
        var data = full();
        accept(data, false);
        var claim = (ObjectNode) data.at("/claims/1");
        for (String invalid : new String[]{"", "Demo.a", "Demo..Private", "Demo.theorem", "Classical.choice"}) {
            claim.put("target", invalid);
            reject(inventory("Demo.a", invalid), true, "第 2 项", "target");
            reject(data, false, "第 2 项", "target");
        }
        claim.put("target", "Demo.b");
        var declarations = data.withArray("declarations");
        var first = (ObjectNode) declarations.get(0);
        first.put("target", "Demo.Private");
        reject(data, false, "declarations", "第 1 项", "target");
        first.put("target", "Demo.a");
        reject(data, false, "declarations", "第 2 项", "target");
        first.put("target", "Demo.b").put("Private", true);
        reject(data, false, "declarations", "proof");
        declarations.remove(0);
        reject(data, false, "declarations", "INCOMPLETE");
    }

    @Test void batchStructureDoesNotDependOnTheStoredKeyOrPrefix() throws IOException {
        var data = batch();
        accept(data, false);
        var part = (ObjectNode) data.get("proofBatch");
        for (var field : new String[]{"key", "start", "items"}) {
            var old = part.remove(field);
            reject(data, false, "proofBatch", field);
            part.set(field, old);
        }
        part.put("start", -1);
        reject(data, false, "start");
        part.put("start", 999);
        var item = part.withArray("items").addObject().put("statement", ": True").put("proof", "exact #1");
        accept(data, false);
        item.put("target", "Private");
        reject(data, false, "items", "target");
        item.remove("target");
        item.put("statement", "Private\nx");
        reject(data, false, "items", "statement");
        item.put("statement", ": True").putArray("proof").add("Private");
        reject(data, false, "items", "proof");
    }

    @Test void acceptsLargeInventoriesAndLongFields() throws IOException {
        var data = inventory();
        var claims = data.withArray("claims");
        for (int i = 1; i <= 20_001; i++) {
            claims.addObject().put("line", i).put("statement", "Fact.").put("target", "Demo.c" + i)
                    .put("premises", "无").put("evidenceLine", i);
        }
        ((ObjectNode) claims.get(20_000)).put("statement", "𝔽".repeat(10_000)).put("premises", "n".repeat(10_000));
        ProofSubmission.validate(data, true);
    }

    private static ObjectNode inventory(String... targets) {
        var data = JSON.objectNode();
        var claims = data.putArray("claims");
        for (var target : targets) {
            claims.addObject().put("line", 999).put("statement", "Private excerpt.").put("target", target)
                    .put("premises", "无").put("evidenceLine", 1000);
        }
        return data;
    }

    private static ObjectNode full() {
        var data = inventory("Demo.a", "Demo.b");
        var declarations = data.putArray("declarations");
        declarations.addObject().put("target", "Demo.b").put("statement", ": True").put("proof", "Private\ntext");
        declarations.addObject().put("target", "Demo.a").put("statement", ": True").put("proof", "trivial");
        return data;
    }

    private static ObjectNode batch() {
        var data = inventory();
        data.putObject("proofBatch").put("key", "0123456789abcdef").put("start", 123).putArray("items");
        return data;
    }

    private static void accept(JsonNode data, boolean sourceFiles) throws IOException {
        JsonNode before = data.deepCopy();
        ProofSubmission.validate(data, sourceFiles);
        assertEquals(before, data);
    }

    private static void reject(JsonNode data, boolean sourceFiles, String... hints) {
        JsonNode before = data == null ? null : data.deepCopy();
        var error = assertThrows(IOException.class, () -> ProofSubmission.validate(data, sourceFiles));
        assertEquals(before, data);
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("Private"));
        for (var hint : hints) assertTrue(error.getMessage().contains(hint), error::getMessage);
    }
}
