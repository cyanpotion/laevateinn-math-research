package com.xenoamess.cyan_potion.laevateinn.preferences;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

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

    @Test void tenAdmitsPositiveWeightsRoundedToZeroAndRejectsDisabledAliases() throws IOException {
        checkFieldEligibility(10, 0);
    }

    @ParameterizedTest @ValueSource(ints = {30, 100})
    void largerRequestsKeepAllQualifiedCardsFromEnabledFields(int count) throws IOException {
        checkFieldEligibility(count, count == 100 ? 1 : 0);
    }

    private void checkFieldEligibility(int count, int algebraSuggestion) throws IOException {
        var editor = new TopicPreferences(profile);
        String plan = "图论=0\nGraph Theory=0\n代数=1\n几何=99";
        editor.save(plan);
        for (String alias : List.of("图论\u00a0", "图\u200b论", "Ｇraph  theory", "图论\u2060", "\u202f")) {
            assertThrows(IOException.class, () -> editor.save(plan + "\n" + alias + "=20"), alias);
        }
        var snapshot = editor.weights();
        assertEquals(TopicPreferences.parse(plan), snapshot);
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var response = new JsonMapper().createObjectNode().put("cutoff", "2025-01-01");
        var rows = response.putArray("candidates");
        for (String field : List.of("图论", "代数", "代数")) {
            var points = rows.addObject().put("title", "题目 " + rows.size()).put("question", "问题 " + rows.size())
                    .put("field", field).put("source", "https://example.org/test").put("overlap", "clear")
                    .put("confidence", "中").put("decision", "未入选").put("reason", "待核对")
                    .put("condition", "检查前提").put("evidence", "第 2 节")
                    .putArray("points");
            for (int i = 0; i < 8; i++) points.add(4);
        }
        var batch = pool.accept(count, "", List.of(), snapshot, response.toString());
        assertEquals(algebraSuggestion, batch.targets().get("代数"));
        assertEquals(List.of("代数", "代数"), batch.cards().stream().map(TopicPool.Card::field).toList());
        assertEquals(List.of("T1 主领域已禁用"), batch.issues());
        assertEquals(count - 2, batch.deficit());
        assertEquals(Map.of("图论", 0, "Graph Theory", 0, "代数", 0, "几何", count - algebraSuggestion),
                batch.remaining());
        assertEquals(batch, new TopicPool(profile, Path.of("math_research_public")).latestReveal().orElseThrow());
    }

    @Test void oneOffPercentagesDoNotReplaceSavedChoices() throws IOException {
        var preferences = new TopicPreferences(profile);
        preferences.save("图论");
        var temporary = TopicPreferences.parse("代数=25%\n数学分析＝７５％");
        assertEquals(Map.of("代数", 25, "数学分析", 75), temporary);
        assertEquals(List.of(3, 7), List.copyOf(TopicPool.allocate(10, temporary).values()));
        assertEquals(Map.of("图论", 1), preferences.weights());
    }

    @Test void previewDistinguishesTinyPositiveSharesFromDisabledFieldsAtZeroSuggestedCards() throws IOException {
        var preferences = new TopicPreferences(profile);
        preferences.save("图论=2147483647\n几何=1\n代数=0");
        String preview = preferences.template();
        assertTrue(preview.contains("图论  超过 99.9%    十连 10 张    三十连 30 张    一百连 100 张"));
        assertTrue(preview.contains("几何  不足 0.1%    十连 0 张    三十连 0 张    一百连 0 张"));
        assertTrue(preview.contains("代数  约 0.0%    十连 0 张    三十连 0 张    一百连 0 张"));
        assertEquals(preferences.weights(), TopicPreferences.parse(preview));
        preferences.save("甲=1\n乙=1999");
        assertTrue(preferences.template().contains("甲  约 0.1%"));
    }

    @Test void nearlyEqualHugeWeightsUseExactRemaindersBeforeBreakingTiesByRow() throws IOException {
        var preferences = new TopicPreferences(profile);
        preferences.save("甲=2147483646\n乙=2147483647\n丙=2147483647");
        String preview = preferences.template();
        assertTrue(preview.contains("甲  约 33.3%    十连 3 张    三十连 10 张    一百连 33 张"));
        assertTrue(preview.contains("乙  约 33.3%    十连 4 张    三十连 10 张    一百连 34 张"));
        assertTrue(preview.contains("丙  约 33.3%    十连 3 张    三十连 10 张    一百连 33 张"));
        var weights = TopicPreferences.parse(preview);
        assertEquals(List.of(3, 4, 3), List.copyOf(TopicPool.allocate(10, weights).values()));
        assertEquals(List.of(33, 34, 33), List.copyOf(TopicPool.allocate(100, weights).values()));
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

    @Test void staleWindowCannotSilentlyRestoreOutdatedRemainderPriority() throws IOException {
        Path saved = profile.resolve("topic-weights.txt");
        Files.writeString(saved, "图论=1\n代数=1\n概率=1\n");
        var older = new TopicPreferences(profile);
        String oldForm = older.template();
        var newer = new TopicPreferences(profile);
        newer.save("概率\n图论\n代数");
        // Map equality alone would miss the changed tie-break order.
        assertEquals(newer.weights(), TopicPreferences.parse(oldForm));
        assertThrows(IOException.class, () -> older.save(oldForm));
        var latest = new TopicPreferences(profile).weights();
        assertEquals(List.of("概率", "图论", "代数"), List.copyOf(latest.keySet()));
        assertEquals(Map.of("概率", 4, "图论", 3, "代数", 3), TopicPool.allocate(10, latest));
        older.template();
        older.save("");
        assertTrue(newer.weights().isEmpty());
    }

    @Test void twoOpenEditorsCannotBothReplaceTheUnrestrictedSelection() throws Exception {
        var first = new TopicPreferences(profile);
        var second = new TopicPreferences(profile);
        String firstForm = first.template();
        String secondForm = second.template();
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> edit(first, firstForm + "概率", start));
            var b = pool.submit(() -> edit(second, secondForm + "几何", start));
            assertNotEquals(a.get(), b.get());
            assertEquals(Map.of(a.get() ? "概率" : "几何", 1), new TopicPreferences(profile).weights());
        }
    }

    private static boolean edit(TopicPreferences preferences, String form, CyclicBarrier start)
            throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            preferences.save(form);
            return true;
        } catch (IOException conflict) {
            return false;
        }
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
