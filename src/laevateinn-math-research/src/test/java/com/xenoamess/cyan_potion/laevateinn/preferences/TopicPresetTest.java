package com.xenoamess.cyan_potion.laevateinn.preferences;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TopicPresetTest {
    private static final String SAVED = """
            选用＝＝春季计划
            方案==春季计划
            离散几何
            图论
            概率论
            方案==备用计划
            极值组合=80%
            枚举组合=20%
            """;
    @TempDir Path profile;

    @Test void switchingPresetsDoesNotLeakOtherPlansOrChangeAnApprovedDraw() throws IOException {
        new TopicPreferences(profile).save(SAVED);
        var editor = new TopicPreferences(profile);
        String text = editor.template();
        assertTrue(text.contains("离散几何  约 33.3%    十连 4 张"));
        var snapshot = editor.weights();
        var topics = new TopicPool(profile, Path.of("math_research_public"));
        String request = topics.request(10, "", List.of(), snapshot);
        assertTrue(request.contains("\"targets\":{\"离散几何\":4,\"图论\":3,\"概率论\":3}"));
        for (var withheld : List.of("春季计划", "备用计划", "极值组合", "枚举组合")) {
            assertFalse(request.contains(withheld));
        }
        editor.save(text.replace("选用==春季计划", "选用==备用计划"));
        assertEquals(Map.of("极值组合", 24, "枚举组合", 6), TopicPool.allocate(30, editor.weights()));
        var accepted = topics.accept(10, "", List.of(), snapshot, "{\"cutoff\":\"2001-01-01\",\"candidates\":[]}");
        assertEquals(List.of("离散几何", "图论", "概率论"), List.copyOf(accepted.remaining().keySet()));
        assertEquals(4, accepted.remaining().get("离散几何"));
        assertFalse(accepted.selectionSummary().contains("备用计划"));
    }

    @Test void returningToAllFieldsPreservesPresetsAndClearingRemovesThem() throws IOException {
        var editor = new TopicPreferences(profile);
        editor.save(SAVED);
        editor.save(editor.template().replace("选用==春季计划", "选用==全领域"));
        var reopened = new TopicPreferences(profile);
        assertTrue(reopened.weights().isEmpty());
        String all = reopened.template();
        assertEquals(all, editor.template());
        reopened.save(all.replace("选用==全领域", "选用==春季计划"));
        assertEquals(List.of("离散几何", "图论", "概率论"), List.copyOf(editor.weights().keySet()));
        reopened.save("");
        assertTrue(editor.weights().isEmpty());
        assertFalse(editor.template().contains("春季计划"));
    }

    @Test void invalidOrStaleEditsCannotDiscardAnInactivePlan() throws IOException {
        var editor = new TopicPreferences(profile);
        editor.save(SAVED);
        var saved = profile.resolve("topic-weights.txt");
        String previous = Files.readString(saved);
        for (String invalid : List.of("选用==缺失", "选用==甲\n方案==甲", "选用==甲\n图论\n方案==甲\n概率论",
                "选用==全领域\n方案==全领域\n图论", "选用==A\n方案==A\n图论\n方案==Ａ\n概率论",
                "选用==甲\n方案==甲\n图论\n方案==乙\n概率论=0", "图论\n选用==甲\n方案==甲\n拓扑")) {
            assertThrows(IOException.class, () -> editor.save(invalid));
            assertEquals(previous, Files.readString(saved));
        }
        String stale = editor.template();
        var other = new TopicPreferences(profile);
        other.save(other.template().replace("极值组合=80", "极值组合=70"));
        assertEquals(other.weights(), TopicPreferences.parse(stale));
        assertThrows(IOException.class, () -> editor.save(stale));
        assertTrue(other.template().contains("极值组合=70"));
    }
}
