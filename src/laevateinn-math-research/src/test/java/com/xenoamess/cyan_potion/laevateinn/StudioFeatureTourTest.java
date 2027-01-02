package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.LoopbackAdvisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.*;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.runLocal;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.stream;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest.chatResponse;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in documentation captures. The UI sees synthetic data only. Never run this on a player's session. */
@EnabledIfSystemProperty(named = "laevateinn.featureTour", matches = ".+")
final class StudioFeatureTourTest {
    @TempDir Path home;
    private final LinkedBlockingQueue<HttpExchange> posts = new LinkedBlockingQueue<>();
    private Path output;
    private boolean english;
    private UUID owner;

    private String tr(String zh, String en) { return english ? en : zh; }

    private void capture(ResearchSession s, String name) throws IOException {
        s.tick();
        var target = output.resolve(name + ".png");
        try (var stream = Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW)) {
            assertTrue(ImageIO.write(s.render(), "png", stream));
        }
        System.out.println("Captured " + name);
    }

    private static void await(ResearchSession s, BooleanSupplier ready) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        do {
            s.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(12);
        } while (System.nanoTime() < end);
        fail(s.screen + " " + s.message + " cards " + s.questions.count());
    }

    private static void press(ResearchSession s, String id) {
        var point = s.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + s.screen + " " + s.message));
        int x = point.get("x").asInt(), y = point.get("y").asInt();
        if (id.startsWith("questions_")) assertTrue(point.path("nativeOnly").asBoolean());
        assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
        s.nativeRelease(x, y);
    }

    private static String call(String id, String name, JsonNode args) {
        var tool = JSON.createObjectNode().put("type", "function_call").put("call_id", id)
                .put("name", name).put("arguments", args.toString());
        return """
                data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                data: {"type":"response.output_item.done","output_index":0,"item":%2$s}

                data: {"type":"response.completed","response":{"id":"resp_%1$s","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

                """.formatted(id, tool);
    }

    private String ask(String id, String question, String first, String second) {
        var args = JSON.createObjectNode();
        args.putArray("questions").addObject().put("title", question).putArray("options").add(first).add(second);
        return call(id, "request_user_input_async", args);
    }

    private void respond(String expected, String body) throws Exception {
        try (var exchange = posts.poll(45, TimeUnit.SECONDS)) {
            assertNotNull(exchange, "Expected a local request for " + expected);
            assertTrue(read(exchange, owner).toString().contains(expected), expected);
            stream(exchange, body);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en"})
    void research(String tag) throws Exception {
        setup(tag);
        Path installed = install(home);
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var book = new Notebook(home, profile);
        var title = tr("一棵树有多少条边？", "How many edges does a tree have?");
        String id = book.start(book.topics().add(title, tr("有限树有 n 个顶点，证明它有 n − 1 条边。",
                "Show that a finite tree on n vertices has n − 1 edges.")).id(), "", 1).id();
        book.saveDraft(id, 0, title, "A tree with a single vertex has no edges. We proceed by removing a leaf.");
        book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("initial",
                tr("先确认只有一个顶点的情形，再检查归纳步骤。", "Check the one-vertex case before the induction step.")));
        var accounts = SyntheticAccounts.open(profile);
        owner = accounts.add("Demo");
        accounts.login(owner);
        accounts.select(owner);
        runLocal(home.resolve("native"), accounts.accessToken(owner), posts::add, server -> {
            var advisor = new LoopbackAdvisor().open(accounts, owner, installed, book.rules(), server);
            try (var s = new ResearchSession(home, profile, true, advisor)) {
                prepare(s, tag);
                press(s, "library");
                press(s, "book_0");
                s.budget.save(id, s.budget.template(id).replace("本篇累计请求=不限", "本篇累计请求=1"));
                capture(s, "desk");
                press(s, "auto_start");
                String answer = tr("用一条路径举例", "Use a path");
                String prompt = tr("我在检查归纳步骤。你希望用哪棵小树来说明删去叶子后发生了什么？",
                        "I’m checking the induction step. Which tree should we use to illustrate removing a leaf?");
                respond("request_user_input_async", ask("example", prompt, answer, tr("用一棵星形树", "Use a star")));
                // A new request before any click proves the question did not block the coordinator.
                try (var next = posts.poll(20, TimeUnit.SECONDS)) {
                    assertTrue(read(next, owner).toString().contains("accepted"));
                    stream(next, partial("preview", tr("单个顶点没有边。现在检查移除叶子后的连通性。",
                            "A single vertex has no edges. I’m checking connectivity after removing a leaf.")));
                    await(s, () -> s.questions.count() == 1);
                    capture(s, "arrival");
                    press(s, "questions_open");
                    press(s, "questions_choice_0");
                    capture(s, "async");
                    assertFalse(s.state().toString().contains(prompt));
                    press(s, "questions_later");
                    press(s, "desk_input");
                    s.chatText(tr("当前进展如何了？", "How far have you got?"));
                    capture(s, "aside");
                    press(s, "questions_open");
                    press(s, "questions_send");
                    await(s, () -> s.questions.count() == 0);
                    try (var follow = posts.poll(25, TimeUnit.SECONDS)) {
                        var request = read(follow, owner).toString();
                        assertTrue(request.contains("send_user_message_question_reply") && request.contains(answer));
                        assertFalse(request.contains(tr("当前进展如何了", "How far have you got")));
                        capture(s, "answered");
                        stream(follow, ask("late", tr("最后要附一张小图吗？", "Should I add a sketch at the end?"),
                                tr("附一张路径图", "Include a path diagram"), tr("先保留文字证明", "Keep just the proof")));
                    }
                    respond("accepted", reply(true).replace("已核对单个顶点的情形。",
                            tr("已核对单个顶点的情形。", "Checked the one-vertex case.")));
                }
                await(s, () -> !s.automating() || !posts.isEmpty());
                assertTrue(posts.isEmpty(), "Unexpected synthetic POST");
                assertEquals(1, s.questions.count(), "Expected the remaining late card");
                assertEquals(1, s.run.requirementCount());
                press(s, "questions_open");
                press(s, "questions_choice_0");
                capture(s, "late");
                press(s, "questions_insert");
                assertTrue(s.questions.showing(), "Never overwrite the aside");
                capture(s, "occupied");
                press(s, "questions_later");
                press(s, "desk_input");
                s.chatKey(org.lwjgl.glfw.GLFW.GLFW_KEY_A, org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL);
                s.chatKey(org.lwjgl.glfw.GLFW.GLFW_KEY_BACKSPACE, 0);
                press(s, "questions_open");
                press(s, "questions_insert");
                assertFalse(s.questions.showing());
                capture(s, "draft");
                assertTrue(posts.isEmpty());
            }
        });
    }

    private void setup(String tag) throws IOException {
        english = tag.equals("en");
        output = Files.createDirectories(Path.of(System.getProperty("laevateinn.featureTour")).resolve(tag));
    }

    private static void prepare(ResearchSession s, String tag) {
        s.accounts.refresh.close();
        s.nativeEditor();
        assertTrue(s.language.texts().setLanguage(tag));
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en"})
    void conversation(String tag) throws Exception {
        setup(tag);
        var installed = install(home);
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var book = new Notebook(home, profile);
        var accounts = SyntheticAccounts.open(profile);
        owner = accounts.add("Demo");
        accounts.login(owner);
        accounts.select(owner);
        runLocal(home.resolve("native"), accounts.accessToken(owner), posts::add, server -> {
            var advisor = new LoopbackAdvisor().open(accounts, owner, installed, book.rules(), server);
            try (var s = new ResearchSession(home, profile, true, advisor)) {
                prepare(s, tag);
                press(s, "chat");
                press(s, "chat_search");
                s.chatText(tr("有个证明我想自己做。你能给我一点提示吗？",
                        "I want to find the proof myself. Could you give me a hint?"));
                press(s, "chat_send");
                var prompt = JSON.createObjectNode();
                var question = prompt.putArray("questions").addObject().put("id", "tree")
                        .put("header", tr("树的叶子", "Leaves of a tree"))
                        .put("question", tr("先从哪一步开始？", "Where would you like to start?"));
                var options = question.putArray("options");
                String label = tr("选一条最长的路", "Pick a longest path");
                options.addObject().put("label", label)
                        .put("description", tr("看看它的两个端点", "Look at its two ends"));
                options.addObject().put("label", tr("先画图", "Draw a few examples"))
                        .put("description", tr("找出四个顶点的树", "Start with four vertices"));
                respond("request_user_input", call("tree", "request_user_input", prompt));
                await(s, () -> s.questions.count() == 1);
                capture(s, "chat");
                press(s, "questions_open");
                press(s, "questions_choice_0");
                capture(s, "wait");
                assertTrue(posts.isEmpty());
                press(s, "questions_send");
                respond(label, call("note", "send_message_to_user_async", JSON.createObjectNode()
                        .put("message", tr("我正在画一条最长路，先标出两个端点。", "I’m drawing a longest path and marking both ends."))));
                await(s, () -> s.questions.count() == 1 && !posts.isEmpty());
                press(s, "questions_open");
                capture(s, "notice");
                press(s, "questions_close");
                var plan = JSON.createObjectNode();
                var steps = plan.putArray("plan");
                steps.addObject().put("step", tr("选取最长路", "Choose a longest path")).put("status", "completed");
                steps.addObject().put("step", tr("检查端点的邻居", "Check the neighbours of an endpoint")).put("status", "in_progress");
                steps.addObject().put("step", tr("考虑是否形成环", "Check for a cycle")).put("status", "pending");
                respond("send_message_to_user_async", call("outline", "update_plan", plan));
                try (var next = posts.poll(20, TimeUnit.SECONDS)) {
                    read(next, owner);
                    await(s, () -> s.questions.count() == 0);
                    String answer = tr("有意思！把手指放在这条路的一个端点。假设它还有一个邻居。这个邻居在路上，还是在路外？",
                            "Interesting! Put your finger on one endpoint. Suppose it has another neighbour. Is that neighbour on the path or outside it?");
                    stream(next, chatResponse(answer, null, null));
                    await(s, () -> !s.chat.busy() && s.questions.count() == 1);
                    assertTrue(s.chat.dialogue.turns().getLast().question().contains(label));
                }
                capture(s, "chat-return");
                press(s, "questions_open");
                capture(s, "plan");
                press(s, "questions_revise");
                assertFalse(s.chat.blankDraft());
                capture(s, "plan-draft");
                String activity = s.state().path("controls").valueStream().map(button -> button.path("id").asText())
                        .filter(name -> name.startsWith("chat_activity_")).findFirst().orElseThrow();
                press(s, activity);
                capture(s, "activity");
                assertTrue(posts.isEmpty());
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en"})
    void settings(String tag) throws Exception {
        setup(tag);
        var game = Files.createDirectory(home.resolve("game"));
        install(game);
        var profile = Files.createDirectory(home.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), home.resolve("library").toString());
        try (var s = new ResearchSession(game, profile, true)) {
            prepare(s, tag);
            s.network.save("127.0.0.1:1");
            press(s, "settings");
            press(s, "verify_codex");
            await(s, () -> !s.state().path("busy").asBoolean());
            assertTrue(s.displayMessage().contains(tr("已读取实时音色目录", "Realtime voices listed")));
            capture(s, "check");
            press(s, "more");
            press(s, "voice_options");
            capture(s, "voice");
            assertFalse(s.state().path("voiceEnabled").asBoolean());
        }
    }
}
