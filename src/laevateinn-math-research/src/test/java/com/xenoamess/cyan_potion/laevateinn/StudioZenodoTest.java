package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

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
        id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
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
            run = run.skip();
        }
        String revision = LessonBook.revision(book.store(), id);
        String rules = RuleLoader.selected(HOME, home.resolve("player")).snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var sent = run.dispatch(revision, rules);
        var receipts = StepReport.required(6).stream().map(check -> check == StepReport.Check.FINAL_FILES
                ? new StepReport.Receipt(check, revision, "reference-files", "sha256:" + expectedPdf)
                : new StepReport.Receipt(check, revision, "synthetic-" + check, "location-" + check)).toList();
        String done = "本轮核验通过。";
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

    @Test void lostPublicReplyCanOnlyLeadToAnonymousReadback() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            server.lost = true;
            var first = selection.preview();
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
            assertEquals(List.of("GET /api/records/123", "GET /api/records/123/files/main.pdf/content"),
                    server.requests.subList(sent, server.requests.size()));
            assertTrue(selection.preview().verified());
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
            book.saveRun(id, pass(sha));
            var old = selection.preview();
            book.store().saveDraft(id, "Later", PaperPdf.draft("Trees", "Later"));
            assertThrows(IOException.class, () -> old.execute(confirm(old)));
            assertTrue(assertThrows(IOException.class, selection::preview).getMessage().contains("历史稿件仅可核对"));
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

    @Test void lostDraftCreationReceiptListsCandidatesWithoutTakingOwnership() throws Exception {
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = setup(credentials);
            signIn(credentials);
            book.saveRun(id, pass(sha));
            server.unknown = true;
            var first = selection.preview();
            assertThrows(IOException.class, () -> first.execute(confirm(first)));
            var recovery = selection.preview();
            String result = recovery.execute(recovery.form() + "仅查询沙盒 " + sha.substring(0, 12));
            assertTrue(result.contains("候选草稿编号 [123]"), result);
            assertFalse(selection.preview().fresh());
            assertEquals(List.of("POST /api/deposit/depositions", "GET /api/deposit/depositions"), server.requests);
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
            assertTrue(result.contains("已只读确认原草稿"), result);
            assertEquals(List.of("POST /api/deposit/depositions", "PUT /api/files/123/main.pdf", "GET /api/records/123",
                    "GET /api/deposit/depositions/123", "GET /api/files/123/main.pdf"), server.requests);
        }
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
