package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioDrawPoolTest {
    private static final String EXTRA = "请考虑\"树\"。\n也请留意平面图。";
    private static final String REPLY = """
            {"cutoff":"2026-01-01","candidates":[{"title":"奇数阶路径","question":"奇数阶路径有多少种匹配？",
            "field":"图论","source":"https://example.org/paths","overlap":"%s","evidence":"摘要未列出奇偶条件。",
            "reason":"核对匹配公式","condition":"核定定理二的阶数限制","confidence":"中","localDecision":true,
            "points":[4,4,4,4,4,4,4,4]}]}
            """;

    @TempDir Path home;
    private ResearchSession room;
    private UUID owner;
    private int launches;

    @Test void themedPoolsCoverEachSubjectOnceAndMixedKeepsTheOriginalText() {
        var groups = StudioDrawPool.values();
        assertEquals(List.of("mixed/综合", "algebra/代数", "number/数论与代数几何", "analysis/分析",
                "geometry/几何与拓扑", "discrete/组合与信息论", "probability/概率与统计",
                "logic/逻辑与基础", "applied/应用与数学物理"),
                Arrays.stream(groups).map(group -> group.key + "/" + group.label).toList());
        assertEquals(32, StudioDrawSubject.values().length);
        assertEquals(List.of(StudioDrawSubject.values()), StudioDrawBanner.members(StudioDrawPool.MIXED));
        assertEquals(List.of("", "GR QA RA RT KT", "NT AC AG", "CA CV FA OA SP", "AT DG GN GT MG SG",
                        "CO IT", "PR ST", "LO CT GM HO", "AP DS MP NA OC"),
                Arrays.stream(groups).map(group -> Arrays.stream(StudioDrawSubject.values())
                        .filter(subject -> subject.group == group).map(Enum::name).collect(Collectors.joining(" "))).toList());
        for (String text : List.of("", "   ", EXTRA)) assertEquals(text, StudioDrawPool.MIXED.focus(text));
    }

    @Test void eachThemeFavoursItsSubjectsWithoutExcludingOtherGroupsOrSendingCharacterNames() {
        for (var pool : StudioDrawPool.values()) {
            if (pool == StudioDrawPool.MIXED) continue;
            String focus = pool.focus("");
            assertTrue(focus.startsWith("本次主题池为「" + pool.label + "」"));
            assertTrue(focus.contains("较高概率") && focus.contains("较低概率") && focus.contains("不设固定占比"));
            assertFalse(focus.contains("配比") || focus.contains("权重"));
            assertEquals(focus, pool.focus("   "));
            assertTrue(pool.focus(EXTRA).startsWith(focus));
            assertTrue(pool.focus(EXTRA).endsWith(EXTRA));
            for (var subject : StudioDrawSubject.values()) {
                assertEquals("math." + subject.name(), subject.code());
                assertFalse(focus.contains(StudioDrawBanner.name(subject)));
                assertEquals(pool == subject.group, StudioDrawBanner.members(pool).contains(subject));
                assertFalse(subject.label.isBlank() || subject.topics.isBlank());
                if (pool == subject.group) assertTrue(focus.contains(subject.code() + " " + subject.label));
                else assertFalse(focus.contains(subject.code()));
            }
        }
    }

    private void open() throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        var scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Compare synthetic questions.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        // Only the preview checks for this file. All traffic uses an in-memory app-server.
        var bin = Files.createDirectories(home.resolve("runtime/codex").resolve(CodexAppServer.REQUIRED_VERSION)
                .resolve("bin"));
        Files.createFile(bin.resolve(java.io.File.separatorChar == '\\' ? "codex.exe" : "codex"));
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.addAccount("合成主题抽题");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        advisor.select("chosen", "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10, 30, 100})
    void oneCodexRequestKeepsTheChosenPoolAndAllowsFieldsDisabledInLegacySettings(int count) throws Exception {
        open();
        Files.writeString(room.profile.resolve("topic-weights.txt"),
                "选用==甲\n方案==甲\n图论=0\n旧偏好=2\n方案==乙\n备用未发送\n");
        String supplement = count == 100 ? EXTRA.repeat(512) + "末尾标记" : EXTRA;
        String focus = StudioDrawPool.ANALYSIS.focus(supplement);
        assertTrue(focus.endsWith(supplement));
        var preview = StudioDraw.prepare(room, room.profile, count, focus, 1);
        assertEquals(1, preview.allowance());
        assertTrue(preview.description().contains("原版 Codex"));
        assertFalse(preview.preview().contains("旧偏好") || preview.preview().contains("备用未发送"));
        var input = JSON.readTree(preview.preview().lines().toList().getLast());
        assertEquals(count, input.path("count").intValue());
        assertEquals(focus, input.path("focus").textValue());
        assertFalse(input.has("weights") || input.has("targets"));

        var server = new SyntheticCodexCheck();
        var accounts = SyntheticAccounts.restore(room.profile, id -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        server.events = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w"}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"w","status":"completed","action":{"type":"open_page","url":"https://example.org/paths"}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w","action":{"type":"openPage","url":"https://example.org/paths"}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":%s}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(JSON.writeValueAsString(REPLY.formatted("clear")));
        var search = new StudioCodexDraw(room.advisor, room.network, () -> true, ignored -> {}, () -> {
            assertEquals(1, ++launches);
            return server.bindRequest(accounts, owner, home.resolve("unused"), home.resolve("state"), UUID.randomUUID(),
                    room.notebook.rules(), "chosen", "high", true, ignored -> {});
        });
        var draw = new TopicDraw(room.notebook.topics(), owner, room.collection, count, focus, Map.of(),
                room.notebook.topicShelf(), () -> true, search, 1);
        // The in-memory binding gets its own approval and therefore its own request ID.
        assertEquals(preview.preview().replace(input.get("requestId").textValue(), draw.requestId().toString()), draw.preview());
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(1, launches);
        assertEquals("turn/start", server.pipe.sent(1).path("method").textValue());
        assertEquals(draw.preview(), server.pipe.sent(1).at("/params/input/0/text").textValue());
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
        assertNotNull(result.batch(), result.message());
        assertEquals(count, result.batch().target());
        assertEquals(1, result.batch().cards().size(), result.message());
        assertEquals(focus, result.batch().focus());
        assertEquals("图论", result.batch().cards().getFirst().field());
        assertTrue(result.batch().weights().isEmpty());
        assertTrue(result.batch().targets().isEmpty());
    }

    @Test void everyPoolIgnoresMalformedPreferencesAndKeepsAnInterruptedWeightedReveal() throws Exception {
        open();
        var legacy = new TopicDraw(room.notebook.topics(), owner, room.collection, 10, EXTRA,
                Map.of("图论", 1, "数论", 0), room.notebook.topicShelf(), () -> true, request -> REPLY.formatted("clear"));
        var previous = legacy.run(legacy.preview(), ignored -> {}).batch();
        assertEquals(1, previous.cards().size());
        assertEquals(Map.of("图论", 10, "数论", 0), previous.targets());
        // Old draws kept a group ID and could lose a later reply after saving the first review.
        var file = room.profile.resolve("topics/pool.json");
        var state = JSON.readTree(Files.readString(file));
        var checkpoint = (ObjectNode) state.path("draws").properties().iterator().next().getValue();
        String groupId = UUID.randomUUID().toString();
        checkpoint.put("id", groupId);
        checkpoint.remove("limit");
        var turns = checkpoint.withArray("turns");
        turns.addObject().put("rules", turns.get(0).path("rules").asText()).put("batch", "");
        Files.writeString(file, state.toString());
        Files.writeString(room.profile.resolve("topic-weights.txt"), "图论=无效\n");
        for (var pool : StudioDrawPool.values()) {
            String focus = pool.focus(EXTRA);
            var plain = StudioDraw.prepare(room, room.profile, 10, focus, 1);
            assertFalse(plain.preview().contains("配比") || plain.preview().contains("权重"));
            var original = JSON.readTree(plain.preview().lines().toList().getLast());
            assertEquals(focus, original.path("focus").textValue());
            assertFalse(original.has("weights") || original.has("targets"));
        }
        var reopened = new TopicPool(room.profile, home.resolve("math_research_public"));
        assertEquals(List.of(previous), reopened.batches());
        var replay = reopened.latestReveal().orElseThrow();
        assertEquals(groupId, replay.id());
        assertEquals(previous.cards(), replay.cards());
        assertEquals(previous.weights(), replay.weights());
        assertEquals(previous.targets(), replay.targets());
        assertEquals(state, JSON.readTree(Files.readString(file)));
    }

    @Test void recheckingOnePendingCardIgnoresTheCurrentSubjectAndDistribution() throws Exception {
        open();
        var batch = room.notebook.topics().accept(1, "图论", List.of(), REPLY.formatted("uncertain"));
        var card = batch.discards().getFirst();
        assertTrue(card.pendingReview());
        Files.writeString(room.profile.resolve("topic-weights.txt"), "图论=无效\n");
        var recheck = StudioDraw.prepare(room, room.profile, 1, StudioDrawPool.GEOMETRY.focus(EXTRA), 1, ignored -> {}, card);
        assertEquals(1, recheck.allowance());
        assertTrue(recheck.preview().contains("不抽新题"));
        assertFalse(recheck.preview().contains("math.DG"));
        assertFalse(recheck.preview().contains("平面图"));
        var input = JSON.readTree(recheck.preview().lines().toList().getLast());
        assertFalse(input.has("weights") || input.has("targets") || input.has("focus"));
        assertEquals(card.field(), input.path("field").textValue());
        assertEquals(card.question(), input.path("question").textValue());
    }
}
