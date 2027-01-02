package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.Completion;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.ConnectionFailure;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexDeviceLogin;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMedia;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.Delivery;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.FailureDiagnostic;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.RoundFailure;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ResearchAgentTest {
    private static final Duration LIMIT = Duration.ofSeconds(15);
    private static final Consumer<String> IGNORE = part -> { };

    @TempDir Path home;
    private Path rules;
    private Path state;
    private final UUID request = UUID.randomUUID();
    private final Stub session = new Stub();

    @BeforeEach void setUp() throws Exception {
        state = home.resolve("private-state");
        rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],
                "steps":{"1":["paper.md"],"7":["lessons.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "SHARED_RULE");
        Files.writeString(rules.resolve("paper.md"), "STEP_ONE");
        Files.writeString(rules.resolve("lessons.md"), "STEP_SEVEN");
        Files.writeString(home.resolve("secret.md"), "NEVER_INCLUDE");
    }

    private ResearchAgent bind(UUID id, Stub server) {
        return new ResearchAgent(state, id, new RuleLoader(rules), "chosen", "xhigh", directory -> {
            server.opens++;
            server.directory = directory;
            return server;
        }, unused -> server.released++);
    }

    @Test void interactiveGrantsReachTheOriginalDisplayAndCannotBeChangedOrReusedAfterRevocation() throws Exception {
        var allowed = new AtomicBoolean(true);
        var grants = new CodexCapabilities(CodexAddons.Selection.NONE, true, null, allowed::get);
        var registry = new CodexMcpServices(home, UUID.randomUUID());
        CodexApprovals.Display display = card -> fail("unexpected question");
        var launcher = new ResearchSession.Launcher() {
            @Override public ResearchSession open(Path directory) { return fail("lost the interactive grant"); }
            @Override public ResearchSession open(Path directory, CodexMcpServices services, CodexCapabilities selected) {
                assertSame(registry, services);
                assertSame(grants, selected);
                return session;
            }
        };
        var message = new ResearchInstructions.Message("role", "input");
        try (var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "high", launcher,
                ignored -> {})) {
            assertFalse(agent.accepts(grants));
            agent.capabilities(grants);
            agent.useMcp(registry);
            agent.receiveQuestions(display);
            agent.executeChatTurn(message, LIMIT, IGNORE, () -> {});
            assertSame(display, session.display);
            assertTrue(agent.canContinueChat());
            assertTrue(agent.accepts(grants));
            assertFalse(agent.checkpointAllowed());
            assertThrows(IllegalStateException.class, () -> agent.capabilities(CodexCapabilities.NONE));
            assertThrows(IllegalStateException.class, () -> agent.useMcp(registry));
            allowed.set(false);
            assertFalse(agent.accepts(grants));
            assertFalse(agent.canContinueChat());
            assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class,
                    () -> agent.executeChatTurn(message, LIMIT, IGNORE, () -> {})).delivery());
            assertEquals(1, session.events.stream().filter("turn:high"::equals).count());
        }
    }

    @Test void revocationDuringTokenRefreshDoesNotOpenAProcess() {
        var allowed = new AtomicBoolean(true);
        var selected = new CodexCapabilities(CodexAddons.Selection.NONE, true, null, allowed::get);
        try (var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "high", () -> {
            allowed.set(false);
            return directory -> fail("expired grant");
        }, ignored -> {})) {
            agent.capabilities(selected);
            assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class, () -> agent.executeChatTurn(
                    new ResearchInstructions.Message("role", "input"), LIMIT, IGNORE, () -> {})).delivery());
        }
    }

    @Test void deviceUsageDoesNotPauseThePlayersSubscriptionOrUpdateItsMeter() {
        var media = new CodexMedia(List.of(), new CodexDeviceLogin(code -> fail(), account -> fail()));
        var selected = new CodexCapabilities(CodexAddons.Selection.NONE, false, media, () -> true);
        session.result = new Completion("failed", "", FailureKind.USAGE_LIMIT, 429);
        try (var agent = bind(request, session)) {
            agent.capabilities(selected);
            agent.observeWindows(usage -> fail("foreign meter"));
            var failure = assertThrows(RoundFailure.class, () -> agent.executeChatTurn(
                    new ResearchInstructions.Message("role", "input"), LIMIT, IGNORE, () -> {}));
            assertTrue(failure.rateLimited());
            assertFalse(failure.usageLimited());
            assertFalse(session.limited);
            assertNull(session.meter);
        }
    }

    @Test void publicationAndBlindReviewNeverInheritAChatToolGrant() {
        var message = new ResearchInstructions.Message("role", "input");
        try (var agent = bind(request, session)) {
            agent.useMcp(new CodexMcpServices(home, UUID.randomUUID()));
            agent.receiveQuestions(card -> {});
            assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class,
                    () -> agent.executePublicationTurn(message, LIMIT, IGNORE, () -> {})).delivery());
            var review = ResearchTools.reviewEvidence(Map.of("article.txt", "review"), () -> true);
            assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class,
                    () -> agent.executeMeteredRound(message, LIMIT, IGNORE, review, true)).delivery());
            assertEquals(0, session.opens);
        }
    }

    @Test void nativeCheckpointIsBoundToOneRoleAndCannotDuplicateTheLocalHistory() throws Exception {
        var binding = new Binding(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64), "b".repeat(64));
        var message = new ResearchInstructions.Message("role", "input");
        try (var agent = bind(request, session)) {
            assertThrows(IOException.class, () -> agent.resumeChat(binding, "different"));
            agent.resumeCoordinator(binding, binding.settings());
            assertThrows(IOException.class, () -> agent.resumeChat(binding, binding.settings()));
            assertThrows(RoundFailure.class, () -> agent.executeChatTurn(message, LIMIT, IGNORE, () -> {}));
        }
        try (var agent = bind(UUID.randomUUID(), session)) {
            agent.resumeChat(binding, binding.settings());
            var history = List.of(new Turn("q", "a"));
            assertThrows(RoundFailure.class, () -> agent.executeChatTurn(message, LIMIT, IGNORE, () -> {}, history));
        }
        assertEquals(0, session.opens);
        assertFalse(Files.exists(state));
    }

    @Test void unapprovedProfileCannotStartOrCreateState() {
        Path profile = home.resolve("empty-profile");
        try (var advisor = new Advisor(home, profile)) {
            assertThrows(IOException.class, () -> advisor.codex(home.resolve("absent"), state, request));
        }
        assertFalse(Files.exists(state));
        assertFalse(Files.exists(profile));
    }

    @Test void damagedNetworkSettingsCannotBeIgnoredByEitherDispatchPath() throws Exception {
        Files.writeString(Files.createDirectory(home.resolve("network")).resolve("proxy.tsv"), "broken");
        var damaged = new NetworkProxy(home);
        assertTrue(damaged.damaged());
        try (var agent = bind(request, session)) {
            assertThrows(IOException.class, () -> agent.useNetwork(damaged));
            assertThrows(IOException.class, () -> agent.run(1, "question", LIMIT, IGNORE));
            var message = new ResearchInstructions.Message("role", "input");
            assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class,
                    () -> agent.executeMeteredRound(message, LIMIT, IGNORE)).delivery());
            assertEquals(0, session.opens);
            assertFalse(Files.exists(state));
        }
    }

    @Test void redirectedProfileCannotEvenCreateAnEmptyStateDirectoryOutsideTheProfile() throws Exception {
        Path elsewhere = Files.createDirectory(home.resolve("unrelated"));
        Path link = home.resolve("renamed-profile");
        if (java.io.File.separatorChar == '\\') {
            var create = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    link.toString(), elsewhere.toString()).start();
            assertEquals(0, create.waitFor());
        } else {
            Files.createSymbolicLink(link, elsewhere);
        }
        state = link.resolve("codex/private");
        try (var agent = bind(request, session)) {
            IOException failure = assertThrows(IOException.class, () -> agent.run(1, "private draft", LIMIT, IGNORE));
            assertFalse(failure.getMessage().contains(home.toString()));
            assertFalse(Files.exists(elsewhere.resolve("codex")));
            assertEquals(0, session.opens);
            assertEquals(1, session.released);
        } finally {
            Files.delete(link);
        }
    }

    @Test void onlyApprovedTextAndCurrentRulesEnterEachNewThread() throws Exception {
        try (var first = bind(request, session)) {
            assertThrows(IllegalArgumentException.class, () -> first.run(0, "question", LIMIT, IGNORE));
            var preview = new StringBuilder();
            String result = first.run(1, "DRAFT_A", LIMIT, preview::append);
            assertEquals("preview", preview.toString());
            assertTrue(result.contains("本轮未联网检索"));
            assertTrue(result.contains(new RuleLoader(rules).snapshot(1, RuleLoader.Role.COORDINATOR).digest()));
            assertTrue(result.endsWith("final"));
            assertFalse(result.contains("preview"));
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "closed"), session.events);
            assertTrue(session.input.contains("STEP_ONE") && session.input.contains("DRAFT_A"));
            assertFalse(session.input.contains("STEP_SEVEN") || session.input.contains("NEVER_INCLUDE"));
            assertFalse(session.input.contains("web_search"));
            assertThrows(IOException.class, () -> first.run(1, "DRAFT_A", LIMIT, IGNORE));
            assertThrows(IOException.class, () -> first.steer("late steer"));
        }
        assertEquals(1, session.released);
        Files.writeString(rules.resolve("common.md"), "UPDATED_RULE");
        Stub other = new Stub();
        try (var second = bind(UUID.randomUUID(), other)) {
            second.run(7, "DRAFT_B", LIMIT, IGNORE);
            assertTrue(other.input.contains("UPDATED_RULE") && other.input.contains("STEP_SEVEN"));
            assertFalse(other.input.contains("STEP_ONE") || other.input.contains("DRAFT_A"));
            assertNotEquals(other.directory, session.directory);
        }
    }

    @Test void sameLabelAfterReloginDoesNotRestoreTheOriginalGrant() throws Exception {
        var identity = new AtomicReference<>(Optional.of(new Account("test", true)));
        var valid = ResearchSession.grant(identity::get);
        assertTrue(valid.getAsBoolean());
        identity.set(Optional.of(new Account("test", true)));
        assertFalse(valid.getAsBoolean());
        identity.set(Optional.empty());
        assertThrows(IOException.class, () -> ResearchSession.grant(identity::get));
        identity.set(Optional.of(new Account("test", false)));
        assertThrows(IOException.class, () -> ResearchSession.grant(identity::get));
    }

    @Test void ruleChangesDuringDiscussionWarnWithoutReplacingOrResendingTheProposal() throws Exception {
        var loader = new RuleLoader(rules);
        String initial = loader.snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        try (var agent = bind(request, session)) {
            String answer = agent.run(1, "approved", LIMIT, part ->
                    assertDoesNotThrow(() -> Files.writeString(rules.resolve("paper.md"), "NEW_RULE")));
            assertTrue(answer.contains("有新版待使用"));
            assertTrue(answer.contains(initial));
            assertFalse(answer.contains(loader.snapshot(1, RuleLoader.Role.COORDINATOR).digest()));
            assertTrue(answer.endsWith("final"));
            assertTrue(session.input.contains("STEP_ONE"));
            assertFalse(session.input.contains("NEW_RULE") || answer.contains("NEW_RULE"));
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "closed"), session.events);
        }
    }

    @Test void onlyChangesAffectingThisStepRequireRechecking() throws Exception {
        try (var agent = bind(request, session)) {
            String answer = agent.run(1, "approved", LIMIT, part ->
                    assertDoesNotThrow(() -> Files.writeString(rules.resolve("lessons.md"), "NEW_LESSON")));
            assertTrue(answer.startsWith("Codex 只读讨论"));
        }
        try (var agent = bind(UUID.randomUUID(), new Stub())) {
            String answer = agent.run(1, "approved", LIMIT, part ->
                    assertDoesNotThrow(() -> Files.delete(rules.resolve("common.md"))));
            assertTrue(answer.contains("无法核对公共规范"));
            assertFalse(answer.contains(home.toString()));
            assertTrue(answer.endsWith("final"));
        }
    }

    @Test void lostGrantBeforeSendingDoesNotExposeTheDraft() {
        session.allowed = false;
        try (var agent = bind(request, session)) {
            assertThrows(IOException.class, () -> agent.run(1, "draft", LIMIT, IGNORE));
            assertNull(session.input);
            assertEquals(List.of("closed"), session.events);
        }
    }

    @Test void lateSuccessAfterAuthorizationChangeCannotBeAdopted() {
        try (var agent = bind(request, session)) {
            var failure = assertThrows(IOException.class, () ->
                    agent.run(1, "draft", LIMIT, part -> session.allowed = false));
            assertTrue(failure.getMessage().contains("授权"));
            assertFalse(failure.getMessage().contains("final"));
            assertEquals(1, session.released);
        }
    }

    @Test void interventionAfterAuthorizationLossNeverReachesTheServer() throws Exception {
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.run(7, "excerpt", LIMIT, IGNORE));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            session.allowed = false;
            assertThrows(IOException.class, () -> agent.steer("do not send"));
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "closed"), session.events);
        }
    }

    @Test void closingDuringTheGrantCheckAfterSteerCannotConfirmAnActiveTurn() throws Exception {
        session.waiting = true;
        var message = new ResearchInstructions.Message("role", "question");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.executeMeteredRound(message, LIMIT, IGNORE));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            var checks = new AtomicInteger();
            session.onGrant = () -> {
                if (checks.incrementAndGet() == 2) agent.close();
            };
            assertThrows(IOException.class, () -> agent.steer("correction"));
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertEquals(Delivery.ACCEPTED, assertInstanceOf(RoundFailure.class, failure.getCause()).delivery());
            assertEquals(List.of("round:chosen", "turn:xhigh", "await", "steer:correction", "closed"), session.events);
            assertEquals(1, session.released);
        }
    }

    @Test void interruptionDuringReleaseDiscardsEvenACompletedProposal() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "high",
                     unused -> session, unused -> Thread.currentThread().interrupt())) {
            var pending = pool.submit(() -> agent.run(1, "draft", LIMIT, IGNORE));
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertEquals(List.of("thread:chosen", "turn:high", "await", "closed"), session.events);
        }
    }

    @Test void closingWhileACompletedSteeredRoundIsBeingReleasedWithholdsItsAnswerAndUsage() throws Exception {
        var releasing = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        session.waiting = true;
        session.result = new Completion("completed", "private proposal", FailureKind.NONE, 0, 11, 7);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "high",
                     unused -> session, unused -> {
                         session.released++;
                         releasing.countDown();
                         try {
                             assertTrue(resume.await(5, TimeUnit.SECONDS));
                         } catch (InterruptedException stopped) {
                             Thread.currentThread().interrupt();
                         }
                     })) {
            var message = new ResearchInstructions.Message("role", "question");
            var pending = pool.submit(() -> agent.executeMeteredRound(message, LIMIT, IGNORE));
            try {
                assertTrue(session.entered.await(5, TimeUnit.SECONDS));
                agent.steer("correction");
                session.finish.countDown();
                assertTrue(releasing.await(5, TimeUnit.SECONDS));
                agent.close();
            } finally {
                resume.countDown();
            }
            var failed = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            var stopped = assertInstanceOf(RoundFailure.class, failed.getCause());
            assertEquals(Delivery.ACCEPTED, stopped.delivery());
            assertFalse(stopped.getMessage().contains("private proposal"));
            assertEquals(1, session.released);
        }
    }

    @Test void isolatedRoundKeepsApprovedRolesSeparateAndReturnsOnlyTheExactFinalPayload() throws Exception {
        var message = new ResearchInstructions.Message("  独立复核\n只返回 JSON。\n", "  Synthetic lemma.\n");
        String raw = " \n{\"status\":\"incomplete\",\"data\":{}}\n";
        session.result = new Completion("completed", raw);
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            for (var invalid : List.of(new ResearchInstructions.Message("", "input"),
                    new ResearchInstructions.Message("instructions", " "))) {
                assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class,
                        () -> agent.executeRound(invalid, LIMIT, IGNORE)).delivery());
            }
            assertFalse(Files.exists(state));
            var preview = new StringBuilder();
            var pending = pool.submit(() -> agent.executeRound(message, LIMIT, preview::append));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            assertEquals(message.instructions(), session.instructions);
            assertEquals(message.input(), session.input);
            assertEquals("preview", preview.toString());
            agent.steer("clarify the lemma");
            session.finish.countDown();
            assertEquals(raw, pending.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("round:chosen", "turn:xhigh", "await", "steer:clarify the lemma", "closed"),
                    session.events);
            assertThrows(IOException.class, () -> agent.executeRound(message, LIMIT, IGNORE));
            assertThrows(IOException.class, () -> agent.run(1, "other", LIMIT, IGNORE));
        }
        var next = new Stub();
        try (var duplicate = bind(request, next)) {
            assertEquals(Delivery.UNKNOWN, assertThrows(RoundFailure.class,
                    () -> duplicate.executeRound(message, LIMIT, IGNORE)).delivery());
            assertEquals(0, next.opens);
        }
    }

    @Test void liveChatUsesOnePersistentThreadAndOnlyTheFreshlyApprovedQuestionPerTurn() throws Exception {
        var releases = new AtomicInteger();
        try (var pipe = new SyntheticCodexPipe()) {
            try (var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "xhigh",
                    directory -> new ResearchSession.Native(pipe.open(directory, chatReply(1), false, "T", "A1"),
                            () -> {}, () -> true),
                    ignored -> releases.incrementAndGet())) {
                agent.useChatContext(128_000, 96_000);
                assertFalse(agent.canContinueChat());
                for (int i = 1; i <= 40; i++) {
                    if (i > 1) pipe.send("""
                            {"id":%d,"result":{"turn":{"id":"A%d"}}}
                            """.formatted(i + 1, i) + chatReply(i));
                    var checks = new AtomicInteger();
                    var message = new ResearchInstructions.Message("Chat.", "Question " + i);
                    var answer = agent.executeChatTurn(message, LIMIT, IGNORE, checks::incrementAndGet);
                    assertEquals("Answer " + i, answer.text());
                    assertEquals(i == 1 ? 3 : 2, checks.get());
                    assertTrue(agent.canContinueChat());
                    assertFalse(agent.canAwaitTurn());
                    assertFalse(agent.running());
                    var turn = pipe.sent(i);
                    assertEquals("turn/start", turn.path("method").textValue());
                    assertEquals("T", turn.at("/params/threadId").textValue());
                    assertEquals(message.input(), turn.at("/params/input/0/text").textValue());
                    assertEquals(0, releases.get());
                }
                var thread = pipe.sent(0);
                assertEquals("thread/start", thread.path("method").textValue());
                assertEquals(BooleanNode.FALSE, thread.at("/params/ephemeral"));
                assertEquals(128_000, thread.at("/params/config/model_context_window").intValue());
                assertEquals(96_000, thread.at("/params/config/model_auto_compact_token_limit").intValue());
                assertThrows(IllegalStateException.class, () -> agent.useChatContext(16_000, 0));
                assertThrows(IllegalStateException.class, agent::enableChatCitations);
                assertThrows(IOException.class, () -> agent.run(1, "draft", LIMIT, IGNORE));
                assertThrows(IOException.class, () -> agent.executeRound(
                        new ResearchInstructions.Message("role", "draft"), LIMIT, IGNORE));
                assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(41));
                assertTrue(pipe.isAlive());
            }
            assertFalse(pipe.isAlive());
            assertEquals(1, releases.get());
        }
    }

    private static String chatReply(int turn) {
        return """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A%1$d","item":{"type":"agentMessage","id":"m","text":"Answer %1$d"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A%1$d","status":"completed","items":[]}}}
                """.formatted(turn);
    }

    @Test void changedChatInstructionsGrantOrApprovalEndTheOriginalSessionBeforeTheNextQuestion() throws Exception {
        var first = new ResearchInstructions.Message("Chat.", "first");
        for (String changed : List.of("instructions", "grant", "approval", "cancel", "deadline")) {
            var stub = new Stub();
            try (var agent = bind(UUID.randomUUID(), stub)) {
                assertEquals("final", agent.executeChatTurn(first, LIMIT, IGNORE, () -> {}).text());
                if (changed.equals("grant")) {
                    stub.allowed = false;
                    assertFalse(agent.canContinueChat());
                }
                if (changed.equals("cancel")) agent.cancel();
                var message = new ResearchInstructions.Message(changed.equals("instructions") ? "Other." : "Chat.",
                        "second");
                Duration limit = changed.equals("deadline") ? Duration.ofNanos(1) : LIMIT;
                assertThrows(RoundFailure.class, () -> agent.executeChatTurn(message, limit, IGNORE, () -> {
                    if (changed.equals("approval")) throw new IllegalStateException("private");
                }));
                stub.allowed = true;
                assertFalse(agent.canContinueChat());
                assertThrows(RoundFailure.class, () -> agent.executeChatTurn(first, LIMIT, IGNORE, () -> {}));
                assertEquals(List.of("round:chosen", "turn:xhigh", "await", "closed"), stub.events);
                assertEquals(1, stub.released);
            }
        }
    }

    @Test void failedChatFollowUpCannotRestoreAnEarlierConversation() throws Exception {
        var message = new ResearchInstructions.Message("Chat.", "question");
        for (String failure : List.of("start", "stream", "grant", "approval", "result")) {
            var stub = new Stub();
            try (var agent = bind(UUID.randomUUID(), stub)) {
                assertEquals("final", agent.executeChatTurn(message, LIMIT, IGNORE, () -> {}).text());
                stub.fail = failure;
                if (failure.equals("result")) stub.result = new Completion("failed", "");
                var approved = new AtomicBoolean(true);
                var error = assertThrows(RoundFailure.class, () -> agent.executeChatTurn(message, LIMIT, part -> {
                    if (failure.equals("grant")) stub.allowed = false;
                    if (failure.equals("approval")) approved.set(false);
                }, () -> {
                    if (!approved.get()) throw new IllegalStateException("private");
                }));
                assertFalse(error.getMessage().contains("private"));
                assertFalse(agent.canContinueChat());
                assertThrows(RoundFailure.class, () -> agent.executeChatTurn(message, LIMIT, IGNORE, () -> {}));
                assertEquals(2, stub.events.stream().filter("turn:xhigh"::equals).count());
                assertEquals(1, stub.opens);
                assertEquals(1, stub.released);
            }
        }
    }

    @Test void publicChatEventsSurviveTheAgentAndDisplayFailureCannotConsumeTheReply() throws Exception {
        String frames = """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"n","phase":"commentary","text":"Checking."}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"Done."}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """;
        var log = new ArrayList<String>();
        var observer = new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { log.add(text); }
            @Override public void chatActivity(String action, String detail) {
                log.add(action + " " + detail);
                throw new IllegalStateException("display closed");
            }
        };
        try (var pipe = new SyntheticCodexPipe();
             var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "xhigh",
                     directory -> new ResearchSession.Native(pipe.open(directory, frames), () -> {}, () -> true),
                     ignored -> {})) {
            var message = new ResearchInstructions.Message("Chat.", "Question");
            assertEquals("Done.", agent.executeChatTurn(message, LIMIT, observer, () -> {}).text());
            assertEquals(List.of("进度说明 Checking.", "Done."), log);
        }
    }

    @Test void chatActivityIsScopedToTheAuthorizedQuestionEvenWhenTheProcessIsReused() throws Exception {
        var message = new ResearchInstructions.Message("Chat.", "question");
        var events = new ArrayList<String>();
        var observer = new ResponseActivity() {
            ResponseActivity previous;
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) {
                if (previous != null) previous.chatActivity("进度说明", "late");
                previous = assertInstanceOf(ResponseActivity.class, session.listener);
                previous.chatActivity("进度说明", text);
            }
            @Override public void chatActivity(String action, String detail) { events.add(detail); }
        };
        try (var agent = bind(request, session)) {
            agent.executeChatTurn(message, LIMIT, observer, () -> {});
            agent.executeChatTurn(message, LIMIT, observer, () -> {});
            observer.previous.chatActivity("进度说明", "retired");
            assertEquals(List.of("preview", "preview"), events);
        }
    }

    @Test void aRetiredChatListenerCannotPublishDuringTheNextTurn() throws Exception {
        var message = new ResearchInstructions.Message("Chat.", "question");
        var preview = new ArrayList<String>();
        try (var agent = bind(request, session)) {
            agent.executeChatTurn(message, LIMIT, preview::add, () -> {});
            var previous = session.listener;
            agent.executeChatTurn(message, LIMIT, text -> {
                previous.accept("late");
                preview.add(text);
            }, () -> {});
            assertEquals(List.of("preview", "preview"), preview);
        }
    }

    @Test void onlyTheActiveChatApprovalCanSteerTheCurrentTurnInOrder() throws Exception {
        var message = new ResearchInstructions.Message("Chat.", "question");
        session.waiting = true;
        Runnable grant = () -> {};
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.executeChatTurn(message, LIMIT, IGNORE, grant));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            assertFalse(agent.steerChat(() -> {}, "other thread", () -> fail()));
            var confirmations = new ArrayList<String>();
            for (String text : List.of("进展如何", "再解释第二段"))
                assertTrue(agent.steerChat(grant, text, () -> confirmations.add(text)));
            assertEquals(List.of("进展如何", "再解释第二段"), confirmations);
            assertEquals(List.of("steer:进展如何", "steer:再解释第二段"),
                    session.events.stream().filter(name -> name.startsWith("steer:")).toList());
            agent.cancel();
            assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertFalse(agent.steerChat(grant, "too late", () -> fail()));
        }
    }

    @Test void concurrentChatSubmissionsCannotSteerOrReplaceTheActiveQuestion() throws Exception {
        var message = new ResearchInstructions.Message("Chat.", "question");
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.executeChatTurn(message, LIMIT, IGNORE, () -> {}));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            assertFalse(agent.canContinueChat());
            assertThrows(IOException.class, () -> agent.steer("another question"));
            assertThrows(RoundFailure.class, () -> agent.executeChatTurn(message, LIMIT, IGNORE, () -> fail()));
            assertTrue(agent.running());
            agent.cancel();
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(RoundFailure.class, failure.getCause());
            assertFalse(agent.canContinueChat());
            assertEquals(List.of("round:chosen", "turn:xhigh", "await", "interrupt", "closed"), session.events);
            assertEquals(1, session.released);
        }
    }

    @Test void onlyTheApprovedPublicationRequestCanSteerAndTheProcessRetiresAfterOneTurn() throws Exception {
        var message = new ResearchInstructions.Message("Publication.", "question");
        var checks = new AtomicInteger();
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.executePublicationTurn(message, LIMIT, IGNORE, checks::incrementAndGet));
            try {
                assertTrue(session.entered.await(5, TimeUnit.SECONDS));
                assertEquals(2, checks.get());
                assertThrows(IOException.class, () -> agent.steer("unbound"));
                assertThrows(IOException.class, () -> agent.steer(UUID.randomUUID(), "wrong request"));
                assertThrows(RoundFailure.class, () -> agent.executeChatTurn(message, LIMIT, IGNORE, () -> fail()));
                agent.steer(request, "correction");
                assertEquals(4, checks.get());
            } finally {
                session.finish.countDown();
            }
            assertEquals("final", pending.get(5, TimeUnit.SECONDS).text());
            assertEquals(5, checks.get());
            assertFalse(agent.canContinueChat());
            assertThrows(IOException.class, () -> agent.steer(request, "late"));
            assertThrows(RoundFailure.class, () -> agent.executePublicationTurn(message, LIMIT, IGNORE, () -> fail()));
            assertEquals(List.of("round:chosen", "turn:xhigh", "await", "steer:correction", "closed"), session.events);
            assertEquals(1, session.released);
        }
    }

    @Test void aRefusedSupplementDoesNotEndTheDiscussionOrChangeItsGrant() throws Exception {
        var ready = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var pipe = new SyntheticCodexPipe();
             var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "xhigh",
                     directory -> new ResearchSession.Native(pipe.open(directory), () -> {}, () -> true), ignored -> {})) {
            var message = new ResearchInstructions.Message("role", "input");
            var answer = pool.submit(() -> agent.executeRound(message, LIMIT, part -> ready.countDown()));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            pipe.send("""
                    {"id":3,"error":{"code":-32600,"message":"private","data":{"codexErrorInfo":{"activeTurnNotSteerable":{"turnKind":"review"}}}}}
                    """);
            var failure = assertThrows(CodexExchangeException.class, () -> agent.steer("keep this draft"));
            assertTrue(failure.rpcError().notice().contains("审阅"));
            assertTrue(agent.running());
            assertFalse(answer.isDone());
            assertThrows(IOException.class, () -> agent.steer(UUID.randomUUID(), "different request"));
            pipe.send("""
                    {"id":4,"result":{"turnId":"A"}}
                    """);
            agent.steer("second input");
            pipe.send(chatReply(1).replace("\"A1\"", "\"A\""));
            assertEquals("Answer 1", answer.get(5, TimeUnit.SECONDS));
            assertEquals("second input", pipe.sent(3).at("/params/input/0/text").asText());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(4));
        }
    }

    @Test void anOrdinaryResearchSteerDoesNotReportATransportRetry() throws Exception {
        var ready = new CountDownLatch(1);
        var resets = new AtomicInteger();
        var preview = new ResponseActivity() {
            @Override public void accept(String part) { ready.countDown(); }
            @Override public void activity(Phase phase) {
                if (phase == Phase.RETRYING) resets.incrementAndGet();
            }
        };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var pipe = new SyntheticCodexPipe();
             var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "xhigh",
                     directory -> new ResearchSession.Native(pipe.open(directory), () -> {}, () -> true), ignored -> {})) {
            var message = new ResearchInstructions.Message("role", "input");
            var answer = pool.submit(() -> agent.executeRound(message, LIMIT, preview));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            var correction = pool.submit(() -> { agent.steer("clarification"); return null; });
            assertEquals("turn/steer", pipe.pendingControl().path("method").textValue());
            pipe.send("""
                    {"id":3,"result":{"turnId":"A"}}
                    """ + chatReply(1).replace("\"A1\"", "\"A\""));
            correction.get(5, TimeUnit.SECONDS);
            assertEquals("Answer 1", answer.get(5, TimeUnit.SECONDS));
            assertEquals(0, resets.get());
        }
    }

    @Test void concurrentAutomaticRoundsReturnOnlyTheirOwnCountsAndKeepProposalTextPrivate() throws Exception {
        var message = new ResearchInstructions.Message("role", "input");
        session.result = new Completion("completed", "private proposal", FailureKind.NONE, 0, 11, 7);
        session.waiting = true;
        var other = new Stub();
        other.result = new Completion("completed", "other proposal", FailureKind.NONE, 0, 124, 15);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var first = bind(request, session); var second = bind(UUID.randomUUID(), other)) {
            var pending = pool.submit(() -> first.executeMeteredRound(message, LIMIT, IGNORE));
            try {
                assertTrue(session.entered.await(5, TimeUnit.SECONDS));
                // Another invocation's deadline must never interrupt the first one.
                var duplicate = assertThrows(RoundFailure.class,
                        () -> first.executeMeteredRound(message, Duration.ofNanos(1), IGNORE));
                assertEquals(Delivery.UNKNOWN, duplicate.delivery());
                assertTrue(first.running());
                var answer = second.executeMeteredRound(message, LIMIT, IGNORE);
                assertEquals(new ResearchAgent.MeteredRound("other proposal", 124, 15), answer);
                assertNotEquals(session.directory, other.directory);
                first.steer("clarification");
            } finally {
                session.finish.countDown();
            }
            var answer = pending.get(5, TimeUnit.SECONDS);
            assertEquals(new ResearchAgent.MeteredRound("private proposal", 11, 7), answer);
            assertFalse(answer.toString().contains("private"));
            assertThrows(RoundFailure.class, () -> first.executeRound(message, LIMIT, IGNORE));
        }
    }

    @Test void manualMeterFollowsOnlyItsOriginalGrantDuringDispatch() throws Exception {
        var params = new ObjectMapper().readTree("""
                {"rateLimits":{"limitId":"codex","primary":{"usedPercent":37,"windowDurationMins":300}}}
                """);
        var seen = new ArrayList<UsageWindows>();
        try (var agent = bind(request, session)) {
            agent.observeWindows(seen::add);
            assertTrue(agent.run(1, "draft", LIMIT, ignored -> {
                assertThrows(IllegalStateException.class, () -> agent.observeWindows(other -> fail()));
                JsonNode otherMeter = params.deepCopy();
                otherMeter.withObject("/rateLimits").put("limitId", "other");
                session.meter.accept(otherMeter);
                session.meter.accept(params);
                session.allowed = false;
                session.meter.accept(params);
                session.allowed = true;
            }).endsWith("final"));
            session.meter.accept(params);
            assertEquals(1, seen.size());
            var sample = seen.getFirst();
            assertEquals("Codex 5小时余约63%", sample.summary(sample.observedAt()).orElseThrow());
        }
    }

    @Test void oldSessionReturningTokenClaimsAsTextHasNoVerifiedUsage() throws Exception {
        var message = new ResearchInstructions.Message("role", "input");
        session.result = new Completion("completed", "{\"inputTokens\":32,\"outputTokens\":3}");
        try (var agent = bind(request, session)) {
            var answer = agent.executeMeteredRound(message, LIMIT, IGNORE);
            assertEquals(session.result.text(), answer.text());
            assertEquals(-1, answer.inputTokens());
            assertEquals(-1, answer.outputTokens());
        }
    }

    @Test void automaticRoundDiscardsLateTextAfterCancellationDeadlineOrLossOfGrant() throws Exception {
        var message = new ResearchInstructions.Message("role", "input");
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var preview = new StringBuilder();
            var pending = pool.submit(() -> agent.executeRound(message, LIMIT, preview::append));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            agent.cancel();
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertEquals(Delivery.ACCEPTED, assertInstanceOf(RoundFailure.class, failure.getCause()).delivery());
            assertEquals("preview", preview.toString());
            assertEquals(List.of("round:chosen", "turn:xhigh", "await", "interrupt", "closed"), session.events);
        }
        var late = new Stub();
        late.fail = "late";
        try (var agent = bind(UUID.randomUUID(), late)) {
            assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class,
                    () -> agent.executeRound(message, Duration.ofNanos(1), part -> fail())).delivery());
            assertEquals(0, late.opens);
            assertEquals(1, late.released);
        }
        var revoked = new Stub();
        try (var agent = bind(UUID.randomUUID(), revoked)) {
            assertEquals(Delivery.ACCEPTED, assertThrows(RoundFailure.class,
                    () -> agent.executeRound(message, LIMIT, part -> revoked.allowed = false)).delivery());
        }
    }

    @Test void automaticDispatchDistinguishesARefusalFromAConnectionLossAndAnAcceptedStream() throws Exception {
        var constructor = CodexExchangeException.class.getDeclaredConstructor(Stage.class, Reason.class);
        constructor.setAccessible(true);
        try (var cancelled = bind(request, session)) {
            cancelled.cancel();
            var message = new ResearchInstructions.Message("role", "input");
            assertEquals(Delivery.REJECTED, assertThrows(RoundFailure.class,
                    () -> cancelled.executeRound(message, LIMIT, IGNORE)).delivery());
            assertEquals(0, session.opens);
        }
        var denied = new Stub();
        denied.allowed = false;
        assertEquals(Delivery.REJECTED, automaticFailure(denied).delivery());
        assertNull(denied.input);
        for (Reason reason : List.of(Reason.REJECTED, Reason.DEADLINE, Reason.DISCONNECTED, Reason.MALFORMED)) {
            var stub = new Stub();
            stub.startError = constructor.newInstance(Stage.REPLY, reason);
            var failure = automaticFailure(stub);
            assertEquals(reason == Reason.REJECTED ? Delivery.REJECTED : Delivery.UNKNOWN, failure.delivery());
            assertEquals(new FailureDiagnostic.Exchange(Stage.REPLY, reason), failure.diagnostic());
            assertEquals(1, stub.opens);
        }
        for (boolean preview : List.of(false, true)) {
            var stub = new Stub();
            stub.preview = preview;
            stub.fail = "stream";
            assertEquals(preview ? Delivery.ACCEPTED : Delivery.UNKNOWN, automaticFailure(stub).delivery());
        }
    }

    @Test void failureObserverIsScopedToOneDispatchAndCannotChangeOrRepeatIt() throws Exception {
        session.preview = false;
        session.result = new Completion("failed", "SENSITIVE", FailureKind.FAILED, 0,
                9, 7, false, List.of("https://private.invalid/"), ConnectionFailure.STREAM_DISCONNECTED);
        var events = new ArrayList<FailureDiagnostic>();
        try (var agent = bind(request, session)) {
            agent.observeFailures((delivery, detail) -> {
                assertEquals(Delivery.UNKNOWN, delivery);
                events.add(detail);
                throw new IllegalStateException("SENSITIVE observer failure");
            });
            var message = new ResearchInstructions.Message("SENSITIVE role", "SENSITIVE input");
            var failure = assertThrows(RoundFailure.class, () -> agent.executeRound(message, LIMIT, IGNORE));
            assertEquals(Delivery.UNKNOWN, failure.delivery());
            assertEquals(-1, failure.inputTokens());
            assertEquals(-1, failure.outputTokens());
            assertNull(failure.getCause());
            assertEquals(new FailureDiagnostic.Turn(FailureKind.FAILED, ConnectionFailure.STREAM_DISCONNECTED, 0),
                    failure.diagnostic());
            assertFalse(failure.diagnostic().toString().contains("SENSITIVE"));
            assertFalse(failure.diagnostic().toString().contains("private"));
            assertThrows(IllegalStateException.class, () -> agent.observeFailures((delivery, detail) -> fail()));
            assertThrows(RoundFailure.class, () -> agent.executeRound(message, LIMIT, IGNORE));
            assertEquals(List.of(failure.diagnostic()), events);
            assertEquals(1, session.opens);
        }
    }

    @Test void nativeTurnObserverIsBoundToOneLiveGrantAndCannotResendOrOverrideTheResult() throws Exception {
        String thread = UUID.randomUUID().toString();
        String turn = UUID.randomUUID().toString();
        for (String[] ids : List.of(new String[]{thread, turn}, new String[]{"T", "A"},
                new String[]{"https://private.invalid/", turn}, new String[]{thread, "private@example.org"})) {
            var observed = new ArrayList<String>();
            String events = """
                    {"method":"turn/completed","params":{"threadId":"%s","turn":{"id":"%s","status":"failed","items":[]}}}
                    """.formatted(ids[0], ids[1]);
            var allowed = new AtomicBoolean(true);
            try (var pipe = new SyntheticCodexPipe();
                 var agent = new ResearchAgent(state, UUID.randomUUID(), new RuleLoader(rules), "chosen", "xhigh",
                         directory -> new ResearchSession.Native(pipe.open(directory, events, false, ids[0], ids[1]),
                                 () -> fail("No quota stop"), allowed::get), ignored -> {})) {
                assertFalse(agent.canAwaitTurn());
                agent.observeTurn((threadId, turnId) -> {
                    observed.add(threadId);
                    observed.add(turnId);
                    assertTrue(agent.canAwaitTurn());
                    allowed.set(false);
                    assertFalse(agent.canAwaitTurn());
                    allowed.set(true);
                    assertThrows(IllegalStateException.class, () -> agent.observeTurn((a, b) -> fail()));
                    throw new IllegalStateException("Observer unavailable");
                });
                var failure = assertThrows(RoundFailure.class, () -> agent.executeRound(
                        new ResearchInstructions.Message("role", "input"), LIMIT, IGNORE));
                assertEquals(Delivery.UNKNOWN, failure.delivery());
                assertEquals(new FailureDiagnostic.Turn(FailureKind.FAILED, ConnectionFailure.NONE, 0), failure.diagnostic());
                assertFalse(agent.canAwaitTurn());
                assertEquals(thread.equals(ids[0]) && turn.equals(ids[1]) ? List.of(thread, turn) : List.of(), observed);
                assertEquals("turn/start", pipe.sent(1).path("method").textValue());
                assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            }
        }
    }

    @Test void onlyStructuredRefusalsBeforeModelOutputCanReleaseAnAutomaticReservation() {
        for (var kind : FailureKind.values()) {
            if (kind == FailureKind.NONE) continue;
            for (boolean preview : List.of(false, true)) {
                var stub = new Stub();
                stub.preview = preview;
                stub.result = new Completion(kind == FailureKind.NO_FINAL_ANSWER ? "completed" : "failed",
                        "SENSITIVE", kind, 0);
                var error = automaticFailure(stub);
                var expected = switch (kind) {
                    case USAGE_LIMIT, AUTHORIZATION, MODEL, RATE_LIMIT, CONTEXT_WINDOW_EXCEEDED -> Delivery.REJECTED;
                    case RESTRICTED, UNEXPECTED_TOOL, NO_FINAL_ANSWER -> Delivery.ACCEPTED;
                    default -> Delivery.UNKNOWN;
                };
                assertEquals(preview ? Delivery.ACCEPTED : expected, error.delivery(), kind.name());
                assertEquals(new FailureDiagnostic.Turn(kind, ConnectionFailure.NONE, 0), error.diagnostic());
                assertEquals(kind == FailureKind.USAGE_LIMIT, error.usageLimited());
                if (kind == FailureKind.AUTHORIZATION) assertTrue(error.getMessage().contains("授权"));
                if (kind == FailureKind.USAGE_LIMIT) assertTrue(error.getMessage().contains("管理用量"));
            }
        }
    }

    private RoundFailure automaticFailure(Stub stub) {
        try (var agent = bind(UUID.randomUUID(), stub)) {
            var message = new ResearchInstructions.Message("SENSITIVE role", "SENSITIVE input");
            var error = assertThrows(RoundFailure.class, () -> agent.executeRound(message, LIMIT, IGNORE));
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("SENSITIVE"));
            assertEquals(1, stub.released);
            return error;
        }
    }

    @Test void activeTurnAcceptsAnInstructionWithoutResubmission() throws Exception {
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.run(7, "excerpt", LIMIT, IGNORE));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            assertTrue(agent.running());
            agent.steer("approved follow-up");
            session.finish.countDown();
            assertTrue(pending.get(5, TimeUnit.SECONDS).endsWith("final"));
            assertFalse(agent.running());
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "steer:approved follow-up", "closed"),
                    session.events);
        }
    }

    @Test void cancellationSuppressesLateDeltasAndLateSuccess() throws Exception {
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var preview = new StringBuilder();
            var pending = pool.submit(() -> agent.run(1, "excerpt", LIMIT, preview::append));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            agent.cancel();
            agent.cancel();
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertEquals("preview", preview.toString());
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "interrupt", "closed"), session.events);
        }
        assertEquals(1, session.released);
    }

    @Test void cancellationDoesNotQueueBehindAnUnacknowledgedInstruction() throws Exception {
        session.waiting = true;
        session.fail = "blocked-steer";
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.run(1, "excerpt", LIMIT, IGNORE));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            var instruction = pool.submit(() -> { agent.steer("approved"); return null; });
            assertTrue(session.steering.await(5, TimeUnit.SECONDS));
            var cancellation = pool.submit(() -> assertThrows(IOException.class, agent::cancel));
            assertTrue(cancellation.get(2, TimeUnit.SECONDS).getMessage().contains("未确认服务端中断"));
            agent.cancel();
            var stopped = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, stopped.getCause());
            var rejected = assertThrows(ExecutionException.class, () -> instruction.get(5, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, rejected.getCause());
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "steer:approved", "closed"), session.events);
            assertEquals(1, session.released);
        }
    }

    @Test void cancelWhileOpeningNeverStartsATurnEvenIfLaunchReturnsLate() throws Exception {
        var opening = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "high", directory -> {
            session.entered.countDown();
            try {
                assertTrue(session.finish.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException ignored) {
                // A process that opened just as cancellation arrived still needs to be closed.
            }
            return session;
        }, unused -> session.released++);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); opening) {
            var pending = pool.submit(() -> opening.run(1, "excerpt", LIMIT, IGNORE));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            assertFalse(opening.running());
            opening.cancel();
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertEquals(List.of("closed"), session.events);
            assertEquals(1, session.released);
        }
    }

    @Test void uncertainSteerEndsTheTurnWithoutReplayingTheInstruction() throws Exception {
        session.fail = "steer";
        session.waiting = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.run(1, "excerpt", LIMIT, IGNORE));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            var error = assertThrows(IOException.class, () -> agent.steer("approved"));
            assertFalse(error.getMessage().contains("SENSITIVE"));
            assertThrows(IOException.class, () -> agent.steer("approved"));
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "steer:approved", "closed"), session.events);
        }
    }

    @Test void rejectedStartAndRestrictedCompletionKeepTheirClaimAndOnlyShowLocalReasons() throws Exception {
        var constructor = CodexExchangeException.class.getDeclaredConstructor(Stage.class, Reason.class);
        constructor.setAccessible(true);
        for (int status : List.of(-1, 0, 403)) {
            var stub = new Stub();
            if (status < 0) stub.startError = constructor.newInstance(Stage.REPLY, Reason.REJECTED);
            else stub.result = new Completion("failed", "SENSITIVE", FailureKind.RESTRICTED, status);
            UUID id = UUID.randomUUID();
            try (var agent = bind(id, stub)) {
                var error = assertThrows(ResearchAgent.Notice.class,
                        () -> agent.run(1, "SENSITIVE draft", LIMIT, IGNORE));
                String message = error.getMessage();
                assertTrue(message.contains(status < 0 ? "明确拒绝" : "服务限制了本轮请求"));
                assertTrue(message.contains("未自动重投"));
                assertFalse(message.contains("可能已送达") || message.contains("用量") || message.contains("SENSITIVE"));
                assertNull(error.getCause());
            }
            assertEquals(status < 0 ? List.of("thread:chosen", "turn:xhigh", "closed")
                    : List.of("thread:chosen", "turn:xhigh", "await", "closed"), stub.events);
            assertEquals(1, stub.released);
            assertTrue(Files.isDirectory(stub.directory));
            var duplicate = new Stub();
            try (var retry = bind(id, duplicate)) {
                assertThrows(IOException.class, () -> retry.run(1, "draft", LIMIT, IGNORE));
                assertEquals(0, duplicate.opens);
            }
        }
    }

    @Test void droppedAckAndDisconnectedStreamRemainClaimedAfterRestart() throws Exception {
        for (String failure : List.of("start", "stream")) {
            Stub lost = new Stub();
            lost.fail = failure;
            UUID id = UUID.randomUUID();
            try (var agent = bind(id, lost)) {
                IOException error = assertThrows(IOException.class, () -> agent.run(1, "draft", LIMIT, IGNORE));
                assertTrue(error.getMessage().contains("未自动重投"));
                assertFalse(error.getMessage().contains("SENSITIVE"));
                assertNull(error.getCause());
            }
            assertEquals(1, lost.opens);
            assertEquals(1, lost.events.stream().filter("turn:xhigh"::equals).count());
            assertTrue(Files.isDirectory(lost.directory));
            var duplicate = new Stub();
            try (var retry = bind(id, duplicate)) {
                assertThrows(IOException.class, () -> retry.run(1, "draft", LIMIT, IGNORE));
                assertEquals(0, duplicate.opens);
            }
        }
    }

    @Test void missingRulesBlockLaunchAndUnsuccessfulTurnsNeverYieldText() throws Exception {
        try (var agent = bind(request, session)) {
            assertThrows(IOException.class, () -> agent.run(4, "draft", LIMIT, IGNORE));
            assertFalse(Files.exists(state));
            assertEquals(0, session.opens);
        }
        for (var completion : List.of(new Completion("failed", "SENSITIVE"), new Completion("completed", " "))) {
            var stub = new Stub();
            stub.result = completion;
            try (var agent = bind(UUID.randomUUID(), stub)) {
                IOException failure = assertThrows(IOException.class, () -> agent.run(1, "draft", LIMIT, IGNORE));
                assertFalse(failure.getMessage().contains("SENSITIVE"));
            }
        }
    }

    @Test void expiredDiscussionRejectsLatePreviewSteerAndCompletionWithoutReusingTheClaim() throws Exception {
        session.waiting = true;
        session.fail = "late";
        var preview = new StringBuilder();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var agent = bind(request, session)) {
            var pending = pool.submit(() -> agent.run(1, "draft", Duration.ofNanos(1), preview::append));
            assertTrue(session.entered.await(5, TimeUnit.SECONDS));
            try {
                assertFalse(agent.running());
                assertThrows(IOException.class, () -> agent.steer("late instruction"));
            } finally {
                session.finish.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, failure.getCause());
            assertTrue(failure.getCause().getMessage().contains("超时"));
            assertEquals("", preview.toString());
            assertEquals(List.of("thread:chosen", "turn:xhigh", "await", "closed"), session.events);
            assertEquals(1, session.released);
        }
        Stub second = new Stub();
        try (var retry = bind(request, second)) {
            assertThrows(IOException.class, () -> retry.run(1, "draft", LIMIT, IGNORE));
            assertEquals(0, second.opens);
        }
    }

    @Test void cleanupFailureCannotReturnDraftOrDiscloseProcessDiagnostics() {
        session.fail = "close";
        try (var agent = bind(request, session)) {
            var error = assertThrows(IOException.class, () -> agent.run(1, "draft", LIMIT, IGNORE));
            assertFalse(error.toString().contains("SENSITIVE"));
            assertNull(error.getCause());
            assertFalse(agent.running());
            assertEquals(1, session.released);
            assertThrows(IOException.class, () -> agent.run(1, "draft", LIMIT, IGNORE));
        }
    }

    @Test void interruptedLaunchDoesNotPassThroughPrivateDiagnostics() {
        try (var agent = new ResearchAgent(state, request, new RuleLoader(rules), "chosen", "high",
                directory -> { throw new InterruptedException("SENSITIVE " + directory); },
                unused -> session.released++)) {
            var failure = assertThrows(InterruptedException.class, () -> agent.run(1, "draft", LIMIT, IGNORE));
            assertFalse(failure.getMessage().contains("SENSITIVE"));
            assertFalse(failure.getMessage().contains(home.toString()));
            assertEquals(1, session.released);
        }
    }

    private static final class Stub implements ResearchSession {
        final List<String> events = new ArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        final CountDownLatch steering = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        int opens, released;
        Path directory;
        String input;
        String instructions;
        String fail = "";
        boolean preview = true;
        Consumer<String> listener;
        boolean waiting;
        volatile boolean allowed = true;
        Consumer<JsonNode> meter;
        Consumer<CodexQuestions.Card> display;
        boolean limited;
        Runnable onGrant = () -> { };
        IOException startError;
        Completion result = new Completion("completed", "final");

        @Override public boolean authorized() {
            onGrant.run();
            return allowed;
        }
        @Override public void observeRateLimits(Consumer<JsonNode> observer) { meter = observer; }
        @Override public void markUsageLimited() { limited = true; }
        @Override public void questions(Consumer<CodexQuestions.Card> listener, CodexQuestions.Guard guard) {
            display = listener;
        }
        @Override public void startThread(String model) { events.add("thread:" + model); }
        @Override public void startRoundThread(String model, String base) {
            events.add("round:" + model);
            instructions = base;
        }
        @Override public void steer(String text) throws IOException {
            events.add("steer:" + text);
            if (fail.equals("blocked-steer")) {
                steering.countDown();
                try {
                    assertTrue(closed.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
            }
            if (fail.equals("steer")) {
                throw new IOException("SENSITIVE");
            }
        }
        @Override public void interrupt() { events.add("interrupt"); }
        @Override public void close() {
            events.add("closed");
            closed.countDown();
            if (fail.equals("close")) throw new IllegalStateException("SENSITIVE");
        }

        @Override public void startTurn(String text, String effort) throws IOException {
            events.add("turn:" + effort);
            input = text;
            if (startError != null) throw startError;
            if (fail.equals("start")) {
                throw new IOException("SENSITIVE");
            }
        }

        @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) throws IOException {
            if (instructions == null) assertEquals(fail.equals("late") ? Duration.ofNanos(1) : LIMIT, timeout);
            else assertTrue(timeout.isPositive() && timeout.compareTo(LIMIT) < 0);
            events.add("await");
            listener = delta;
            if (fail.equals("late")) {
                long start = System.nanoTime();
                while (System.nanoTime() - start < timeout.toNanos()) Thread.onSpinWait();
            }
            if (preview) delta.accept("preview");
            entered.countDown();
            if (fail.equals("stream")) {
                throw new IOException("SENSITIVE");
            }
            if (waiting) {
                try {
                    assertTrue(finish.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException ignored) {
                    delta.accept("late");
                }
            }
            return result;
        }
    }
}
