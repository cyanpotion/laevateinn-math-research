package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class CodexMediaTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final CodexDeviceLogin LOGIN = new CodexDeviceLogin(code -> fail(), account -> false);
    private static final String ANSWER = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"answer","phase":"final_answer","text":"OK"}}}
            """;

    @TempDir Path root;

    static CodexMedia.Picture fixture() throws IOException {
        return CodexMedia.Picture.selected(ChatDocument.screenshot(new BufferedImage(7, 5, BufferedImage.TYPE_INT_RGB)));
    }

    private static ObjectNode generated(String png) {
        return JSON.createObjectNode().put("type", "imageGeneration").put("status", "completed")
                .put("id", "create").put("result", png).put("revisedPrompt", "private prompt");
    }

    private static String event(String thread, String turn, ObjectNode item) {
        return """
                {"method":"item/completed","params":{"threadId":"%s","turnId":"%s","item":%s}}
                """.formatted(thread, turn, item);
    }

    private static String terminal(ObjectNode item) {
        return """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[%s]}}}
                """.formatted(item);
    }

    private CodexAppServer open(SyntheticCodexPipe pipe, CodexMedia media, String timeline) throws Exception {
        var home = Files.createTempDirectory(root, "home");
        var work = Files.createTempDirectory(root, "work");
        var process = new ProcessBuilder().directory(work.toFile());
        process.environment().put("CODEX_HOME", home.toString());
        var access = new CodexCapabilities(CodexAddons.Selection.NONE, false, media, () -> true);
        media.prepare(work);
        var thread = Map.of("thread", Map.of("id", "T", "ephemeral", false), "model", "model",
                "modelProvider", CodexProcess.PROVIDER, "cwd", work.toString(),
                "approvalPolicy", "never", "sandbox", Map.of("type", "readOnly"),
                "activePermissionProfile", Map.of("id", "media"), "runtimeWorkspaceRoots", List.of(work.toString()));
        pipe.send(JSON.writeValueAsString(Map.of("id", 1, "result", thread)) + "\n"
                + "{\"id\":2,\"result\":{\"turn\":{\"id\":\"A\"}}}\n" + timeline);
        return new CodexAppServer(new CodexStdio(pipe), process, false, access);
    }

    @Test void nativeInputIsInlineAndOnlyTheApprovedNumberedSnapshotsCanBeViewed() throws Exception {
        var media = new CodexMedia(List.of(fixture()), null);
        try (var pipe = new SyntheticCodexPipe(); var server = open(pipe, media, "")) {
            server.startChatThread("model", "Read picture.", 0, 0);
            server.startTurn("How wide?", "high");
            assertFalse(pipe.sent(0).path("params").has("sandbox"));
            var params = pipe.sent(1).path("params");
            assertFalse(params.has("sandboxPolicy"));
            assertEquals("image", params.at("/input/1/type").textValue());
            assertTrue(params.at("/input/1/url").asText().startsWith("data:image/png;base64,"));
            assertFalse(params.toString().contains("work"));
            Path copy = Path.of(pipe.sent(0).at("/params/cwd").asText()).resolve("image-1.png");
            var view = JSON.createObjectNode().put("type", "imageView").put("id", "call").put("path", copy.toString());
            pipe.send(event("T", "A", view) + ANSWER + terminal(view));
            assertEquals("OK", server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).text());
            assertEquals(1, media.views());
            assertThrows(IOException.class, () -> server.startTurn("Another?", "high"));
            assertFalse(media.item(view.put("path", root.resolve("other.png").toString()), "item/completed", true));
            Files.writeString(copy, "changed");
            assertFalse(media.item(view.put("path", copy.toString()), "item/completed", true));
        }
    }

    @Test void onlyThisThreadAndTurnContributeImagesAndTheExportIsANewCopyOfTheOriginal() throws Exception {
        var png = Files.readAllBytes(root.resolve(fixture().save(root)));
        var event = generated(Base64.getEncoder().encodeToString(png));
        var other = event.deepCopy().put("id", "other");
        for (var frames : List.of(ANSWER + terminal(event),
                event("child", "A", other) + event("T", "old", other) + event("T", "A", event)
                        + ANSWER + terminal(event))) {
            var media = new CodexMedia(List.of(), LOGIN);
            try (var pipe = new SyntheticCodexPipe(); var server = open(pipe, media, frames)) {
                server.startChatThread("model", "Make picture.", 0, 0);
                assertEquals("workspace", pipe.sent(0).at("/params/config/tools.image_generation.storage").asText());
                server.startTurn("Prompt", "high");
                var result = server.awaitCompletion(Duration.ofSeconds(5), ignored -> {});
                assertTrue(result.successful());
                assertEquals("OK", result.text());
                assertEquals(1, media.results().size());
                var image = media.results().getFirst();
                assertEquals(7, image.preview().getWidth());
                assertEquals(5, image.preview().getHeight());
                String first = image.save(root), second = image.save(root);
                assertNotEquals(first, second);
                assertArrayEquals(png, Files.readAllBytes(root.resolve(first)));
                assertThrows(IOException.class, () -> image.save(root.resolve("sub/..")));
                assertFalse(media.toString().contains("private prompt"));
            }
        }
    }

    @Test void redirectedPathsUnauthorisedWritesAndUnknownImagesStopTheTurn() throws Exception {
        var item = generated("private");
        for (ObjectNode illegal : List.of(item.deepCopy().put("savedPath", root.resolve("secret.png").toString()),
                item.deepCopy().<ObjectNode>set("inputImages", JSON.createArrayNode().add(JSON.createObjectNode().put("path", "outside"))),
                item.deepCopy().put("type", "imageView").put("path", "/any"))) {
            var media = new CodexMedia(List.of(), LOGIN);
            try (var pipe = new SyntheticCodexPipe(); var server = open(pipe, media, ANSWER + terminal(illegal))) {
                server.startChatThread("model", "Test.", 0, 0);
                server.startTurn("Prompt", "high");
                var result = server.awaitCompletion(Duration.ofSeconds(5), ignored -> {});
                assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL, result.failureKind());
                assertTrue(media.results().isEmpty());
            }
        }
        var analysis = new CodexMedia(List.of(fixture()), null);
        try (var pipe = new SyntheticCodexPipe(); var server = open(pipe, analysis, ANSWER + terminal(item))) {
            server.startChatThread("model", "Test.", 0, 0);
            server.startTurn("Prompt", "high");
            assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL,
                    server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).failureKind());
        }
    }

    @Test void aNonImageAFileIdOrALimitCannotBecomeAnImageOrATextReply() throws Exception {
        var media = new CodexMedia(List.of(), LOGIN);
        media.prepare(root);
        media.start(new java.util.HashMap<>(Map.of("input", List.of())));
        var item = generated("not base64");
        assertTrue(media.item(item, "item/completed", true));
        assertEquals(CodexMedia.Status.UNAVAILABLE, media.status());
        assertTrue(media.item(item.put("id", "two").put("fileId", "https://example.invalid"), "turn/completed", true));
        assertEquals(CodexMedia.Status.UNAVAILABLE, media.status());
        item.put("id", "three").put("status", "failed").putObject("failure").put("type", "usageLimitExceeded");
        assertTrue(media.item(item, "item/completed", true));
        assertEquals(CodexMedia.Status.LIMITED, media.status());
        assertTrue(media.results().isEmpty());
    }

    @Test void namedProfileAndOnlyOneRootAreRequired() throws Exception {
        var media = new CodexMedia(List.of(fixture()), null);
        media.prepare(root);
        var config = JSON.readTree("""
                {"default_permissions":"media","permissions":{"media":{"filesystem":{":workspace_roots":"read"}}},
                "features":{"view_image":true,"image_generation":false}}
                """);
        assertTrue(media.verified(config));
        ((ObjectNode) config.at("/permissions/media/filesystem")).put(":root", "read");
        assertFalse(media.verified(config));
        var result = JSON.createObjectNode();
        result.putObject("activePermissionProfile").put("id", "media");
        result.putArray("runtimeWorkspaceRoots").add(root.toString());
        media.verifyThread(result, root);
        result.withArray("runtimeWorkspaceRoots").add(root.getParent().toString());
        assertThrows(IOException.class, () -> media.verifyThread(result, root));
    }

    @Test void closingRemovesOnlyUnchangedSnapshotsAndNeverOverwritesAnExistingFile() throws Exception {
        var image = fixture();
        var first = root.resolve("image-1.png");
        var second = root.resolve("image-2.png");
        var third = Files.writeString(root.resolve("image-3.png"), "existing");
        try (var media = new CodexMedia(List.of(image, image, image), null)) {
            media.prepare(root);
            assertThrows(IOException.class, () -> media.start(new java.util.HashMap<>(Map.of("input", List.of()))));
            assertTrue(Files.exists(first));
            Files.writeString(second, "changed");
        }
        assertFalse(Files.exists(first));
        assertEquals("changed", Files.readString(second));
        assertEquals("existing", Files.readString(third));
    }

    @Test void editsTakeUpToFiveInlineReferencesWithoutExposingLocalFiles() throws Exception {
        var image = fixture();
        assertThrows(IllegalArgumentException.class,
                () -> new CodexMedia(java.util.Collections.nCopies(6, image), LOGIN));
        try (var media = new CodexMedia(java.util.Collections.nCopies(5, image), LOGIN)) {
            assertFalse(media.enables("view_image"));
            assertTrue(media.enables("image_generation"));
            media.prepare(root);
            var params = new java.util.HashMap<String, Object>();
            params.put("input", List.of());
            media.start(params);
            assertEquals(5, JSON.valueToTree(params).path("input").size());
            assertFalse(Files.exists(root.resolve("image-1.png")));
        }
    }

}
