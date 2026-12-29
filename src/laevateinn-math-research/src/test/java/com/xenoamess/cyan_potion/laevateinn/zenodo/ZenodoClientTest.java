package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Author;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Metadata;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Plan;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Review;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Confirmation.PUBLIC_RELEASE;
import static org.junit.jupiter.api.Assertions.*;

class ZenodoClientTest {
    private static final String TOKEN = "mock-only-credential";
    private static final Metadata METADATA = new Metadata("Test preprint", "Consider a < b & c.",
            "Editing only.", List.of(new Author("Example, Alice", "Test Institute",
            "https://orcid.org/0000-0002-1694-233X")), List.of("trees"), LocalDate.of(2026, 1, 1), "cc-by-4.0");

    @TempDir
    Path folder;
    private Path file;
    private final MockApi remote = new MockApi();
    private final List<Receipt> log = new ArrayList<>();

    @BeforeEach
    void makePdf() throws IOException {
        file = Files.write(folder.resolve("private-name.pdf"), PaperPdf.draft("Test preprint", "Example text."));
    }

    private Plan preview(ZenodoClient client) throws IOException {
        return client.prepare("private-id", "v1", file, METADATA);
    }

    private Review review(Plan plan) {
        return new Review(plan.sha256(), "private-evidence", "private-audit", true);
    }

    // Synthetic build receipt and last-page stream exercise the archive without a TeX installation.
    private void archiveLongArticle(Notebook book, String id) throws Exception {
        try (var document = new PDDocument()) {
            for (int i = 0; i < 301; i++) document.addPage(new PDPage());
            var stream = new PDStream(document);
            try (var output = stream.createOutputStream()) {
                byte[] block = " ".repeat(64 * 1024).getBytes(StandardCharsets.US_ASCII);
                for (int i = 0; i < 512; i++) output.write(block);
                output.write("q Q\n".getBytes(StandardCharsets.US_ASCII));
            }
            document.getPage(300).setContents(stream);
            document.save(file.toFile());
        }
        byte[] pdf = Files.readAllBytes(file);
        assertTrue(pdf.length > 32 << 20);
        String source = ArticleSource.write(METADATA.title(), "A synthetic article.");
        var sha = MessageDigest.getInstance("SHA-256");
        String texHash = HexFormat.of().formatHex(sha.digest(source.getBytes(StandardCharsets.UTF_8)));
        String pdfHash = HexFormat.of().formatHex(sha.digest(pdf));
        String log = "engine=TeX-Live-pdflatex\nshellEscape=disabled\nsourceSha256=" + texHash
                + "\npdfSha256=" + pdfHash + "\npages=301\nexitCode=0\npasses=1\n";
        var receipt = JSON.createObjectNode().put("schema", 1).put("paperId", id).put("edition", 1)
                .put("sourceSha256", texHash).put("pdfSha256", pdfHash).put("log", log);
        book.store().saveDraft(id, 0, source, pdf, JSON.writeValueAsBytes(receipt));
    }

    @Test void longArticleRequiresTheLastPublicByteAndOnlyRetriesAnonymousReadback() throws Exception {
        Path profile = folder.resolve("profile");
        var book = new Notebook(folder, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "").id();
        archiveLongArticle(book, id);
        var reopened = new Notebook(folder, profile);
        assertTrue(reopened.articleBuildVerified(id, 1));
        String form = PreprintDesk.template(reopened, id, 1, folder, profile)
                .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Test preprint")
                .replace("摘要=", "摘要=Consider a < b & c.").replace("AI 披露=", "AI 披露=Editing only.")
                .replace("日期=", "日期=2026-01-01").replace("许可=", "许可=cc-by-4.0")
                .replace("作者=", "作者=Example, Alice|Test Institute|0000-0002-1694-233X");
        var saved = PreprintDesk.save(reopened, id, 1, folder, profile, form);
        assertTrue(saved.startsWith("已保存"), saved);
        var pub = PreprintDesk.publication(reopened, id, 1, profile);
        assertEquals(Files.size(file), pub.size());
        String download = "/api/records/123/files/main.pdf/content";
        try (var client = new ZenodoClient(Site.SANDBOX, TOKEN.toCharArray(), new Routes(), (request, limit) -> {
            var reply = remote.send(request, limit);
            if (request.uri().getPath().equals(download)) {
                assertEquals(pub.size(), limit);
                if (remote.anonymousReads == 2) reply.body()[limit - 1] ^= 1;
            }
            return reply;
        })) {
            var plan = client.prepare(id, "v1", pub.pdf(), pub.metadata());
            assertEquals(pub.sha256(), plan.sha256());
            assertEquals(pub.size(), plan.size());
            assertTrue(remote.requests.isEmpty());
            var journal = new PublicationJournal(profile.resolve("publications"), "local", Site.SANDBOX,
                    id, "v1", pub.sha256());
            var mismatch = assertThrows(IOException.class,
                    () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
            assertTrue(mismatch.getMessage().contains("公开 PDF 与本次发布版本不一致"));
            assertEquals(2, remote.anonymousReads);
            assertEquals(Stage.PENDING, journal.history().getLast().receipt().stage());
            assertArrayEquals(Files.readAllBytes(file), remote.pdf);
            int sent = remote.requests.size();
            assertEquals(Stage.VERIFIED, journal.verifyPublic(client, plan).stage());
            assertEquals(List.of("GET /api/records/123", "GET " + download),
                    remote.requests.subList(sent, remote.requests.size()));
            assertEquals(1, remote.publications);
        }
    }

    private static final class Routes extends ProxySelector {
        final List<String> paths = new ArrayList<>();
        List<Proxy> choices = List.of(Proxy.NO_PROXY);
        int deny;

        @Override public List<Proxy> select(URI destination) {
            assertEquals("sandbox.zenodo.org", destination.getHost());
            assertNull(destination.getUserInfo());
            paths.add(destination.getPath());
            if (deny == paths.size()) throw new IllegalStateException("private proxy");
            return choices;
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException error) {
            fail("No real connections");
        }
    }

    @Test void brokenOrUnsupportedRoutesNeverFallBackToDirectConnections() throws IOException {
        var routes = new Routes();
        try (var client = new ZenodoClient(Site.SANDBOX, TOKEN.toCharArray(), routes, remote)) {
            routes.choices = null;
            assertThrows(ZenodoClient.RouteUnavailable.class, client::testConnection);
            routes.choices = List.of();
            assertThrows(ZenodoClient.RouteUnavailable.class, client::testConnection);
            var socks = new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("127.0.0.1", 12345));
            routes.choices = List.of(socks, Proxy.NO_PROXY);
            assertThrows(ZenodoClient.RouteUnavailable.class, client::testConnection);
            assertTrue(remote.requests.isEmpty());
        }
    }

    @Test void routeBeforeEveryExchangeAndOnlyReserveActionsWhichCouldHaveBeenSent() throws IOException {
        // Each write selects a route first and waits for any nested draft reads before sending.
        record Step(String path, int sent, Stage stage) { }
        String draft = "/api/deposit/depositions/123";
        String file = "/api/files/abc/main.pdf";
        var steps = List.of(
                new Step("/api/deposit/depositions", 0, null),
                new Step(file, 1, Stage.DRAFT),
                new Step(draft, 1, Stage.DRAFT),
                new Step(draft + "/actions/publish", 3, Stage.UPLOADED),
                new Step(file, 3, Stage.UPLOADED),
                new Step(draft, 4, Stage.UPLOADED),
                new Step(draft, 5, Stage.PUBLISHING),
                new Step("/api/records/123", 7, Stage.PENDING),
                new Step("/api/records/123/files/main.pdf/content", 8, Stage.PENDING));
        for (int deny = 1; deny <= steps.size(); deny++) {
            var routes = new Routes();
            routes.deny = deny;
            var server = new MockApi();
            try (var client = new ZenodoClient(Site.SANDBOX, TOKEN.toCharArray(), routes, server)) {
                Plan plan = preview(client);
                assertTrue(routes.paths.isEmpty());
                var journal = new PublicationJournal(folder.resolve("route-" + deny), "account", Site.SANDBOX,
                        "private-id", "v1", plan.sha256());
                var blocked = assertThrows(ZenodoClient.RouteUnavailable.class,
                        () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
                assertTrue(blocked.getMessage().contains("尚未发出"));
                assertFalse(blocked.getMessage().contains("private"));
                assertNull(blocked.getCause());
                assertEquals(steps.subList(0, deny).stream().map(Step::path).toList(), routes.paths);
                var step = steps.get(deny - 1);
                assertEquals(step.sent(), server.requests.size());
                if (step.stage() == null) {
                    assertTrue(journal.history().isEmpty());
                    assertEquals(Stage.VERIFIED, journal.publish(client, plan, review(plan), PUBLIC_RELEASE).stage());
                    assertEquals(1, server.publications);
                } else {
                    assertEquals(step.stage(), journal.history().getLast().receipt().stage());
                    assertEquals(step.stage() == Stage.PENDING ? 1 : 0, server.publications);
                    assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
                    assertEquals(step.sent(), server.requests.size());
                }
            }
        }
    }

    @Test void invalidatedPreviewDuringRoutingCannotLeaveAnUnsentCreationForRecovery() throws IOException {
        var routes = new Routes();
        try (var client = new ZenodoClient(Site.SANDBOX, TOKEN.toCharArray(), routes, remote)) {
            var plan = client.prepare("private-id", "v1", file, METADATA, null, () -> {
                if (!routes.paths.isEmpty()) throw new IOException("Authorization changed");
            });
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
            assertEquals(List.of(ZenodoApi.DEPOSITS), routes.paths);
            assertTrue(remote.requests.isEmpty());
            assertTrue(journal.history().isEmpty());
            var reopened = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            assertEquals(PublicationJournal.Recovery.CONFIRM_NEW, reopened.recovery());
        }
    }

    @Test void disconnectAfterThePublishPostIsAmbiguousAndCanOnlyBeReadBack() throws IOException {
        var routes = new Routes();
        remote.losePublishReply = true;
        try (var client = new ZenodoClient(Site.SANDBOX, TOKEN.toCharArray(), routes, remote)) {
            Plan plan = preview(client);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            var failure = assertThrows(IOException.class,
                    () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
            assertFalse(failure instanceof ZenodoClient.RouteUnavailable);
            assertEquals(Stage.PUBLISHING, journal.history().getLast().receipt().stage());
            assertEquals(1, remote.publications);
            routes.deny = routes.paths.size() + 1;
            assertThrows(ZenodoClient.RouteUnavailable.class, () -> journal.verifyPublic(client, plan));
            assertEquals(Stage.PUBLISHING, journal.history().getLast().receipt().stage());
            assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
            assertEquals(Stage.VERIFIED, journal.verifyPublic(client, plan).stage());
            assertEquals(1, remote.publications);
        }
    }

    @Test
    void localPreviewThenOnePostPerActionAndAnonymousVerification() throws IOException {
        try (var client = remote.connect()) {
            Plan plan = preview(client);
            assertTrue(remote.requests.isEmpty());
            assertEquals(Files.size(file), plan.size());
            client.testConnection();
            assertEquals(List.of("GET /api/deposit/depositions"), remote.requests);
            Receipt result = client.publish(plan, review(plan), PUBLIC_RELEASE, log::add);
            assertEquals(Stage.VERIFIED, result.stage());
            assertEquals(Site.SANDBOX, result.site());
            assertEquals("10.5072/zenodo.123", result.doi());
            assertEquals("10.5072/zenodo.122", result.conceptDoi());
            assertEquals("https://sandbox.zenodo.org/records/123", result.publicUrl().toString());
            assertEquals(List.of(Stage.CREATING, Stage.DRAFT, Stage.UPLOADED, Stage.PUBLISHING,
                    Stage.PENDING, Stage.VERIFIED), log.stream().map(Receipt::stage).toList());
            assertFalse(log.toString().contains(TOKEN));
            assertArrayEquals(Files.readAllBytes(file), remote.pdf);
            assertEquals(1, remote.publications);
            assertEquals(2, remote.anonymousReads);
            assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
        }
    }

    @Test
    void cachedVerificationStillRequiresThisSessionAndTheSameSitePaperAndEdition() throws IOException {
        try (var client = remote.connect(); var other = remote.connect();
             var live = new ZenodoClient(Site.PRODUCTION, TOKEN.toCharArray(), remote)) {
            var plan = preview(client);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            var verified = journal.publish(client, plan, review(plan), PUBLIC_RELEASE);
            assertEquals(Stage.VERIFIED, verified.stage());
            int requests = remote.requests.size();

            assertThrows(IOException.class, () -> journal.verifyPublic(other, plan));
            assertThrows(IOException.class, () -> journal.verifyPublic(live, preview(live)));
            assertThrows(IOException.class, () -> journal.verifyPublic(client,
                    client.prepare("other-paper", "v1", file, METADATA)));
            assertThrows(IOException.class, () -> journal.verifyPublic(client,
                    client.prepare("private-id", "v2", file, METADATA)));
            var foreign = new PublicationJournal(folder, "another-account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            assertThrows(IOException.class, () -> foreign.verifyPublic(other, preview(other)));
            assertEquals(verified, journal.verifyPublic(client, plan));
            assertEquals(requests, remote.requests.size());
        }
    }

    @Test
    void wrongJournalCannotConsumeTheRightEditionsReservation() throws IOException {
        try (var client = remote.connect()) {
            var plan = preview(client);
            var wrong = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v2", plan.sha256());
            assertThrows(IOException.class, () -> wrong.publish(client, plan, review(plan), PUBLIC_RELEASE));
            assertTrue(remote.requests.isEmpty());
            assertTrue(wrong.history().isEmpty());
            var right = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            assertEquals(Stage.VERIFIED, right.publish(client, plan, review(plan), PUBLIC_RELEASE).stage());
            assertEquals(1, remote.publications);
        }
    }

    @Test
    void blocksMissingConfirmationEvidenceChangedFileAndWrongSessionBeforeCreating() throws IOException {
        try (var client = remote.connect(); var other = remote.connect()) {
            Plan plan = preview(client);
            assertThrows(IOException.class, () -> client.publish(plan, review(plan), null, log::add));
            assertThrows(IOException.class, () -> other.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
            for (Review invalid : List.of(new Review("stale", "human", "pass", true),
                    new Review(plan.sha256(), "", "pass", true), new Review(plan.sha256(), "human", "", true),
                    new Review(plan.sha256(), "human", "pass", false))) {
                assertThrows(IOException.class, () -> client.publish(plan, invalid, PUBLIC_RELEASE, log::add));
            }
            Files.write(file, PaperPdf.draft("Modified", "Another version."));
            assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
            assertTrue(remote.requests.isEmpty());
            assertTrue(log.isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> new Author("Example, Alice", "", "0000-0002-1694-2330"));
        assertThrows(IllegalArgumentException.class, () -> new ZenodoClient(Site.PRODUCTION, new char[0], remote));
    }

    @Test
    void cannotForwardCredentialsToRedirectsOrDifferentBuckets() throws IOException {
        for (String bucket : List.of("https://zenodo.org/api/files/abc",
                "https://sandbox.zenodo.org.evil.invalid/api/files/abc",
                "https://sandbox.zenodo.org/api/files/abc?access_token=foo",
                "https://sandbox.zenodo.org/api/files/../admin")) {
            remote.bucket = bucket;
            try (var client = remote.connect()) {
                Plan plan = preview(client);
                assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
            }
        }
        assertNull(remote.pdf);
        assertEquals(4, remote.requests.size());
        for (int status : List.of(302, 401, 403, 429)) {
            try (var client = new ZenodoClient(Site.PRODUCTION, TOKEN.toCharArray(), (request, limit) -> {
                assertEquals("zenodo.org", request.uri().getHost());
                assertEquals("GET", request.method());
                return new ZenodoApi.Reply(status, TOKEN.getBytes(StandardCharsets.UTF_8));
            })) {
                IOException failure = assertThrows(IOException.class, client::testConnection);
                assertFalse(failure.getMessage().contains(TOKEN));
                assertNull(failure.getCause());
            }
        }
    }

    @Test
    void remoteChangesAlwaysStopAtDraft() throws IOException {
        List<Consumer<ObjectNode>> mutations = List.of(
                draft -> draft.withArray("files").addObject().put("filename", "extra.pdf"),
                draft -> ((ObjectNode) draft.at("/files/0")).put("checksum", "wrong"),
                draft -> ((ObjectNode) draft.at("/metadata/creators/0")).put("name", "Other, Alice"),
                draft -> ((ObjectNode) draft.path("metadata")).put("access_right", "closed"),
                draft -> ((ObjectNode) draft.path("metadata")).put("notes", "Unexpected addition"),
                draft -> draft.put("owner", 8));
        for (Consumer<ObjectNode> mutation : mutations) {
            remote.onUploadedRead = mutation;
            try (var client = remote.connect()) {
                Plan plan = preview(client);
                assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
                assertEquals(Stage.UPLOADED, log.getLast().stage());
                assertEquals(0, remote.publications);
            }
        }
    }

    @Test
    void unreviewedPublicFieldsInInitialDraftPreventUploadingThePdf() throws IOException {
        List<Consumer<ObjectNode>> changes = List.of(
                metadata -> metadata.put("notes", "private-note"),
                metadata -> metadata.putArray("references").add("private-review"),
                metadata -> metadata.putArray("grants").addObject().put("id", "private-grant"),
                metadata -> metadata.putArray("subjects").addObject().put("term", "private-project"),
                metadata -> metadata.put("contributors", "private-contributor"),
                metadata -> metadata.putObject("communities"));
        for (var change : changes) {
            var server = new MockApi();
            server.onCreate = change;
            try (var client = server.connect()) {
                var plan = preview(client);
                IOException failure = assertThrows(IOException.class,
                        () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
                assertEquals(Stage.DRAFT, log.getLast().stage());
                assertEquals(List.of("POST /api/deposit/depositions"), server.requests);
                assertFalse(failure.toString().contains("private-"));
                assertNull(server.pdf);
                assertEquals(0, server.publications);
            }
        }
    }

    @Test
    void conflictingResourceAndInheritedVersionIdentifiersStopBeforeUploading() throws IOException {
        List<Consumer<ObjectNode>> changes = List.of(
                m -> m.putObject("resource_type").put("type", "publication").put("subtype", "article"),
                m -> m.putObject("resource_type").put("id", "dataset"),
                m -> {
                    m.remove("publication_type");
                    m.putObject("resource_type").put("subtype", "preprint");
                },
                m -> m.put("doi", "10.5281/zenodo.123"),
                m -> m.put("doi", "10.5072/zenodo.120"));
        for (var mutation : changes) {
            var server = new MockApi();
            server.onCreate = mutation;
            try (var client = server.connect()) {
                var plan = client.prepare("private-id", "v2", file, METADATA);
                assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
                assertEquals(Stage.DRAFT, log.getLast().stage());
                assertEquals(List.of("POST /api/deposit/depositions"), server.requests);
                assertNull(server.pdf);
                assertEquals(0, server.publications);
            }
        }
    }

    @Test
    void anonymousStructuredCreatorsMustMatchAllApprovedFieldsAndTheirOrder() throws IOException {
        var authors = List.of(METADATA.authors().getFirst(), new Author("Example, Bob", "", ""));
        var two = new Metadata(METADATA.title(), METADATA.abstractText(), METADATA.aiDisclosure(),
                authors, METADATA.keywords(), METADATA.date(), METADATA.license());
        Consumer<ObjectNode> structured = metadata -> {
            metadata.putObject("resource_type").put("id", "publication-preprint");
            var creators = metadata.putArray("creators");
            var first = creators.addObject();
            first.putArray("affiliations").addObject().put("name", "Test Institute");
            first.putObject("person_or_org").put("type", "personal").put("name", "Example, Alice")
                    .put("family_name", "Example").put("given_name", "Alice").putArray("identifiers")
                    .addObject().put("scheme", "orcid").put("identifier", "0000-0002-1694-233X");
            creators.addObject().putObject("person_or_org").put("type", "personal").put("name", "Example, Bob");
        };
        remote.onPublic = structured;
        try (var client = remote.connect()) {
            var plan = client.prepare("private-id", "v2", file, two);
            assertEquals(Stage.VERIFIED, client.publish(plan, review(plan), PUBLIC_RELEASE, log::add).stage());
            List<Consumer<ObjectNode>> changes = List.of(
                    m -> ((ObjectNode) m.at("/creators/0/person_or_org")).put("type", "organizational"),
                    m -> ((ObjectNode) m.at("/creators/0/person_or_org")).put("family_name", "private-other"),
                    m -> ((ObjectNode) m.at("/creators/0/person_or_org/identifiers/0")).put("identifier", "private-other"),
                    m -> ((ObjectNode) m.at("/creators/0/affiliations/0")).put("name", "private-other"),
                    m -> ((ObjectNode) m.at("/creators/1")).put("email", "private-other"),
                    m -> m.withArray("creators").add(m.withArray("creators").remove(0)));
            for (var change : changes) {
                remote.onPublic = structured.andThen(change);
                var error = assertThrows(IOException.class, () -> client.verifyPublic(plan, 123));
                assertTrue(error.getMessage().contains("作者"));
                assertFalse(error.toString().contains("private-other"));
            }
            assertEquals(1, remote.publications);
        }
    }

    @Test
    void restartedSecondEditionOnlyRechecksTheSameSandboxVersionAndNeverReposts() throws IOException {
        remote.onRecord = record -> record.remove("doi");
        try (var client = remote.connect()) {
            var plan = client.prepare("private-id", "v2", file, METADATA);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v2", plan.sha256());
            assertEquals(Stage.PENDING, journal.publish(client, plan, review(plan), PUBLIC_RELEASE).stage());
        }
        int requests = remote.requests.size();
        try (var client = remote.connect();
             var live = new ZenodoClient(Site.PRODUCTION, TOKEN.toCharArray(), remote)) {
            var plan = client.prepare("private-id", "v2", file, METADATA);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v2", plan.sha256());
            var production = live.prepare("private-id", "v2", file, METADATA);
            assertThrows(IOException.class, () -> journal.publish(live, production, review(production), PUBLIC_RELEASE));
            assertThrows(IOException.class, () -> journal.verifyPublic(live, production));
            assertThrows(IOException.class, () -> journal.verifyPublic(client, preview(client)));
            assertEquals(requests, remote.requests.size());
            List<Consumer<ObjectNode>> invalid = List.of(
                    r -> r.put("id", 123.5),
                    r -> r.withObject("/links").put("self", Site.SANDBOX.origin + "/api/records/124?format=json"),
                    r -> r.put("doi", "10.5281/zenodo.123"),
                    r -> r.put("doi", "10.5072/zenodo.120"),
                    r -> r.put("conceptdoi", "10.5281/zenodo.122"),
                    r -> r.put("conceptdoi", "10.5072/zenodo.123"),
                    r -> r.putObject("conceptdoi"),
                    r -> ((ObjectNode) r.get("metadata")).put("doi", "10.5072/zenodo.120"));
            for (var change : invalid) {
                remote.onRecord = change;
                assertThrows(IOException.class, () -> client.verifyPublic(plan, 123));
                assertThrows(IOException.class, () -> journal.verifyPublic(client, plan));
                assertEquals(Stage.PENDING, journal.history().getLast().receipt().stage());
            }
            remote.onRecord = r -> r.put("id", "123").withObject("/links")
                    .put("self", Site.SANDBOX.origin + "/api/records/123");
            var accepted = journal.verifyPublic(client, plan);
            assertEquals("10.5072/zenodo.123", accepted.doi());
            assertEquals("10.5072/zenodo.122", accepted.conceptDoi());
            assertEquals("sandbox.zenodo.org", accepted.publicUrl().getHost());
            assertEquals(1, remote.publications);
            assertTrue(remote.requests.stream().skip(requests).allMatch(path -> path.startsWith("GET /api/records/123")));
        }
    }

    @Test
    void inconsistentFileAliasesAndRoundedSizesStopBeforePublication() throws IOException {
        List<Consumer<ObjectNode>> changes = List.of(
                file -> file.put("key", "private-supplement.pdf"),
                file -> file.put("size", file.path("filesize").asLong() + 1),
                file -> file.put("filesize", file.path("filesize").asLong() + 0.25));
        for (var change : changes) {
            var server = new MockApi();
            server.onUploadedRead = draft -> change.accept((ObjectNode) draft.at("/files/0"));
            try (var client = server.connect()) {
                var plan = preview(client);
                var failure = assertThrows(IOException.class,
                        () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
                assertEquals(Stage.UPLOADED, log.getLast().stage());
                assertFalse(failure.getMessage().contains("private-"));
                assertEquals(0, server.publications);
            }
        }
    }

    @Test
    void reportsWhichPublicFieldChangedWithoutPrintingItsValue() throws IOException {
        remote.onUploadedRead = draft -> {
            var attachment = (ObjectNode) draft.at("/files/0");
            attachment.put("key", "main.pdf").put("size", attachment.path("filesize").asLong());
        };
        remote.onPublic = metadata -> metadata.put("description", "private-description");
        try (var client = remote.connect()) {
            var plan = preview(client);
            var failure = assertThrows(IOException.class,
                    () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
            assertEquals(Stage.PENDING, log.getLast().stage());
            assertTrue(failure.getMessage().contains("摘要"), failure.getMessage());
            assertFalse(failure.getMessage().contains("private-description"));
            remote.onPublic = metadata -> metadata.putArray("grants").addObject().put("id", "private-funding");
            var changed = assertThrows(IOException.class, () -> client.verifyPublic(plan, 123));
            assertTrue(changed.getMessage().contains("资助"), changed.getMessage());
            assertFalse(changed.getMessage().contains("private-funding"));
            remote.onPublic = metadata -> {
                metadata.putArray("grants");
                metadata.putArray("subjects");
            };
            assertEquals(Stage.VERIFIED, client.verifyPublic(plan, 123).stage());
            assertEquals(1, remote.publications);
        }
    }

    @Test
    void publicMetadataDiscrepancyCanOnlyBeRecheckedAnonymously() throws IOException {
        remote.onPublic = metadata -> metadata.put("notes", "private-review");
        try (var client = remote.connect()) {
            var plan = preview(client);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            var error = assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
            assertFalse(error.toString().contains("private-review"));
            assertEquals(Stage.PENDING, journal.history().getLast().receipt().stage());
        }
        try (var client = remote.connect()) {
            var plan = preview(client);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
            assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
            assertThrows(IOException.class, () -> journal.verifyPublic(client, plan));
            remote.onPublic = metadata -> {
                metadata.put("notes", "");
                metadata.putArray("contributors");
                metadata.putArray("communities");
                metadata.putArray("references");
            };
            assertEquals(Stage.VERIFIED, journal.verifyPublic(client, plan).stage());
            assertEquals(1, remote.publications);
            assertEquals(4, remote.anonymousReads);
        }
    }

    @Test
    void byteMismatchOnEitherSideStopsPublicationEvenWithExpectedChecksum() throws IOException {
        remote.changedDownload = true;
        try (var client = remote.connect()) {
            Plan plan = preview(client);
            assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
            assertEquals(Stage.UPLOADED, log.getLast().stage());
            assertEquals(0, remote.publications);
        }
        remote.changedDownload = false;
        byte[] replacement = PaperPdf.draft("Edited", "An altered draft.");
        try (var client = remote.connect()) {
            Plan plan = preview(client);
            assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, receipt -> {
                if (receipt.stage() == Stage.UPLOADED) {
                    assertDoesNotThrow(() -> Files.write(file, replacement));
                }
            }));
            assertEquals("PUT /api/files/abc/main.pdf", remote.requests.getLast());
            assertEquals(0, remote.publications);
        }
    }

    @Test
    void aLocalEditDuringJournalPersistenceBlocksTheNextWrite() throws IOException {
        byte[] original = Files.readAllBytes(file);
        byte[] replacement = PaperPdf.draft("Test preprint", "Revised manuscript.");
        for (Stage stage : List.of(Stage.CREATING, Stage.DRAFT, Stage.PUBLISHING)) {
            Files.write(file, original);
            var server = new MockApi();
            try (var client = server.connect()) {
                Plan plan = preview(client);
                assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, receipt -> {
                    log.add(receipt);
                    if (receipt.stage() == stage) {
                        assertDoesNotThrow(() -> Files.write(file, replacement));
                    }
                }), stage.name());
                assertEquals(stage, log.getLast().stage());
                if (stage == Stage.CREATING) assertTrue(server.requests.isEmpty());
                if (stage != Stage.PUBLISHING) assertNull(server.pdf);
                else assertArrayEquals(original, server.pdf);
                assertEquals(0, server.publications);
            }
        }
    }

    @Test
    void lostPublishResponseCanOnlyBeFollowedByReadOnlyReconciliation() throws IOException {
        remote.losePublishReply = true;
        remote.notIndexed = true;
        try (var client = remote.connect()) {
            Plan plan = preview(client);
            IOException failure = assertThrows(IOException.class,
                    () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
            assertFalse(failure.toString().contains(TOKEN));
            assertNull(failure.getCause());
            assertEquals(Stage.PUBLISHING, log.getLast().stage());
            long id = log.getLast().depositId();
            assertThrows(IOException.class, () -> client.publish(preview(client), review(plan), PUBLIC_RELEASE, log::add));
            assertEquals(Stage.PENDING, client.verifyPublic(plan, id).stage());
            remote.notIndexed = false;
            assertEquals(Stage.VERIFIED, client.verifyPublic(plan, id).stage());
            assertEquals(1, remote.publications);
        }
    }

    @Test
    void recoveredRecordCannotBecomeAnotherEditionsDraftEvenWithTheSamePdf() throws IOException {
        remote.losePublishReply = true;
        try (var original = remote.connect()) {
            var first = preview(original);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", first.sha256());
            assertThrows(IOException.class, () -> journal.publish(original, first, review(first), PUBLIC_RELEASE));
            assertEquals(Stage.PUBLISHING, journal.history().getLast().receipt().stage());
        }
        remote.losePublishReply = false;
        try (var client = remote.connect()) {
            var first = preview(client);
            var journal = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v1", first.sha256());
            assertEquals(Stage.VERIFIED, journal.verifyPublic(client, first).stage());
            int before = remote.requests.size();
            assertThrows(IOException.class, () -> client.publish(first, review(first), PUBLIC_RELEASE, log::add));
            assertTrue(log.isEmpty());
            var next = client.prepare("private-id", "v2", file, METADATA);
            var second = new PublicationJournal(folder, "account", Site.SANDBOX, "private-id", "v2", next.sha256());
            var conflict = assertThrows(IOException.class,
                    () -> second.publish(client, next, review(next), PUBLIC_RELEASE));
            assertFalse(conflict.getMessage().contains("private-id"));
            assertEquals(Stage.CREATING, second.history().getLast().receipt().stage());
            assertEquals(0, second.history().getLast().receipt().depositId());
            assertEquals(List.of("POST /api/deposit/depositions"), remote.requests.subList(before, remote.requests.size()));
            var other = client.prepare("other-paper", "v1", file, METADATA);
            assertThrows(IOException.class, () -> client.verifyPublic(other, 123));
            assertThrows(IOException.class, () -> client.verifyPublic(next, 123));
            assertEquals(before + 1, remote.requests.size());
            assertEquals(1, remote.publications);
        }
    }

    @Test
    void anUnresolvedRecordIsAlreadyReservedAgainstAnotherPaper() throws IOException {
        remote.notIndexed = true;
        try (var client = remote.connect()) {
            var plan = preview(client);
            assertEquals(Stage.PENDING, client.verifyPublic(plan, 123).stage());
            var other = client.prepare("other-paper", "v1", file, METADATA);
            assertThrows(IOException.class, () -> client.publish(other, review(other), PUBLIC_RELEASE, log::add));
            assertEquals(List.of("GET /api/records/123", "POST /api/deposit/depositions"), remote.requests);
            assertNull(remote.pdf);
            assertEquals(0, remote.publications);
        }
    }

    @Test
    void distinctDepositsCanShareAConceptDoi() throws IOException {
        try (var client = remote.connect()) {
            var plan = preview(client);
            var first = client.publish(plan, review(plan), PUBLIC_RELEASE, log::add);
            remote.id = 124;
            var next = client.prepare("private-id", "v2", file, METADATA);
            var second = client.publish(next, review(next), PUBLIC_RELEASE, log::add);
            assertEquals(Stage.VERIFIED, second.stage());
            assertNotEquals(first.depositId(), second.depositId());
            assertNotEquals(first.doi(), second.doi());
            assertEquals(first.conceptDoi(), second.conceptDoi());
            assertEquals(2, remote.publications);
        }
    }

    @Test
    void explicitInitialAccessDenialRequiresANewPreviewAndConfirmedSessionWithoutAutomaticPosts() throws IOException {
        for (int status : List.of(401, 403)) {
            var server = new MockApi();
            var directory = folder.resolve("access-" + status);
            try (var denied = new ZenodoClient(Site.SANDBOX, "mock-no-write".toCharArray(), (request, limit) -> {
                assertEquals("POST", request.method());
                assertEquals("/api/deposit/depositions", request.uri().getPath());
                assertEquals("Bearer mock-no-write", request.headers().firstValue("Authorization").orElseThrow());
                server.requests.add("denied");
                return new ZenodoApi.Reply(status, TOKEN.getBytes(StandardCharsets.UTF_8));
            })) {
                var plan = preview(denied);
                var journal = new PublicationJournal(directory, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
                var failure = assertThrows(IOException.class, () -> journal.publish(denied, plan, review(plan), PUBLIC_RELEASE));
                assertTrue(failure.getMessage().contains("HTTP " + status));
                assertFalse(failure.getMessage().contains(TOKEN));
                assertEquals(List.of(Stage.CREATING, Stage.CREATE_REJECTED),
                        journal.history().stream().map(event -> event.receipt().stage()).toList());
                assertEquals(0, journal.history().getLast().receipt().depositId());
                assertThrows(IOException.class, () -> journal.publish(denied, plan, review(plan), PUBLIC_RELEASE,
                        journal.history()));
                assertEquals(List.of("denied"), server.requests);
            }
            try (var corrected = server.connect()) {
                var plan = preview(corrected);
                var journal = new PublicationJournal(directory, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
                assertEquals(PublicationJournal.Recovery.CONFIRM_NEW, journal.recovery());
                assertThrows(IOException.class, () -> journal.publish(corrected, plan, review(plan), null, journal.history()));
                assertThrows(IOException.class, () -> journal.publish(corrected, plan, review(plan), PUBLIC_RELEASE));
                assertThrows(IOException.class, () -> journal.publish(corrected, plan, review(plan), PUBLIC_RELEASE, List.of()));
                assertEquals(List.of("denied"), server.requests);
                assertEquals(Stage.VERIFIED,
                        journal.publish(corrected, plan, review(plan), PUBLIC_RELEASE, journal.history()).stage());
                assertThrows(IOException.class, () -> journal.publish(corrected, plan, review(plan), PUBLIC_RELEASE));
                assertEquals(8, journal.history().size());
                assertEquals(1, server.requests.stream().filter("POST /api/deposit/depositions"::equals).count());
                assertEquals(1, server.publications);
            }
        }
    }

    @Test
    void onlyActualInitialAccessDenialCanUnlockCreationAcrossRestarts() throws IOException {
        for (int status : List.of(-1, 201, 302, 400, 422, 429, 500, 503)) {
            var attempts = new ArrayList<String>();
            var directory = folder.resolve("uncertain-" + status);
            try (var client = new ZenodoClient(Site.SANDBOX, TOKEN.toCharArray(), (request, limit) -> {
                attempts.add(request.method() + " " + request.uri().getPath());
                if (status == -1) throw new IOException("Zenodo HTTP 401，令牌无效。");
                return new ZenodoApi.Reply(status, "HTTP 403".getBytes(StandardCharsets.UTF_8));
            })) {
                var plan = preview(client);
                var journal = new PublicationJournal(directory, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
                assertThrows(IOException.class, () -> journal.publish(client, plan, review(plan), PUBLIC_RELEASE));
                assertEquals(List.of("POST /api/deposit/depositions"), attempts);
            }
            try (var corrected = remote.connect()) {
                var plan = preview(corrected);
                var journal = new PublicationJournal(directory, "account", Site.SANDBOX, "private-id", "v1", plan.sha256());
                assertEquals(PublicationJournal.Recovery.LOCATE_DRAFT, journal.recovery());
                assertThrows(IOException.class, () -> journal.publish(corrected, plan, review(plan), PUBLIC_RELEASE));
                assertTrue(remote.requests.isEmpty());
            }
        }
    }

    @Test
    void lostCreationResponseAndClosingCredentialsStopWrites() throws IOException {
        remote.loseCreateReply = true;
        try (var client = remote.connect()) {
            Plan plan = preview(client);
            assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, log::add));
            assertEquals(Stage.CREATING, log.getLast().stage());
            assertEquals(0, log.getLast().depositId());
            assertThrows(IOException.class, () -> client.publish(preview(client), review(plan), PUBLIC_RELEASE, log::add));
            assertEquals(1, remote.requests.size());
        }
        remote.loseCreateReply = false;
        ZenodoClient client = remote.connect();
        Plan plan = preview(client);
        assertThrows(IOException.class, () -> client.publish(plan, review(plan), PUBLIC_RELEASE, receipt -> {
            if (receipt.stage() == Stage.UPLOADED) {
                client.close();
            }
        }));
        assertThrows(IOException.class, client::testConnection);
        assertEquals(0, remote.publications);
    }

    /** In-memory HTTP boundary. This test never instantiates a network client. */
    private static final class MockApi implements ZenodoApi.Transport {
        private final List<String> requests = new ArrayList<>();
        private long id = 123;
        private String bucket = "https://sandbox.zenodo.org/api/files/abc";
        private ObjectNode draft;
        private byte[] pdf;
        private int publications;
        private int anonymousReads;
        private boolean losePublishReply;
        private boolean loseCreateReply;
        private boolean notIndexed;
        private boolean changedDownload;
        private Consumer<ObjectNode> onUploadedRead = draft -> { };
        private Consumer<ObjectNode> onCreate = metadata -> { };
        private Consumer<ObjectNode> onPublic = metadata -> { };
        private Consumer<ObjectNode> onRecord = record -> { };

        ZenodoClient connect() {
            return new ZenodoClient(Site.SANDBOX, TOKEN.toCharArray(), this);
        }

        @Override
        public ZenodoApi.Reply send(HttpRequest request, int limit) throws IOException {
            assertEquals("https", request.uri().getScheme());
            assertEquals("sandbox.zenodo.org", request.uri().getHost());
            assertFalse(request.uri().toString().contains(TOKEN));
            assertTrue(limit > 0);
            String path = request.uri().getPath();
            if (path.startsWith("/api/records/")) {
                assertTrue(request.headers().firstValue("Authorization").isEmpty());
                anonymousReads++;
            } else {
                assertEquals("Bearer " + TOKEN, request.headers().firstValue("Authorization").orElseThrow());
            }
            String action = request.method() + " " + path;
            requests.add(action);
            return switch (action) {
                case "GET /api/deposit/depositions" -> new ZenodoApi.Reply(200, new byte[]{'[', ']'});
                case "POST /api/deposit/depositions" -> {
                    if (loseCreateReply) {
                        throw new IOException(TOKEN);
                    }
                    draft = (ObjectNode) JSON.readTree(body(request));
                    assertFalse(draft.toString().contains("private-"));
                    assertFalse(draft.toString().contains(TOKEN));
                    assertEquals("preprint", draft.at("/metadata/publication_type").asText());
                    assertEquals("0000-0002-1694-233X", draft.at("/metadata/creators/0/orcid").asText());
                    assertEquals("<p>Consider a &lt; b &amp; c.</p><p>AI disclosure — Editing only.</p>",
                            draft.at("/metadata/description").asText());
                    draft.put("id", id).put("owner", 7).put("submitted", false);
                    draft.putObject("links").put("bucket", bucket);
                    draft.putArray("files");
                    onCreate.accept((ObjectNode) draft.path("metadata"));
                    yield new ZenodoApi.Reply(201, JSON.writeValueAsBytes(draft));
                }
                case "PUT /api/files/abc/main.pdf" -> {
                    assertEquals("application/pdf", request.headers().firstValue("Content-Type").orElseThrow());
                    pdf = body(request);
                    draft.withArray("files").addObject().put("filename", "main.pdf")
                            .put("filesize", pdf.length).put("checksum", md5());
                    yield new ZenodoApi.Reply(201, new byte[0]);
                }
                case "GET /api/files/abc/main.pdf", "GET /api/records/123/files/main.pdf/content",
                        "GET /api/records/124/files/main.pdf/content" -> {
                    byte[] download = pdf.clone();
                    if (changedDownload) {
                        download[10] ^= 1;
                    }
                    yield new ZenodoApi.Reply(200, download);
                }
                case "GET /api/deposit/depositions/123", "GET /api/deposit/depositions/124" -> {
                    if (!draft.path("files").isEmpty()) onUploadedRead.accept(draft);
                    yield new ZenodoApi.Reply(200, JSON.writeValueAsBytes(draft));
                }
                case "POST /api/deposit/depositions/123/actions/publish",
                        "POST /api/deposit/depositions/124/actions/publish" -> {
                    publications++;
                    if (losePublishReply) {
                        throw new IOException(TOKEN);
                    }
                    yield new ZenodoApi.Reply(202, new byte[0]);
                }
                case "GET /api/records/123", "GET /api/records/124" -> {
                    if (notIndexed) {
                        yield new ZenodoApi.Reply(404, new byte[0]);
                    }
                    var record = draft.deepCopy().put("doi", "10.5072/zenodo." + id)
                            .put("conceptdoi", "10.5072/zenodo.122");
                    // This anonymous projection omits the private draft's submitted flag.
                    record.remove("submitted");
                    var metadata = (ObjectNode) record.path("metadata");
                    metadata.remove(List.of("upload_type", "publication_type"));
                    metadata.putObject("resource_type").put("type", "publication").put("subtype", "preprint");
                    metadata.putObject("license").put("id", "cc-by-4.0");
                    onPublic.accept(metadata);
                    record.putArray("files").addObject().put("key", "main.pdf").put("size", pdf.length)
                            .put("checksum", "md5:" + md5());
                    onRecord.accept(record);
                    yield new ZenodoApi.Reply(200, JSON.writeValueAsBytes(record));
                }
                default -> throw new AssertionError(action);
            };
        }

        private String md5() {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(pdf));
            } catch (NoSuchAlgorithmException e) {
                throw new AssertionError(e);
            }
        }

        private static byte[] body(HttpRequest request) {
            var sink = HttpResponse.BodySubscribers.ofByteArray();
            request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
                public void onSubscribe(Flow.Subscription subscription) { sink.onSubscribe(subscription); }
                public void onNext(ByteBuffer bytes) { sink.onNext(List.of(bytes)); }
                public void onError(Throwable error) { sink.onError(error); }
                public void onComplete() { sink.onComplete(); }
            });
            return sink.getBody().toCompletableFuture().join();
        }
    }
}
