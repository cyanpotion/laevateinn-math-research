package com.xenoamess.cyan_potion.laevateinn.preferences;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TopicFieldSpacingTest {
    @Test void pastedPaddingPreservesTheEnabledFieldAfterRestart(@TempDir Path profile) throws IOException {
        var editor = new TopicPreferences(profile);
        editor.save("选用==甲\n方案==甲\n\u00a0图论\u202f=1\n方案==乙\nGraph\u00a0Theory=2");
        var reopened = new TopicPreferences(profile);
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var batch = pool.accept(10, "", List.of(), reopened.weights(), """
                {"cutoff":"2025-01-01","candidates":[
                    {"title":"Trees","question":"Count leaves.","field":"图论","source":"https://example.org/test",
                     "overlap":"clear","confidence":"中","decision":"未入选","reason":"待核对","condition":"检查前提",
                     "evidence":"第 2 节","points":[4,4,4,4,4,4,4,4]}]}
                """);
        assertEquals(Map.of("图论", 9), batch.remaining());
        assertEquals("图论", batch.cards().getFirst().field());
        reopened.save(reopened.template().replace("选用==甲", "选用==乙"));
        // Stripping pasted padding must never turn a saved field into a comment on the next read.
        assertThrows(IOException.class, () -> reopened.save("\u00a0#Graph=1"));
        assertEquals(Map.of("Graph\u00a0Theory", 2), new TopicPreferences(profile).weights());
    }
}
