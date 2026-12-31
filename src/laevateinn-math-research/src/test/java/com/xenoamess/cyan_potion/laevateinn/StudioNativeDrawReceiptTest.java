package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** One synthetic search. No native executable, network, or follow-up request. */
@Timeout(30)
final class StudioNativeDrawReceiptTest {
    @TempDir Path home;

    private ResearchSession room() throws IOException, InterruptedException {
        var profile = home.resolve("profile");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        String scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Check a synthetic graph.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("合成单抽"));
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        advisor.select("chosen", "high");
        return room;
    }

    @Test void nativePreviewBindsThePanelIdWithoutRecordingAnUnapprovedSearch() throws Exception {
        try (var room = room()) {
            var bin = Files.createDirectories(home.resolve("runtime/codex").resolve(CodexAppServer.REQUIRED_VERSION)
                    .resolve("bin"));
            Files.createFile(bin.resolve(java.io.File.separatorChar == '\\' ? "codex.exe" : "codex"));
            var output = new StudioDraw.Output();
            var draw = StudioDraw.prepare(room, room.profile, 1, "图论", 1, output);
            assertTrue(draw.description().contains("原版 Codex"));
            String heading = draw.preview().lines().findFirst().orElseThrow();
            assertEquals(heading, output.requestNote().strip());
            String id = UUID.fromString(heading.substring("请求编号 ".length())).toString();
            assertThrows(IOException.class, () -> draw.run(draw.preview() + "changed", ignored -> fail()));
            assertTrue(ProfileFiles.read(room.profile, "draw-requests", id, 4096).isEmpty());
        }
    }

    private static String receipt(Path profile, UUID id) throws IOException {
        return new String(ProfileFiles.read(profile, "draw-requests", id.toString(), 4096).orElseThrow(), UTF_8);
    }

    @Test void acceptedTurnKeepsOnlyItsThreeIdsAfterTheOriginalPipeDisconnects() throws Exception {
        String thread = UUID.randomUUID().toString();
        String turn = UUID.randomUUID().toString();
        var server = new SyntheticCodexCheck(thread, turn);
        // Only the classified answer may reach the preview and trigger the disconnect.
        server.events = """
                {"method":"turn/started","params":{"threadId":"%1$s","turn":{"id":"%2$s","status":"inProgress"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"%1$s","turnId":"%2$s","itemId":"m","delta":"private preview"}}
                {"method":"item/started","params":{"threadId":"%1$s","turnId":"%2$s","item":{"type":"agentMessage","id":"answer","phase":"final_answer"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"%1$s","turnId":"%2$s","itemId":"answer","delta":"{\\"cutoff\\":"}}
                """.formatted(thread, turn);
        var phases = new ArrayList<ResponseActivity.Phase>();
        var previews = new ArrayList<String>();
        var deliveries = new ArrayList<ResearchAgent.Delivery>();
        var launches = new AtomicInteger();
        UUID id;
        try (var room = room()) {
            var owner = room.advisor.profiles().getFirst().id();
            var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
            accounts.select(owner);
            var trace = new StudioDrawRequest(room.profile, new ResponseActivity() {
                @Override public void activity(Phase phase) { phases.add(phase); }
                @Override public void drawCommentary(String text) { fail("Unexpected draw commentary"); }
                @Override public void accept(String text) {
                    previews.add(text);
                    server.pipe.close();
                }
            }, true, 1);
            var search = new StudioCodexDraw(room.advisor, room.network, () -> true, trace, () -> {
                assertEquals(1, launches.incrementAndGet());
                var agent = server.bindRequest(accounts, owner, home.resolve("unused"), home.resolve("state"),
                        trace.clientRequestId(), room.notebook.rules(), "chosen", "high", true, ignored -> {});
                agent.observeFailures((delivery, detail) -> deliveries.add(delivery));
                return agent;
            });
            var plan = new TopicDraw(room.notebook.topics(), owner, room.collection, 1, "图论", Map.of(),
                    room.notebook.topicShelf(), () -> true, search, 1);
            id = plan.requestId();
            trace.bind(id);
            assertTrue(plan.preview().startsWith("请求编号 " + id + "\n"));
            assertTrue(ProfileFiles.read(room.profile, "draw-requests", id.toString(), 4096).isEmpty());
            server.beforeTurn = () -> assertEquals(id + "\tCODEX\t1\t\t\t-1\t\t",
                    assertDoesNotThrow(() -> receipt(room.profile, id)));
            TopicDraw.Result result;
            try {
                result = plan.run(plan.preview(), ignored -> {});
            } finally {
                trace.finish();
            }
            assertFalse(trace.saveFailed());
            assertEquals(1, launches.get(), result::message);
            assertEquals(List.of("{\"cutoff\":"), previews);
            assertTrue(phases.contains(ResponseActivity.Phase.ACCEPTED), () -> phases + " " + result.message());
            assertFalse(phases.contains(ResponseActivity.Phase.COMPLETED));
            assertEquals(List.of(ResearchAgent.Delivery.ACCEPTED), deliveries);
            assertTrue(result.message().contains("本轮未确认，已停止"), result::message);
            assertTrue(result.batch().cards().isEmpty());
            assertEquals("turn/start", server.pipe.sent(1).path("method").textValue());
            assertEquals(plan.preview(), server.pipe.sent(1).at("/params/input/0/text").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
        }
        assertEquals(id + "\tCODEX\t1\t\t\t-1\t" + thread + "\t" + turn, receipt(home.resolve("profile"), id));
    }
}
