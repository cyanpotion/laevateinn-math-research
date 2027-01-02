package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class CodexAppServerWorkspaceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PAPER = "synthetic-author-only";
    private static final String PAGE = "https://example.org/reference";

    @Test void identicalSchemasCannotMoveAnIndependentGrantIntoAnAuthorThread(@TempDir Path root) throws Exception {
        var review = ResearchTools.reviewEvidence(Map.of("article.txt", "anonymous"), () -> true);
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, "")) {
            server.enableResearchTools(review);
            assertThrows(IllegalStateException.class, () -> server.startCoordinatorThread("chosen", 0, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(0));
        }
        var author = new ResearchTools(review.definitions(), (_, _) -> PAPER);
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, "")) {
            server.enableResearchTools(author);
            server.startCoordinatorThread("chosen", 0, 0);
            assertThrows(IllegalStateException.class,
                    () -> server.startCoordinatorTurn("Instructions", "Question", "high", review));
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
        }
    }

    /** Exercise the 0.180.0 conversion from Responses events to app-server items and a turn summary. */
    @Test @Timeout(60)
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void writerReportsPublicMessagesBeforeTheFinalAnswer(@TempDir Path root) throws Exception {
        var tools = new ResearchTools(List.of(new ResearchTools.Definition(
                "read_file", "Read", JSON.createObjectNode().put("type", "object"))), (_, _) -> fail());
        var stream = """
                data: {"type":"response.created","response":{"id":"resp_test","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"id":"rs_test","type":"reasoning","summary":[]}}

                data: {"type":"response.reasoning_summary_part.added","item_id":"rs_test","output_index":0,"summary_index":0,"part":{"type":"summary_text","text":""}}

                data: {"type":"response.reasoning_summary_text.delta","item_id":"rs_test","output_index":0,"summary_index":0,"delta":"核对条件。"}

                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"核对条件。"}],"content":[{"type":"reasoning_text","text":"private_fixture"}]}}

                """ + message(1, "commentary", "查找原文。") + message(2, "partial_answer", "找到定义。")
                + message(3, null, "再验算一次。") + message(4, "final_answer", PAPER) + """
                data: {"type":"response.completed","response":{"id":"resp_test","status":"completed","output":[]}}

                """;
        var events = new CopyOnWriteArrayList<String>();
        CodexRoundProbeTest.runLocal(root, true, exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                CodexRoundProbeTest.stream(exchange, stream);
            }
        }, server -> {
            server.enableStageReply();
            server.enableResearchTools(tools);
            server.startCoordinatorThread("gpt-5.4", 128_000, 0);
            server.startCoordinatorTurn("Check the definition.", "Verify.", "high", tools);
            var result = server.awaitCompletion(Duration.ofSeconds(30), new ResponseActivity() {
                @Override public boolean stageReply() { return true; }
                @Override public void activity(Phase phase) { }
                @Override public void accept(String text) { }
                @Override public void chatActivity(String action, String detail) { events.add(action + " " + detail); }
            });
            assertEquals(PAPER, result.text());
        });
        // 0.180.0 also emits public thread notices before and after the writer's messages.
        var notices = List.of("Codex 已建立原生会话", "Codex 已核对原生会话设置", "Codex 原生会话有未读内容",
                "会话状态 会话空闲，等待本轮回执。");
        assertEquals(List.of("公开摘要 核对条件。", "进度说明 查找原文。", "进度说明 找到定义。", "进度说明 再验算一次。"),
                events.stream().filter(event -> !notices.contains(event)).toList());
    }

    private static String message(int index, String phase, String text) {
        return """
                data: {"type":"response.output_item.added","output_index":%1$d,"item":{"type":"message","id":"msg_%1$d","role":"assistant"%2$s,"content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg_%1$d","output_index":%1$d,"content_index":0,"delta":"%3$s"}

                data: {"type":"response.output_item.done","output_index":%1$d,"item":{"type":"message","id":"msg_%1$d","role":"assistant"%2$s,"content":[{"type":"output_text","text":"%3$s"}]}}

                """.formatted(index, phase == null ? "" : ",\"phase\":\"" + phase + "\"", text);
    }

    /** Only the model and its hosted search are synthetic. The paper files and command are real. */
    @Test @Timeout(90)
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void oneAuthorCanSearchEditAndRunWhileTheReviewerSeesOnlyItsSnapshot(@TempDir Path root) throws Exception {
        Path collection = Files.createDirectory(root.resolve("researches"));
        String id = UUID.randomUUID().toString();
        var authorPosts = new CopyOnWriteArrayList<JsonNode>();
        var progress = new CopyOnWriteArrayList<String>();
        var reviewPosts = new CopyOnWriteArrayList<JsonNode>();
        try (var paper = PaperWorkspace.author(root, collection, id, "v1", PAPER, "", () -> true, null)) {
            var grant = paper.authorTools(false);
            CodexRoundProbeTest.runLocal(root.resolve("author"), true, exchange -> {
                try (exchange) {
                    authorPosts.add(JSON.readTree(exchange.getRequestBody()));
                    int n = authorPosts.size();
                    String result = switch (n) {
                        case 1 -> call(n, "read_file", Map.of("path", "request.txt"));
                        case 2 -> call(n, "write_file", Map.of("path", "sample.txt", "content", "first\n"));
                        case 3 -> call(n, "apply_patch", Map.of("patch",
                                "*** Begin Patch\n*** Update File: sample.txt\n@@\n-first\n+" + PAPER + "\n*** End Patch"));
                        case 4 -> call(n, "run_shell", Map.of("command",
                                File.separatorChar == '\\' ? "type sample.txt" : "cat sample.txt"));
                        case 5 -> call(n, "list_commands", Map.of());
                        default -> CodexWebSearchProbeTest.chatResponse("finished", PAGE, null);
                    };
                    CodexRoundProbeTest.stream(exchange, result);
                }
            }, server -> {
                server.enableResearchTools(grant);
                server.startCoordinatorThread("gpt-5.4", 128_000, 0);
                server.startCoordinatorTurn("Apply the current rules.", "Work locally.", "high", grant);
                var answer = server.awaitCompletion(Duration.ofSeconds(30), new ResponseActivity() {
                    @Override public boolean stageReply() { return true; }
                    @Override public void accept(String delta) { }
                    @Override public void activity(Phase phase) { }
                    @Override public void chatActivity(String action, String detail) {
                        progress.add(action + " · " + detail);
                    }
                });
                assertEquals("finished", answer.text());
                assertTrue(answer.searchSources().contains(PAGE));
            });
            assertEquals(6, authorPosts.size());
            assertEquals(5, progress.stream().filter(line -> line.startsWith("工作区 · ")
                    && line.endsWith("等待结果")).count());
            assertEquals(5, progress.stream().filter(line -> line.startsWith("工作区 · ")
                    && line.matches(".*耗时 [0-9]+ 毫秒")).count());
            assertTrue(progress.stream().anyMatch(line -> line.contains("查看命令状态 · 已返回")));
            assertTrue(progress.stream().anyMatch(line -> line.contains("退出码 0")));
            assertTrue(progress.stream().anyMatch(line -> line.startsWith("网页工具 · 已返回")));
            assertFalse(progress.stream().anyMatch(line -> line.contains(PAPER) || line.contains("sample.txt")));
            checkTools(authorPosts.getFirst(), grant, true);
            assertTrue(authorPosts.getFirst().at("/input/0/content/0/text").asText().contains("web_search"));
            assertEquals(PAPER, output(authorPosts.get(1)));
            assertEquals("saved", output(authorPosts.get(2)));
            assertEquals("patched", output(authorPosts.get(3)));
            assertEquals("exit=0\n" + PAPER, output(authorPosts.get(4)).strip());
            assertEquals(PAPER, Files.readString(root.resolve("research-workspaces/paper-" + id + "/sample.txt")).strip());

            var review = ResearchTools.reviewEvidence(Map.of("article.txt", "anonymous"), () -> true);
            CodexRoundProbeTest.runLocal(root.resolve("reviewer"), exchange -> {
                try (exchange) {
                    reviewPosts.add(JSON.readTree(exchange.getRequestBody()));
                    CodexRoundProbeTest.stream(exchange, reviewPosts.size() == 1
                            ? call(1, "read_evidence", Map.of("path", "article.txt"))
                            : CodexWebSearchProbeTest.chatResponse("reviewed", null, null));
                }
            }, server -> {
                server.enableResearchTools(review);
                server.startRoundThread("gpt-5.4", "Read only the supplied document.");
                server.startTurn("Review.", "high");
                assertEquals("reviewed", server.awaitCompletion(Duration.ofSeconds(30), _ -> {}).text());
            });
            assertEquals(2, reviewPosts.size());
            for (var post : reviewPosts) {
                checkTools(post, review, false);
                assertFalse(post.toString().contains(PAPER));
                assertFalse(post.toString().contains(id));
                assertFalse(post.toString().contains(PAGE));
            }
            assertEquals("anonymous", output(reviewPosts.getLast()));
        }
    }

    private static void checkTools(JsonNode request, ResearchTools tools, boolean search) {
        int namespaces = 0, searches = 0;
        for (var entry : request.path("tools")) {
            if ("web_search".equals(entry.path("type").textValue())) {
                assertTrue(entry.path("external_web_access").booleanValue());
                searches++;
            } else if (!"message_user".equals(entry.path("name").textValue())) {
                assertEquals("research_tools", entry.path("name").textValue());
                assertEquals(tools.definitions().stream().map(ResearchTools.Definition::name).sorted().toList(),
                        entry.path("tools").valueStream().map(t -> t.path("name").textValue()).sorted().toList());
                namespaces++;
            }
        }
        assertEquals(1, namespaces);
        assertEquals(search ? 1 : 0, searches);
    }

    private static String output(JsonNode request) {
        return request.path("input").valueStream().filter(i -> "function_call_output".equals(i.path("type").textValue()))
                .toList().getLast().path("output").textValue();
    }

    private static String call(int n, String tool, Map<String, ?> arguments) throws IOException {
        var added = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("id", "fc_" + n).put("call_id", "call_" + n).put("name", tool)
                .put("arguments", "").put("status", "in_progress");
        var done = added.deepCopy().put("arguments", JSON.writeValueAsString(arguments)).put("status", "completed");
        return """
                data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":%s}

                data: {"type":"response.output_item.done","output_index":0,"item":%s}

                data: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[]}}

                """.formatted(n, added, done, n);
    }
}
