package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexReadPage;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch.Draft;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the real tool grant and disposable files without starting Lean or a research process. */
@Timeout(20)
class PaperWorkspaceTest {
    private static final String INPUT = "甲𝔸🙂乙";
    private static final String MANUSCRIPT = "manuscript/main.tex";
    private static final String CHALLENGE = "theorem demo (a : ℕ) : a = a := by sorry\r\n";
    private static final String SOLUTION = "theorem demo (a : ℕ) : a = a := by rfl\n";
    private static final String CLAIMS = "lean/claims.json";
    private static final String PATCH_AND_CHECK = "apply_patch_and_check";
    @TempDir Path temp;
    private Path root;
    private final AtomicBoolean valid = new AtomicBoolean(true);
    private final AtomicInteger cleanups = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private ResearchTools grant;

    @BeforeEach void directory() throws IOException {
        root = Files.createDirectory(temp.resolve("copy"));
    }

    private PaperWorkspace open(PaperWorkspace.Shell shell) throws IOException {
        var workspace = PaperWorkspace.initialize(root, INPUT, "", valid::get, shell, cleanups::incrementAndGet);
        grant = workspace.tools();
        return workspace;
    }

    private PaperWorkspace filesOnly() throws IOException {
        return open(command -> fail("Unexpected shell call"));
    }

    private static ObjectNode path(String name) {
        return JsonNodeFactory.instance.objectNode().put("path", name);
    }

    private String call(String tool, ObjectNode args) throws IOException, InterruptedException {
        return grant.call("call-" + calls.incrementAndGet(), tool, args);
    }

    private String read(String name) throws IOException, InterruptedException {
        return call("read_file", path(name));
    }

    private String readFiles(ObjectNode... requests) throws IOException, InterruptedException {
        var args = JsonNodeFactory.instance.objectNode();
        args.putArray("reads").addAll(List.of(requests));
        return call("read_files", args);
    }

    private String write(String name, String content) throws IOException, InterruptedException {
        return call("write_file", path(name).put("content", content));
    }

    private static ObjectNode patchArgs(String sections) {
        return JsonNodeFactory.instance.objectNode().put("patch", "*** Begin Patch\n" + sections + "*** End Patch");
    }

    private String patch(String sections) throws Exception {
        return call("apply_patch", patchArgs(sections));
    }

    private String run(String command) throws IOException, InterruptedException {
        return call("run_shell", JsonNodeFactory.instance.objectNode().put("command", command));
    }

    private void denied(String name) throws Exception {
        assertTrue(read(name).contains("无法访问"), name);
        assertTrue(write(name, "replacement").contains("无法访问"), name);
    }

    @Test void undeclaredOptionsNeverAuthorizeAnEditOrCommand() throws Exception {
        var launched = new AtomicInteger();
        try (var work = open(command -> "ran " + launched.incrementAndGet())) {
            assertEquals("saved", write("draft.txt", "original"));
            var write = path("draft.txt").put("content", "replacement").put("append", true);
            var patch = patchArgs("*** Add File: other.txt\n+preview\n").put("dry_run", true);
            var shell = JsonNodeFactory.instance.objectNode().put("command", "echo fixture").put("workdir", "other");
            var activity = new java.util.ArrayList<String>();
            work.onProofActivity(activity::add);
            assertTrue(call("write_file", write).contains("未执行"));
            assertTrue(call("apply_patch", patch).contains("未执行"));
            assertTrue(call("run_shell", shell).contains("未执行"));
            var unknown = call("write_file", path("draft.txt").put("content", "private").putNull("private-option"));
            assertTrue(unknown.contains("未执行"));
            assertFalse(unknown.contains("private"));
            assertTrue(activity.isEmpty());
            assertEquals("original", read("draft.txt"));
            assertTrue(Files.notExists(root.resolve("other.txt")));
            assertEquals(0, launched.get());
            assertEquals("saved", write("draft.txt", "authorized"));
            assertEquals("patched", patch("*** Add File: other.txt\n+authorized\n"));
            assertEquals("ran 1", run("echo fixture"));
        }
    }

    @Test void aFirstManuscriptCanBeCreatedByPatchOrReplacedByTheFileTool() throws Exception {
        try (var work = filesOnly()) {
            work.restoreManuscript(null);
            work.restoreManuscript("");
            assertTrue(work.manuscript().isEmpty());
            assertTrue(Files.notExists(root.resolve(MANUSCRIPT)));
            String patch = "*** Begin Patch\n*** Add File: " + MANUSCRIPT + "\n+First draft.\n*** End Patch";
            assertEquals("patched", call("apply_patch", JsonNodeFactory.instance.objectNode().put("patch", patch)));
            assertEquals("First draft.\n", work.manuscript().orElseThrow());
            assertEquals("saved", write(MANUSCRIPT, "Revised."));
            assertEquals("Revised.", work.manuscript().orElseThrow());
            assertEquals(INPUT, read("request.txt"));
            assertEquals(new Draft("", ""), work.draft());
        }
    }

    @Test void anExplicitReferenceCanReadTheRestoredBodyAndThenTheEditedBody() throws Exception {
        try (var work = filesOnly()) {
            String previous = "A lemma for 𝔸.\r\nProof.\r\n";
            work.restoreManuscript(previous);
            assertEquals(previous, read(MANUSCRIPT));
            assertEquals(previous, work.manuscript().orElseThrow());
            String patch = "*** Begin Patch\n*** Update File: " + MANUSCRIPT
                    + "\n@@\n-Proof.\n+Proof by induction.\n*** End Patch";
            assertEquals("patched", call("apply_patch", JsonNodeFactory.instance.objectNode().put("patch", patch)));
            assertEquals(previous.replace("Proof.", "Proof by induction."), work.manuscript().orElseThrow());
        }
    }

    @Test void bothDirectionsCheckTheEntireAnonymousManuscriptWithoutExposingRejectedText() throws Exception {
        try (var work = filesOnly()) {
            work.restoreManuscript("Original.");
            for (String unsafe : List.of("  \n", "secret\0binary", "\\author{Secret}", "\\affiliation{Secret}",
                    "Ordinary words.\n".repeat(1000) + "secret@example.test")) {
                var failure = assertThrows(IOException.class, () -> work.restoreManuscript(unsafe));
                assertFalse(failure.getMessage().toLowerCase(java.util.Locale.ROOT).contains("secret"));
                assertEquals("Original.", work.manuscript().orElseThrow());
                Files.writeString(root.resolve(MANUSCRIPT), unsafe);
                assertThrows(IOException.class, work::manuscript);
                work.restoreManuscript("Original.");
            }
            Files.write(root.resolve(MANUSCRIPT), new byte[]{(byte) 0xc3, 0x28});
            assertThrows(IOException.class, work::manuscript);
        }
    }

    @Test void manuscriptAccessRejectsLinksRevocationAndClosedWorkspaces() throws Exception {
        var work = filesOnly();
        try (work) {
            Path original = Files.writeString(temp.resolve("original.tex"), "Original.");
            Path linked = Files.createLink(Files.createDirectory(root.resolve("manuscript")).resolve("main.tex"), original);
            assertThrows(IOException.class, work::manuscript);
            assertThrows(IOException.class, () -> work.restoreManuscript("Modified."));
            assertTrue(Files.isSameFile(original, linked));
            assertEquals("Original.", Files.readString(original));
            Files.delete(linked);
            work.restoreManuscript("Local.");
            valid.set(false);
            assertThrows(IOException.class, work::manuscript);
            assertThrows(IOException.class, () -> work.restoreManuscript("Modified."));
        }
        valid.set(true);
        assertThrows(IOException.class, work::manuscript);
        assertThrows(IOException.class, () -> work.restoreManuscript(""));
    }

    @Test void slicesUseUnicodeCodePointsAndReturnTheExactResumePosition() throws Exception {
        try (var workspace = filesOnly()) {
            assertEquals(INPUT, read("request.txt"));
            assertEquals(INPUT, call("read_file", path("request.txt").putNull("offset").putNull("length")));
            for (var definition : grant.definitions()) {
                var schema = definition.inputSchema();
                assertEquals(schema.path("properties").size(), schema.path("required").size(), definition.name());
                assertFalse(schema.path("additionalProperties").asBoolean(true));
            }
            assertEquals("𝔸🙂\n[next offset=3]", call("read_file", path("request.txt").put("offset", 1).put("length", 2)));
            assertEquals("乙", call("read_file", path("request.txt").put("offset", 3).put("length", Integer.MAX_VALUE)));
            assertEquals("", call("read_file", path("request.txt").put("offset", 4)));
            String page = "x".repeat(12 * 1024 - 1) + "🙂";
            assertEquals("saved", write("long.txt", page + "尾"));
            assertEquals(page + "尾", read("long.txt"));
            assertEquals(page + "尾", call("read_file", path("long.txt").put("length", Long.MAX_VALUE)));
            assertEquals("尾", call("read_file", path("long.txt").put("offset", 12288)));
            for (var bad : List.of(path("request.txt").put("offset", -1), path("request.txt").put("offset", 5),
                    path("request.txt").put("length", 0), path("request.txt").put("length", 1.5),
                    path("request.txt").put("offset", "1"))) {
                assertTrue(call("read_file", bad).contains("无法访问"));
            }
        }
    }

    @Test void manyRangesUseTheSingleReadSchemaAndIndependentUnicodeOffsets() throws Exception {
        try (var work = filesOnly()) {
            var json = new ObjectMapper();
            var single = grant.definitions().stream().filter(d -> d.name().equals("read_file")).findFirst().orElseThrow();
            var batch = grant.definitions().stream().filter(d -> d.name().equals("read_files")).findFirst().orElseThrow();
            var schema = batch.inputSchema().at("/properties/reads");
            assertEquals("array", schema.path("type").textValue());
            assertFalse(schema.has("maxItems"));
            assertEquals(single.inputSchema(), schema.path("items"));
            String page = "alpha ".repeat(2047) + "alpha🙂";
            String tail = "尾\n\"quoted\"\\path";
            assertEquals("saved", write("long.txt", page + tail));
            String result = readFiles(path("request.txt").put("offset", 1).put("length", 2),
                    path("long.txt").putNull("offset").put("length", 12288),
                    path("request.txt").put("offset", 3), path("long.txt").put("offset", 12288));
            assertEquals(json.valueToTree(List.of("𝔸🙂\n[next offset=3]", page + "\n[next offset=12288]", "乙", tail)),
                    json.readTree(result));
            var requests = new ObjectNode[257];
            for (int i = 0; i < requests.length; i++) requests[i] = path("request.txt");
            var pages = json.readTree(readFiles(requests));
            assertEquals(requests.length, pages.size());
            for (var item : pages) assertEquals(INPUT, item.textValue());
        }
    }

    @Test void aDeniedRangeNeverReturnsOtherPagesOrPrivateDiagnostics() throws Exception {
        try (var work = filesOnly()) {
            Files.createLink(root.resolve("alias"), Files.writeString(temp.resolve("outside"), "private"));
            for (var bad : List.of(path("../outside"), path("alias"), path("missing"), path("tools/lean"),
                    path("request.txt").put("offset", -1), path("request.txt").put("length", 0),
                    path("request.txt").put("length", 1.5), path("request.txt").put("extra", true))) {
                String response = readFiles(path("request.txt"), bad);
                assertTrue(response.contains("无法访问"));
                assertFalse(response.contains(INPUT));
                assertFalse(response.contains("private"));
            }
            assertTrue(readFiles().contains("无法访问"));
            assertTrue(call("read_files", path("request.txt")).contains("无法访问"));
            valid.set(false);
            assertThrows(IOException.class, () -> readFiles(path("request.txt")));
        }
    }

    @Test void losingPermissionBetweenPagesDiscardsTheBatch() throws Exception {
        var checks = new AtomicInteger();
        var started = new AtomicBoolean();
        try (var work = PaperWorkspace.initialize(root, INPUT, "",
                () -> !started.get() || checks.incrementAndGet() < 3,
                command -> fail("Unexpected shell call"), cleanups::incrementAndGet)) {
            grant = work.tools();
            started.set(true);
            // Permit the tool entry and the first path, then revoke before the second path.
            assertThrows(IOException.class, () -> readFiles(path("request.txt"), path("request.txt")));
            assertThrows(IOException.class, () -> read("request.txt"));
        }
    }

    @Test void privacyChecksCoverEachRawPageAndCredentialsSplitAcrossReads() throws Exception {
        try (var work = filesOnly()) {
            String value = "access_token=synthetic";
            assertEquals("saved", write("private", value));
            String denied = read("private");
            assertTrue(denied.contains("未回传"));
            assertEquals(denied, readFiles(path("request.txt"), path("private")));
            assertEquals(denied, readFiles(path("private").put("length", 7), path("private").put("offset", 7)));
            assertEquals("saved", write("left", "access_"));
            assertEquals("saved", write("right", "token=synthetic"));
            assertEquals(denied, readFiles(path("left"), path("right")));
            // A JSON array wrapper or a preceding page must not obscure a line-anchored private label.
            assertEquals("saved", write("signed", "By Jane Doe\n"));
            assertEquals(denied, readFiles(path("request.txt"), path("signed")));
        }
    }

    @Test void nestedWritesReplaceOnlyTheRequestedFileAndPreservePartialDrafts() throws Exception {
        try (var workspace = filesOnly()) {
            assertEquals(new Draft("", ""), workspace.draft());
            assertTrue(Files.notExists(root.resolve("lean")));
            workspace.restore(new Draft(CHALLENGE, ""));
            assertEquals(new Draft(CHALLENGE, ""), workspace.draft());
            assertEquals(CHALLENGE, read("lean\\Challenge.lean"));
            assertEquals("saved", write("lean/Solution.lean", "partial"));
            assertEquals("saved", write("lean\\Solution.lean", SOLUTION));
            assertEquals(new Draft(CHALLENGE, SOLUTION), workspace.draft());
            assertEquals("saved", write("说明/notes/β.txt", INPUT));
            assertEquals(INPUT, Files.readString(root.resolve("说明/notes/β.txt")));
            try (var files = Files.list(root.resolve("lean"))) {
                assertEquals(2, files.count());
            }
        }
        assertEquals(1, cleanups.get());
    }

    @Test void previousProofFilesAreSearchableAndPagedButNeverCollectedAsANewDraft() throws Exception {
        String page = "-- " + "𝔸".repeat(12 * 1024 - 4) + "\n";
        String claims = "[\n\t{\"statement\":\"previous claim\"}\n]";
        try (var work = filesOnly()) {
            work.restoreReference(new Draft(CHALLENGE, page + SOLUTION, claims));
            assertEquals("previous/lean/Challenge.lean\nprevious/lean/Solution.lean\nprevious/lean/claims.json\nrequest.txt\n",
                    call("list_files", JsonNodeFactory.instance.objectNode().putNull("offset")));
            assertEquals(CHALLENGE, read("previous/lean/Challenge.lean"));
            assertEquals(claims, read("previous/lean/claims.json"));
            assertEquals(CodexReadPage.preview(page + SOLUTION, 0), read("previous/lean/Solution.lean"));
            assertEquals(SOLUTION, call("read_file", path("previous/lean/Solution.lean").put("offset", 12288)));
            assertEquals("previous/lean/Solution.lean:2: " + SOLUTION,
                    call("search_files", JsonNodeFactory.instance.objectNode().put("literal", "by rfl")));
            assertEquals(INPUT, read("request.txt"));
            assertTrue(Files.notExists(root.resolve("lean")));
            assertEquals(new Draft("", ""), work.draft());
            assertEquals("saved", write("lean/Solution.lean", "new attempt"));
            assertEquals(new Draft("", "new attempt"), work.draft());
        }
    }

    @Test void previousProofSkipsEmptyFilesAndPreservesBothExistingTrees() throws Exception {
        try (var work = filesOnly()) {
            var current = new Draft("new challenge", "new solution", "[]");
            work.restore(current);
            work.restoreReference(new Draft("", ""));
            assertTrue(Files.notExists(root.resolve("previous")));
            work.restoreReference(new Draft("", SOLUTION));
            assertThrows(IOException.class, () -> work.restoreReference(new Draft(CHALLENGE, "replacement", "[]")));
            assertEquals(SOLUTION, read("previous/lean/Solution.lean"));
            assertTrue(Files.notExists(root.resolve("previous/lean/Challenge.lean")));
            assertTrue(Files.notExists(root.resolve("previous/lean/claims.json")));
            assertEquals(current, work.draft());
        }
    }

    @Test void anUnsafeReferenceIsRejectedInFullBeforeAnyFilesBecomeVisible() throws Exception {
        try (var work = filesOnly()) {
            for (var unsafe : List.of(new Draft("private-test@example.test", SOLUTION),
                    new Draft(CHALLENGE, SOLUTION.repeat(500) + "\\affiliation{private-test}"),
                    new Draft(CHALLENGE, "private-test\tbad"),
                    new Draft(CHALLENGE, SOLUTION, "{\"password\":\"private-test\"}"))) {
                var failure = assertThrows(IOException.class, () -> work.restoreReference(unsafe));
                assertFalse(failure.getMessage().contains("private-test"));
                assertTrue(Files.notExists(root.resolve("previous")));
            }
            assertEquals(new Draft("", ""), work.draft());
        }
    }

    @Test void revokingTheGrantDuringReferencePublicationLeavesNoPartialCopy() throws Exception {
        try (var work = PaperWorkspace.initialize(root, INPUT, "", () -> {
            if (Files.exists(root.resolve("previous/lean/Challenge.lean"))) valid.set(false);
            return valid.get();
        }, command -> fail(), cleanups::incrementAndGet)) {
            assertThrows(IOException.class, () -> work.restoreReference(new Draft(CHALLENGE, SOLUTION, "[]")));
            assertFalse(valid.get());
            assertTrue(Files.notExists(root.resolve("previous")));
            assertEquals(INPUT, Files.readString(root.resolve("request.txt")));
        }
    }

    @Test void aClaimsFileCanBeStartedFirstAndContinuedInANewWorkspace() throws Exception {
        var store = new ProofScratch(temp, "paper", "v2", "account", "DIRECT");
        String prefix = "[\n" + "\t{\"statement\":\"公式 𝔸\",\"line\":1},\n".repeat(20_001);
        try (var work = filesOnly()) {
            assertEquals("saved", write("claims.json", "other"));
            assertEquals("saved", write("research/claims.json", "unrelated"));
            assertEquals("", work.draft().claims());
            assertEquals("saved", write("lean\\claims.json", prefix));
            assertEquals(new Draft("", "", prefix), work.draft());
            store.save(work.draft());
        }
        root = Files.createDirectory(temp.resolve("next"));
        try (var work = filesOnly()) {
            work.restore(store.load().orElseThrow());
            assertEquals(CodexReadPage.preview(prefix, 0), read(CLAIMS));
            assertTrue(Files.notExists(root.resolve("lean/Challenge.lean")));
            assertTrue(Files.notExists(root.resolve("lean/Solution.lean")));
            String patch = "*** Begin Patch\n*** Update File: lean/claims.json\n@@\n"
                    + "+{\"line\":2}]\n*** End of File\n*** End Patch";
            assertEquals("patched", call("apply_patch", JsonNodeFactory.instance.objectNode().put("patch", patch)));
            work.restore(new Draft(CHALLENGE, SOLUTION));
            var complete = new Draft(CHALLENGE, SOLUTION, prefix + "{\"line\":2}]\n");
            assertEquals(complete, work.draft());
            store.save(work.draft());
            assertEquals(complete, store.load().orElseThrow());
        }
    }

    @Test void unsafeClaimsCannotReplaceTheDraftOrEchoPrivateText() throws Exception {
        try (var work = filesOnly()) {
            var original = new Draft(CHALLENGE, SOLUTION, "[\n");
            work.restore(original);
            for (String bad : List.of("private-test\0", "private-test\ud800", "{\"password\":\"private-test\"}")) {
                String failure = write(CLAIMS, bad);
                assertTrue(failure.contains("未写入"));
                assertFalse(failure.contains("private-test"));
                assertThrows(IOException.class, () -> work.restore(new Draft("", "", bad)));
                assertEquals(original, work.draft());
            }
            String patch = "*** Begin Patch\n*** Update File: lean/claims.json\n@@\n"
                    + "+password=private-test\n*** End of File\n*** End Patch";
            String failure = call("apply_patch", JsonNodeFactory.instance.objectNode().put("patch", patch));
            assertTrue(failure.contains("未写入"));
            assertFalse(failure.contains("private-test"));
            assertEquals(original, work.draft());
            Files.writeString(root.resolve(CLAIMS), "password=private-test");
            assertFalse(assertThrows(IOException.class, work::draft).getMessage().contains("private-test"));
            Files.write(root.resolve(CLAIMS), new byte[]{(byte) 0xc3, 0x28});
            assertThrows(IOException.class, work::draft);
        }
    }

    @Test void claimsCannotBeReadOrReplacedThroughLinksOrAfterRevocation() throws Exception {
        var work = filesOnly();
        try (work) {
            Path original = Files.writeString(temp.resolve("outside"), "outside");
            var linked = Files.createLink(Files.createDirectory(root.resolve("lean")).resolve("claims.json"), original);
            denied(CLAIMS);
            assertThrows(IOException.class, work::draft);
            assertThrows(IOException.class, () -> work.restore(new Draft("", "", "[]")));
            assertEquals("outside", Files.readString(original));
            Files.delete(linked);
            work.restore(new Draft("", "", "[]"));
            valid.set(false);
            assertThrows(IOException.class, work::draft);
            assertThrows(IOException.class, () -> work.restore(new Draft("", "", "[")));
            assertEquals("[]", Files.readString(linked));
        }
        valid.set(true);
        assertThrows(IOException.class, work::draft);
        assertThrows(IOException.class, () -> work.restore(new Draft("", "", "[]")));
    }

    @Test void oneCallCanKeepBothModulesAndTheInventoryInSync() throws Exception {
        try (var work = filesOnly()) {
            grant = work.tools(true);
            assertEquals("patched", patch("""
                    *** Add File: lean/Challenge.lean
                    +import Init
                    *** Add File: lean/Solution.lean
                    +import Init
                    """));
            grant = work.tools();
            assertEquals("patched", patch("""
                    *** Update File: lean/Challenge.lean
                    @@
                    +theorem demo (a : ℕ) : a = a := by sorry
                    *** End of File
                    *** Add File: lean/claims.json
                    +[{"line":1}]
                    *** Update File: lean/Solution.lean
                    @@
                     import Init
                    +theorem demo (a : ℕ) : a = a := by rfl
                    """));
            assertEquals(new Draft("import Init\n" + CHALLENGE.replace("\r\n", "\n"),
                    "import Init\n" + SOLUTION, "[{\"line\":1}]\n"), work.draft());
            try (var files = Files.list(root)) {
                assertEquals(2, files.count());
            }
        }
    }

    @Test void patchAndCheckRequiresBothGrantsAndOnlyAcceptsAPatch() throws Exception {
        try (var work = filesOnly()) {
            var args = patchArgs("*** Add File: lean/Solution.lean\n+" + SOLUTION);
            for (var other : List.of(work.tools(), work.tools(true), work.tools(true, false), work.tools(false, true))) {
                assertTrue(other.definitions().stream().noneMatch(d -> d.name().equals(PATCH_AND_CHECK)));
                assertThrows(IOException.class, () -> other.call("wrong-grant", PATCH_AND_CHECK, args));
            }
            grant = work.tools(true, true);
            var schema = grant.definitions().stream().filter(d -> d.name().equals(PATCH_AND_CHECK))
                    .findFirst().orElseThrow().inputSchema();
            assertEquals(grant.definitions().stream().filter(d -> d.name().equals("apply_patch"))
                    .findFirst().orElseThrow().inputSchema(), schema);
            assertTrue(schema.path("additionalProperties").isBoolean() && !schema.get("additionalProperties").asBoolean());
            for (var invalid : List.of(args.deepCopy().put("command", "private-test"), path("lean/Solution.lean"),
                    args.deepCopy().putNull("patch"), args.deepCopy().put("patch", 12))) {
                String failure = call(PATCH_AND_CHECK, invalid);
                assertTrue(failure.contains("未应用") && failure.contains("未试编"));
                assertFalse(failure.contains("private-test"));
                assertTrue(Files.notExists(root.resolve("lean")));
            }
        }
    }

    @Test void oneAuthorizedCallPublishesTheWholeBatchBeforeOneFixedTrial() throws Exception {
        var executions = new AtomicInteger();
        try (var work = open(command -> {
            assertEquals("lean lean/Solution.lean", command);
            assertEquals(1, executions.incrementAndGet());
            assertEquals(SOLUTION, Files.readString(root.resolve("lean/Solution.lean")));
            assertEquals(CHALLENGE.replace("\r\n", "\n"), Files.readString(root.resolve("lean/Challenge.lean")));
            assertEquals("[]\n", Files.readString(root.resolve(CLAIMS)));
            return "exit=0\n";
        })) {
            grant = work.tools(true, true);
            assertEquals("patched", patch("*** Add File: lean/Solution.lean\n+old\n"));
            assertEquals(0, executions.get());
            var args = patchArgs("*** Update File: lean/Solution.lean\n@@\n-old\n+" + SOLUTION
                    + "*** Add File: lean/Challenge.lean\n+" + CHALLENGE.replace("\r\n", "\n")
                    + "*** Add File: lean/claims.json\n+[]\n");
            assertEquals("patched\nexit=0\n", grant.call("combined", PATCH_AND_CHECK, args));
            assertThrows(IOException.class, () -> grant.call("combined", PATCH_AND_CHECK, args));
            assertEquals(1, executions.get());
        }
    }

    @Test void rejectedPatchNeverCompilesThePreviousSolution() throws Exception {
        try (var work = filesOnly()) {
            grant = work.tools(true, true);
            var original = new Draft(CHALLENGE, SOLUTION);
            work.restore(original);
            String append = "*** Update File: lean/Solution.lean\n@@\n+-- edit\n*** End of File\n";
            for (String invalid : List.of("*** Update File: missing\n@@\n-no\n+yes\n",
                    "*** Add File: lean/claims.json\n+password=private-test\n")) {
                String result = call(PATCH_AND_CHECK, patchArgs(append + invalid));
                assertTrue(result.contains("未应用") || result.contains("未写入"));
                assertFalse(result.contains("private-test"));
                assertEquals(original, work.draft());
            }
        }
    }

    @Test void trialFailuresAndPrivateOutputKeepTheAppliedEditAndItsStatus() throws Exception {
        var executions = new AtomicInteger();
        String secret = "synthetic@example.test";
        try (var work = open(command -> switch (executions.incrementAndGet()) {
            case 1 -> "exit=1\nSolution.lean:2: type mismatch";
            case 2 -> throw new IOException(secret);
            case 3 -> "exit=1\n" + secret;
            case 4 -> "exit=-1 timeout truncated\n";
            default -> fail("Unexpected retry");
        })) {
            grant = work.tools(true, true);
            work.restore(new Draft(CHALLENGE, SOLUTION));
            var args = patchArgs("*** Update File: lean/Solution.lean\n@@\n+-- edit\n*** End of File\n");
            for (String message : List.of("exit=1\nSolution.lean:2: type mismatch", "无法运行", "未回传", "timeout truncated")) {
                var result = call(PATCH_AND_CHECK, args);
                assertTrue(result.startsWith("patched\n") && result.contains(message));
                assertFalse(result.contains(secret));
                assertEquals(SOLUTION + "-- edit\n".repeat(executions.get()), work.draft().solution());
            }
            assertEquals(4, executions.get());
        }
    }

    @Test void revocationDuringCombinedPatchRollsBackWithoutATrial() throws Exception {
        var file = root.resolve("lean/Solution.lean");
        try (var work = PaperWorkspace.initialize(root, INPUT, "", () -> {
            if (Files.exists(file)) valid.set(false);
            return valid.get();
        }, command -> fail("Revoked"), cleanups::incrementAndGet)) {
            grant = work.tools(true, true);
            assertThrows(IOException.class, () -> call(PATCH_AND_CHECK,
                    patchArgs("*** Add File: lean/Solution.lean\n+" + SOLUTION)));
            assertFalse(valid.get());
            assertTrue(Files.notExists(file));
        }
    }

    @Test void cancellationAfterCommitStopsBeforeCompilationWithoutReapplying() throws Exception {
        var file = root.resolve("lean/Solution.lean");
        var publishedChecks = new AtomicInteger();
        try (var work = PaperWorkspace.initialize(root, INPUT, "", () -> {
            // The first check after publication still belongs to the patch transaction.
            if (Files.exists(file) && publishedChecks.incrementAndGet() == 2) Thread.currentThread().interrupt();
            return true;
        }, command -> fail("Cancelled"), cleanups::incrementAndGet)) {
            grant = work.tools(true, true);
            var args = patchArgs("*** Add File: lean/Solution.lean\n+" + SOLUTION);
            assertThrows(InterruptedException.class, () -> grant.call("cancelled", PATCH_AND_CHECK, args));
            assertThrows(IOException.class, () -> grant.call("cancelled", PATCH_AND_CHECK, args));
            assertEquals(SOLUTION, work.draft().solution());
        }
    }

    @Test void aRejectedFinalSectionLeavesAllEarlierFilesAndParentsUntouched() throws Exception {
        Path outside = Files.writeString(temp.resolve("outside"), "old\n");
        Files.createLink(root.resolve("linked"), outside);
        String prefix = "*** Update File: original\n@@\n-old\n+new\n*** Add File: nested/entry\n+text\n";
        try (var work = filesOnly()) {
            Path original = Files.writeString(root.resolve("original"), "old\n");
            Files.writeString(root.resolve("other"), "old\n");
            for (String bad : List.of("*** Update File: other\n@@\n-missing\n+text\n",
                    "*** Update File: linked\n@@\n-old\n+unsafe\n",
                    "*** Add File: other\n+duplicate\n", "*** Add File: more/Tools/unsafe\n+x\n",
                    "*** Add File: lean/claims.json\n+password=private-test\n",
                    "*** Add File: lean/Challenge.lean\n+private-test\tbad\n",
                    "*** Update File: Original\n@@\n-old\n+other\n")) {
                String failure = patch(prefix + bad);
                assertTrue(failure.contains("未应用") || failure.contains("未写入"));
                assertFalse(failure.contains("private-test"));
                assertEquals("old\n", Files.readString(original));
                assertEquals("old\n", Files.readString(outside));
                assertEquals(new Draft("", ""), work.draft());
                try (var files = Files.list(root)) {
                    assertEquals(4, files.count());
                }
            }
        }
    }

    @Test void aLateChangeRollsBackEarlierEditsWithoutOverwritingTheChangedFile() throws Exception {
        Path first = Files.writeString(root.resolve("first"), "old\r\n");
        Path other = Files.writeString(root.resolve("other"), "old\n");
        var replaced = new AtomicBoolean();
        try (var work = PaperWorkspace.initialize(root, INPUT, "", () -> {
            if (Files.exists(root.resolve("new/item")) && replaced.compareAndSet(false, true)) {
                try { Files.writeString(other, "external edit\n"); }
                catch (IOException failure) { throw new AssertionError(failure); }
            }
            return true;
        }, command -> fail(), cleanups::incrementAndGet)) {
            grant = work.tools();
            String result = patch("*** Update File: first\n@@\n-old\n+new\n*** Add File: new/item\n+entry\n"
                    + "*** Update File: other\n@@\n-old\n+new\n");
            assertTrue(replaced.get());
            assertTrue(result.contains("未应用"));
            assertEquals("old\r\n", Files.readString(first));
            assertEquals("external edit\n", read("other"));
            assertTrue(Files.notExists(root.resolve("new")));
            try (var files = Files.list(root)) {
                assertEquals(3, files.count());
            }
        }
    }

    @Test void revocationAfterPublicationUndoesChangesEvenThoughTheToolsAreNoLongerUsable() throws Exception {
        Path first = Files.writeString(root.resolve("first"), "old\n");
        try (var work = PaperWorkspace.initialize(root, INPUT, "", () -> {
            if (Files.exists(root.resolve("entry"))) valid.set(false);
            return valid.get();
        }, command -> fail(), cleanups::incrementAndGet)) {
            grant = work.tools();
            assertThrows(IOException.class, () -> patch("*** Update File: first\n@@\n-old\n+new\n"
                    + "*** Add File: entry\n+text\n"));
            assertFalse(valid.get());
            assertEquals("old\n", Files.readString(first));
            assertTrue(Files.notExists(root.resolve("entry")));
            assertThrows(IOException.class, work::draft);
        }
    }

    @Test void cancellationDuringPublicationRestoresOriginalsAndRemovesNewParents() throws Exception {
        Path first = Files.writeString(root.resolve("first"), "old\n");
        try (var work = PaperWorkspace.initialize(root, INPUT, "", () -> {
            if (Files.exists(root.resolve("new/item"))) Thread.currentThread().interrupt();
            return true;
        }, command -> fail(), cleanups::incrementAndGet)) {
            grant = work.tools();
            assertThrows(InterruptedException.class, () -> patch("*** Update File: first\n@@\n-old\n+new\n"
                    + "*** Add File: new/item\n+text\n*** Add File: next\n+more\n"));
            assertEquals("old\n", read("first"));
            assertTrue(Files.notExists(root.resolve("new")));
            assertTrue(Files.notExists(root.resolve("next")));
            assertEquals("old\n", Files.readString(first));
        }
    }

    @Test void unsafeProofWritesKeepThePreviousModulesAndPointToTheLineToFix() throws Exception {
        try (var work = filesOnly()) {
            String path = "lean\\Challenge.lean";
            var original = new Draft(CHALLENGE, SOLUTION);
            work.restore(original);
            for (String bad : List.of("\t", "\0", "\r", "\u0085", "\u200b", "\u2028", "\u2029", "\ud800")) {
                String rejected = write(path, CHALLENGE + "-- private" + bad + "note\n");
                assertTrue(rejected.contains("未写入") && rejected.contains("第 2 行"), rejected);
                assertTrue(rejected.contains("空格") && rejected.contains("制表符"));
                assertFalse(rejected.contains("private"));
                assertEquals(original, work.draft());
            }
            var patch = "*** Begin Patch\n*** Update File: lean/Solution.lean\n@@\n"
                    + "+-- private\tnote\n*** End of File\n*** End Patch";
            var args = JsonNodeFactory.instance.objectNode().put("patch", patch);
            String rejected = call("apply_patch", args);
            assertTrue(rejected.contains("未写入") && rejected.contains("第 2 行"), rejected);
            assertFalse(rejected.contains("private"));
            assertEquals(original, work.draft());
            assertEquals("patched", call("apply_patch", args.put("patch", patch.replace('\t', ' '))));
            assertEquals(new Draft(CHALLENGE, SOLUTION + "-- private note\n"), work.draft());
            assertEquals("saved", write("notes.tsv", "id\tstatement\n"));
            assertEquals("id\tstatement\n", read("notes.tsv"));
        }
    }

    @Test void malformedEncodingCannotReplaceAGoodFile() throws Exception {
        try (var workspace = filesOnly()) {
            assertTrue(write("request.txt", "\ud800").contains("无法访问"));
            assertEquals(INPUT, read("request.txt"));
            assertEquals(INPUT, call("read_file", path("request.txt").putNull("offset").putNull("length")));
            for (var definition : grant.definitions()) {
                var schema = definition.inputSchema();
                assertEquals(schema.path("properties").size(), schema.path("required").size(), definition.name());
                assertFalse(schema.path("additionalProperties").asBoolean(true));
            }
            Files.write(Files.createDirectory(root.resolve("lean")).resolve("Solution.lean"),
                    new byte[]{(byte) 0xc3, 0x28});
            assertTrue(read("lean/Solution.lean").contains("无法访问"));
            assertThrows(IOException.class, workspace::draft);
        }
    }

    @Test void previewAndConsecutivePagesUseTheSameUnicodeOffsets() throws Exception {
        String first = "🙂".repeat(11995);
        String middle = INPUT.repeat(3 * 1024);
        String all = first + middle + "尾";
        assertSame(first, PaperWorkspace.preview(first));
        assertEquals(first + "\n[next offset=11995]", CodexReadPage.preview(all, 0));
        try (var work = PaperWorkspace.initialize(root, all, "", valid::get, command -> fail(), () -> {})) {
            grant = work.tools();
            assertEquals(CodexReadPage.preview(all, 0), read("request.txt"));
            String preview = PaperWorkspace.preview(all);
            String marker = "\n[next offset=12288]";
            assertTrue(preview.endsWith(marker));
            assertEquals(all, preview.substring(0, preview.length() - marker.length())
                    + call("read_file", path("request.txt").put("offset", 12288)));
            assertEquals(middle + "尾", call("read_file", path("request.txt").put("offset", 11995)));
            assertEquals("🙂甲\n[next offset=11996]", call("read_file", path("request.txt")
                    .put("offset", 11994).put("length", 2)));
            assertEquals("𝔸🙂乙\n[next offset=11999]", call("read_file", path("request.txt")
                    .put("offset", 11996).put("length", 3)));
        }
    }

    @Test void batchSharesActualEncodedBudgetAndEveryCursorResumesExactly() throws Exception {
        try (var work = filesOnly()) {
            var json = new ObjectMapper();
            String first = "𝔸\n\"\\\t甲".repeat(8000);
            String second = "xyz".repeat(26000);
            Files.writeString(root.resolve("one"), first);
            Files.writeString(root.resolve("two"), second);
            String batch = readFiles(path("one").put("offset", 1), path("two"), path("request.txt"));
            assertTrue(batch.getBytes(UTF_8).length <= CodexToolBudget.TEXT_BYTES);
            var pages = json.readTree(batch);
            assertEquals(3, pages.size());
            assertEquals(INPUT, pages.get(2).textValue());
            var marker = java.util.regex.Pattern.compile("\\n\\[next offset=(\\d+)]$");
            for (int i = 0; i < 2; i++) {
                String page = pages.get(i).textValue();
                int offset = i == 0 ? 1 : 0;
                var seen = new StringBuilder();
                while (true) {
                    assertTrue(page.getBytes(UTF_8).length <= CodexToolBudget.TEXT_BYTES);
                    var next = marker.matcher(page);
                    if (!next.find()) {
                        seen.append(page);
                        break;
                    }
                    int cursor = Integer.parseInt(next.group(1));
                    assertTrue(cursor > offset);
                    assertEquals(offset + page.codePointCount(0, next.start()), cursor);
                    seen.append(page, 0, next.start());
                    offset = cursor;
                    page = call("read_file", path(i == 0 ? "one" : "two").put("offset", cursor));
                }
                assertEquals(i == 0 ? first.substring(2) : second, seen.toString());
            }
            assertTrue(readFiles(path("one"), path("two"), path("../outside")).contains("无法访问"));
        }
    }

    @Test void interleavedUnicodeSeeksUseTheCurrentFileEvenAfterReplacement() throws Exception {
        try (var work = filesOnly()) {
            String a = "a𐐀é界\n".repeat(31_000);
            String b = "字efg🖋".repeat(42_000);
            Files.writeString(root.resolve("a"), a);
            Files.writeString(root.resolve("b"), b);
            for (int offset : List.of(120_001, 96_000, 47_999, 48_001, 137_000)) {
                for (String file : List.of("a", "b")) {
                    String text = file.equals("a") ? a : b;
                    int start = text.offsetByCodePoints(0, offset);
                    String expected = text.substring(start, text.offsetByCodePoints(start, 10));
                    assertEquals(expected + "\n[next offset=" + (offset + 10) + "]",
                            call("read_file", path(file).put("offset", offset).put("length", 10)));
                }
            }
            Files.move(root.resolve("b"), root.resolve("a"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            assertEquals(b.substring(b.offsetByCodePoints(0, 209_000)),
                    call("read_file", path("a").put("offset", 209_000)));
        }
    }

    @Test void commandsCannotReuseABytePositionFromAnEarlierFile() throws Exception {
        try (var work = open(command -> {
            Path file = root.resolve("edited");
            var original = Files.getLastModifiedTime(file);
            Files.writeString(file, "a🙂b");
            Files.setLastModifiedTime(file, original);
            return "changed";
        })) {
            assertEquals("saved", write("edited", "🙂ab"));
            assertEquals("🙂\n[next offset=1]", call("read_file", path("edited").put("length", 1)));
            assertEquals("changed", run("edit"));
            assertEquals("🙂b", call("read_file", path("edited").put("offset", 1)));
        }
    }

    @Test void resultOffsetsPageBothFilesAndSearchMatches() throws Exception {
        try (var work = filesOnly()) {
            assertEquals("saved", write("a", "one hit\ntwo hits\n"));
            assertEquals("saved", write("b", "last hit"));
            assertEquals("b\nrequest.txt\n", call("list_files", JsonNodeFactory.instance.objectNode().put("offset", 1)));
            var terms = JsonNodeFactory.instance.objectNode().put("literal", "hit");
            assertEquals("b:1: last hit\n", call("search_files", terms.put("offset", 2)));
            assertTrue(call("search_files", terms.put("offset", -1)).contains("无法访问"));
            assertTrue(call("search_files", terms.putNull("offset")).startsWith("a:1: one hit\n"));
            assertEquals("a:1-2: hit\\ntwo\n", call("search_files", terms.put("literal", "hit\r\ntwo")));
        }
    }

    @Test void grantCanLocateLongFormulasAndStillWithholdsSensitiveOutput() throws Exception {
        try (var work = filesOnly()) {
            var search = grant.definitions().stream().filter(d -> d.name().equals("search_files")).findFirst().orElseThrow();
            assertFalse(search.inputSchema().path("properties").path("literal").has("maxLength"));
            String formula = "(𝔸 ∧ 𝔹) ∨ ".repeat(2_500) + "C";
            var args = JsonNodeFactory.instance.objectNode().put("literal", formula).putNull("offset");
            Files.writeString(root.resolve("formula.lean"), "have " + formula + " := by\n");
            assertTrue(call("search_files", args).startsWith("formula.lean:1: have "));
            Files.writeString(root.resolve("formula.lean"), formula + " access_token=not-for-transmission");
            String denied = call("search_files", args);
            assertTrue(denied.contains("未回传"));
            assertFalse(denied.contains("not-for-transmission"));
        }
    }

    @Test void aLargeLeanModuleCanBeRestoredPagedPatchedAndSavedWithoutSendingItAll() throws Exception {
        String body = "-- ".concat("x".repeat(900)).concat("\n").repeat(10_000);
        String path = "lean/Solution.lean";
        String patch = "*** Begin Patch\n*** Update File: " + path
                + "\n@@\n-  sorry\n+  trivial\n*** End of File\n*** End Patch";
        try (var work = filesOnly()) {
            work.restore(new Draft(CHALLENGE, body + "theorem last : True := by\n  sorry\n"));
            assertEquals(CodexReadPage.preview(body, 0), read(path));
            assertEquals("patched", call("apply_patch", JsonNodeFactory.instance.objectNode().put("patch", patch)));
            String tail = "theorem last : True := by\n  trivial\n";
            assertEquals(tail, call("read_file", path(path).put("offset", body.length())));
            assertEquals(new Draft(CHALLENGE, body + tail), work.draft());
            assertEquals("saved", write(path, body + tail));
            assertEquals(tail, call("read_file", path(path).put("offset", body.length())));
        }
    }

    @Test void pathsMustStayRelativeAndOutsideReservedTreesAndDeviceNames() throws Exception {
        Path outside = Files.writeString(temp.resolve("outside.txt"), "untouched");
        try (var workspace = filesOnly()) {
            for (var name : List.of("", "../outside.txt", "..\\outside.txt", outside.toString(), "/outside.txt",
                    "a/../../outside.txt", "./request.txt", "a//b", "request.txt/child", "request.txt:stream",
                    ".GiT/config", "lean/ToOls/data", "Packages/cache", "bad\0name", "bad\tname",
                    "trailing ", "trailing.", "NUL.txt", "com1", "LPT².log", "CONOUT$.dat")) {
                denied(name);
            }
            assertEquals(INPUT, read("request.txt"));
            assertEquals(INPUT, call("read_file", path("request.txt").putNull("offset").putNull("length")));
            for (var definition : grant.definitions()) {
                var schema = definition.inputSchema();
                assertEquals(schema.path("properties").size(), schema.path("required").size(), definition.name());
                assertFalse(schema.path("additionalProperties").asBoolean(true));
            }
            assertEquals("untouched", Files.readString(outside));
        }
    }

    @Test void hardLinksCannotSupplyOrReplaceADraft() throws Exception {
        Path original = Files.writeString(temp.resolve("original.lean"), "untouched");
        try (var workspace = filesOnly()) {
            Path linked = Files.createLink(Files.createDirectory(root.resolve("lean")).resolve("Solution.lean"), original);
            denied("lean/Solution.lean");
            assertThrows(IOException.class, workspace::draft);
            assertThrows(IOException.class, () -> workspace.restore(new Draft("", SOLUTION)));
            assertTrue(Files.isSameFile(original, linked));
            assertEquals("untouched", Files.readString(original));
        }
    }

    @Test void aRedirectedParentCannotExposeOrCreateFilesOutsideTheCopy() throws Exception {
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path original = Files.writeString(outside.resolve("Challenge.lean"), "untouched");
        try (var workspace = filesOnly()) {
            Path link = root.resolve("lean");
            if (java.io.File.separatorChar == '\\') {
                var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                        link.toString(), outside.toString()).start();
                assertEquals(0, child.waitFor());
            } else {
                Files.createSymbolicLink(link, outside);
            }
            try {
                denied("lean/Challenge.lean");
                denied("lean/new/file");
                assertTrue(patch("*** Add File: entry\n+new\n*** Add File: lean/new/file\n+x\n")
                        .contains("未应用"));
                assertTrue(Files.notExists(root.resolve("entry")));
                assertThrows(IOException.class, workspace::draft);
                assertThrows(IOException.class, () -> workspace.restore(new Draft("", SOLUTION)));
                assertEquals("untouched", Files.readString(original));
                assertTrue(Files.notExists(outside.resolve("new")));
                assertTrue(Files.notExists(outside.resolve("Solution.lean")));
            } finally {
                Files.delete(link);
            }
        }
    }

    @Test void replacingTheWorkspaceRootInvalidatesExistingHandles() throws Exception {
        try (var workspace = filesOnly()) {
            Files.move(root, temp.resolve("original"));
            Path substitute = Files.writeString(Files.createDirectory(root).resolve("request.txt"), "other");
            assertThrows(IOException.class, () -> read("request.txt"));
            assertThrows(IOException.class, () -> write("request.txt", "replacement"));
            assertThrows(IOException.class, () -> run("test"));
            assertThrows(IOException.class, workspace::draft);
            assertEquals("other", Files.readString(substitute));
        }
    }

    @Test void aRevokedGrantDiscardsInFlightOutputAndDeniesSubsequentAccess() throws Exception {
        var executions = new AtomicInteger();
        try (var workspace = open(command -> {
            executions.incrementAndGet();
            valid.set(false);
            return "withheld output";
        })) {
            assertThrows(IOException.class, () -> run("first"));
            assertThrows(IOException.class, () -> run("second"));
            assertThrows(IOException.class, () -> read("request.txt"));
            assertThrows(IOException.class, () -> write("new", "replacement"));
            assertThrows(IOException.class, () -> workspace.restore(new Draft(CHALLENGE, SOLUTION)));
            assertThrows(IOException.class, workspace::draft);
            assertTrue(Files.notExists(root.resolve("new")));
            assertEquals(1, executions.get());
        }
    }

    @Test void fileAndCommandOutputPassThroughTheSamePrivacyCheck() throws Exception {
        String secret = "synthetic@example.test";
        try (var workspace = open(command -> switch (command) {
            case "check" -> "exit=1\nSolution.lean:2: type mismatch";
            case "sensitive" -> "exit=0\n" + secret;
            case "broken" -> throw new IOException(secret);
            default -> fail("Invalid command dispatched");
        })) {
            assertEquals("saved", write("note", secret));
            String withheld = read("note");
            assertTrue(withheld.contains("未回传"));
            assertFalse(withheld.contains(secret));
            assertEquals(withheld, run("sensitive"));
            assertEquals("exit=1\nSolution.lean:2: type mismatch", run("check"));
            for (var command : List.of("broken", " ", "bad\0command")) {
                String failure = run(command);
                assertTrue(failure.contains("无法运行"));
                assertFalse(failure.contains(secret));
            }
        }
    }

    @Test void interruptionCancelsACommandWithoutReturningAResult() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workspace = open(command -> {
            started.countDown();
            release.await();
            return "late output";
        })) {
            var task = new FutureTask<>(() -> run("wait"));
            Thread worker = Thread.startVirtualThread(task);
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                worker.interrupt();
                var stopped = assertThrows(ExecutionException.class, () -> task.get(5, TimeUnit.SECONDS));
                assertInstanceOf(InterruptedException.class, stopped.getCause());
            } finally {
                release.countDown();
            }
        }
        assertEquals(1, cleanups.get());
    }

    @Test void failedInitializationAndRepeatedCloseEachCleanUpOnce() throws Exception {
        valid.set(false);
        assertThrows(IOException.class, this::filesOnly);
        assertTrue(Files.notExists(root.resolve("request.txt")));
        assertEquals(1, cleanups.get());
        valid.set(true);
        var workspace = filesOnly();
        workspace.close();
        workspace.close();
        assertEquals(2, cleanups.get());
        assertThrows(IOException.class, () -> read("request.txt"));
        assertThrows(IOException.class, () -> run("late"));
        assertThrows(IOException.class, workspace::draft);
    }

    @Test void canFindAndPatchAnExistingProofWithoutShellOrExposingOtherDirectories() throws Exception {
        try (var work = filesOnly()) {
            var json = JsonNodeFactory.instance;
            String patch = "*** Begin Patch\n*** Update File: lean/Solution.lean\n@@\n-  exact bad\n+  rfl\n*** End Patch";
            assertEquals("saved", write("lean/Solution.lean", "theorem a : True := by\n  exact bad\n"));
            assertTrue(call("list_files", json.objectNode()).contains("Solution.lean"));
            assertTrue(call("search_files", json.objectNode().put("literal", "exact bad")).contains("Solution.lean"));
            assertEquals("patched", call("apply_patch", json.objectNode().put("patch", patch)));
            assertTrue(work.draft().solution().endsWith("  rfl\n"));
            assertTrue(call("apply_patch", json.objectNode().put("patch", patch)).contains("未应用"));
            String bad = "*** Begin Patch\n*** Add File: ../breach\n+bad\n*** End Patch";
            assertTrue(call("apply_patch", json.objectNode().put("patch", bad)).contains("未应用"));
            assertTrue(Files.notExists(temp.resolve("breach")));
            write("local.txt", "access_token=not-for-transmission");
            assertFalse(call("search_files", json.objectNode().put("literal", "token")).contains("not-for-transmission"));
        }
    }
}
