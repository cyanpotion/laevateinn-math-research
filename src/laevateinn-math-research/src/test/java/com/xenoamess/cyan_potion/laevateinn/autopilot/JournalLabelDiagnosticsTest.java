package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class JournalLabelDiagnosticsTest {
    @ParameterizedTest
    @ValueSource(strings = {"期刊", "路线", "分区"})
    void identifiesTheOneBasedRowAndFieldWithoutEchoingTheRejectedValue(String field) {
        for (int row = 1; row <= 3; row++) {
            var data = JournalStageTest.sample();
            var route = (ObjectNode) data.at("/routes/" + (row - 1));
            route.put(field, "PRIVATE_LABEL/" + row);
            var failure = assertThrows(IOException.class, () -> JournalStage.routes(data, null));
            assertEquals("第 " + row + " 条的" + field + "标签需先在本机核对。", failure.getMessage());
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                assertFalse(cause.toString().contains("PRIVATE_LABEL"));
            }
        }
    }

    @Test void archivedRoutesKeepTheirOriginalLabelsAndHistoricalSourceDates() throws IOException {
        var data = JournalStageTest.sample();
        var route = (ObjectNode) data.at("/routes/1");
        String historical = "https://synthetic.invalid/evidence | 过往条款 | 2020-01-01 | 2020-01-31";
        route.put("期刊", "Journal of Trees & Paths").put("路线", "Open Access").put("分区", "二区")
                .put("费用来源", historical);
        var rows = JournalStage.routes(data, null);
        assertEquals(3, rows.size());
        assertEquals("Example 1", rows.getFirst().get("期刊"));
        assertEquals("Journal of Trees & Paths", rows.get(1).get("期刊"));
        assertEquals("Open Access", rows.get(1).get("路线"));
        assertEquals("二区", rows.get(1).get("分区"));
        assertEquals(historical, rows.get(1).get("费用来源"));
        assertEquals("Example 3", rows.getLast().get("期刊"));
    }
}
