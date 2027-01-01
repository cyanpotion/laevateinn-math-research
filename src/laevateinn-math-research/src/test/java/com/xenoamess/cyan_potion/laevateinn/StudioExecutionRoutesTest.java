package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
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
            assertTrue(preview.contains("不启用 web_search　原版 Codex"), preview);
            assertTrue(preview.contains("必搜轮次须搜索并核实公开网页"), preview);
            assertTrue(preview.contains("只打开链接或检索完成后缺少可核对的来源时，在有效委托内自动补查"), preview);
            assertTrue(preview.contains("可能额外消耗用量"), preview);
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
        boolean exerciseFiles;

        @Override public String id() { return "synthetic"; }
        @Override public String label() { return "Fixture"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    control.check();
                    if (exerciseFiles && !request.independent()) {
                        var args = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                                .put("path", "notes/step-two.txt");
                        if (requests.isEmpty()) {
                            assertEquals("saved", request.tools().call("save", "write_file", args.put("content", "tree")));
                        } else {
                            assertEquals("tree", request.tools().call("resume", "read_file", args));
                        }
                    }
                    requests.add(request);
                    return new Result("See https://example.org/text-only", request.search() ? sources : List.of(), 8, 3);
                }
                @Override public void close() { }
            };
        }
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void onlyTheCoordinatorGetsShellNetworkInstructionsEvenWhenSearchIsDisabled(Mode mode) throws Exception {
        room.execution.save(RESEARCH, mode);
        var capture = new Capture();
        capture.exerciseFiles = true;
        var book = room.notebook;
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        String id = book.startReviewed(card, "", 10, Notebook.Harness.valueOf(mode.name())).id();
        String revision = Stage.revisionOf(book, id);
        Path work = book.store().open(id).directory().resolve("private/workspace");
        try (var channel = new StudioChannel(room, id, profile, 70, 2, new ResearchRoutes(List.of(capture)))) {
            for (int step : List.of(2, 7)) {
                channel.coordinate(UUID.randomUUID(), TASK, step == 2, step, revision, false);
                var request = capture.requests.getLast();
                assertEquals("tree", Files.readString(work.resolve("notes/step-two.txt")));
                assertTrue(Files.notExists(home.resolve("research-workspaces")));
                assertEquals(step == 2, request.search());
                assertNotNull(request.tools());
                String help = request.message().instructions();
                assertTrue(help.contains("当前用户权限") && help.contains("跨轮保留"));
                assertTrue(help.contains("旧文件仅供参考") && help.contains("工作目录文件不会自动提交"));
                assertTrue(help.contains("run_shell 和 exec_command 可出站访问公开网络"));
                assertTrue(help.contains("使用其他文件工具前") && help.contains("stop_command"));
                boolean jobs = request.tools().definitions().stream().anyMatch(t -> t.name().equals("list_commands"));
                assertEquals(jobs, help.contains("list_commands"));
                assertEquals(jobs, help.contains("outputs"));
                assertTrue(help.contains("不得向外站发送未公开稿件"));
                assertTrue(help.contains("不得把令牌、密钥或代理密码写入命令、环境变量、日志或工具输出"));
                assertTrue(help.contains("必搜轮次仍须调用 web_search") && help.contains("不能替代检索证据"));
                assertTrue(help.contains("本机正式验收离线进行"));
                assertFalse(help.contains("命令不联网") || help.contains("临时研究副本") || help.contains("AppContainer"));
            }
            channel.sendObserved(UUID.randomUUID(), TASK, true, true, 5);
            var review = capture.requests.getLast();
            assertNull(review.tools());
            assertFalse(review.message().instructions().contains("run_shell"));
            assertFalse(review.message().instructions().contains("exec_command"));
        }
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void registeredSourcesAllowOptionalSearchOnlyForOptimizationAndFirstCitationAudit(Mode mode) throws Exception {
        room.execution.save(RESEARCH, mode);
        var capture = new Capture();
        capture.sources = List.of();
        var book = room.notebook;
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        String id = book.startReviewed(card, "", 10, Notebook.Harness.valueOf(mode.name())).id();
        book.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        String revision = Stage.revisionOf(book, id);
        try (var channel = new StudioChannel(room, id, profile, 70, 3, new ResearchRoutes(List.of(capture)))) {
            assertTrue(channel.canSearchOnDemand());
            for (int step : List.of(3, 6)) {
                assertTrue(channel.coordinate(UUID.randomUUID(), TASK, false, step, revision, false)
                        .searchSources().isEmpty());
                var sent = capture.requests.getLast();
                assertEquals(ResearchProvider.WebSearch.OPTIONAL, sent.searchMode());
                assertTrue(sent.message().instructions().contains("按需使用 web_search"));
                assertFalse(sent.independent());
            }
            var missing = assertThrows(ResearchPilot.Unavailable.class,
                    () -> channel.coordinate(UUID.randomUUID(), TASK, true, 6, revision, false));
            assertEquals(ResearchPilot.Delivery.ACCEPTED, missing.delivery());
            assertEquals(ResearchProvider.WebSearch.REQUIRED, capture.requests.getLast().searchMode());
        }
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void onlyCodexSearchAddsSourceInstructionsForBothRoles(Mode mode) throws Exception {
        room.execution.save(RESEARCH, mode);
        room.language.texts().setLanguage("en");
        var localized = new Message(ResearchPrompt.prefer(TASK.instructions(), true), TASK.input());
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
                    assertTrue(instructions.contains("web_search") && instructions.contains("可复查来源"));
                    assertFalse(instructions.contains("open_page"));
                } else assertEquals(localized, request.message());
                assertTrue(request.message().instructions().contains("Prefer English"));
            }
            channel.sendObserved(UUID.randomUUID(), TASK, false, false, 7);
            assertEquals(localized, capture.requests.getLast().message());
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
