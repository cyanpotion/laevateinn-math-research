package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.StudioChatTransport.Approval;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
final class StudioChatAttachmentTransportTest {
    private static final Advisor.Choice MODEL = new Advisor.Choice("chosen", "high");
    private static final String NOTE = "只在附件中出现的标记";
    private static final String ANSWER = "已核对。";
    private static final String FINISHED = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"已核对。"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String READ = """
            {"method":"item/tool/call","id":7,"params":{"threadId":"T","turnId":"A","namespace":"research_tools","callId":"read_1","tool":"read_attachment","arguments":{"document":1,"pages":[1],"format":"text"}}}
            """;
    private final SyntheticCodexCheck codex = new SyntheticCodexCheck();
    private final List<JsonNode> posts = new CopyOnWriteArrayList<>();
    private volatile Approval replaceBeforeRead;
    private HttpServer direct;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        direct = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        direct.createContext("/v1/responses", exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                String output = """
                        {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"已核对。"}]}""";
                // The same page request exercises both a live approval and one replaced after dispatch.
                if (posts.size() == 1) {
                    if (replaceBeforeRead != null) room.chat.approved = replaceBeforeRead;
                    output = """
                            {"type":"function_call","namespace":"research_tools","name":"read_attachment","status":"completed",\
                            "call_id":"read_1","arguments":"{\\"document\\":1,\\"pages\\":[1],\\"format\\":\\"text\\"}"}""";
                }
                byte[] reply = """
                        data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":3,"output_tokens":2},"output":[%s]}}

                        """.formatted(output).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        direct.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, direct.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.addAccount("合成甲");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Chat", List.of("high"))));
        room.chat.open(room);
        codex.events = FINISHED;
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (direct != null) direct.stop(0);
    }

    private Approval approve(List<ChatDocument> documents) throws IOException {
        var approval = new Approval(StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT),
                room.chat.dialogue.autoSearch(), room.chat.dialogue.current(), documents);
        room.chat.approved = approval;
        return approval;
    }

    private String send(String question, Consumer<String> delta) throws Exception {
        var history = room.chat.dialogue.context();
        codex.historyReply = history.isEmpty() ? null : "{\"id\":2,\"result\":{}}";
        return StudioChatTransport.send(room, owner, history, question, MODEL, delta,
                (id, state, request, model, search) -> {
                    assertEquals(owner, id);
                    assertEquals(MODEL, model);
                    assertEquals(room.chat.approved.autoSearch(), search);
                    var accounts = SyntheticAccounts.restore(room.profile, _ -> SyntheticAccounts.Refresh.OK);
                    accounts.select(id);
                    return codex.bindRequest(accounts, id, room.profile.resolve("unused"), state.resolve(id.toString()),
                            request, new RuleLoader(room.profile.resolve("unused")), model.slug(), model.effort(),
                            search, _ -> {});
                }).text();
    }

    private void complete(String question) throws Exception {
        var dialogue = room.chat.dialogue;
        var ticket = dialogue.begin(room, question);
        var answer = send(question, _ -> {});
        assertEquals(ANSWER, answer);
        assertTrue(dialogue.completed(room, ticket, answer));
        room.chat.approved = null;
    }

    @Test void selectedSnapshotsUseAnIsolatedThreadAndNeverEnterReplayedHistory(@TempDir Path dir) throws Exception {
        approve(List.of());
        complete("上一轮");
        var plain = codex.pipe;
        assertTrue(plain.isAlive());

        var file = Files.createDirectory(dir.resolve("private-folder")).resolve("figure.png");
        assertTrue(ImageIO.write(new BufferedImage(7, 5, BufferedImage.TYPE_INT_RGB), "png", file.toFile()));
        var picture = ChatDocument.file(file);
        var note = ChatDocument.text("notes.txt", NOTE);
        var selected = new ArrayList<>(List.of(note, picture));
        var approved = approve(selected);
        selected.clear();
        Files.delete(file);
        assertEquals(List.of(note, picture), approved.documents());
        assertThrows(UnsupportedOperationException.class, () -> approved.documents().clear());
        assertFalse(approved.toString().contains(NOTE));

        codex.events = READ + FINISHED;
        complete("请核对图文");
        var isolated = codex.pipe;
        assertNotSame(plain, isolated);
        assertFalse(plain.isAlive());
        assertFalse(isolated.isAlive());
        var thread = isolated.sent(0).path("params");
        assertEquals(BooleanNode.FALSE, thread.path("ephemeral"));
        assertEquals(Advisor.chatInstructions(approved.autoSearch(), true), thread.path("baseInstructions").asText());
        assertEquals(1, thread.at("/dynamicTools/0/tools").size());
        assertEquals("read_attachment", thread.at("/dynamicTools/0/tools/0/name").asText());
        var input = isolated.sent(2).at("/params/input");
        assertEquals(2, input.size());
        assertEquals(new ChatMaterials(approved.documents(), () -> {}).prompt("请核对图文"), input.at("/0/text").asText());
        assertFalse(input.toString().contains("private-folder"));
        assertEquals("image", input.at("/1/type").asText());
        assertEquals(picture.image(1), input.at("/1/url").asText());
        assertTrue(isolated.sent(3).at("/result/contentItems/0/text").asText().contains(NOTE));
        assertEquals(new Turn("请核对图文", ANSWER), room.chat.dialogue.context().getLast());

        codex.events = FINISHED;
        approve(List.of());
        complete("下一轮");
        var next = codex.pipe;
        assertNotSame(isolated, next);
        assertTrue(next.isAlive());
        assertFalse(next.sent(0).path("params").has("dynamicTools"));
        var restored = next.sent(1).at("/params/items");
        assertEquals(List.of("上一轮", ANSWER, "请核对图文", ANSWER),
                restored.valueStream().map(item -> item.at("/content/0/text").asText()).toList());
        assertTrue(restored.valueStream().allMatch(item -> item.path("content").size() == 1));
        assertEquals(1, next.sent(2).at("/params/input").size());
        assertEquals("下一轮", next.sent(2).at("/params/input/0/text").asText());
        assertTrue(posts.isEmpty());
    }

    @Test void evenAnIdenticalNewApprovalCannotDispatchThePreviousTurn() throws Exception {
        approve(List.of());
        complete("旧问题");
        var first = approve(List.of(ChatDocument.text("notes.txt", NOTE)));
        var next = new Approval(first.account(), first.mode(), first.autoSearch(), first.thread(), first.documents());
        assertEquals(first, next);
        codex.beforeTurn = () -> room.chat.approved = next;
        assertThrows(StudioChatTransport.Unavailable.class, () -> send("核对材料", _ -> fail()));
        assertSame(next, room.chat.approved);
        assertEquals("thread/inject_items", codex.pipe.sent(1).path("method").asText());
        assertFalse(codex.pipe.sent(1).toString().contains(NOTE));
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(2));
        assertFalse(codex.pipe.isAlive());
        assertTrue(posts.isEmpty());
    }

    @Test void replacingApprovalDuringATurnWithholdsThePreviousPageAndStopsTheToolLoop() throws Exception {
        var first = approve(List.of(ChatDocument.text("notes.txt", NOTE)));
        var next = new Approval(first.account(), first.mode(), first.autoSearch(), first.thread(), List.of());
        codex.events = READ + FINISHED;
        var replace = new ResponseActivity() {
            @Override public void activity(Phase phase) {
                if (phase == Phase.CONNECTED) room.chat.approved = next;
            }
            @Override public void accept(String text) { fail("A revoked turn cannot display an answer"); }
        };
        assertThrows(StudioChatTransport.Unavailable.class, () -> send("请核对", replace));
        assertSame(next, room.chat.approved);
        assertEquals("turn/start", codex.pipe.sent(1).path("method").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(2));
        assertFalse(codex.pipe.isAlive());
        assertTrue(posts.isEmpty());
    }

    @Test void directReadsOnlyTheCurrentSelectionAndReplaysTheOriginalQuestion() throws Exception {
        room.execution.save(CHAT, DIRECT);
        approve(List.of(ChatDocument.text("notes.txt", NOTE)));
        complete("核对附件");
        approve(List.of());
        complete("续聊");
        assertNull(codex.pipe);
        assertEquals(3, posts.size());
        var first = posts.getFirst().toString();
        assertTrue(first.contains(NOTE));
        assertTrue(first.contains("read_attachment"));
        var read = posts.get(1).at("/input/2");
        assertEquals("function_call_output", read.path("type").asText());
        assertEquals("read_1", read.path("call_id").asText());
        assertTrue(read.at("/output/0/text").asText().contains(NOTE));
        var next = posts.getLast();
        assertFalse(next.toString().contains(NOTE));
        assertFalse(next.toString().contains("read_attachment"));
        assertEquals(List.of("核对附件", "续聊"), next.path("input").valueStream()
                .filter(item -> "user".equals(item.path("role").asText()))
                .map(item -> item.path("content").asText()).toList());
    }

    @Test void directCannotFollowUpAnAttachmentReadAfterTheTurnApprovalChanges() throws Exception {
        room.execution.save(CHAT, DIRECT);
        var first = approve(List.of(ChatDocument.text("notes.txt", NOTE)));
        replaceBeforeRead = new Approval(first.account(), first.mode(), first.autoSearch(), first.thread(), List.of());
        assertThrows(Advisor.Notice.class, () -> send("核对附件", _ -> fail()));
        assertNull(codex.pipe);
        assertSame(replaceBeforeRead, room.chat.approved);
        assertEquals(1, posts.size());
        assertTrue(posts.getFirst().toString().contains(NOTE));
    }
}
