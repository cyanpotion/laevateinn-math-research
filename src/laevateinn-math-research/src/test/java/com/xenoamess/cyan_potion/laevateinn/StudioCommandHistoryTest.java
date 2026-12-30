package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewMaterials;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The provider is local. Both channel modes use the real paper workspace, command runner and review grant. */
class StudioCommandHistoryTest {
    private static final String ARTICLE = "A singleton tree has no edges.";
    private static final String DIRECTORY = "history/commands/step-4/";
    private static final String MARKER = "proof-calculation-173";

    @ParameterizedTest @EnumSource(StudioExecution.Mode.class)
    void onlyTheCoordinatorCanRecoverThePreviousCommand(StudioExecution.Mode mode, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        if (mode == StudioExecution.Mode.DIRECT)
            new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            advisor.login(advisor.addAccount("合成测试"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("fixture", "Test", List.of("high"))));
            advisor.select("fixture", "high");
            var book = room.notebook;
            var card = book.topics().add("Trees", "How many edges?");
            var paper = book.startReviewed(card, "", 10, Notebook.Harness.valueOf(mode.name())).id();
            book.saveDraft(paper, 0, "Trees", ARTICLE);
            String revision = Stage.revisionOf(book, paper);
            var provider = new Local(mode);
            try (var channel = new StudioChannel(room, paper, profile, 70, 4, new ResearchRoutes(List.of(provider)))) {
                assertEquals(mode, channel.mode());
                var first = channel.coordinateProof(provider.first, new Message("Calculate.", ARTICLE), revision, null);
                assertEquals("calculated", first.text());
                var second = channel.coordinateProof(UUID.randomUUID(), new Message("Check.", "Read the previous result."),
                        revision, null);
                assertEquals("recovered", second.text());

                var calls = ResearchRun.CallIds.random();
                book.saveRun(paper, ResearchRun.start(paper, 5, 10).dispatch(revision, "review-rules", calls));
                var evidence = new ReviewMaterials(revision, Map.of("article.txt", ARTICLE), "Read the article.");
                var review = channel.reviewObserved(calls.independent(), new Message("Review.", "Check the claim."),
                        5, evidence);
                assertEquals("reviewed", review.text());
            }
        }
    }

    private static final class Local implements ResearchProvider {
        private final StudioExecution.Mode mode;
        private final UUID first = UUID.randomUUID();
        private String path;

        Local(StudioExecution.Mode mode) { this.mode = mode; }
        @Override public String id() { return "local"; }
        @Override public String label() { return "Command history fixture"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }

        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    control.check();
                    assertEquals(mode == StudioExecution.Mode.DIRECT, control.posts() != null);
                    if (control.posts() != null) control.posts().beforeTool(12, 4);
                    String answer = request.independent() ? review(request) : coordinate(request, control);
                    if (control.posts() != null) control.posts().next();
                    control.check();
                    return new Result(answer, request.search() ? List.of("https://example.test/trees") : List.of(), 9, 2);
                }
                @Override public void close() { }
            };
        }

        private String coordinate(Request request, Control control) throws IOException, InterruptedException {
            var tools = request.tools();
            String help = request.message().instructions();
            assertTrue(help.contains(DIRECTORY + request.id() + "/"));
            assertTrue(help.contains("list_files") && help.contains("read_file"));
            if (first.equals(request.id())) {
                String reply = tools.call("calculate", "run_shell", args().put("command", "echo " + MARKER));
                assertTrue(reply.startsWith("exit=0\n") && reply.contains(MARKER), reply);
                return "calculated";
            }
            assertFalse(help.contains(MARKER) || request.message().input().contains(MARKER));
            String files = tools.call("list", "list_files", args().putNull("offset"));
            path = files.lines().filter(line -> line.startsWith(DIRECTORY + first + "/")).findFirst().orElseThrow();
            // The direct model learns the archived filename only after receiving the listing.
            if (control.posts() != null) {
                control.posts().next();
                control.check();
                control.posts().beforeTool(10, 3);
            }
            String saved = tools.call("replay", "read_file", read(path));
            assertEquals("exit=0\n" + MARKER, saved.strip());
            return "recovered";
        }

        private String review(Request request) throws IOException, InterruptedException {
            assertNotNull(path);
            String prompt = request.message().instructions() + "\n" + request.message().input();
            assertFalse(prompt.contains(DIRECTORY) || prompt.contains(MARKER));
            var tools = request.tools();
            assertTrue(tools.readOnlyReview());
            assertEquals(ARTICLE, tools.call("approved", "read_evidence", read("article.txt")));
            assertThrows(IOException.class, () -> tools.call("archive", "read_evidence", read(path)));
            assertThrows(IOException.class, () -> tools.call("workspace", "read_file", read(path)));
            return "reviewed";
        }

        private static ObjectNode args() { return JsonNodeFactory.instance.objectNode(); }
        private static ObjectNode read(String path) {
            return args().put("path", path).putNull("offset").putNull("length");
        }
    }
}
