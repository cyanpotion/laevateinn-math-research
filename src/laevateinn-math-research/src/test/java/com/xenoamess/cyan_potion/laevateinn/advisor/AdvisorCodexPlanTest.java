package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.node.BooleanNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.Delivery;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.RoundFailure;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class AdvisorCodexPlanTest {
    private static final String METER = """
            {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
            """;
    private static final String PREVIEW = """
            {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"12"}}
            """;
    private static final String FINAL = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"　12 "}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    @TempDir Path home;
    private final SyntheticCodexCheck server = new SyntheticCodexCheck();
    private ChatGptAccounts accounts;
    private Advisor advisor;
    private Profile approved;
    private Advisor.Choice choice;
    private NetworkProxy network;
    private Path state;

    @BeforeEach void open() throws Exception {
        accounts = SyntheticAccounts.open(home);
        accounts.login(accounts.add("甲"));
        accounts.login(accounts.add("乙"));
        var client = LoopbackResponses.open(0);
        advisor = new Advisor(new RuleLoader(home.resolve("missing-rules")), accounts,
                id -> new AdvisorService.Registered(accounts, id, client), false, server::bind);
        assertTrue(advisor.followPriority());
        approved = advisor.profiles().getFirst();
        advisor.seedModels(approved, List.of(new Model("chosen", "Model", List.of("high", "xhigh"))));
        advisor.select("chosen", "high");
        choice = advisor.resolveChoice(null);
        network = new NetworkProxy(home);
        network.save("直连");
        state = home.resolve("checks");
        server.events = FINAL;
    }

    @AfterEach void close() {
        advisor.close();
    }

    private boolean submit() throws IOException, InterruptedException {
        return advisor.checkCodexPlan(approved, choice, home.resolve("unused"), state, network);
    }

    @Test void oneFreshThreadPerApprovalSendsOnlyThePreviewAndUsesTheFinalAnswer() throws Exception {
        server.events = METER + FINAL;
        assertTrue(submit());
        assertFalse(server.pipe.isAlive());
        assertNotSame(CodexNetwork.SYSTEM, server.route);
        assertTrue(advisor.usageHint().contains("80%"));
        assertTrue(advisor.profiles().getLast().windows().isEmpty());
        var thread = server.pipe.sent(0);
        assertEquals("thread/start", thread.path("method").textValue());
        assertEquals(BooleanNode.FALSE, thread.at("/params/ephemeral"));
        assertEquals("只回答一个整数。", thread.at("/params/baseInstructions").textValue());
        assertEquals(choice.slug(), thread.at("/params/model").textValue());
        var turn = server.pipe.sent(1);
        assertEquals("turn/start", turn.path("method").textValue());
        assertEquals(choice.effort(), turn.at("/params/effort").textValue());
        assertEquals(1, turn.at("/params/input").size());
        assertEquals("只回答一个整数。三行四列共有多少格？", turn.at("/params/input/0/text").textValue());
        assertFalse(turn.at("/params/sandboxPolicy/networkAccess").asBoolean(true));
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));

        server.events = PREVIEW + FINAL.replace("　12 ", "12。private");
        assertFalse(submit());
        assertEquals(choice, advisor.resolveChoice(null));
        try (var claims = Files.list(state.resolve(approved.id().toString()))) {
            assertEquals(2, claims.map(path -> UUID.fromString(path.getFileName().toString())).distinct().count());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void preservesStructuredFailureAndNeverRetriesOrDisplaysText(boolean quota) throws Exception {
        server.events = PREVIEW + """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],"error":{"message":"private","codexErrorInfo":"%s"}}}}
                """.formatted(quota ? "usageLimitExceeded" : "rateLimitExceeded");
        var failure = assertThrows(RoundFailure.class, this::submit);
        assertEquals(Delivery.ACCEPTED, failure.delivery());
        assertEquals(quota, failure.usageLimited());
        assertEquals(!quota, failure.rateLimited());
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(server.pipe.isAlive());
        assertEquals(quota, SyntheticAccounts.open(home).profiles().getFirst().usageLimited());
        assertTrue(advisor.profiles().getLast().availableForNewTask());
        assertEquals(approved.id(), advisor.selectedAccount().orElseThrow());
    }

    @Test void priorityReloginAndExternalUsageStopInvalidateThePreviewBeforeLaunch() throws Exception {
        advisor.moveAccount(approved.id(), 1);
        assertThrows(Advisor.Notice.class, this::submit);
        advisor.moveAccount(approved.id(), 0);
        assertEquals(approved.identity().orElseThrow(), accounts.login(approved.id()));
        assertThrows(Advisor.Notice.class, this::submit);
        approved = advisor.profiles().getFirst();
        SyntheticAccounts.open(home).markUsageLimited(approved.id());
        assertThrows(Advisor.Notice.class, this::submit);
        assertTrue(advisor.usageLimited());
        assertFalse(Files.exists(state));
    }

    @Test void aChangedEffortBetweenThreadAndTurnStopsBeforeDispatch() {
        server.beforeTurn = () -> advisor.select("chosen", "xhigh");
        var failure = assertThrows(RoundFailure.class, this::submit);
        assertEquals(Delivery.REJECTED, failure.delivery());
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(1));
        assertFalse(server.pipe.isAlive());
    }

    @Test void rechecksThePreviewAfterProcessCleanupBeforeAcceptingTheAnswer() {
        server.released = () -> advisor.select("chosen", "xhigh");
        assertThrows(Advisor.Notice.class, this::submit);
        assertFalse(server.pipe.isAlive());
    }

    @Test void damagedNetworkSettingsReleaseTheAgentWithoutStartingAProcess() throws Exception {
        Files.writeString(home.resolve("network/proxy.tsv"), "private");
        network = new NetworkProxy(home);
        assertTrue(network.damaged());
        var failure = assertThrows(Advisor.Notice.class, this::submit);
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(Files.exists(state));
        assertNull(server.pipe);
        advisor.moveAccount(approved.id(), 1);
        assertTrue(advisor.followPriority());
    }

    @Test void cancellationClosesTheProcessAndReleasesBothRequestAndRegistration() throws Exception {
        server.events = PREVIEW + METER;
        var request = new FutureTask<>(this::submit);
        var worker = Thread.startVirtualThread(request);
        try {
            // The meter is observed only after turn/start and the preview have arrived.
            while (advisor.profiles().getFirst().windows().isEmpty() && !request.isDone()) Thread.sleep(10);
            assertFalse(request.isDone());
        } finally {
            worker.interrupt();
            assertTrue(worker.join(Duration.ofSeconds(10)));
        }
        var stopped = assertThrows(ExecutionException.class, request::get);
        assertEquals(Delivery.ACCEPTED, assertInstanceOf(RoundFailure.class, stopped.getCause()).delivery());
        assertFalse(server.pipe.isAlive());
        advisor.moveAccount(approved.id(), 1);
        assertTrue(advisor.followPriority());
    }
}
