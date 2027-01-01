package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LessonSubmissionTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private static ObjectNode proposal() {
        return JSON.objectNode().put("binding", "ed0e23bd-1241-3746-ab12-d68f13e91bf6")
                .put("anchor", "One vertex.").put("judgment", "原以为有边").put("discovery", "单点无边")
                .put("scope", "有限树").put("nextCheck", "先查单点");
    }

    private static String rejected(JsonNode data) {
        JsonNode before = data.deepCopy();
        var failure = assertThrows(IOException.class, () -> LessonSubmission.validate(data));
        assertEquals(before, data);
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("PRIVATE"));
        return failure.getMessage();
    }

    @Test void onlyTheSixNamedStringsAreAcceptedAndBadInputIsNeverReflected() {
        assertThrows(IOException.class, () -> LessonSubmission.validate(null));
        assertTrue(rejected(JSON.arrayNode().add(proposal())).contains("JSON 对象"));
        assertTrue(rejected(proposal().put("PRIVATE", "私人材料")).contains("六个字符串"));
        for (String field : List.of("binding", "anchor", "judgment", "discovery", "scope", "nextCheck")) {
            var data = proposal();
            data.remove(field);
            assertTrue(rejected(data).contains("data." + field));
            assertTrue(rejected(data.putNull(field)).contains("data." + field));
            assertTrue(rejected(data.put(field, 3)).contains("data." + field));
            assertTrue(rejected(data.put(field, "  ")).contains("data." + field));
            assertTrue(rejected(data.put(field, "PRIVATE\n换行")).contains("data." + field));
        }
    }

    @Test void reportsEachRepairableFieldTogetherWithoutAssessingItsTruth() throws Exception {
        String message = rejected(proposal().put("anchor", "仅有中文").put("scope", "   ")
                .put("nextCheck", "检查\u2028原文"));
        assertTrue(message.contains("data.anchor") && message.contains("英文正文"));
        assertTrue(message.contains("data.scope") && message.contains("适用边界"));
        assertTrue(message.contains("data.nextCheck") && message.contains("单行"));
        // A stale code, missing locator, duplicate conclusion or placeholder belongs to the stage's evidence check.
        var data = proposal().put("anchor", "Unverified source.").put("discovery", "原以为有边").put("scope", "待补充");
        var before = data.deepCopy();
        LessonSubmission.validate(data);
        assertEquals(before, data);
    }

    @Test void acceptsProseAcrossLanguagesWithoutCopyingOrLeakingEvidence() throws Exception {
        var data = proposal().put("judgment", "The bound looked sharp.")
                .put("discovery", "Equality requires a connected graph.")
                .put("scope", "Graphes simples uniquement.")
                .put("nextCheck", "Test disconnected examples first.");
        var anchor = LessonSubmission.checkedAnchor(data);
        assertNull(LessonsStage.noteIssue(data, "Some other manuscript.", anchor, java.util.List.of()));
        for (String privateText : java.util.List.of("Contact me at private@example.com", "API key = private",
                "Some other manuscript.")) {
            assertNotNull(LessonsStage.noteIssue(data.put("scope", privateText), "Some other manuscript.", anchor, java.util.List.of()));
        }
    }

    @Test void noArtificialLengthLimitsOrRewriting() throws Exception {
        var data = proposal().put("anchor", "A singleton has no edges. ".repeat(300))
                .put("scope", "适用于允许单顶点的有限树。".repeat(300));
        var before = data.deepCopy();
        LessonSubmission.validate(data);
        assertEquals(before, data);
    }

    @Test void aListedCodeIsAnAlternativeToAQuoteAndMustStandAlone() throws Exception {
        for (String code : List.of("【V1-S0-P1】", "【V25-S2-P11】", "【V1-V2】")) {
            var anchor = LessonSubmission.checkedAnchor(proposal().put("anchor", code));
            assertTrue(anchor.locator());
            assertEquals(code, anchor.quote());
        }
        for (String bad : List.of("【V0-S1-P1】", "【V1-S1-P0】", "【V1-S1-P01】", "【V1-V2】PRIVATE",
                "【V1-S0-P1】【V1-S0-P2】", "【V1-S0-P1】One vertex.")) {
            assertTrue(rejected(proposal().put("anchor", bad)).contains("data.anchor"));
        }
    }

    @Test void anOptionalLinePrefixStillRequiresTheLiteralEnglishQuote() throws Exception {
        assertEquals(new LessonSubmission.Anchor(0, "One vertex."), LessonSubmission.checkedAnchor(proposal()));
        var located = proposal().put("anchor", "【正文第12行】 PRIVATE quote. ");
        var before = located.deepCopy();
        var anchor = LessonSubmission.checkedAnchor(located);
        assertEquals(12, anchor.line());
        assertEquals(" PRIVATE quote. ", anchor.quote());
        assertFalse(anchor.toString().contains("PRIVATE"));
        assertEquals(before, located);
        assertEquals(new LessonSubmission.Anchor(3, 12, "One vertex."),
                LessonSubmission.checkedAnchor(proposal().put("anchor", "【第3版正文第12行】One vertex.")));
        assertEquals(new LessonSubmission.Anchor(0, 4, 7, "One vertex."),
                LessonSubmission.checkedAnchor(proposal().put("anchor", "【正文第4至7行】One vertex.")));
        assertEquals(new LessonSubmission.Anchor(3, 4, 7, "One vertex."),
                LessonSubmission.checkedAnchor(proposal().put("anchor", "【第3版正文第4至7行】One vertex.")));
        for (String text : List.of("【正文第0行】PRIVATE", "【正文第-1行】PRIVATE", "【正文第N行】PRIVATE",
                "【正文第2至2行】PRIVATE", "【正文第4至1行】PRIVATE", "【正文第4至2147483648行】PRIVATE",
                "【正文第1至02行】PRIVATE", "【第3版正文第1至2行】仅中文", "【第1版正文第2至第2版第3行】PRIVATE",
                "【第0版正文第1行】PRIVATE", "【第2版正文第0行】PRIVATE", "【第2版正文第1行】",
                "【正文第2147483648行】PRIVATE", "【正文第2行】", "【正文第2行】仅有中文", "【正文第2行】A\nB")) {
            assertTrue(rejected(proposal().put("anchor", text)).contains("data.anchor"));
        }
    }
}
