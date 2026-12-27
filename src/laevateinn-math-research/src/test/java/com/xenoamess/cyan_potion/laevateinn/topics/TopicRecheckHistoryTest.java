package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Read local snapshots only, including the legacy F label for unresolved overlaps. */
class TopicRecheckHistoryTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String PENDING = "T1 与前作的重合情况待核";
    private final String id = UUID.randomUUID().toString();
    private final String focus = "继续核查 " + id;
    @TempDir Path profile;

    private Batch withheld(String focus, String evidence, String issue) {
        String batch = UUID.randomUUID().toString();
        var card = new Card(id, "树的匹配", "奇数阶树有多少种匹配？", "图论", "https://example.org/trees",
                "F", false, false, "", evidence, issue + "\n初评意见　核对适用范围", "核查附录", batch);
        return new Batch(batch, 1, focus, "2026-01-01", 1, List.of(), List.of(issue), "",
                Map.of(), Map.of(), List.of(card));
    }

    private ObjectNode archive(Batch... batches) {
        var state = JSON.createObjectNode();
        state.putArray("cards");
        state.putArray("frozen");
        state.set("batches", JSON.valueToTree(batches));
        ((ObjectNode) state.at("/batches/0/discards/0")).put("grade", "F");
        return state;
    }

    private Path file() { return profile.resolve("topics/pool.json"); }

    private TopicPool restore(ObjectNode state) throws IOException {
        var pool = new TopicPool(profile, profile.resolve("no-rules"));
        Files.writeString(file(), state.toString());
        return pool;
    }

    @Test void onlyTheFinalVersionCanBeRescuedAndTheOriginalRevealSurvives() throws IOException {
        var original = withheld("图论", "摘要", PENDING);
        var pending = withheld(focus, "正文定理二", PENDING);
        var rejected = withheld(focus, "附录推论三已覆盖", "T1 冻结");
        var state = archive(original, pending, rejected);
        var pool = restore(state);
        assertEquals(rejected.discards(), pool.discards());
        assertEquals(state.toString(), Files.readString(file()));
        assertEquals(rejected.discards().getFirst(), pool.rescue(id));
        pool.trash(id);
        assertTrue(pool.discards().isEmpty());
        assertEquals(List.of(original, pending, rejected), pool.batches());
    }

    private void reject(ObjectNode state) throws IOException {
        var pool = restore(state);
        assertThrows(IOException.class, () -> pool.rescue(id));
        assertThrows(IOException.class, pool::discards);
        assertThrows(IOException.class, pool::latestReveal);
        assertEquals(state.toString(), Files.readString(file()));
    }

    @Test void sharingAnIdCannotReplaceTheQuestionOrReplayTheOldEvidence() throws IOException {
        var original = withheld("图论", "摘要", PENDING);
        var rejected = withheld(focus, "附录推论三已覆盖", "T1 冻结");
        for (String name : List.of("title", "question", "field", "reason")) {
            var state = archive(original, rejected);
            ((ObjectNode) state.at("/batches/1/discards/0")).put(name, "改题");
            reject(state);
        }
        reject(archive(original, withheld(focus, "摘要", "T1 冻结")));
        reject(archive(original, withheld("图论", "正文定理二", "T1 冻结")));
        reject(archive(original, rejected, withheld(focus, "后续结果", PENDING)));
    }

    @Test void aRescuedCardCanBeReappraisedButCannotReappearAsPending() throws IOException {
        var original = withheld("图论", "摘要", "T1 冻结");
        String batch = UUID.randomUUID().toString();
        var kept = new Card(id, "有根树的匹配", "有根树有多少种匹配？", "图论", "https://example.org/rooted",
                "B", false, false, "", "定理四", "限定根的度数", "复查小阶", batch);
        var reappraisal = new Batch(batch, 1, "有根树", "2026-01-02", 1, List.of(kept), List.of(), "", Map.of(), Map.of());
        var state = archive(original, reappraisal);
        state.withArray("cards").add(JSON.valueToTree(kept));
        var pool = restore(state);
        assertEquals(List.of(kept), pool.cards());
        assertTrue(pool.discards().isEmpty());
        assertEquals(reappraisal, pool.latestReveal().orElseThrow());
        state.withArray("batches").add(JSON.valueToTree(withheld(focus, "后续结果", PENDING)));
        reject(state);
    }
}
