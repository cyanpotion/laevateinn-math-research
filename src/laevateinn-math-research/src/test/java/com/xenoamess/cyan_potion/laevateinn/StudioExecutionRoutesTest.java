package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.RESEARCH;
import static org.junit.jupiter.api.Assertions.*;

class StudioExecutionRoutesTest {
    private static final Message TASK = new Message("Original instructions", "Anonymous material");
    private static final List<String> SOURCES = List.of("https://example.org/trees");
    @TempDir Path home;
    private Path profile;
    private ResearchSession room;

    @BeforeEach void open() throws Exception {
        profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        room = new ResearchSession(home, profile, false, advisor);
        advisor.login(advisor.addAccount("合成账号"));
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("fixture", "Fixture", List.of("high"))));
        advisor.select("fixture", "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private Path placeholder() throws IOException {
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        return Files.writeString(bin.resolve(java.io.File.separatorChar == '\\' ? "codex.exe" : "codex"), "fixture");
    }

    @Test void missingCodexBlocksThePreviewAndDisappearanceDoesNotEnableDirectCalls() throws Exception {
        var blocked = assertThrows(StudioConsent.Unavailable.class,
                () -> new StudioChannel(room, "trees", profile, 70, 1));
        assertTrue(blocked.getMessage().contains("Codex"));
        Path executable = placeholder();
        try (var channel = new StudioChannel(room, "trees", profile, 70, 1)) {
            assertEquals(Mode.CODEX, channel.mode());
            String preview = channel.description();
            assertTrue(preview.contains("公开检索　原版 Codex"), preview);
            assertTrue(preview.contains("不检索　原版 Codex"), preview);
            assertTrue(preview.contains("打开公开来源网页"), preview);
            assertFalse(preview.contains("Responses") || preview.contains("直接调用"), preview);
            assertTrue(channel.valid());
            Files.delete(executable);
            assertFalse(channel.valid());
            var failure = assertThrows(ResearchPilot.Unavailable.class,
                    () -> channel.sendObserved(UUID.randomUUID(), TASK, true, false, 1));
            assertEquals(ResearchPilot.Delivery.REJECTED, failure.delivery());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        }
    }

    @Test void openingAQueuedPaperPinsThePreviewedRouteForLaterDelegations() throws Exception {
        placeholder();
        room.execution.save(RESEARCH, Mode.DIRECT);
        var book = room.notebook;
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        String id = Notebook.paperId(card);
        try (var queued = new StudioChannel(room, id, profile, 70, 1)) {
            assertEquals(Mode.DIRECT, queued.mode());
            assertTrue(queued.description().startsWith("Responses 直连"));
            assertFalse(queued.description().contains("Codex"));
            book.startQueued(card, "", 10, Notebook.Harness.valueOf(queued.mode().name()));
            room.execution.save(RESEARCH, Mode.CODEX);
            assertTrue(queued.valid());
            try (var renewed = new StudioChannel(room, id, profile, 70, 6)) {
                assertEquals(Mode.DIRECT, renewed.mode());
                assertTrue(renewed.description().contains("公开检索　Responses"));
                assertFalse(renewed.description().contains("Codex"));
            }
        }
    }

    @Test void anotherWindowCannotChangeTheRouteOfAnUnopenedQueueEntry() throws Exception {
        room.execution.save(RESEARCH, Mode.DIRECT);
        try (var queued = new StudioChannel(room, "trees", profile, 70, 1)) {
            assertTrue(queued.validWithGoal(70));
            new StudioExecution(profile).save(RESEARCH, Mode.CODEX);
            assertFalse(queued.validWithGoal(70));
            assertEquals(Mode.DIRECT, queued.mode());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        }
    }

    private static final class Capture implements ResearchProvider {
        final List<Request> requests = new ArrayList<>();
        List<String> sources = SOURCES;

        @Override public String id() { return "synthetic"; }
        @Override public String label() { return "Fixture"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException {
                    control.check();
                    requests.add(request);
                    return new Result("See https://example.org/text-only", request.search() ? sources : List.of(), 8, 3);
                }
                @Override public void close() { }
            };
        }
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void onlyCodexSearchAddsPageOpeningInstructionsForBothRoles(Mode mode) throws Exception {
        room.execution.save(RESEARCH, mode);
        var capture = new Capture();
        try (var channel = new StudioChannel(room, "trees", profile, 70, 5, new ResearchRoutes(List.of(capture)))) {
            for (boolean independent : List.of(true, false)) {
                var reply = channel.sendObserved(UUID.randomUUID(), TASK, true, independent, 6);
                assertEquals(SOURCES, reply.searchSources());
                var request = capture.requests.getLast();
                assertEquals(independent, request.independent());
                assertEquals(TASK.input(), request.message().input());
                if (mode == Mode.CODEX) {
                    String instructions = request.message().instructions();
                    assertTrue(instructions.startsWith(TASK.instructions()));
                    assertTrue(instructions.contains("web_search") && instructions.contains("open_page"));
                } else assertEquals(TASK, request.message());
            }
            channel.sendObserved(UUID.randomUUID(), TASK, false, false, 7);
            assertEquals(TASK, capture.requests.getLast().message());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void neitherRoleCanReuseAnotherSearchOrAUrlInTheReply(boolean independent) throws Exception {
        var capture = new Capture();
        try (var channel = new StudioChannel(room, "trees", profile, 70, 6, new ResearchRoutes(List.of(capture)))) {
            channel.sendObserved(UUID.randomUUID(), TASK, true, !independent, 6);
            capture.sources = List.of();
            var failure = assertThrows(ResearchPilot.Unavailable.class,
                    () -> channel.sendObserved(UUID.randomUUID(), TASK, true, independent, 6));
            assertEquals(ResearchPilot.Delivery.ACCEPTED, failure.delivery());
            assertEquals(2, capture.requests.size());
            var log = BudgetLog.load(profile).receipts();
            assertEquals(new Usage(Outcome.COMPLETED, 8, 3), log.getFirst().usage());
            assertEquals(new Usage(Outcome.FAILED, 8, 3), log.getLast().usage());
        }
    }
}
