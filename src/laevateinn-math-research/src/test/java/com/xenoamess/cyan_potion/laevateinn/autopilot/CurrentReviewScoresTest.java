package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CurrentReviewScoresTest {
    private static final String LEAN = "基础·Lean 形式化质量";
    private static final String HEADER = "本轮独立评审原分（仅供核对）";
    private static final Pattern LOCATION = Pattern.compile("本轮独立只读报告的 JSON 在 request\\.txt offset=(\\d+)");
    private static final String OLD = "上轮独审仍需核对单点情形的形式化质量。";
    private static final String CURRENT = "本次独审核对了单顶点树的边数与形式化陈述。";

    private static String complete(ObjectNode data) {
        return """
                {"status":"COMPLETE","summary":"本轮核对完毕。","quote":"核对完毕","gaps":[],"data":%s}
                """.formatted(data).strip();
    }

    private static JsonNode previewScores(Message message) throws IOException {
        String preview = PaperWorkspace.preview(message.input());
        assertTrue(preview.startsWith(HEADER + "\n"), "主笔预览须显示本轮独审原分");
        return new JsonMapper().readTree(preview.lines().skip(1).findFirst().orElseThrow());
    }

    @Test void longManuscriptKeepsCurrentScoresVisibleAndPreviousReviewsPrivate(@TempDir Path home) throws Exception {
        copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 3).id();
        String manuscript = SECOND + "\nLet 𝑛 be the number of vertices of a tree.".repeat(400);
        book.saveDraft(id, 0, "Trees", manuscript);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 3).instruct("boundary", "请核对单点树。"));
        var current = review(book, id, 1, home, profile, SECOND, false).put("review", CURRENT);
        var previous = current.deepCopy().put("review", OLD);
        ((ObjectNode) previous.required("scores").required(LEAN)).putNull("score");
        String unfinished = """
                {"status":"INCOMPLETE","summary":"尚需复核。","quote":"尚需复核","gaps":["缺少形式化依据。"],"data":%s}
                """.formatted(previous).strip();
        var principals = new ArrayList<Message>();
        var readers = new ArrayList<Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public void remember(int step, UUID request, String version, String text, String evidence)
                    throws IOException {
                StageHistory.append(profile, id, step, "fixture", "offline", request.toString(), version, text, evidence);
            }
            @Override public StageHistory.Transcript priorContext(int step) throws IOException {
                return StageHistory.indexed(profile, id, step, "fixture", "offline");
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                throw new AssertionError("本例无需格式修正");
            }
            @Override public ResearchPilot.Response reviewObserved(UUID request, Message message, int step,
                                                                   ReviewMaterials materials) throws IOException {
                assertEquals(5, step);
                readers.add(message);
                return switch (readers.size()) {
                    case 1 -> new ResearchPilot.Response(unfinished, List.of(ORIGIN));
                    case 2 -> new ResearchPilot.Response(complete(current), List.of(ORIGIN));
                    default -> throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                };
            }
            @Override public ResearchPilot.Response coordinateReview(UUID request, Message message, boolean search,
                                                                     int step, String version, ReviewMaterials materials) {
                assertEquals(5, step);
                principals.add(message);
                return new ResearchPilot.Response(complete(respond(SECOND, false)), List.of());
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> {})) {
            result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        assertEquals(2, principals.size(), result.gaps()::toString);
        assertEquals(3, readers.size(), result.gaps()::toString);
        for (var blind : readers) {
            String prompt = blind.instructions() + "\n" + blind.input();
            assertFalse(prompt.contains(OLD) || prompt.contains(CURRENT) || prompt.contains(HEADER));
            assertFalse(LOCATION.matcher(prompt).find());
        }
        var principal = principals.getLast();
        String input = principal.input();
        assertTrue(input.contains(current.toString()));
        assertTrue(input.contains(unfinished));
        String preview = PaperWorkspace.preview(input);
        assertFalse(preview.contains(current.toString()));
        assertFalse(preview.contains(OLD));
        assertTrue(previewScores(principals.getFirst()).required(LEAN).isNull());
        assertEquals(4.5, previewScores(principal).required(LEAN).doubleValue());

        var location = LOCATION.matcher(principal.instructions());
        assertTrue(location.find());
        int offset = Integer.parseInt(location.group(1));
        int start = input.offsetByCodePoints(0, offset);
        assertTrue(start > offset, "前文有非 BMP 数学符号，须按 Unicode 码点定位");
        assertTrue(input.startsWith(current.toString(), start));
    }
}
