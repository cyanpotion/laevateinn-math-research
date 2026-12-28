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
        String message = rejected(proposal().put("anchor", "仅有中文").put("scope", "PRIVATE")
                .put("nextCheck", "检查\u2028原文"));
        assertTrue(message.contains("data.anchor") && message.contains("英文正文"));
        assertTrue(message.contains("data.scope") && message.contains("中文") && message.contains("适用边界"));
        assertTrue(message.contains("data.nextCheck") && message.contains("单行"));
        // A stale code, missing locator, duplicate conclusion or placeholder belongs to the stage's evidence check.
        var data = proposal().put("anchor", "Unverified source.").put("discovery", "原以为有边").put("scope", "待补充");
        var before = data.deepCopy();
        LessonSubmission.validate(data);
        assertEquals(before, data);
    }

    @Test void noArtificialLengthLimitsOrRewriting() throws Exception {
        var data = proposal().put("anchor", "A singleton has no edges. ".repeat(300))
                .put("scope", "适用于允许单顶点的有限树。".repeat(300));
        var before = data.deepCopy();
        LessonSubmission.validate(data);
        assertEquals(before, data);
    }
}
