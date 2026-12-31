package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.ResponsesJourney.AuthorGrant;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.TrialProcess;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class ProofTrialJourneyTest {
    private static final String INPUT = "Repair the draft.";
    private static final String ANSWER = """
            {"status":"INCOMPLETE","summary":"已修订","quote":"已修订","gaps":["仍待核验"],"data":{}}
            """.strip();
    private static final String HEADER = "theorem exampleTotal (n : Nat) : (n+1)*n = n*n+n := by\n";
    private static final ProofSources FILES = new ProofSources(HEADER + "  sorry\n",
            HEADER + "  rw [Nat.add_mul, Nat.one_mul]\n");
    private static final String SOURCE = "https://example.invalid/trees";
    @TempDir Path home;

    private String pendingRepair(Path profile, Notebook.Harness harness) throws Exception {
        var book = new Notebook(home, profile);
        var card = book.topics().add("Counting", "How many pairs?");
        String id = book.startReviewed(card, "", 3, harness).id();
        var first = ResearchRun.start(id, 4, 3).dispatch("v1", "fixture");
        var next = first.finish(first.pending().id(), StepReport.unverified("v1", "待修订"));
        book.saveRun(id, next.dispatch("v1", "fixture"));
        return id;
    }

    @Test void directPollsAreSeparatePaidRequestsBeforeReadingBackTheRepair() throws Exception {
        Path profile = home.resolve("profile");
        ResponsesJourney.selectDirect(profile);
        try (var advisor = SyntheticAdvisor.open(home, profile, 0)) {
            advisor.login(advisor.addAccount("合成研究账号"));
        }
        String id = pendingRepair(profile, Notebook.Harness.DIRECT);
        try (var peer = new ResponsesJourney(home, profile, id, SOURCE, FILES, SOURCE, AuthorGrant.WORKSPACE)) {
            peer.useScript(new ResearchPilot.Channel() {
                @Override public boolean valid() { return true; }
                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                    assertEquals(4, step);
                    return ANSWER;
                }
            });
            var room = peer.room;
            var provider = new ResponsesResearchProvider(room.advisor, owner(room), profile);
            execute(room, id, provider, StudioExecution.Mode.DIRECT, "gpt-6-astra", "xhigh");
            peer.verifyLedger();
            // Six planned tools, two write_stdin polls and the final response.
            assertEquals(9, BudgetLog.load(profile).receipts().size());
        }
    }

    @Test void codexPollsAreDynamicToolCallsWithinOnePaidTurn() throws Exception {
        Path profile = home.resolve("profile");
        String id = pendingRepair(profile, Notebook.Harness.CODEX);
        try (var room = CodexJourney.open(home, profile)) {
            var peer = new CodexJourney(room, SOURCE, SOURCE, AuthorGrant.WORKSPACE);
            var provider = peer.provider(id, (request, step) -> new CodexJourney.Reply(ANSWER, FILES));
            execute(room, id, provider, StudioExecution.Mode.CODEX, "chosen", "high");
            peer.verifyLedger(id);
            assertEquals(1, BudgetLog.load(profile).receipts().size());
        }
    }

    private static UUID owner(ResearchSession room) {
        return room.advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElseThrow().id();
    }

    private void execute(ResearchSession room, String id, ResearchProvider provider, StudioExecution.Mode mode,
                         String model, String effort) throws Exception {
        var child = new TrialProcess();
        try (provider; var work = PaperWorkspace.author(home, room.notebook.collection(), id, "v1",
                INPUT, "", () -> true, null)) {
            child.install(work);
            var requestId = UUID.randomUUID();
            work.commandHistory(4, requestId);
            work.restore(new ProofScratch.Draft(FILES.challenge(), HEADER + "  rfl\n"));
            var tools = work.authorTools(true);
            assertTrue(tools.proofSubmission());
            var launch = tools.definitions().stream().filter(t -> t.name().equals("exec_command"))
                    .findFirst().orElseThrow().inputSchema();
            assertTrue(launch.path("required").valueStream().anyMatch(key -> key.asText().equals("outputs")));
            assertEquals("string", launch.at("/properties/outputs/items/type").asText());
            var request = new ResearchProvider.Request(requestId, new Message("research_tools.write_file", INPUT),
                    model, effort, false, false, tools, true);
            var ticket = room.budget.begin(owner(room), id, 4, false, model, request.id());
            try (var posts = new StudioToolPosts(ticket, () -> true, tools); var session = provider.open(request)) {
                var result = session.execute(posts.control(mode));
                posts.finish(new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, result.inputTokens(), result.outputTokens()));
                assertEquals(ANSWER, result.text());
            }
            child.verify();
            assertEquals(FILES.solution(), work.draft().solution());
        }
    }
}
