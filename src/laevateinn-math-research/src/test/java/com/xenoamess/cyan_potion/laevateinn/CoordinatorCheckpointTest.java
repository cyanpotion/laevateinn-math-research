package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Control;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic accounts and a local Responses fixture only. */
class CoordinatorCheckpointTest {
    @TempDir Path home;
    private ResearchSession room;
    private StudioProviders.Manuscript paper;
    private UUID owner;

    @BeforeEach void setUp() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.profiles().isEmpty() ? advisor.addAccount("Synthetic") : advisor.profiles().getFirst().id();
        advisor.login(owner);
        advisor.followPriority();
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-5.4", "Test", List.of("high"))));
        var book = room.notebook;
        var topic = book.topics().add("Trees", "Count the edges of a tree.");
        var id = book.startReviewed(topic, "", 3, Notebook.Harness.CODEX).id();
        book.saveRun(id, ResearchRun.start(id, 1, 3).dispatch("opening-" + id, "rules"));
        paper = new StudioProviders.Manuscript(room, book.store(), id, owner);
    }

    @AfterEach void tearDown() {
        if (room != null) room.close();
    }

    @Test void staleOrCrossPaperEditsCannotConsumeAnotherWritersCheckpoint() throws Exception {
        var first = new Binding(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64), "b".repeat(64));
        var next = new Binding(first.request(), first.thread(), "c".repeat(64), first.settings());
        var other = new StudioProviders.Manuscript(room, paper.store(), "other", owner);
        assertNull(CoordinatorCheckpoint.read(paper));
        var detail = new CoordinatorCheckpoint.Detail(first, new Advisor.Choice("gpt-5.4", "high"), false);
        CoordinatorCheckpoint.save(paper, detail);
        assertThrows(IOException.class, () -> CoordinatorCheckpoint.save(paper, detail));
        assertNull(CoordinatorCheckpoint.read(other));
        assertThrows(IOException.class, () -> CoordinatorCheckpoint.replace(other, first, next));
        CoordinatorCheckpoint.replace(paper, first, next);
        assertThrows(IOException.class, () -> CoordinatorCheckpoint.replace(paper, first, null));
        assertEquals(next, CoordinatorCheckpoint.read(paper));
        CoordinatorCheckpoint.replace(paper, next, null);
        assertNull(CoordinatorCheckpoint.read(paper));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void freshProcessesResumeOnlyWhenTheCurrentPaperAndToolGrantMatch() throws Exception {
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var root = paper.directory().resolve(owner.toString());
        var posts = new AtomicInteger();
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object");
        schema.putObject("properties");
        var definition = new ResearchTools.Definition("check_draft", "Read the synthetic draft", schema);
        UUID original = null;
        for (int n : List.of(1, 2, 3)) {
            var id = UUID.randomUUID();
            var message = new Message("Current rules", "Approved input " + n);
            var tools = new ResearchTools(List.of(definition), (name, args) -> fail("Unexpected tool call"), n == 3);
            var request = new Request(id, message, "gpt-5.4", "high", false, false, tools, true);
            CodexRoundProbeTest.runLocal(root.resolve(id.toString()), accounts.accessToken(owner), exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    posts.incrementAndGet();
                    CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse("Done.", null, null));
                }
            }, server -> {
                try (var provider = new CodexResearchProvider(r -> SyntheticDiscussion.bind(accounts, owner,
                        home.resolve("claims"), id, room.notebook.rules(), server), room.network, false, true, paper);
                     var session = provider.open(request)) {
                    assertEquals("Done.", session.execute(new Control(() -> true, () -> Duration.ofSeconds(30))).text());
                }
            });
            var current = CoordinatorCheckpoint.read(paper);
            assertNotNull(current);
            assertEquals(id, current.request());
            if (n == 1) original = current.thread();
            else if (n == 2) assertEquals(original, current.thread());
            else assertNotEquals(original, current.thread());
        }
        ProjectCodex.sync(room.notebook.store().open(paper.id()).directory());
        assertEquals(3, posts.get());
    }
}
