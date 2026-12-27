package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.Delivery;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.RoundFailure;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Real stdio frames, local registrations and one fresh process per approved request. */
class CodexUsageStopTest {
    private static final String STOP = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],"error":{"message":"private usageLimitExceeded","codexErrorInfo":"usageLimitExceeded"}}}}
            """;
    private static final String MESSAGE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"commentary","text":"private progress"}}}
            """;
    private static final String COUNTS = """
            {"inputTokens":4,"outputTokens":2,"cachedInputTokens":0,"reasoningOutputTokens":1,"totalTokens":6}""";
    private static final String USAGE = """
            {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":%s,"last":%s}}}
            """.formatted(COUNTS, COUNTS);

    @TempDir Path home;
    private RuleLoader rules;

    @BeforeEach void prepare() throws IOException {
        Path dir = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(dir.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"1":["paper.md"]}}
                """);
        Files.writeString(dir.resolve("common.md"), "Shared guidelines");
        Files.writeString(dir.resolve("paper.md"), "Discussion rules");
        rules = new RuleLoader(dir);
    }

    private IOException submit(boolean discussion, String events, ResearchSession.UsageStop pause,
                               Consumer<String> preview) throws Exception {
        try (var pipe = new SyntheticCodexPipe();
             var agent = new ResearchAgent(home, UUID.randomUUID(), rules, "chosen", "high",
                     directory -> new ResearchSession.Native(pipe.open(directory, events), pause, () -> true),
                     ignored -> {})) {
            var timeout = Duration.ofSeconds(5);
            var failure = assertThrows(IOException.class, () -> {
                if (discussion) agent.run(1, "private question", timeout, preview);
                else agent.executeMeteredRound(new Message("private role", "private request"), timeout, preview);
            });
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
            assertFalse(pipe.isAlive());
            var start = pipe.sent(0);
            assertEquals("thread/start", start.get("method").textValue());
            assertFalse(start.path("params").has("threadId"));
            assertEquals(!discussion, start.path("params").has("baseInstructions"));
            assertEquals("turn/start", pipe.sent(1).get("method").textValue());
            return failure;
        }
    }

    @Test void explicitStopIsDurableForTheOwnerBeforeEitherCallerSeesRejection() throws Exception {
        for (boolean discussion : List.of(true, false)) {
            Path root = home.resolve("roster-" + discussion);
            var accounts = SyntheticAccounts.open(root);
            var owner = accounts.add("original");
            var other = accounts.add("second");
            accounts.login(owner);
            accounts.login(other);
            accounts.select(owner);
            var failure = assertInstanceOf(RoundFailure.class,
                    submit(discussion, STOP, () -> accounts.markUsageLimited(owner), ignored -> fail()));
            assertTrue(failure.usageLimited());
            assertFalse(failure.rateLimited());
            assertEquals(Delivery.REJECTED, failure.delivery());
            assertEquals(other, accounts.preferredForNewTask().orElseThrow());
            var restored = SyntheticAccounts.open(root).profiles();
            assertTrue(restored.getFirst().usageLimited());
            assertFalse(restored.getLast().usageLimited());
        }
    }

    @Test void aStopAfterModelOutputCannotReportRejectionEvenIfNoDeltaWasDelivered() throws Exception {
        String snapshot = STOP.replace("\"items\":[]", """
                "items":[{"type":"agentMessage","id":"m","text":"private progress"}]""");
        for (String frames : List.of(MESSAGE + STOP, USAGE + STOP, snapshot)) {
            for (boolean discussion : List.of(false, true)) {
                var stops = new AtomicInteger();
                var failure = assertInstanceOf(RoundFailure.class,
                        submit(discussion, frames, stops::incrementAndGet, ignored -> fail()));
                assertEquals(1, stops.get());
                assertTrue(failure.usageLimited());
                assertEquals(Delivery.ACCEPTED, failure.delivery());
            }
        }
    }

    @Test void staleMessagesAndUnverifiedCountsAreNeverEvidenceOfAcceptance() throws Exception {
        String unrelated = MESSAGE.replace("\"A\"", "\"old\"") + USAGE.replace("\"T\"", "\"old\"");
        String invalid = USAGE.replace("\"totalTokens\":6", "\"totalTokens\":9");
        String nullDelta = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":null}}
                """;
        for (String prefix : List.of(unrelated, invalid, nullDelta, MESSAGE.replace("private progress", ""))) {
            var failure = assertInstanceOf(RoundFailure.class,
                    submit(false, prefix + STOP, () -> {}, ignored -> fail()));
            assertEquals(Delivery.REJECTED, failure.delivery());
            assertTrue(failure.usageLimited());
        }
    }

    @Test void aStructuredRateLimitPreservesDeliveryWithoutPausingTheAccount() throws Exception {
        for (boolean discussion : List.of(true, false)) {
            for (String info : List.of("\"rateLimitExceeded\"", "{\"httpConnectionFailed\":{\"httpStatusCode\":429}}",
                    "{\"responseTooManyFailedAttempts\":{\"httpStatusCode\":429}}")) {
                for (String before : List.of("", MESSAGE, USAGE)) {
                    var failure = assertInstanceOf(RoundFailure.class,
                            submit(discussion, before + STOP.replace("\"usageLimitExceeded\"", info),
                                    () -> fail("A rate limit cannot pause the registration"), ignored -> fail()));
                    assertTrue(failure.rateLimited());
                    assertFalse(failure.usageLimited());
                    assertEquals(before.isEmpty() ? Delivery.REJECTED : Delivery.ACCEPTED, failure.delivery());
                    assertTrue(failure.getMessage().contains("核对用量"));
                }
            }
        }
    }

    @Test void untrustedDiagnosticsCannotEstablishEitherLimit() throws Exception {
        for (boolean discussion : List.of(true, false)) {
            for (String info : List.of("null", "\"unauthorized\"", "{\"httpConnectionFailed\":{\"httpStatusCode\":503}}")) {
                String frames = STOP.replace("\"usageLimitExceeded\"", info)
                        .replace("private usageLimitExceeded", "private rateLimitExceeded 429 usageLimitExceeded");
                var failure = submit(discussion, frames, () -> fail("No explicit usage stop"), ignored -> fail());
                if (discussion) assertFalse(failure instanceof RoundFailure);
                else {
                    var round = assertInstanceOf(RoundFailure.class, failure);
                    assertFalse(round.usageLimited());
                    assertFalse(round.rateLimited());
                }
            }
        }
    }

    @Test void aFailedPauseWriteCannotDiscardAConfirmedStopOrEarlierDeliveryEvidence() throws Exception {
        String preview = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"preview"}}
                """;
        for (boolean discussion : List.of(true, false)) {
            var failure = assertInstanceOf(RoundFailure.class, submit(discussion, preview + STOP,
                    () -> { throw new IOException("private path"); }, part -> assertEquals("preview", part)));
            assertTrue(failure.usageLimited());
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertTrue(failure.getMessage().contains("未写入"));
        }
    }
}
