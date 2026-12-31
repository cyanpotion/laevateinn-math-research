package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoCredentialFixture;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.zip.ZipInputStream;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioZenodoTest {
    private static final Path HOME = Files.isDirectory(Path.of("math_research_public")) ? Path.of(".")
            : Path.of("src/laevateinn-math-research");
    private static final String STATEMENT = "A tree on two vertices has one edge.";
    @TempDir Path home;
    private final Sandbox server = new Sandbox();
    private String id;
    private Notebook book;
    private String sha;

    private StudioZenodo.Selection setup(ZenodoCredentials credentials) throws Exception {
        Path profile = home.resolve("player");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable", 10).id();
        book.store().saveDraft(id, "\\section{Trees}\n" + STATEMENT, PaperPdf.draft("Trees", STATEMENT));
        return prepareEdition(credentials, 1);
    }

    private StudioZenodo.Selection prepareEdition(ZenodoCredentials credentials, int edition) throws Exception {
        Path profile = home.resolve("player");
        String form = PreprintDesk.template(book, id, edition, HOME, profile)
                .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                .replace("作者=", "作者=Test, Alice|Example Lab");
        String saved = PreprintDesk.save(book, id, edition, HOME, profile, form);
        assertTrue(saved.startsWith("已保存"), saved);
        sha = PreprintDesk.publication(book, id, edition, profile).sha256();
        // Test the transport and consent boundary without requiring a TeX installation.
        // The production archive reader must reject this synthetic checkpoint (see below).
        return new StudioZenodo.Selection(book, id, edition, HOME, profile, credentials, (notebook, paperId, event) -> {
            assertEquals(id, paperId);
            assertEquals(event, notebook.run(paperId).orElseThrow().history().getLast());
        });
    }

    private void signIn(ZenodoCredentials credentials) throws IOException {
        credentials.apply(SANDBOX, "local", credentials.revision(SANDBOX, "local"),
                ZenodoCredentialDialog.Choice.SAVE, "mock-test".toCharArray());
    }

    private ResearchRun pass(String expectedPdf) throws Exception {
        var run = book.run(id).orElseThrow();
        while (run.step() < 6) {
            for (int count = 0; count < run.limit(); count++) {
                run = run.dispatch("draft", "rules");
                run = run.finish(run.pending().id(), StepReport.unverified("draft", "待核"));
            }
            run = LegacySkip.skip(run);
        }
        String revision = LessonBook.revision(book.store(), id);
        String rules = RuleLoader.selected(HOME, home.resolve("player")).snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var sent = run.dispatch(revision, rules);
        var receipts = StepReport.required(6).stream().map(check -> check == StepReport.Check.FINAL_FILES
                ? new StepReport.Receipt(check, revision, "reference-files", "sha256:" + expectedPdf)
                : new StepReport.Receipt(check, revision, "synthetic-" + check, "location-" + check)).toList();
        String done = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        var passed = sent.finish(sent.pending().id(), new StepReport(revision, done, StepReport.Meaning.COMPLETE,
                done, List.of(), receipts));
        assertEquals(7, passed.step());
        return passed;
    }

    private String confirm(StudioZenodo.Preview preview) {
        return preview.form().replace("本版原句=", "本版原句=" + STATEMENT)
                .replace("本人核查过程=", "本人核查过程=private-check: A single pair of distinct vertices must be adjacent.")
                + "授权公开到沙盒 " + sha.substring(0, 12);
    }

    private SubmissionHistory.Log preprints() throws IOException {
        return SubmissionHistory.readPreprints(home, book.collection(), id);
    }

    @Test void aNewMessageDuringDataSelectionOrReadbackInvalidatesOnlyThatConfirmation() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            var first = new StudioZenodo.Conversation(selection, home);
            assertTrue(selection.preview(null).fresh());
            SubmissionHistory.appendPreprint(home, book.collection(), id, null, 1, "PLAYER", "我想修改附件。");
            var finalPreview = selection.preview();
            assertTrue(first.execute(finalPreview, confirm(finalPreview)).contains("对话已变化"));
            assertTrue(server.requests.isEmpty());
            assertFalse(Files.exists(home.resolve("player/zenodo-contributions")));
            var missing = selection.preview();
            assertTrue(new StudioZenodo.Conversation(selection, home).execute(missing, missing.form())
                    .contains("未确认"));
            assertEquals(1, preprints().size());
            assertTrue(server.requests.isEmpty());

            var release = new StudioZenodo.Conversation(selection, home);
            var preview = selection.preview();
            server.lost = true;
            assertTrue(release.execute(preview, confirm(preview)).contains("发布结果待确认"));
            int sent = server.requests.size();
            var retry = new StudioZenodo.Conversation(selection, home);
            var recovery = selection.preview();
            SubmissionHistory.appendPreprint(home, book.collection(), id, preprints().head(), 1, "PLAYER", "先等等。");
            String query = "仅查询沙盒 " + sha.substring(0, 12);
            assertTrue(retry.execute(recovery, recovery.form() + query).contains("对话已变化"));
            assertEquals(sent, server.requests.size());
            var active = selection.preview();
            var read = new StudioZenodo.Conversation(selection, home);
            assertTrue(read.execute(active, active.form() + query).contains("10.5072/zenodo.123"));
            assertTrue(server.requests.subList(sent, server.requests.size()).stream().allMatch(r -> r.startsWith("GET ")));
            var entries = preprints().entries();
            assertEquals(List.of("PLAYER", "APPROVED", "RESULT", "PLAYER", "PUBLISH", "RESULT"),
                    entries.stream().map(SubmissionHistory.Entry::kind).toList());
            assertTrue(entries.get(1).text().contains("授权"));
            assertTrue(entries.get(2).text().contains("发布结果待确认"));
            assertFalse(entries.get(2).text().contains("DOI"));
            assertTrue(entries.get(4).text().contains("只读核对"));
            assertFalse(entries.get(4).text().contains("授权"));
            assertTrue(entries.getLast().text().contains("10.5072/zenodo.123"));
            assertTrue(entries.getLast().text().contains("沙盒"));
            for (var row : entries) {
                assertEquals(1, row.edition());
                for (var hidden : List.of("local", "mock-test", "Test, Alice", "private-check", "本人核查过程",
                        "确认=", home.toString(), STATEMENT, sha.substring(0, 12))) assertFalse(row.text().contains(hidden));
            }
            assertTrue(SubmissionHistory.read(home, book.collection(), id).entries().isEmpty());
        }
    }

    @Test void conversationChangeDuringReleaseStopsNextWriteAndKeepsTheRealJournalOutcome() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var source = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            var selection = new StudioZenodo.Selection(book, id, 1, HOME, source.profile(), credentials,
                    (notebook, paper, event) -> {
                        source.archive().verify(notebook, paper, event);
                        if (server.requests.isEmpty()) return;
                        var log = preprints();
                        assertEquals("APPROVED", log.entries().getLast().kind());
                        SubmissionHistory.appendPreprint(home, book.collection(), id, log.head(), 1, "PLAYER", "暂停上传。");
                    });
            var conversation = new StudioZenodo.Conversation(selection, home);
            var preview = selection.preview();
            String report = conversation.execute(preview, confirm(preview));
            assertTrue(report.contains("编号 123") && report.contains("已有草稿") && report.contains("未写入"), report);
            assertEquals(List.of("POST /api/deposit/depositions"), server.requests);
            assertEquals(List.of("APPROVED", "PLAYER"),
                    preprints().entries().stream().map(SubmissionHistory.Entry::kind).toList());
            var journal = new PublicationJournal(source.profile().resolve("publications"), "local", SANDBOX, id, "v1", sha);
            assertEquals(PublicationJournal.Recovery.INSPECT_DRAFT, journal.recovery());
        }
    }

    private void recordStepFourPass() throws Exception {
        String revision = LessonBook.revision(book.store(), id);
        var step = ResearchRun.start(id, 4, 10).dispatch(revision, "rules");
        var receipts = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "synthetic", "missing-" + check)).toList();
        String done = "本版全文所有数学结论均已完成形式化证明。";
        book.saveRun(id, step.finish(step.pending().id(), new StepReport(revision, done,
                StepReport.Meaning.COMPLETE, done, List.of(), receipts)));
        assertEquals(5, book.run(id).orElseThrow().step());
    }

    @Test void aStepFourPassAloneCannotCertifyTheCurrentFilesOrPreventRelease() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            recordStepFourPass();
            book.saveRun(id, pass(sha));
            var preview = selection.preview();
            assertFalse(preview.form().contains("同版有全文结论清单和全量本机通过回执"));
            assertTrue(preview.form().contains("暂无可核实的本版全量通过回执"));
            var conversation = new StudioZenodo.Conversation(selection, home);
            assertTrue(conversation.execute(preview, confirm(preview)).contains("10.5072/zenodo.123"));
            assertEquals(List.of("APPROVED", "RESULT"),
                    preprints().entries().stream().map(SubmissionHistory.Entry::kind).toList());
            assertTrue(preprints().entries().getLast().text().contains("本版 DOI 10.5072/zenodo.123"));
        }
    }

    @Test void laterProofsUpdateCoverageAndChangedReceiptsRevokeConsent() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            setup(credentials);
            signIn(credentials);
            recordStepFourPass();
            book.store().saveDraft(id, "\\section{Edge count}\n" + STATEMENT, PaperPdf.draft("Trees", STATEMENT));
            var selection = prepareEdition(credentials, 2);
            var passed = book.saveRun(id, pass(sha));
            var data = Files.writeString(home.resolve("edges.csv"), "vertices,edges\n2,1\n");
            var before = selection.preview(List.of(data));
            assertTrue(before.form().contains("早期稿件的通过记录，未确认覆盖本版"));
            assertFalse(before.form().contains("lean/Solution.lean"));
            String replay = saveSyntheticProofs(2);
            byte[] receipt = book.store().readEvidence(id, replay).orElseThrow();
            var checked = selection.preview(List.of(data));
            assertTrue(checked.form().contains("已跳过步骤 [5]") && checked.form().contains("两项同时通过 1/1"));
            assertTrue(checked.form().contains("未隔离") && checked.form().contains("官方核验未执行"));
            assertFalse(checked.form().contains("早期稿件") || checked.form().contains("private-output"));
            assertTrue(assertThrows(IOException.class, () -> before.execute(confirm(before)))
                    .getMessage().contains("请重新核对发布预览"));
            book.store().saveEvidence(id, replay, "{}".getBytes(UTF_8));
            assertTrue(assertThrows(IOException.class, () -> checked.execute(confirm(checked)))
                    .getMessage().contains("请重新核对发布预览"));
            assertTrue(server.requests.isEmpty());
            assertFalse(Files.exists(home.resolve("player/zenodo-contributions")));
            var damaged = selection.preview(List.of(data));
            assertTrue(damaged.form().contains("早期稿件的通过记录，未确认覆盖本版"));
            assertFalse(damaged.form().contains("两项同时通过") || damaged.form().contains("lean/Solution.lean"));
            assertEquals(passed, book.run(id).orElseThrow());

            book.store().saveEvidence(id, replay, receipt);
            var restored = selection.preview(List.of(data));
            assertEquals(checked.form(), restored.form());
            assertTrue(restored.execute(confirm(restored)).contains("10.5072/zenodo.123"));
            assertUploadedResearch(restored.form(), data);
        }
    }

    private void assertUploadedResearch(String preview, Path data) throws Exception {
        byte[] archive = server.uploadedSupplement();
        assertTrue(preview.contains("research.zip · " + archive.length + " 字节 · SHA-256 " + digest(archive)));
        var files = new TreeMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive), UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                byte[] bytes = zip.readAllBytes();
                assertNull(files.put(name, bytes), name);
                assertTrue(preview.contains(name + " · " + bytes.length + " 字节 · SHA-256 " + digest(bytes)), name);
                assertFalse(new String(bytes, UTF_8).contains("private-output"), name);
            }
        }
        assertEquals(Set.of("README.md", "SHA256SUMS", "paper/main.tex", "data/edges.csv",
                "lean/Challenge.lean", "lean/Solution.lean", "lean/lean-toolchain", "lean/lake-manifest.json",
                "lean/lakefile.toml", "lean/comparator.json", "lean/Audit.lean", "lean/claims.json"), files.keySet());
        assertArrayEquals(book.store().readVersion(id, 2).getBytes(UTF_8), files.get("paper/main.tex"));
        assertArrayEquals(Files.readAllBytes(data), files.get("data/edges.csv"));
        for (String name : List.of("lean/Challenge.lean", "lean/Solution.lean")) {
            assertArrayEquals(book.store().readEvidence(id, name).orElseThrow(), files.get(name), name);
        }
    }

    private static String digest(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    // Simulate a later local replay without starting tools or adding a step-four workflow event.
    private String saveSyntheticProofs(int edition) throws Exception {
        var profile = home.resolve("player");
        var store = book.store();
        String lock = LeanToolchains.pinPending(store, id, LeanToolchains.choose("4.10.0"), LeanToolchains.offline());
        var files = ProofDraft.assemble(List.of("Tree.edges"), JSON.readTree("""
                [{"target":"Tree.edges","statement":": (2 : Nat) - 1 = 1","proof":"rfl"}]
                """)).files();
        for (var file : files.entrySet()) store.saveEvidence(id, file.getKey(), file.getValue());
        String form = ClaimDesk.template(book, id, edition, HOME, profile).lines().filter(line -> line.startsWith("#"))
                .collect(Collectors.joining("\n")).replace("全文核定=否", "全文核定=是")
                + "\nC1｜2｜" + STATEMENT + "｜无｜｜line 2｜Tree.edges\n";
        ClaimDesk.save(book, id, edition, HOME, profile, form);
        var review = ClaimDesk.reviewed(book, id, edition, profile).orElseThrow();
        String revision = LessonBook.revision(store, id);
        String source = digest(store.readVersion(id, edition).getBytes(UTF_8));
        var evidence = new KnowledgeIndex.Evidence("lean/Challenge.lean", "本版声明人工核对", review.challengeSha256());
        var item = new KnowledgeIndex.Claim("C1", "Tree.edges", "", STATEMENT, List.of(),
                KnowledgeIndex.Status.UNCHECKED, "", List.of(), List.of("L2"), evidence, List.of());
        byte[] claims = JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript(id, edition, source, List.of(item)));
        store.saveEvidence(id, "research/claims.json", claims);
        String header = digest("theorem Tree.edges : (2 : Nat) - 1 = 1".getBytes(UTF_8));
        var claim = new Formalization.Claim("C1", "Tree.edges", header, true);
        byte[] inventory = JSON.writeValueAsBytes(new Formalization.Inventory(revision, "synthetic", digest(claims),
                Map.of("main.tex", source), true, List.of(), List.of(claim)));
        var target = new Formalization.Target("C1", "Tree.edges", header, true, true, true, true, false,
                List.of(), List.of());
        var runs = new ArrayList<Formalization.Run>();
        for (var tool : Formalization.Tool.values()) {
            boolean lean = tool == Formalization.Tool.LEAN;
            var inputs = new Formalization.Inputs(lock, digest(files.get("lean/lake-manifest.json")),
                    "Challenge", review.challengeSha256(), "Solution", digest(files.get("lean/Solution.lean")),
                    lean ? "" : digest(files.get("lean/comparator.json")));
            runs.add(new Formalization.Run(tool, inputs, lean ? "4.10.0" : "synthetic", "5.0", "Windows", "Windows",
                    true, false, true, lean ? List.of("lean", "Solution.lean") : List.of("comparator", "--json"),
                    "private-output", 0, false, List.of(target)));
        }
        byte[] replay = JSON.writeValueAsBytes(new Formalization.Replay(revision, "synthetic", digest(inventory), runs));
        String path = "research/proofs/" + digest(replay) + ".json";
        store.saveEvidence(id, "research/proofs/" + digest(inventory) + ".json", inventory);
        store.saveEvidence(id, path, replay);
        String policy = RuleLoader.selected(HOME, profile).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        ProfileFiles.write(profile, "proof-checks", digest((id + "\n" + revision).getBytes(UTF_8)) + ".json",
                JSON.writeValueAsBytes(Map.of("session", "synthetic", "policy", policy, "review",
                        digest(JSON.writeValueAsBytes(review)), "inventory", digest(inventory), "replay", digest(replay))));
        return path;
    }

    @Test void releaseAndAuditBothRequireCurrentApprovalsBeforeSendingAnything() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            Path profile = home.resolve("player");
            Path root = Files.createDirectory(home.resolve("synthetic-guides"));
            Files.writeString(root.resolve("rules.json"), """
                    {"format":1,"common":[],"optional":{"zenodo_preprint":["ZENODO_RELEASE_GUIDE.md"]},
                     "steps":{"6":["REFERENCE_AUDIT_PROMPT.md","REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                     "sections":{"6":{"use":"Review","independent":"Read only"}}}
                    """);
            var choice = new RuleSelection(HOME, profile);
            choice.choosePrivate(root);
            String prompt = "REFERENCE_AUDIT_PROMPT.md";
            Files.writeString(root.resolve(prompt), "Omitted\n## Review\nCheck all.\n## Read only\nRead all.");
            choice.approve(choice.preview(prompt, "2-3,4-5"));
            String guide = "ZENODO_RELEASE_GUIDE.md";
            for (String file : List.of("REFERENCE_AUDIT.md", "REFERENCE_AUDIT_TEMPLATE.md", guide)) {
                Files.writeString(root.resolve(file), "Omitted\nCompare synthetic evidence.");
                if (!file.equals(guide)) choice.approve(choice.preview(file, "2"));
            }
            book.saveRun(id, pass(sha));
            assertTrue(PreprintDesk.report(book, id, 1, HOME, profile).contains("预印本规范未就绪"));
            assertFalse(assertThrows(IOException.class, selection::preview).getMessage().contains(guide));
            choice.approve(choice.preview(guide, "2"));
            String report = PreprintDesk.report(book, id, 1, HOME, profile);
            assertTrue(report.contains("已核准私人摘录"), report);
            var pending = selection.preview();
            String digest = RuleLoader.selected(HOME, profile).snapshot("zenodo_preprint", RuleLoader.Role.COORDINATOR).digest();
            for (String hidden : List.of("Compare synthetic evidence.", root.toString(), digest)) {
                assertFalse(report.contains(hidden) || pending.form().contains(hidden));
            }
            choice.revoke(guide);
            choice.approve(choice.preview(guide, "2"));
            assertThrows(IOException.class, () -> pending.execute(confirm(pending)));
            assertTrue(selection.preview().fresh());
            choice.useBundled();
            assertTrue(assertThrows(IOException.class, selection::preview).getMessage().contains("引用回执未覆盖"));
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void privatePreviewRequiresTheExactHumanConfirmationCurrentTokenAndMatchingAudit() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            assertThrows(IOException.class, selection::preview);
            signIn(credentials);
            assertThrows(IOException.class, selection::preview);
            var wrong = pass("0".repeat(64));
            String revision = LessonBook.revision(book.store(), id);
            String rules = wrong.history().getLast().attempt().rulesVersion();
            assertThrows(IOException.class, () -> StudioZenodo.reference(wrong, revision, sha, rules));
            var passed = pass(sha);
            book.saveRun(id, passed);
            var productionChecks = new StudioZenodo.Selection(book, id, 1, HOME, home.resolve("player"), credentials);
            assertTrue(assertThrows(IOException.class, productionChecks::preview).getMessage().contains("封存记录"));
            assertThrows(IOException.class, () -> StudioZenodo.reference(passed, revision, sha, "new rules"));
            var preview = selection.preview();
            assertTrue(preview.form().contains("Test, Alice"));
            assertTrue(preview.form().contains("已跳过步骤 [1, 2, 3, 4, 5]"));
            assertTrue(preview.form().contains("已人工跳过，未核实本版覆盖范围"));
            assertFalse(preview.form().contains("mock-test"));
            assertThrows(IOException.class, () -> preview.execute(preview.form()));
            var altered = selection.preview();
            assertThrows(IOException.class, () -> altered.execute(confirm(altered).replace("Trees", "Other")));
            var missing = selection.preview();
            assertThrows(IOException.class, () -> missing.execute(confirm(missing).replace(STATEMENT, "Unrelated")));
            var stale = selection.preview();
            signIn(credentials);
            assertThrows(IOException.class, () -> stale.execute(confirm(stale)));
            assertTrue(server.requests.isEmpty());
            assertFalse(Files.exists(home.resolve("player/zenodo-contributions")));
            var finalPreview = selection.preview();
            String result = finalPreview.execute(confirm(finalPreview));
            assertTrue(result.contains("10.5072/zenodo.123") && result.contains("沙盒"), result);
            assertFalse(result.contains("Test, Alice") || result.contains("private-check"));
            int count = server.requests.size();
            assertThrows(IOException.class, () -> finalPreview.execute(confirm(finalPreview)));
            assertTrue(selection.preview().verified());
            assertEquals(count, server.requests.size());
            assertEquals(passed, book.run(id).orElseThrow());
        }
    }

    @Test void contributionMustQuoteOneWholeSentenceOfTheManuscript() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            setup(credentials);
            String sentence = "The bound is sharp, e.g. for weights of 0.5.";
            String body = "# Heading. Title only.\n% Note. Comment only.\n"
                    + STATEMENT + " " + sentence + " This ends the proof.";
            book.store().saveDraft(id, body, PaperPdf.draft("Trees", body));
            var selection = prepareEdition(credentials, 2);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            for (String invalid : List.of("tree", "two vertices has one edge.", "A tree on two vertices",
                    "Title only.", "Comment only.", STATEMENT + " " + sentence)) {
                var preview = selection.preview();
                String answer = confirm(preview).replace(STATEMENT, invalid);
                assertThrows(IOException.class, () -> preview.execute(answer), invalid);
                assertTrue(server.requests.isEmpty());
                assertFalse(Files.exists(home.resolve("player/zenodo-contributions")));
            }
            var preview = selection.preview();
            assertTrue(preview.execute(confirm(preview).replace(STATEMENT, sentence)).contains("10.5072/zenodo.123"));
        }
    }

    @Test void lostPublicReplyCanOnlyLeadToAnonymousReadback() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            server.lost = true;
            var first = selection.preview();
            assertTrue(first.form().contains("research.zip") && first.form().contains("paper/main.tex"));
            assertTrue(first.form().contains("未附支撑数据"));
            var lost = assertThrows(IOException.class, () -> first.execute(confirm(first)));
            assertTrue(first.failure(lost).contains("发布结果待确认"));
            assertTrue(first.failure(lost).contains("编号 123"));
            book.store().saveDraft(id, "Later", PaperPdf.draft("Trees", "Later"));
            int sent = server.requests.size();
            var retry = selection.preview();
            assertFalse(retry.fresh());
            assertThrows(IOException.class, () -> retry.execute(confirm(retry)));
            var recovery = selection.preview();
            String result = recovery.execute(recovery.form() + "仅查询沙盒 " + sha.substring(0, 12));
            assertTrue(result.contains("10.5072/zenodo.123"));
            assertEquals(List.of("GET /api/records/123", "GET /api/records/123/files/main.pdf/content",
                            "GET /api/records/123/files/research.zip/content"),
                    server.requests.subList(sent, server.requests.size()));
            assertTrue(selection.preview().verified());
        }
    }

    @Test void changedSelectedDataRequiresANewPreviewAndConsentBeforeAnyRequest() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            var data = Files.writeString(home.resolve("counts.csv"), "vertices,edges\n2,1\n");
            var before = selection.preview(List.of(data));
            String consent = confirm(before);
            assertTrue(consent.contains("data/counts.csv") && consent.contains(digest(Files.readAllBytes(data))));
            Files.writeString(data, "vertices,edges\n3,2\n");
            assertThrows(IOException.class, () -> before.execute(consent));
            var after = selection.preview(List.of(data));
            assertTrue(after.fresh());
            assertTrue(after.form().contains(digest(Files.readAllBytes(data))));
            assertThrows(IOException.class, () -> after.execute(consent));

            var missing = selection.preview(List.of(data));
            Files.delete(data);
            String notice = new StudioZenodo.Conversation(selection, home).execute(missing, confirm(missing));
            assertTrue(notice.contains("所选公开数据"), notice);
            assertFalse(notice.contains("counts.csv") || notice.contains(home.toString()));
            assertTrue(preprints().entries().isEmpty());
            assertFalse(Files.exists(home.resolve("player/zenodo-contributions")));
            assertTrue(server.requests.isEmpty());
            assertTrue(new PublicationJournal(home.resolve("player/publications"), "local", SANDBOX, id, "v1", sha)
                    .history().isEmpty());
        }
    }

    @Test void largeArchiveIsReviewedInFullAndCanBeFollowedByASmallerEdition() throws Exception {
        Path file = home.resolve("large.pdf");
        try (var document = new PDDocument()) {
            for (int i = 0; i < 301; i++) document.addPage(new PDPage());
            var padding = new PDStream(document);
            try (var output = padding.createOutputStream()) {
                byte[] block = new byte[64 * 1024];
                Arrays.fill(block, (byte) ' ');
                for (int i = 0; i < 512; i++) output.write(block);
            }
            document.getPage(300).setContents(padding);
            document.save(file.toFile());
        }
        byte[] pdf = Files.readAllBytes(file);
        assertTrue(pdf.length > 32 << 20);
        try (var credentials = new ZenodoCredentials(server)) {
            setup(credentials);
            book.store().saveDraft(id, STATEMENT, pdf);
            prepareEdition(credentials, 2);
            var edition = PreprintDesk.publication(book, id, 2, home.resolve("player"));
            assertEquals(pdf.length, edition.size());
            assertEquals(digest(pdf), edition.sha256());
            try (var client = server.apply(SANDBOX, "mock".toCharArray())) {
                var plan = client.prepare(id, "v2", edition.pdf(), edition.metadata());
                assertEquals(edition.size(), plan.size());
                assertEquals(edition.sha256(), plan.sha256());
            }
            book.store().saveDraft(id, STATEMENT, PaperPdf.draft("Trees", "Shorter"));
            var current = prepareEdition(credentials, 3);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            assertTrue(current.preview().fresh());
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void missingPriorPdfCannotHideAnUncertainPublicationOrBreakItsVersionChain() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var first = setup(credentials);
            signIn(credentials);
            Path profile = home.resolve("player");
            var original = PreprintDesk.publication(book, id, 1, profile);
            var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", sha);
            // The old attempt reached the in-memory sandbox but its publish response was lost.
            server.lost = true;
            try (var client = credentials.open(SANDBOX, "local", credentials.revision(SANDBOX, "local"))) {
                var plan = client.prepare(id, "v1", original.pdf(), original.metadata());
                var review = new ZenodoClient.Review(sha, "local-check", "local-audit", true);
                assertThrows(IOException.class, () -> journal.publish(client, plan, review,
                        ZenodoClient.Confirmation.PUBLIC_RELEASE));
            }
            var history = journal.history();
            assertEquals(ZenodoClient.Stage.PUBLISHING, history.getLast().receipt().stage());
            int sent = server.requests.size();
            book.store().saveDraft(id, STATEMENT, PaperPdf.draft("Trees", "Later"));
            var current = prepareEdition(credentials, 2);
            book.saveRun(id, pass(sha));
            var oldPdf = Files.readAllBytes(original.pdf());
            Files.delete(original.pdf());
            var blocked = assertThrows(IOException.class, current::preview);
            assertTrue(blocked.getMessage().contains("第 1 版") && blocked.getMessage().contains("PDF"));
            assertFalse(blocked.getMessage().contains(home.toString()));
            assertEquals(history, journal.history());
            assertEquals(sent, server.requests.size());

            Files.write(original.pdf(), oldPdf);
            assertTrue(assertThrows(IOException.class, current::preview).getMessage().contains("状态未确认"));
            assertEquals(sent, server.requests.size());
            var recovery = first.preview();
            recovery.execute(recovery.form() + "仅查询沙盒 " + original.sha256().substring(0, 12));
            assertEquals(List.of("GET /api/records/123", "GET /api/records/123/files/main.pdf/content"),
                    server.requests.subList(sent, server.requests.size()));
            assertTrue(current.preview().form().contains("原版 DOI 10.5072/zenodo.123"));
        }
    }

    @Test void recoveringAnInheritedDraftShowsTheOriginalSeriesAndRefusesChangedHistory() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var first = setup(credentials);
            signIn(credentials);
            Path profile = home.resolve("player");
            Path journals = profile.resolve("publications");
            var original = PreprintDesk.publication(book, id, 1, profile);
            var journal = new PublicationJournal(journals, "local", SANDBOX, id, "v1", sha);
            ZenodoClient.Receipt prior;
            try (var client = credentials.open(SANDBOX, "local", credentials.revision(SANDBOX, "local"))) {
                var plan = client.prepare(id, "v1", original.pdf(), original.metadata());
                prior = journal.publish(client, plan, new ZenodoClient.Review(sha, "local-check", "local-audit", true),
                        ZenodoClient.Confirmation.PUBLIC_RELEASE);
            }
            Path parent;
            try (var files = Files.list(journals)) {
                parent = files.findFirst().orElseThrow();
            }
            book.store().saveDraft(id, STATEMENT, PaperPdf.draft("Trees", "Later"));
            var current = prepareEdition(credentials, 2);
            var next = PreprintDesk.publication(book, id, 2, profile);
            var attempt = new PublicationJournal(journals, "local", SANDBOX, id, "v2", sha);
            // Stop before either PUT. Keep the inherited fields and attachment on the fake service.
            try (var client = credentials.open(SANDBOX, "local", credentials.revision(SANDBOX, "local"))) {
                var plan = client.prepare(id, "v2", next.pdf(), next.metadata(), prior, () -> {
                    if (attempt.recovery() == PublicationJournal.Recovery.INSPECT_DRAFT) {
                        throw new IOException("Interrupted before replacing metadata");
                    }
                });
                assertThrows(IOException.class, () -> attempt.publish(client, plan,
                        new ZenodoClient.Review(sha, "local-check", "local-audit", true),
                        ZenodoClient.Confirmation.PUBLIC_RELEASE));
            }
            // Model a lost creation reply by restoring the last pre-response checkpoint.
            Path active;
            try (var files = Files.list(journals)) {
                active = files.filter(f -> !f.equals(parent)).findFirst().orElseThrow();
            }
            var lines = Files.readAllLines(active);
            assertEquals(2, lines.size());
            Files.writeString(active, lines.getFirst() + "\n");
            assertEquals(PublicationJournal.Recovery.LOCATE_DRAFT, attempt.recovery());
            int sent = server.requests.size();
            String report = PreprintDesk.report(book, id, 2, HOME, profile);
            assertTrue(report.contains("待复核") && report.contains("只读核对"), report);
            var preview = current.preview();
            assertTrue(preview.form().contains("原系列 DOI " + prior.conceptDoi()));
            String query = "仅查询沙盒 " + sha.substring(0, 12);
            String originalLog = Files.readString(parent);
            String differentSeries = originalLog.replace(prior.conceptDoi(), "10.5072/zenodo.120");
            Files.writeString(parent, differentSeries);
            assertThrows(IOException.class, () -> preview.execute(preview.form() + query));
            assertEquals(sent, server.requests.size());
            var wrong = current.preview();
            assertFalse(wrong.execute(wrong.form() + query).contains("[124]"));
            Files.writeString(parent, originalLog);
            var changed = current.preview();
            Files.write(active, lines);
            assertThrows(IOException.class, () -> changed.execute(changed.form() + query));
            assertEquals(sent + 1, server.requests.size());
            Files.writeString(active, lines.getFirst() + "\n");
            var retry = current.preview();
            String found = retry.execute(retry.form() + query);
            assertTrue(found.contains("第 2 版") && found.contains("待复核") && found.contains("同系列候选草稿编号 [124]"), found);
            assertTrue(found.contains("原系列 DOI " + prior.conceptDoi()) && found.contains("sandbox.zenodo.org"), found);
            assertFalse(found.contains("本版 DOI") || found.contains("Test, Alice") || found.contains("mock-test"));
            assertEquals(List.of("GET /api/deposit/depositions", "GET /api/deposit/depositions"),
                    server.requests.subList(sent, server.requests.size()));
            assertEquals(PublicationJournal.Recovery.LOCATE_DRAFT, attempt.recovery());
            assertTrue(first.preview().verified());
        }
    }

    @Test void recheckStopsIfAnUnpublishedOlderPdfDisappearsButSkipsSourceOnlyEditions() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            setup(credentials);
            signIn(credentials);
            Path first = book.store().pdf(id, 1).orElseThrow();
            byte[] pdf = Files.readAllBytes(first);
            book.store().saveDraft(id, "Only source", null);
            book.store().saveDraft(id, STATEMENT, PaperPdf.draft("Trees", "Third edition"));
            var current = prepareEdition(credentials, 3);
            book.saveRun(id, pass(sha));
            var preview = current.preview();
            assertTrue(preview.form().contains("新建公开预印本"));
            Files.delete(first);
            var blocked = assertThrows(IOException.class, () -> preview.execute(confirm(preview)));
            assertTrue(blocked.getMessage().contains("第 1 版") && blocked.getMessage().contains("PDF"));
            assertTrue(server.requests.isEmpty());
            Files.write(first, pdf);
            var restored = current.preview();
            assertTrue(restored.fresh());
            assertTrue(restored.execute(confirm(restored)).contains("10.5072/zenodo.123"));
            assertEquals(1, server.requests.stream().filter("POST /api/deposit/depositions"::equals).count());
            assertTrue(book.store().pdf(id, 2).isEmpty());
        }
    }

    @Test void newEditionRevokesEarlierConsentAndAnOlderEditionIsAlwaysReadOnly() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            recordStepFourPass();
            var passed = book.saveRun(id, pass(sha));
            saveSyntheticProofs(1);
            var old = selection.preview();
            assertTrue(old.form().contains("两项同时通过 1/1"));
            // Even identical source and PDF bytes do not transfer a local proof receipt across editions.
            book.store().saveDraft(id, book.store().readVersion(id, 1), book.store().readPdf(id, 1, 1024 * 1024));
            assertThrows(IOException.class, () -> old.execute(confirm(old)));
            assertTrue(assertThrows(IOException.class, selection::preview).getMessage().contains("历史稿件仅可核对"));
            var next = prepareEdition(credentials, 2);
            book.saveRun(id, passed.reaudit());
            book.saveRun(id, pass(sha));
            var current = next.preview();
            assertFalse(current.form().contains("两项同时通过"));
            assertTrue(current.form().contains("早期稿件的通过记录，未确认覆盖本版"));
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void aDeniedCreationNeedsACompletelyNewConfirmationBeforeWritingAgain() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            var stale = selection.preview();
            var first = selection.preview();
            String create = "POST /api/deposit/depositions";
            server.forbidden = create;
            var denied = assertThrows(IOException.class, () -> first.execute(confirm(first)));
            var notice = first.failure(denied);
            assertTrue(notice.contains("403") && notice.contains("更正令牌"), notice);
            assertFalse(notice.contains("创建结果未知") || notice.contains("勿重复提交"));
            server.forbidden = null;
            assertThrows(IOException.class, () -> first.execute(confirm(first)));
            assertThrows(IOException.class, () -> stale.execute(confirm(stale)));
            var oldToken = selection.preview();
            credentials.apply(SANDBOX, "local", credentials.revision(SANDBOX, "local"),
                    ZenodoCredentialDialog.Choice.SAVE, "mock-corrected".toCharArray());
            assertThrows(IOException.class, () -> oldToken.execute(confirm(oldToken)));
            var unconfirmed = selection.preview();
            assertThrows(IOException.class, () -> unconfirmed.execute(unconfirmed.form()));
            assertEquals(List.of(create), server.requests);
            var retry = selection.preview();
            assertTrue(retry.fresh() && retry.form().contains("上次建稿被拒"));
            assertTrue(retry.execute(confirm(retry)).contains("10.5072/zenodo.123"));
            assertEquals(2, server.requests.stream().filter(create::equals).count());
            assertTrue(selection.preview().verified());
        }
    }

    @Test void deniedHistoricalCreationCanNeitherBeResentNorBlockTheNextFreshEdition() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var old = setup(credentials);
            signIn(credentials);
            var profile = home.resolve("player");
            var original = PreprintDesk.publication(book, id, 1, profile);
            var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", sha);
            server.forbidden = "POST /api/deposit/depositions";
            try (var client = credentials.open(SANDBOX, "local", credentials.revision(SANDBOX, "local"))) {
                var plan = client.prepare(id, "v1", original.pdf(), original.metadata());
                var review = new ZenodoClient.Review(sha, "local-check", "local-audit", true);
                assertThrows(IOException.class, () -> journal.publish(client, plan, review,
                        ZenodoClient.Confirmation.PUBLIC_RELEASE));
            }
            assertThrows(IOException.class, old::preview);
            book.store().saveDraft(id, STATEMENT, PaperPdf.draft("Trees", "Later"));
            var next = prepareEdition(credentials, 2);
            book.saveRun(id, pass(sha));
            assertTrue(assertThrows(IOException.class, old::preview).getMessage().contains("历史稿件仅可核对"));
            assertTrue(next.preview().form().contains("新建公开预印本"));
            assertEquals(List.of(server.forbidden), server.requests);
        }
    }

    private StudioZenodo.Selection loseDraftCreationReply(ZenodoCredentials credentials) throws Exception {
        var selection = setup(credentials);
        signIn(credentials);
        book.saveRun(id, pass(sha));
        server.unknown = true;
        var first = selection.preview();
        assertThrows(IOException.class, () -> first.execute(confirm(first)));
        return selection;
    }

    @Test void lostDraftCreationReceiptListsCandidatesWithoutTakingOwnership() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = loseDraftCreationReply(credentials);
            var recovery = selection.preview();
            String result = recovery.execute(recovery.form() + "仅查询沙盒 " + sha.substring(0, 12));
            assertTrue(result.contains("候选草稿编号 [123]"), result);
            assertFalse(selection.preview().fresh());
            assertEquals(List.of("POST /api/deposit/depositions", "GET /api/deposit/depositions"), server.requests);
        }
    }

    @Test @Timeout(120)
    void historicalSandboxDraftRequiresItsOwnTokenAndReadOnlyConfirmationAfterRestart() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            loseDraftCreationReply(credentials);
        }
        book.store().saveDraft(id, STATEMENT, PaperPdf.draft("Trees", "Later"));
        Path profile = home.resolve("player");
        var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", sha);
        var history = journal.history();
        assertEquals(PublicationJournal.Recovery.LOCATE_DRAFT, journal.recovery());
        String draft = PreprintDesk.template(book, id, 1, HOME, profile);

        var vault = new ZenodoCredentials(server);
        try (var room = new ResearchSession(home, profile, false, null, vault)) {
            room.nativeEditor();
            var production = ZenodoClient.Site.PRODUCTION;
            vault.apply(production, "local", 0, ZenodoCredentialDialog.Choice.SAVE, "mock-live".toCharArray());
            long original = vault.revision(production, "local");
            for (String key : List.of("library", "book_0", "reader", "older")) press(room, key);
            assertEquals(ResearchSession.Screen.READER, room.screen);
            assertEquals(1, room.edition);
            for (String key : List.of("paper_tools", "research_record", "assistants", "help_next", "help_next",
                    "helper_preprints")) press(room, key);
            settle(room);
            assertEquals(1, room.edition);
            assertTrue(room.report.contains("草稿创建结果未知"), room.report);
            click(room, "zenodo_publish");
            assertTrue(vault.showing());
            room.chatText("mock-discarded");
            click(room, "secret_cancel");
            assertEquals(0, vault.revision(SANDBOX, "local"));
            assertEquals(draft, PreprintDesk.template(room.notebook, id, 1, HOME, profile));

            click(room, "zenodo_publish");
            room.chatText("mock-sandbox");
            click(room, "secret_save");
            assertTrue(room.message.contains("只读核对"), room.message);
            assertTrue(vault.revision(SANDBOX, "local") > 0);
            assertEquals(original, vault.revision(production, "local"));
            query(room, "正式站");
            assertTrue(room.report.contains("查询未确认"), room.report);
            assertEquals(List.of("POST /api/deposit/depositions"), server.requests);

            query(room, "沙盒");
            assertTrue(room.report.contains("候选草稿编号 [123]") && room.report.contains("sandbox.zenodo.org"),
                    room.report);
            assertEquals(List.of("POST /api/deposit/depositions", "GET /api/deposit/depositions"), server.requests);
            assertEquals(history, journal.history());
        }
    }

    @Test void lostUploadAcknowledgementInspectsTheKnownDraftAndItsBytesWithoutPublishing() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            server.uploadLost = true;
            server.pending = true;
            var first = selection.preview();
            assertThrows(IOException.class, () -> first.execute(confirm(first)));
            var recovery = selection.preview();
            String result = recovery.execute(recovery.form() + "仅查询沙盒 " + sha.substring(0, 12));
            assertTrue(result.contains("缺少 research.zip") && result.contains("未续传或发布"), result);
            assertEquals(List.of("POST /api/deposit/depositions", "GET /api/deposit/depositions/123",
                    "PUT /api/files/123/main.pdf", "GET /api/records/123", "GET /api/deposit/depositions/123",
                    "GET /api/files/123/main.pdf", "GET /api/deposit/depositions/123"), server.requests);
        }
    }

    @Test void lostSupplementAcknowledgementOnlyInspectsBothFilesAndRejectsACorruptCache() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            server.supplementLost = true;
            server.pending = true;
            var first = selection.preview();
            assertThrows(IOException.class, () -> first.execute(confirm(first)));
            assertEquals(List.of("POST /api/deposit/depositions", "PUT /api/files/123/main.pdf",
                    "PUT /api/files/123/research.zip"), server.requests.stream()
                    .filter(action -> !action.startsWith("GET ")).toList());
            int sent = server.requests.size();
            var recovery = selection.preview();
            String query = "仅查询沙盒 " + sha.substring(0, 12);
            String result = recovery.execute(recovery.form() + query);
            assertTrue(result.contains("主 PDF 和 research.zip") && result.contains("未续传或发布"), result);
            assertEquals(List.of("GET /api/records/123", "GET /api/deposit/depositions/123",
                    "GET /api/files/123/main.pdf", "GET /api/files/123/research.zip",
                    "GET /api/deposit/depositions/123"), server.requests.subList(sent, server.requests.size()));
            Path profile = home.resolve("player");
            var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", sha);
            var history = journal.history();
            assertEquals(ZenodoClient.Stage.DRAFT, history.getLast().receipt().stage());
            String zip = history.getLast().supplementSha256();
            var cached = ProfileFiles.publicationZip(profile, zip);
            cached[0] ^= 1;
            Files.write(profile.resolve("zenodo-supplements").resolve(zip + ".zip"), cached);
            int checked = server.requests.size();
            var retry = selection.preview();
            assertThrows(IOException.class, () -> retry.execute(retry.form() + query));
            assertEquals(checked, server.requests.size());
            assertEquals(history, journal.history());
        }
    }

    private static void click(ResearchSession room, String key) throws InterruptedException {
        var button = room.state().path("controls").valueStream()
                .filter(c -> key.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(key));
        assertTrue(button.path("nativeOnly").asBoolean(), key);
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), key);
        settle(room);
    }

    private static void settle(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty() && !room.zenodoCredentials.showing()) {
            room.tick();
            Thread.sleep(5);
        }
        room.tick();
    }

    private void openPreprint(ResearchSession room) throws InterruptedException {
        room.nativeEditor();
        for (String key : List.of("library", "book_0", "research_record")) press(room, key);
        click(room, "preprint_open");
        assertEquals(id, room.paper.id());
        assertEquals(1, room.edition);
        assertFalse(room.zenodoCredentials.showing(), room.message);
        click(room, "zenodo_credentials");
        assertTrue(room.zenodoCredentials.showing(), room.message);
    }

    @Test @Timeout(90)
    void replacingAKeyAfterAnotherWindowChangesSiteCannotTestOrOverwriteTheOldAccount() throws Exception {
        var probes = new AtomicInteger();
        var vault = new ZenodoCredentials((site, token) -> {
            int status = Arrays.equals("mock-denied".toCharArray(), token) ? 403 : 200;
            return ZenodoCredentialFixture.create(site, token, () -> {
                probes.incrementAndGet();
                return status;
            });
        });
        setup(vault);
        try (var room = new ResearchSession(home, home.resolve("player"), false, null, vault)) {
            openPreprint(room);
            room.chatText("mock-denied");
            click(room, "secret_test");
            assertEquals(0, vault.revision(SANDBOX, "local"));
            assertTrue(room.message.contains("读取草稿列表失败"), room.message);
            assertTrue(room.preprintControls());
            click(room, "zenodo_publish");
            room.chatText("mock-approved");
            click(room, "secret_test");
            long approved = vault.revision(SANDBOX, "local");
            assertTrue(approved > 0);
            assertEquals(2, probes.get());

            click(room, "zenodo_credentials");
            assertTrue(vault.showing());
            // A different window saves the same edition while the replacement dialog is open.
            String switched = PreprintDesk.template(book, id, 1, HOME, room.profile)
                    .replace("站点=沙盒", "站点=正式站");
            assertTrue(PreprintDesk.save(book, id, 1, HOME, room.profile, switched).startsWith("已保存"));
            room.chatText("mock-stale");
            click(room, "secret_test");
            assertEquals(2, probes.get(), "A stale dialog must not send a probe");
            assertEquals(approved, vault.revision(SANDBOX, "local"));
            assertEquals(0, vault.revision(ZenodoClient.Site.PRODUCTION, "local"));
            assertTrue(room.message.contains("站点"), room.message);

            click(room, "zenodo_publish");
            assertTrue(vault.showing());
            click(room, "secret_cancel");
            click(room, "preprint_edit");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText(PreprintDesk.template(book, id, 1, HOME, room.profile)
                    .replace("站点=正式站", "站点=沙盒"));
            click(room, "form_confirm");
            assertTrue(room.preprintControls());
            assertFalse(room.formOpen());
            click(room, "zenodo_credentials");
            click(room, "secret_cancel");
            assertTrue(room.message.contains("已取消"), room.message);
            assertEquals(approved, vault.revision(SANDBOX, "local"));
            assertFalse((room.state().toString() + room.report + room.message).contains("mock-"));
            assertFalse(Files.exists(room.profile.resolve("publications")));
        }
    }

    @Test @Timeout(120)
    void returnToThePaperAfterALostZipReplyAndCorrectTheKeyWithoutResending() throws Exception {
        // Only the initial release uses synthetic review evidence. Recovery uses the desktop controls.
        try (var vault = new ZenodoCredentials(server)) {
            var selection = setup(vault);
            signIn(vault);
            book.saveRun(id, pass(sha));
            server.supplementLost = true;
            server.pending = true;
            var preview = selection.preview();
            assertThrows(IOException.class, () -> preview.execute(confirm(preview)));
        }
        var profile = home.resolve("player");
        var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", sha);
        var history = journal.history();
        assertEquals(ZenodoClient.Stage.DRAFT, history.getLast().receipt().stage());
        assertFalse(history.getLast().supplementSha256().isEmpty());
        int writesDone = server.requests.size();
        var restored = new ZenodoCredentials((site, token) -> {
            server.forbidden = Arrays.equals("mock-expired".toCharArray(), token)
                    ? "GET /api/deposit/depositions/123" : null;
            return server.apply(site, token);
        });
        try (var room = new ResearchSession(home, profile, false, null, restored)) {
            openPreprint(room);
            assertTrue(room.report.contains("编号 123"), room.report);
            room.chatText("mock-expired");
            click(room, "secret_save");
            assertFalse(room.message.contains("尚未上传"), room.message);
            assertEquals(writesDone, server.requests.size());
            query(room, "沙盒");
            assertTrue(room.report.contains("403") && room.report.contains("令牌"), room.report);
            var failed = preprints().entries();
            assertEquals(List.of("PUBLISH", "RESULT"), failed.stream().map(SubmissionHistory.Entry::kind).toList());
            assertTrue(failed.getLast().text().contains("未完成"));
            assertFalse(failed.getLast().text().contains("403") || failed.getLast().text().contains("令牌"));
            assertEquals(history, journal.history());
            assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
            assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
            click(room, "preprint_open");
            click(room, "zenodo_credentials");
            room.chatText("mock-corrected");
            click(room, "secret_save");
            query(room, "沙盒");
            assertTrue(room.report.contains("主 PDF 和 research.zip") && room.report.contains("未续传或发布"),
                    room.report);
            var recovered = preprints().entries();
            assertEquals(List.of("PUBLISH", "RESULT", "PUBLISH", "RESULT"),
                    recovered.stream().map(SubmissionHistory.Entry::kind).toList());
            assertTrue(recovered.getLast().text().contains("已有草稿"));
            assertFalse(recovered.getLast().text().contains("DOI"));
            assertEquals(history, journal.history());
            assertEquals(id, room.paper.id());
            assertEquals(1, room.edition);
            assertEquals(List.of("GET /api/records/123", "GET /api/deposit/depositions/123",
                    "GET /api/records/123", "GET /api/deposit/depositions/123", "GET /api/files/123/main.pdf",
                    "GET /api/files/123/research.zip", "GET /api/deposit/depositions/123"),
                    server.requests.subList(writesDone, server.requests.size()));
        }
    }

    private void query(ResearchSession room, String site) throws InterruptedException {
        click(room, "zenodo_publish");
        assertTrue(room.form.showing(), room.message);
        room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
        room.chatText("仅查询" + site + " " + sha.substring(0, 12));
        click(room, "form_confirm");
        assertTrue(room.preprintControls());
    }

    @Test void roomAutomationCannotEnterCredentialOrPublicationDialogs() throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            press(s, "pool");
            s.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "How many edges?"));
            press(s, "start");
            s.execute("save_draft", JSON.createObjectNode().put("title", "Trees").put("body", STATEMENT));
            press(s, "research_record");
            press(s, "assistants");
            press(s, "help_next");
            press(s, "help_next");
            press(s, "helper_preprints");
            long start = System.nanoTime();
            while (s.state().path("busy").asBoolean() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30)) {
                s.tick();
                Thread.sleep(25);
            }
            assertEquals("REPORT", s.state().path("screen").asText());
            for (String key : List.of("zenodo_credentials", "zenodo_publish")) {
                var button = s.state().path("controls").valueStream()
                        .filter(node -> node.path("id").asText().equals(key)).findFirst().orElseThrow();
                assertTrue(button.path("nativeOnly").asBoolean());
                assertThrows(IllegalArgumentException.class, () -> press(s, key));
                assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", JSON.createObjectNode()
                        .put("x", button.get("x").asInt()).put("y", button.get("y").asInt())));
            }
            assertFalse(Files.exists(home.resolve("player/publications")));
        }
    }

    @Test void reviewedMetadataCannotSilentlyContradictTheFrozenByline() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            setup(credentials);
            var profile = home.resolve("player");
            var identities = new IdentityBook(profile);
            identities.save("别名=甲\n英文署名=Alice Test\n机构=Example Lab");
            identities.bind(id, 1, "作者=甲|机构");
            String stale = PreprintDesk.template(book, id, 1, HOME, profile).replace("Example Lab", "Different Lab");
            assertTrue(PreprintDesk.save(book, id, 1, HOME, profile, stale).startsWith("已保存"));
            assertTrue(assertThrows(IOException.class, () -> PreprintDesk.publication(book, id, 1, profile))
                    .getMessage().contains("已选机构"));
            String restored = PreprintDesk.template(book, id, 1, HOME, profile).replace("Different Lab", "Example Lab");
            assertTrue(PreprintDesk.save(book, id, 1, HOME, profile, restored).startsWith("已保存"));
            assertEquals("Test, Alice", PreprintDesk.publication(book, id, 1, profile).metadata().authors().getFirst().name());
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void aCompiledArticleIsNotMistakenForTheNotebookTextPreview() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(TexCompiler.available());
        var profile = home.resolve("player");
        var notebook = new Notebook(home, profile);
        var paper = notebook.start(notebook.topics().add("Trees", "How many edges?").id(), "stable").id();
        notebook.saveDraft(paper, 0, "Trees", STATEMENT);
        notebook.saveArticle(paper, 1, "Trees", "# Introduction\n" + STATEMENT);
        for (int number = 1; number <= 2; number++) {
            String form = PreprintDesk.template(notebook, paper, number, HOME, profile)
                    .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                    .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                    .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                    .replace("作者=", "作者=Test, Alice|Example Lab");
            String saved = PreprintDesk.save(notebook, paper, number, HOME, profile, form);
            assertTrue(saved.startsWith("已保存"), saved);
            assertEquals(number == 1, saved.contains("笔记生成的纯文本预览"), saved);
        }
        var publication = PreprintDesk.publication(notebook, paper, 2, profile);
        assertEquals("Trees", publication.metadata().title());
        assertEquals(SANDBOX, publication.destination().site());
        assertThrows(IOException.class, () -> PreprintDesk.publication(notebook, paper, 1, profile));
    }

    private static void press(ResearchSession session, String key) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", key)).path("ok").asBoolean());
    }
}
