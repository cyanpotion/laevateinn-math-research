package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class DirectCommandHistoryJourneyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MARKER = "proof-result-173";
    private final UUID first = UUID.randomUUID();
    private final String directory = "history/commands/step-4/" + first + "/";
    private final List<Post> posts = new CopyOnWriteArrayList<>();

    private record Post(UUID id, JsonNode body) {
        JsonNode input() { return body.required("input"); }
        String output() { return input().get(input().size() - 1).path("output").asText(); }
    }

    @Test void reconnectReusesOneCommandAndOnlyAnAuthorizedLaterTurnCanReadIt(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var id = UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                posts.add(new Post(id, JSON.readTree(exchange.getRequestBody())));
                if (posts.size() > 7) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var bytes = response(posts.size(), home, profile).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.accounts.refresh.close();
            var advisor = room.advisor;
            advisor.login(advisor.addAccount("合成测试"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
            advisor.select("chosen", "high");
            var book = room.notebook;
            var card = book.topics().add("Trees", "How many edges?");
            var paper = book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
            book.saveDraft(paper, 0, "Trees", "A singleton tree has no edges.");
            var revision = Stage.revisionOf(book, paper);
            var work = book.store().open(paper).directory().resolve("private/workspace");
            try (var channel = new StudioChannel(room, paper, profile, 70, 4)) {
                var calculate = new Message("Calculate.", "Check the claim.");
                assertEquals("done", channel.coordinateProof(first, calculate, revision, null).text());
                assertEquals(3, posts.size());
                assertEquals(first, posts.getFirst().id());
                var interrupted = posts.get(1);
                assertEquals("exit=0\n" + MARKER, interrupted.output().strip());
                assertEquals(interrupted.input(), posts.get(2).input());
                assertEquals(interrupted.id(), BudgetLog.load(profile).receipts().get(2).reconnectOf());
                assertTrue(BudgetLog.responseStop(profile, interrupted.id()).orElseThrow().reconnectAllowed());
                assertEquals(List.of("invoked"), Files.readAllLines(work.resolve("runs.txt")));
                var archive = onlyArchive(work);
                assertTrue(archive.startsWith(work.resolve(directory)));
                assertEquals(interrupted.output(), Files.readString(archive));

                var read = new Message("Check.", "Read the previous calculation.");
                var next = UUID.randomUUID();
                assertEquals("done", channel.coordinateProof(next, read, revision, null).text());
                assertEquals(6, posts.size());
                assertEquals(next, posts.get(3).id());
                assertFalse(posts.get(3).body().toString().contains(MARKER));
                assertEquals(archive, work.resolve(listedPath()));
                assertEquals(interrupted.output(), posts.get(5).output());

                // The last response requests the same file after the player invalidates this delegation.
                var stopped = assertThrows(Unavailable.class,
                        () -> channel.coordinateProof(UUID.randomUUID(), read, revision, null));
                assertEquals(Delivery.ACCEPTED, stopped.delivery());
                assertFalse(channel.valid());
                var refused = assertThrows(Unavailable.class,
                        () -> channel.coordinateProof(UUID.randomUUID(), read, revision, null));
                assertEquals(Delivery.REJECTED, refused.delivery());
                assertEquals(7, posts.size());
                assertFalse(posts.getLast().body().toString().contains(MARKER));
                assertEquals(7, BudgetLog.load(profile).receipts().size());
                assertEquals(archive, onlyArchive(work));
                assertEquals(interrupted.output(), Files.readString(archive));
                assertTrue(Files.notExists(home.resolve("research-workspaces")));
            }
        } finally {
            server.stop(0);
        }
    }

    private static Path onlyArchive(Path work) throws IOException {
        try (var files = Files.walk(work.resolve("history/commands"))) {
            var records = files.filter(Files::isRegularFile).toList();
            assertEquals(1, records.size());
            return records.getFirst();
        }
    }

    private String listedPath() {
        return posts.get(4).output().lines().filter(line -> line.startsWith(directory)).findFirst().orElse("missing");
    }

    private String response(int n, Path home, Path profile) throws IOException {
        if (n == 2) return """
                data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_interrupted"}}

                """;
        var event = JSON.createObjectNode().put("type", "response.completed").put("sequence_number", 0);
        var response = event.putObject("response").put("id", "resp_" + n).put("status", "completed");
        response.putObject("usage").put("input_tokens", 11).put("output_tokens", 5);
        var item = response.putArray("output").addObject().put("status", "completed");
        if (n == 3 || n == 6) {
            item.put("type", "message").put("role", "assistant").putArray("content").addObject()
                    .put("type", "output_text").put("text", "done");
        } else {
            if (n == 7) {
                var rules = new RuleSelection(home, profile);
                rules.choosePrivate(Files.createDirectory(home.resolve("local-rules")));
                rules.useBundled();
            }
            var args = JSON.createObjectNode();
            String tool = switch (n) {
                case 1 -> {
                    args.put("command", "echo invoked>>runs.txt&& echo " + MARKER);
                    yield "run_shell";
                }
                case 4 -> {
                    args.putNull("offset");
                    yield "list_files";
                }
                case 5, 7 -> {
                    args.put("path", listedPath()).putNull("offset").putNull("length");
                    yield "read_file";
                }
                default -> throw new IOException("Unexpected request " + n);
            };
            item.put("type", "function_call").put("namespace", "research_tools").put("name", tool)
                    .put("id", "fc_" + n).put("call_id", "call_" + n).put("arguments", args.toString());
        }
        return "data: " + event + "\n\n";
    }
}
