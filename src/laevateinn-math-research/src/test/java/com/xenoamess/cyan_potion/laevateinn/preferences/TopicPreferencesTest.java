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

class TopicPreferencesTest {
    @TempDir Path profile;

    @Test void missingProfileAndEmptyFormAreUnrestricted() throws IOException {
        Path home = profile.resolve("玩家 Lævateinn");
        var preferences = new TopicPreferences(home);
        assertTrue(preferences.template().contains("全数学领域"));
        assertTrue(preferences.weights().isEmpty());
        assertFalse(Files.exists(home));
        preferences.save(preferences.template());
        assertTrue(preferences.weights().isEmpty());
        preferences.save("几何与拓扑");
        assertEquals(Map.of("几何与拓扑", 1), preferences.weights());
        preferences.save("\n  # 恢复默认\n");
        assertTrue(preferences.weights().isEmpty());
    }

    @Test void targetPreviewAndRealRequestUseTheSameAllocation() throws IOException {
        var preferences = new TopicPreferences(profile);
        preferences.save(" 图论 ＝ 5 \r\n概率论=3\r\n 组合数学=2\n");
        var reopened = new TopicPreferences(profile);
        Map<String, Integer> snapshot = reopened.weights();
        assertEquals(List.of("图论", "概率论", "组合数学"), List.copyOf(snapshot.keySet()));
        assertEquals(Map.of("图论", 5, "概率论", 3, "组合数学", 2), snapshot);
        assertEquals(Map.of("图论", 15, "概率论", 9, "组合数学", 6), TopicPool.allocate(30, snapshot));
        String form = reopened.template();
        assertTrue(form.contains("图论  约 50.0%    十连 5 张    三十连 15 张    一百连 50 张"));
        reopened.save(form);
        assertEquals(form, reopened.template());
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        String request = pool.request(30, "", List.of(), snapshot);
        assertTrue(request.contains("\"targets\":{\"图论\":15,\"概率论\":9,\"组合数学\":6}"));
        reopened.save("数论");
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("代数", 1));
        var batch = pool.accept(30, "", List.of(), snapshot, "{\"cutoff\":\"2001-01-01\",\"candidates\":[]}");
        assertEquals(snapshot, batch.weights());
        assertEquals(TopicPool.allocate(30, snapshot), batch.remaining());
    }

    @Test void equalWeightsPreserveOrderIncludingCustomDirections() throws IOException {
        var preferences = new TopicPreferences(profile);
        preferences.save("随机游走\n代数组合 =\n偏微分方程\n几何与拓扑=0");
        var loaded = new TopicPreferences(profile);
        assertEquals(List.of(4, 3, 3, 0), List.copyOf(TopicPool.allocate(10, loaded.weights()).values()));
        assertTrue(loaded.template().contains("随机游走  约 33.3%"));
        assertTrue(loaded.template().contains("代数组合  约 33.3%"));
    }

    @Test void oneOffPercentagesDoNotReplaceSavedChoices() throws IOException {
        var preferences = new TopicPreferences(profile);
        preferences.save("图论");
        var temporary = TopicPreferences.parse("代数=25%\n数学分析＝７５％");
        assertEquals(Map.of("代数", 25, "数学分析", 75), temporary);
        assertEquals(List.of(3, 7), List.copyOf(TopicPool.allocate(10, temporary).values()));
        assertEquals(Map.of("图论", 1), preferences.weights());
    }

    @Test void invalidInputNeverReplacesAPreviousSelection() throws IOException {
        var preferences = new TopicPreferences(profile);
        preferences.save("概率论");
        for (String invalid : List.of("=10", "图论=0", "图论=-1", "图论=1.5", "图论=2147483648",
                "代数\n代数=4", "Graphs\nＧraphs", "图论=一", "图论==1", "概率论=70%\n代数=1",
                "图论=70%", "图论=100%\n概率论=%", "代\0数", "待填", "—", "图".repeat(8193))) {
            assertThrows(IOException.class, () -> preferences.save(invalid));
            assertEquals(Map.of("概率论", 1), preferences.weights());
        }
        assertThrows(IOException.class, () -> preferences.save(null));
    }

    @Test void unreadablePreferencesNeverSilentlyBroadenADraw() throws IOException {
        Path file = Files.createDirectory(profile.resolve("topic-weights.txt"));
        var preferences = new TopicPreferences(profile);
        assertThrows(IOException.class, preferences::weights);
        assertThrows(IOException.class, () -> preferences.save("代数"));
        assertTrue(Files.isDirectory(file));
        try (var names = Files.list(profile)) {
            assertEquals(List.of(file), names.toList());
        }
    }
}
