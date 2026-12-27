package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicPoolPriorDuplicateTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path RULES = Path.of("math_research_public");

    @TempDir Path profile;

    @Test
    void duplicateWithoutExplicitFreezeCannotBeOverruledBySameBatchOrManualEntry() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var input = response(row("甲", "clear"), row("甲", "duplicate").put("freeze", ""),
                row("乙", "duplicate"), row("乙", "clear"), row("丙", "clear"));
        var batch = pool.accept(10, "", List.of(), input);
        assertEquals(List.of("丙"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertEquals(4, batch.issues().size());
        Path report = Path.of(batch.report());
        assertEquals(input, Files.readString(report.resolveSibling("research.json")));
        assertTrue(Files.readString(report).contains("| T2 | 甲 | 80 | X |"));
        var reopened = new TopicPool(profile, RULES);
        assertThrows(IllegalStateException.class, () -> reopened.add("乙", "改写问题"));
    }

    @Test
    void duplicateFreezesExistingCardButUncertaintyDoesNot() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var old = pool.add("甲", "手录问题");
        var pending = pool.add("乙", "另一问题");
        var duplicate = row("甲", "duplicate").put("source", "见证据")
                .put("evidence", "https://example.org/prior 定理 1").put("freeze", "—");
        duplicate.withArray("points").set(1, 0);
        var batch = pool.accept(10, "", List.of(), response(duplicate, row("乙", "uncertain")));
        assertTrue(batch.cards().isEmpty());
        var reopened = new TopicPool(profile, RULES);
        var frozen = reopened.cards().getFirst();
        assertEquals(old.id(), frozen.id());
        assertEquals("冻结", frozen.grade());
        assertTrue(frozen.reason().contains("与前作重复"));
        assertThrows(IllegalStateException.class, () -> reopened.markStarted(old.id(), "paper"));
        assertEquals(pending, reopened.cards().getLast());
        var corrected = row("甲", "clear").put("previousId", old.id()).put("previousBatchId", batch.id())
                .put("change", "复查定理 1 的假设，排除直接覆盖");
        var reviewed = reopened.accept(10, "", List.of(), response(corrected));
        assertEquals(old.id(), reviewed.cards().getFirst().id());
        assertEquals("B", reviewed.cards().getFirst().grade());
    }

    @Test
    void explicitReasonAndUnsupportedSignalsKeepTheirOriginalMeaning() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var unsupported = pool.add("甲", "核查来源");
        pool.add("乙", "核查已知覆盖");
        var batch = pool.accept(10, "", List.of(), response(
                row("甲", "duplicate").put("source", "未知"),
                row("乙", "duplicate").put("freeze", "已有直接推论")));
        assertTrue(batch.cards().isEmpty());
        assertEquals(unsupported, pool.cards().getFirst());
        assertTrue(pool.cards().getLast().reason().contains("已有直接推论"));
    }

    private static String response(ObjectNode... rows) {
        ObjectNode data = JSON.createObjectNode().put("cutoff", "2025-01-01");
        data.putArray("candidates").addAll(List.of(rows));
        return data.toString();
    }

    private static ObjectNode row(String title, String overlap) {
        var row = JSON.createObjectNode().put("title", title).put("question", "求解" + title)
                .put("field", "图论").put("source", "https://example.org/prior").put("overlap", overlap)
                .put("confidence", "中").put("decision", "未入选").put("reason", "核查前作")
                .put("condition", "复查假设").put("evidence", "定理 1");
        var points = row.putArray("points");
        for (int i = 0; i < 8; i++) points.add(4);
        return row;
    }
}
