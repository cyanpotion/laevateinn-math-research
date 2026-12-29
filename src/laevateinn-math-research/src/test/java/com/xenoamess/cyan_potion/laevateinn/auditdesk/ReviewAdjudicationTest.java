package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewAdjudication.Finding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReviewAdjudicationTest {
    private static final String ID = "auto-aabbccdd-1234-5678-9abc-123456789abc";
    private static final String HEADER = "# @review-adjudication/1 ";
    private static final String LABEL = "基础·成果深度";
    private static final String QUOTE = "Private 𝑥 + 1.";
    private static final String REASON = "Private \"reason\" \\ end";

    private static ObjectNode proposal() {
        var data = new JsonMapper().createObjectNode().put("previous", ID);
        data.putObject("differences").putObject(LABEL).put("previous", 3).put("current", 3.5)
                .put("excerpt", QUOTE).put("reason", REASON);
        return data;
    }

    private static void refuses(Executable action) {
        var error = assertThrows(IllegalArgumentException.class, action);
        assertTrue(error.getMessage().contains("data.adjudication"));
        assertFalse(error.getMessage().contains("Private"));
        assertNull(error.getCause());
    }

    @Test void roundTripPreservesDistinctRulingsAndRequiresEveryExactExcerpt() {
        var data = proposal();
        ((ObjectNode) data.get("differences")).putObject("已验证贡献·成果深度")
                .put("previous", 0).put("current", 5).put("excerpt", "Second claim").put("reason", "独立核对");
        var ruling = ReviewAdjudication.parse(data);
        assertEquals(HEADER + data, ruling.marker());
        assertEquals(1, ruling.marker().lines().count());
        var restored = ReviewAdjudication.read("# @review-decision/1 prior\r\n" + ruling.marker() + "\r\n意见=\r\n");
        assertEquals(ruling, restored);
        var row = restored.differences().get(LABEL);
        assertEquals(BigDecimal.valueOf(3), row.previous());
        assertEquals(BigDecimal.valueOf(3.5), row.current());
        assertEquals(REASON, row.reason());
        assertFalse(restored.toString().contains("Private") || row.toString().contains("Private"));
        restored.verifyExcerpt("Text " + QUOTE + "\nSecond claim.");
        refuses(() -> restored.verifyExcerpt(QUOTE));
        refuses(() -> restored.verifyExcerpt("Second claim. Private 𝑥+ 1."));
        refuses(() -> restored.verifyExcerpt("Second claim. Private 𝑥 +\n1."));
        refuses(() -> restored.verifyExcerpt("Second claim. private 𝑥 + 1."));
        refuses(() -> restored.verifyExcerpt(null));
    }

    @Test void valuesAreImmutableAndOnlyNumericalHalfPointsAreAdmissible() {
        var input = new LinkedHashMap<String, Finding>();
        for (int i = 0; i <= 10; i++) {
            var value = BigDecimal.valueOf(i * 5L, 1);
            input.put("基础·维度" + i, new Finding(value, value, "x", "同上"));
        }
        var ruling = new ReviewAdjudication(ID, input);
        input.clear();
        assertEquals(11, ruling.differences().size());
        assertThrows(UnsupportedOperationException.class, () -> ruling.differences().clear());
        assertEquals(ruling, ReviewAdjudication.read(ruling.marker()));
        refuses(() -> new ReviewAdjudication(ID, Map.of()));
        refuses(() -> new Finding(null, BigDecimal.ONE, "x", "y"));
        refuses(() -> new Finding(BigDecimal.ONE, new BigDecimal("4.99999999999999999999"), "x", "y"));
        for (String bad : List.of("null", "\"3.5\"", "true", "-0.5", "5.5", "0.001", "1e-999999",
                "0.500000000000000000000001", "[]", "{}")) {
            String marker = HEADER + proposal();
            refuses(() -> ReviewAdjudication.read(marker.replace("\"previous\":3", "\"previous\":" + bad)));
            refuses(() -> ReviewAdjudication.read(marker.replace("\"current\":3.5", "\"current\":" + bad)));
        }
        var data = proposal();
        ((ObjectNode) data.path("differences").path(LABEL)).put("current", Double.NaN);
        refuses(() -> ReviewAdjudication.parse(data));
    }

    @Test void requiredFieldsAndDimensionPrefixesAreStrictWithoutEchoingThePayload() {
        refuses(() -> ReviewAdjudication.parse(null));
        refuses(() -> ReviewAdjudication.parse(proposal().put("Private", true)));
        refuses(() -> ReviewAdjudication.parse(proposal().put("differences", "Private")));
        for (String id : List.of("", "Private", ID.substring(5), ID.toUpperCase(), "auto-" + "-".repeat(36))) {
            refuses(() -> ReviewAdjudication.parse(proposal().put("previous", id)));
        }
        for (String name : List.of("depth", "Private", "成果深度", "基础·", "基础· 成果深度",
                "已验证贡献·成果深度=", "基础·成果\n深度")) {
            var data = proposal();
            var fields = (ObjectNode) data.path("differences");
            fields.set(name, fields.remove(LABEL));
            refuses(() -> ReviewAdjudication.parse(data));
        }
        for (String key : List.of("previous", "current", "excerpt", "reason")) {
            var data = proposal();
            var row = (ObjectNode) data.path("differences").path(LABEL);
            row.remove(key);
            refuses(() -> ReviewAdjudication.parse(data));
            row.put("Private", 3);
            refuses(() -> ReviewAdjudication.parse(data));
        }
        for (String key : List.of("excerpt", "reason")) {
            var data = proposal();
            var row = (ObjectNode) data.path("differences").path(LABEL);
            row.put(key, 1);
            refuses(() -> ReviewAdjudication.parse(data));
            for (String text : List.of("", " ", "\u00a0", "Private\rtest", "\u0000", "Private\u2028test", "\ud800")) {
                row.put(key, text);
                refuses(() -> ReviewAdjudication.parse(data));
            }
        }
    }

    @Test void absentLegacyMarkersAreDistinctFromDuplicatedOrDamagedOnes() {
        assertNull(ReviewAdjudication.read(""));
        assertNull(ReviewAdjudication.read("# 历史意见\n意见=示例中出现 " + HEADER + "{}"));
        String marker = HEADER + proposal();
        for (String malformed : List.of(HEADER, HEADER + "Private", marker + " true", marker + "\n " + marker,
                marker + "\n" + marker, marker.replace("/1 ", "/2 "), marker.substring(2),
                "# @review-adjudication", "#@review-adjudication/1 Private",
                marker.replace("\"differences\":", "\"differences\":{},\"differences\":"),
                marker.replace("\"current\":", "\"current\":0,\"current\":"))) {
            refuses(() -> ReviewAdjudication.read(malformed));
        }
    }

    @Test void longEvidenceWithLiteralMarkerTextStaysOneComment() {
        String longText = "原文".repeat(50_000) + HEADER;
        var finding = new Finding(BigDecimal.ZERO, BigDecimal.ZERO, longText, longText);
        var ruling = new ReviewAdjudication(ID, Map.of("基础·Lean 形式化质量", finding));
        assertEquals(ruling, ReviewAdjudication.read(ruling.marker()));
        ruling.verifyExcerpt(longText);
    }
}
