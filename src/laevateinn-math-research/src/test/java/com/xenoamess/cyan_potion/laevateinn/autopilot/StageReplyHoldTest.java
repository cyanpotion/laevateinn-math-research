package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

final class StageReplyHoldTest {
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"status\":\"BLOCKED\"}",
            "{Status:\"blocked\"}",
            "{\" ＳＴＡＴＵＳ \":\"COLLISION\"}",
            "\"{\\\"status\\\":\\\"BLOCKED\\\"}\"",
            "{\"summary\":\"前作待核。\",\"status\":\"  cOlLiSiOn\\t\"}",
            "\ufeff  ```JSON\r\n{\"status\":\"blocked\"}\r\n```  ",
            "```\n{\"status\":\"COLLISION\",\"data\":{}}\n```",
            "{\"sta\\u0074us\":\"BLO\\u0043KED\"}"
    })
    void recognizesAnExplicitHoldBeforeOtherFieldsAreRepaired(String original) {
        assertThrows(StageReply.Invalid.class, () -> StageReply.parse(original));
        assertTrue(StageReply.requestedHold(original));
    }

    @Test void manuscriptTextAndNestedDecisionsNeverOverrideTheTopLevelStatus() throws Exception {
        String original = """
                {"summary":"文中把 BLOCKED 和 COLLISION 用作状态名。","quote":"用作状态名。",
                 "gaps":[],"data":{"body":"The state is BLOCKED.","example":{"status":"COLLISION"}},
                 "status":"COMPLETE"}
                """;
        assertEquals(StepReport.Meaning.COMPLETE, StageReply.parse(original).meaning());
        assertFalse(StageReply.requestedHold(original));
        assertTrue(StageReply.requestedHold(original.replace("COMPLETE", "BLOCKED").replace("COLLISION", "COMPLETE")));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "  \n", "BLOCKED", "status: COLLISION", "\"BLOCKED\"", "null", "{}",
            "{\"status\":\"INCOMPLETE\"}", "{\"status\":\"UNCLEAR\"}", "{\"status\":\"NOT BLOCKED\"}",
            "{\"status\":null}", "{\"status\":[\"BLOCKED\"]}", "{\"status\":{\"status\":\"COLLISION\"}}",
            "[{\"status\":\"BLOCKED\"}]", "{\"data\":{\"status\":\"BLOCKED\"}}",
            "{\"body\":\"{\\\"status\\\":\\\"COLLISION\\\"}\"}",
            "{\"status\":\"BLOCKED\",\"status\":\"COMPLETE\"}",
            "{\"status\":\"COMPLETE\",\"sta\\u0074us\":\"COLLISION\"}",
            "{\"status\":\"BLOCKED\",\"Status\":\"COMPLETE\"}",
            "{Status:\"BLOCKED\", \" ＳＴＡＴＵＳ \":\"BLOCKED\"}",
            "{\"status\":\"COLLISION\",\" status \":\"INCOMPLETE\"}",
            "{\"status\":\"COLLISION\",\"data\":{\"x\":0,\"x\":1}}",
            "{\"status\":\"BLOCKED\"", "{\"status\":\"BLOCKED\"} {}",
            "前言 {\"status\":\"COLLISION\"}", "{\"status\":\"BLOCKED\"} 后记",
            "```json\n{\"status\":\"BLOCKED\"}", "```text\n{\"status\":\"COLLISION\"}\n```"
    })
    void ignoresAmbiguousUnstructuredOrMalformedReplies(String original) {
        assertFalse(StageReply.requestedHold(original));
    }
}
