package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.function.BiFunction;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.*;
import static org.junit.jupiter.api.Assertions.*;

public final class ZenodoVersionTest {
    /** Shared in-memory HTTP boundary for the desktop tests. No real HTTP client exists. */
    public static final class Sandbox implements BiFunction<Site, char[], ZenodoClient> {
        public final List<String> requests = new ArrayList<>();
        public boolean pending;
        public boolean lost;
        public boolean unknown;
        public boolean uploadLost;
        public boolean supplementLost;
        public String forbidden;
        private boolean unsafe;
        private boolean extras;
        private boolean switched;
        private boolean edited;
        private boolean lostVersionReply;
        private boolean changedSeries;
        private boolean parentEditing;
        private ObjectNode draft;
        private byte[] pdf;
        private byte[] zip;
        private int id = 123;

        public byte[] uploadedSupplement() {
            assertNotNull(zip, "research.zip was not uploaded");
            return zip.clone();
        }

        @Override public ZenodoClient apply(Site site, char[] token) {
            assertEquals(Site.SANDBOX, site);
            return new ZenodoClient(site, token, this::send);
        }

        ZenodoApi.Reply send(HttpRequest request, int limit) throws IOException {
            assertEquals("sandbox.zenodo.org", request.uri().getHost());
            String path = request.uri().getPath();
            boolean anonymous = path.startsWith("/api/records/");
            assertEquals(anonymous, request.headers().firstValue("Authorization").isEmpty());
            String action = request.method() + " " + path;
            requests.add(action);
            if (action.equals(forbidden)) return new ZenodoApi.Reply(403, new byte[0]);
            return switch (action) {
                case "POST /api/deposit/depositions" -> {
                    draft = (ObjectNode) JSON.readTree(body(request));
                    assertFalse(draft.toString().contains("private-check"));
                    draft.put("id", id).put("owner", 55).put("submitted", false).put("conceptrecid", "122");
                    draft.putObject("links").put("bucket", bucket());
                    draft.putArray("files");
                    if (unknown) throw new IOException("Lost response");
                    yield json(201, draft);
                }
                case "GET /api/deposit/depositions" -> {
                    assertEquals("status=draft&size=100", request.uri().getQuery());
                    yield new ZenodoApi.Reply(200, JSON.writeValueAsBytes(List.of(draft)));
                }
                case "GET /api/deposit/depositions/123", "GET /api/deposit/depositions/124" -> json(200, draft);
                case "POST /api/deposit/depositions/123/actions/newversion" -> {
                    var old = draft.deepCopy();
                    ((ObjectNode) old.get("links")).put("latest_draft",
                            "https://" + (unsafe ? "" : "sandbox.") + "zenodo.org/api/deposit/depositions/124");
                    draft.remove("doi");
                    draft.put("id", ++id).put("submitted", false);
                    draft.putObject("links").put("bucket", bucket());
                    if (extras) draft.withArray("files").addObject().put("filename", "extra.pdf");
                    if (edited) ((ObjectNode) draft.get("metadata")).put("title", "Concurrent title");
                    if (changedSeries) old.put("conceptdoi", "10.5072/zenodo.120");
                    if (parentEditing) old.put("state", "inprogress");
                    if (lostVersionReply) throw new IOException("Lost new version response");
                    yield json(201, old);
                }
                case "PUT /api/deposit/depositions/124" -> {
                    assertEquals("application/json", request.headers().firstValue("Content-Type").orElseThrow());
                    draft.set("metadata", JSON.readTree(body(request)).path("metadata"));
                    if (switched) draft.withArray("files").removeAll().addObject().put("filename", "other.pdf");
                    yield json(200, draft);
                }
                case "PUT /api/files/123/main.pdf", "PUT /api/files/124/main.pdf" -> {
                    assertEquals("application/pdf", request.headers().firstValue("Content-Type").orElseThrow());
                    storeMain(body(request));
                    if (uploadLost) throw new IOException("Upload acknowledgement lost");
                    yield new ZenodoApi.Reply(201, new byte[0]);
                }
                case "PUT /api/files/123/research.zip", "PUT /api/files/124/research.zip" -> {
                    assertEquals("application/zip", request.headers().firstValue("Content-Type").orElseThrow());
                    zip = body(request);
                    storeFiles();
                    if (supplementLost) throw new IOException("Lost supplement response");
                    yield new ZenodoApi.Reply(200, new byte[0]);
                }
                case "GET /api/files/123/research.zip", "GET /api/files/124/research.zip",
                     "GET /api/records/123/files/research.zip/content", "GET /api/records/124/files/research.zip/content" -> {
                    assertEquals(zip.length, limit);
                    yield new ZenodoApi.Reply(200, zip.clone());
                }
                case "GET /api/files/123/main.pdf", "GET /api/files/124/main.pdf",
                     "GET /api/records/123/files/main.pdf/content", "GET /api/records/124/files/main.pdf/content" -> {
                    assertEquals(draft.at("/files/0/filesize").asInt(), limit);
                    yield new ZenodoApi.Reply(200, pdf.clone());
                }
                case "POST /api/deposit/depositions/123/actions/publish",
                     "POST /api/deposit/depositions/124/actions/publish" -> {
                    draft.put("submitted", true).put("doi", "10.5072/zenodo." + id).put("conceptdoi", "10.5072/zenodo.122");
                    if (lost) throw new IOException("Lost response");
                    yield new ZenodoApi.Reply(202, new byte[0]);
                }
                case "GET /api/records/123", "GET /api/records/124" -> pending
                        ? new ZenodoApi.Reply(404, new byte[0]) : json(200, draft);
                default -> throw new AssertionError(action);
            };
        }

        private void storeMain(byte[] bytes) {
            pdf = bytes;
            storeFiles();
        }

        private void storeFiles() {
            draft.putArray("files").addObject().put("filename", "main.pdf").put("filesize", pdf.length)
                    .put("checksum", hash("MD5", pdf));
            if (zip != null) draft.withArray("files").addObject().put("key", "research.zip")
                    .put("size", zip.length).put("checksum", "md5:" + hash("MD5", zip));
        }

        private String bucket() { return "https://sandbox.zenodo.org/api/files/" + id; }
        private static ZenodoApi.Reply json(int status, ObjectNode object) throws IOException {
            return new ZenodoApi.Reply(status, JSON.writeValueAsBytes(object));
        }

        static byte[] body(HttpRequest request) {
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

    private static String hash(String algorithm, byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
    }

    static Plan plan(ZenodoClient client, Path home, Receipt previous) throws IOException {
        String version = previous == null ? "v1" : "v2";
        var pdf = Files.write(home.resolve(version + ".pdf"), PaperPdf.draft("Trees", version));
        return client.prepare("paper", version, pdf, metadata(version), previous, () -> {});
    }

    static Metadata metadata(String description) {
        return new Metadata("Trees", description, "Editing only.",
                List.of(new Author("Test, A", "", "")), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");
    }

    static Receipt publish(ZenodoClient client, Plan plan) throws IOException {
        return client.publish(plan, new Review(plan.sha256(), "human", "audit", true),
                Confirmation.PUBLIC_RELEASE, ignored -> {});
    }

    @Test void losingRoutingBetweenParentReadAndNewVersionDoesNotReserveAnUnsentDraft(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        Receipt first;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            first = publish(client, plan(client, home, null));
        }
        server.requests.clear();
        var routes = new ProxySelector() {
            @Override public List<Proxy> select(URI destination) {
                if (destination.getPath().endsWith("/actions/newversion")) throw new IllegalStateException();
                return List.of(Proxy.NO_PROXY);
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { fail(); }
        };
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), routes, server::send)) {
            var next = plan(client, home, first);
            var journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX,
                    "paper", "v2", next.sha256());
            assertThrows(RouteUnavailable.class, () -> journal.publish(client, next,
                    new Review(next.sha256(), "local", "checked", true), Confirmation.PUBLIC_RELEASE));
            assertEquals(List.of("GET /api/deposit/depositions/123"), server.requests);
            assertTrue(journal.history().isEmpty());
        }
    }

    @Test void versionsShareOnlyTheirSeriesAndNeverMutateTheOldBucket(@TempDir Path home) throws Exception {
        var server = new Sandbox();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var old = publish(client, plan(client, home, null));
            var next = publish(client, plan(client, home, old));
            assertEquals("10.5072/zenodo.124", next.doi());
            assertEquals(old.conceptDoi(), next.conceptDoi());
            assertEquals(1, server.requests.stream().filter("POST /api/deposit/depositions"::equals).count());
            assertEquals(1, server.requests.stream().filter("PUT /api/files/123/main.pdf"::equals).count());
            assertEquals(1, server.requests.stream().filter("PUT /api/files/124/main.pdf"::equals).count());
        }
    }

    @ParameterizedTest @CsvSource({"DRAFT, false, main", "PUBLISHING, false, extra",
            "PUBLISHING, true, extra", "PUBLISHING, true, main"})
    void unexpectedAttachmentDuringCheckpointStopsTheNextWrite(Stage stage, boolean revision, String change,
                                                              @TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        var replacement = PaperPdf.draft("Trees", "Concurrent edit");
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            Receipt prior = revision ? publish(client, plan(client, home, null)) : null;
            var plan = plan(client, home, prior);
            server.requests.clear();
            var saved = new ArrayList<Receipt>();
            var failure = assertThrows(IOException.class, () -> client.publish(plan,
                    new Review(plan.sha256(), "work", "audit", true), Confirmation.PUBLIC_RELEASE, receipt -> {
                        saved.add(receipt);
                        if (receipt.stage() == stage) {
                            if (change.equals("main")) server.storeMain(replacement);
                            else server.draft.withArray("files").addObject().put("filename", "private-note.txt");
                        }
                    }));
            assertEquals(stage, saved.getLast().stage());
            assertFalse(failure.getMessage().contains("private-note"));
            assertFalse(server.requests.stream().anyMatch(request -> request.endsWith("/actions/publish")));
            if (change.equals("main")) assertArrayEquals(replacement, server.pdf);
            if (stage == Stage.DRAFT) assertFalse(server.requests.stream().anyMatch(r -> r.startsWith("PUT ")));
            int sent = server.requests.size();
            assertThrows(IOException.class, () -> publish(client, plan));
            assertTrue(server.requests.stream().skip(sent).allMatch(request -> request.startsWith("GET ")));
        }
    }

    @Test void remoteSizeCannotOverrideTheVerifiedPriorArchiveLength(@TempDir Path home) throws IOException {
        var server = new Sandbox();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var original = plan(client, home, null);
            var first = publish(client, original);
            var pdf = Files.write(home.resolve("v2.pdf"), PaperPdf.draft("Trees", "v2"));
            var next = client.prepare("paper", "v2", pdf, metadata("v2"), first, original.size(), () -> {});
            var file = (ObjectNode) server.draft.at("/files/0");
            server.requests.clear();
            file.put("filesize", original.size() + 1);
            assertThrows(IOException.class, () -> publish(client, next));
            assertEquals(List.of("GET /api/deposit/depositions/123"), server.requests);
            file.put("filesize", original.size());
            assertEquals(Stage.VERIFIED, publish(client, next).stage());
        }
    }

    @Test void unexpectedParentAttachmentBlocksNewVersionBeforeReservingIt(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var first = publish(client, plan(client, home, null));
            server.requests.clear();
            server.draft.withArray("files").addObject().put("filename", "private-note.txt");
            var next = plan(client, home, first);
            var saved = new ArrayList<Receipt>();
            var failure = assertThrows(IOException.class, () -> client.publish(next,
                    new Review(next.sha256(), "work", "audit", true), Confirmation.PUBLIC_RELEASE, saved::add));
            assertFalse(failure.getMessage().contains("private-note"));
            assertTrue(saved.isEmpty());
            assertEquals(List.of("GET /api/deposit/depositions/123"), server.requests);
        }
    }

    @Test void restoringAnotherParentDuringLookupCannotReserveAnUnsentVersion(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        Receipt prior;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            prior = publish(client, plan(client, home, null));
        }
        var previousDoi = Files.writeString(home.resolve("previous-doi"), prior.doi());
        var pdf = Files.write(home.resolve("v2.pdf"), PaperPdf.draft("Trees", "v2"));
        server.requests.clear();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            var reply = server.send(request, limit);
            Files.writeString(previousDoi, "10.5072/zenodo.120");
            return reply;
        })) {
            var next = client.prepare("paper", "v2", pdf, metadata("v2"), prior, () -> {
                if (!prior.doi().equals(Files.readString(previousDoi))) throw new IOException("Parent changed");
            });
            var journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX,
                    "paper", "v2", next.sha256());
            assertThrows(IOException.class, () -> journal.publish(client, next,
                    new Review(next.sha256(), "work", "audit", true), Confirmation.PUBLIC_RELEASE));
            assertEquals(List.of("GET /api/deposit/depositions/123"), server.requests);
            assertTrue(journal.history().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/deposit/depositions/123", "/api/deposit/depositions/124", "/api/files/124/main.pdf"})
    void changedApprovalDuringRoutingStopsPrivateReadsOfTheInheritedVersion(String path, @TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        Receipt prior;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            prior = publish(client, plan(client, home, null));
        }
        server.requests.clear();
        var routes = new ProxySelector() {
            boolean changed;
            @Override public List<Proxy> select(URI destination) {
                if (path.equals(destination.getPath())) changed = true;
                return List.of(Proxy.NO_PROXY);
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { fail(); }
        };
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), routes, server::send)) {
            var pdf = Files.write(home.resolve("v2.pdf"), PaperPdf.draft("Trees", "v2"));
            var next = client.prepare("paper", "v2", pdf, metadata("v2"), prior, () -> {
                if (routes.changed) throw new IOException("Form changed");
            });
            assertThrows(IOException.class, () -> publish(client, next));
            assertTrue(routes.changed);
            assertFalse(server.requests.contains("GET " + path), server.requests.toString());
            assertTrue(server.requests.stream().noneMatch(r -> r.startsWith("PUT ") || r.endsWith("/publish")));
        }
    }

    @ParameterizedTest @CsvSource({
            "form, /api/deposit/depositions/124",
            "form, /api/files/124/main.pdf",
            "form, /api/deposit/depositions/124/actions/publish",
            "extra, /api/deposit/depositions/124",
            "extra, /api/files/124/main.pdf",
            "extra, /api/deposit/depositions/124/actions/publish",
            "replaced, /api/files/124/main.pdf",
            "bytes, /api/files/124/main.pdf",
            "bytes, /api/deposit/depositions/124/actions/publish",
            "title, /api/deposit/depositions/124/actions/publish"
    })
    void changesDuringRoutingStopTheNextWriteToTheNewVersion(String change, String target, @TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        Receipt prior;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            prior = publish(client, plan(client, home, null));
        }
        boolean publishing = target.endsWith("/publish");
        var routes = new ProxySelector() {
            boolean changed;
            @Override public List<Proxy> select(URI destination) {
                // Each inherited resource is read first. The second visit selects the route for its PUT.
                if (!changed && target.equals(destination.getPath())
                        && (publishing || server.requests.contains("GET " + target))) {
                    changed = true;
                    switch (change) {
                        case "extra" -> server.draft.withArray("files").addObject().put("filename", "private-note.txt");
                        case "replaced" -> ((ObjectNode) server.draft.at("/files/0")).put("checksum", "0".repeat(32));
                        case "bytes" -> server.pdf[10] ^= 1;
                        case "title" -> server.draft.put("title", "private-title");
                    }
                }
                return List.of(Proxy.NO_PROXY);
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { fail(); }
        };
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), routes, server::send)) {
            var pdf = Files.write(home.resolve("v2.pdf"), PaperPdf.draft("Trees", "v2"));
            var next = client.prepare("paper", "v2", pdf, metadata("v2"), prior, () -> {
                if (routes.changed && change.equals("form")) throw new IOException("Form changed");
            });
            var journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX,
                    "paper", "v2", next.sha256());
            var failure = assertThrows(IOException.class, () -> journal.publish(client, next,
                    new Review(next.sha256(), "work", "audit", true), Confirmation.PUBLIC_RELEASE));
            assertTrue(routes.changed);
            assertFalse(failure.getMessage().contains("private-"));
            assertEquals(publishing ? Stage.UPLOADED : Stage.DRAFT, journal.history().getLast().receipt().stage());
            assertFalse(server.requests.contains("PUT " + target));
            assertFalse(server.requests.contains("POST /api/deposit/depositions/124/actions/publish"));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"pdf", "form"})
    void recoveryCannotVerifyAReplacedEditionAfterDownloadingItsPublicCopy(String change, @TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        Receipt prior;
        PublicationJournal journal;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            prior = publish(client, plan(client, home, null));
            var next = plan(client, home, prior);
            journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX,
                    "paper", "v2", next.sha256());
            server.lost = true;
            assertThrows(IOException.class, () -> journal.publish(client, next,
                    new Review(next.sha256(), "work", "audit", true), Confirmation.PUBLIC_RELEASE));
        }
        var interrupted = journal.history();
        assertEquals(Stage.PUBLISHING, interrupted.getLast().receipt().stage());
        var pdf = home.resolve("v2.pdf");
        var original = Files.readAllBytes(pdf);
        var form = Files.writeString(home.resolve("approved-form"), "v2");
        server.requests.clear();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            var reply = server.send(request, limit);
            if (request.uri().getPath().endsWith("/content")) {
                if (change.equals("pdf")) Files.write(pdf, Files.readAllBytes(home.resolve("v1.pdf")));
                else Files.writeString(form, "v1");
            }
            return reply;
        })) {
            var next = client.prepare("paper", "v2", pdf, metadata("v2"), prior, () -> {
                if (!"v2".equals(Files.readString(form))) throw new IOException("Form changed");
            });
            assertThrows(IOException.class, () -> journal.verifyPublic(client, next));
            assertEquals(interrupted, journal.history());
        }
        Files.write(pdf, original);
        Files.writeString(form, "v2");
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var next = client.prepare("paper", "v2", pdf, metadata("v2"), prior, () -> {});
            var receipt = journal.verifyPublic(client, next);
            assertEquals(Stage.VERIFIED, receipt.stage());
            assertEquals("10.5072/zenodo.124", receipt.doi());
            assertEquals(prior.conceptDoi(), receipt.conceptDoi());
        }
        assertEquals(List.of("GET /api/records/124", "GET /api/records/124/files/main.pdf/content",
                "GET /api/records/124", "GET /api/records/124/files/main.pdf/content"), server.requests);
    }

    @ParameterizedTest @ValueSource(strings = {"/api/records/123", "/api/deposit/depositions/123",
            "/api/files/123/main.pdf"})
    void changedRecoveryFormStopsPrivateDraftReadsAndConfirmation(String changeAfter, @TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        server.uploadLost = true;
        server.pending = true;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var original = plan(client, home, null);
            assertThrows(IOException.class, () -> publish(client, original));
        }
        server.requests.clear();
        var form = Files.writeString(home.resolve("approved-form"), "v1");
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            var reply = server.send(request, limit);
            if (changeAfter.equals(request.uri().getPath())) Files.writeString(form, "v2");
            return reply;
        })) {
            var original = client.prepare("paper", "v1", home.resolve("v1.pdf"), metadata("v1"), null, () -> {
                if (!"v1".equals(Files.readString(form))) throw new IOException("Form changed");
            });
            assertEquals(Stage.PENDING, client.verifyPublic(original, 123).stage());
            assertThrows(IOException.class, () -> client.inspectDraft(original, 123));
            assertEquals("GET " + changeAfter, server.requests.getLast());
            assertTrue(server.requests.stream().allMatch(action -> action.startsWith("GET ")));
        }
    }

    @Test void changedAttachmentListDuringRecoveryDownloadCannotBeConfirmed(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        server.uploadLost = true;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var original = plan(client, home, null);
            assertThrows(IOException.class, () -> publish(client, original));
        }
        server.requests.clear();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            var reply = server.send(request, limit);
            if (request.uri().getPath().endsWith("/main.pdf")) {
                server.draft.withArray("files").addObject().put("filename", "private-note.txt");
            }
            return reply;
        })) {
            var original = client.prepare("paper", "v1", home.resolve("v1.pdf"), metadata("v1"));
            var failure = assertThrows(IOException.class, () -> client.inspectDraft(original, 123));
            assertFalse(failure.getMessage().contains("private-note"));
            assertTrue(server.requests.stream().allMatch(action -> action.startsWith("GET ")));
        }
    }

    @Test void aForbiddenVersionActionOrLaterWriteCanNeverReopenCreation(@TempDir Path home) throws IOException {
        String create = "POST /api/deposit/depositions/123/actions/newversion";
        for (String refused : List.of(create, "PUT /api/deposit/depositions/124", "PUT /api/files/124/main.pdf",
                "POST /api/deposit/depositions/124/actions/publish")) {
            var server = new Sandbox();
            var directory = Files.createTempDirectory(home, "journal");
            Receipt first;
            try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
                first = publish(client, plan(client, home, null));
                server.forbidden = refused;
                var next = plan(client, home, first);
                var journal = new PublicationJournal(directory, "account", Site.SANDBOX, "paper", "v2", next.sha256());
                assertThrows(IOException.class, () -> journal.publish(client, next,
                        new Review(next.sha256(), "local", "checked", true), Confirmation.PUBLIC_RELEASE));
                assertEquals(refused, server.requests.getLast());
                Stage expected = refused.equals(create) ? Stage.CREATING
                        : refused.endsWith("/publish") ? Stage.PUBLISHING : Stage.DRAFT;
                assertEquals(expected, journal.history().getLast().receipt().stage());
            }
            server.forbidden = null;
            int sent = server.requests.size();
            try (var client = server.apply(Site.SANDBOX, "corrected".toCharArray())) {
                var next = client.prepare("paper", "v2", home.resolve("v2.pdf"), metadata("v2"), first, () -> {});
                var journal = new PublicationJournal(directory, "account", Site.SANDBOX, "paper", "v2", next.sha256());
                assertThrows(IOException.class, () -> journal.publish(client, next,
                        new Review(next.sha256(), "local", "checked", true), Confirmation.PUBLIC_RELEASE));
                assertEquals(sent, server.requests.size());
                assertEquals(1, server.requests.stream().filter(create::equals).count());
            }
        }
    }

    @Test void lostNewVersionReplyCanLocateTheStillInheritedDraftWithoutAdoptingIt(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        Receipt first;
        PublicationJournal journal;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            first = publish(client, plan(client, home, null));
            var next = plan(client, home, first);
            journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX, "paper", "v2", next.sha256());
            server.lostVersionReply = true;
            assertThrows(IOException.class, () -> journal.publish(client, next,
                    new Review(next.sha256(), "local", "checked", true), Confirmation.PUBLIC_RELEASE));
        }
        var before = journal.history();
        assertEquals(Stage.CREATING, before.getLast().receipt().stage());
        int sent = server.requests.size();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var next = client.prepare("paper", "v2", home.resolve("v2.pdf"), metadata("v2"), first, () -> {});
            String result = client.locateDrafts(next);
            assertTrue(result.contains("同系列候选草稿编号 [124]"), result);
            assertFalse(result.contains("Test, A"));
            assertThrows(IOException.class, () -> journal.publish(client, next,
                    new Review(next.sha256(), "local", "checked", true), Confirmation.PUBLIC_RELEASE));
            assertEquals(before, journal.history());
            assertEquals(List.of("GET /api/deposit/depositions"), server.requests.subList(sent, server.requests.size()));
            server.draft.put("conceptrecid", "121").put("conceptdoi", "10.5072/zenodo.121");
            assertFalse(client.locateDrafts(next).contains("124"));
            server.draft.put("conceptrecid", "122").put("conceptdoi", "10.5072/zenodo.122");
            server.draft.withArray("files").addObject().put("filename", "extra.pdf");
            assertFalse(client.locateDrafts(next).contains("124"));
            assertTrue(server.requests.stream().skip(sent).allMatch("GET /api/deposit/depositions"::equals));
        }
    }

    @Test void samePdfCannotTurnTheParentOrSeriesIntoTheNewEditionAfterRestart(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        Receipt first;
        try (var original = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            first = publish(original, plan(original, home, null));
        }
        int sent = server.requests.size();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var next = client.prepare("paper", "v2", home.resolve("v1.pdf"), metadata("v1"), first, () -> {});
            assertThrows(IOException.class, () -> client.verifyPublic(next, first.depositId()));
            assertThrows(IOException.class, () -> client.rememberDeposit(next, 122));
            assertEquals(sent, server.requests.size());
        }
    }

    @Test void reservedIdentifierDoesNotProvePublicationAndCannotContradictTheSeries(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var plan = plan(client, home, null);
            var journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX, "paper", "v1", plan.sha256());
            server.lost = true;
            assertThrows(IOException.class, () -> journal.publish(client, plan,
                    new Review(plan.sha256(), "local", "checked", true), Confirmation.PUBLIC_RELEASE));
            int sent = server.requests.size();
            var reserved = ((ObjectNode) server.draft.get("metadata")).putObject("prereserve_doi");
            reserved.put("recid", "123").put("doi", "10.5072/zenodo.123");
            server.draft.put("submitted", false);
            assertEquals(Stage.PUBLISHING, journal.verifyPublic(client, plan).stage());
            assertEquals(List.of("GET /api/records/123"), server.requests.subList(sent, server.requests.size()));
            server.draft.put("submitted", true).put("conceptrecid", "121");
            assertThrows(IOException.class, () -> journal.verifyPublic(client, plan));
            server.draft.put("conceptrecid", "122");
            reserved.put("recid", 124);
            assertThrows(IOException.class, () -> journal.verifyPublic(client, plan));
            var metadata = (ObjectNode) server.draft.get("metadata");
            metadata.put("prereserve_doi", "10.5072/zenodo.124");
            assertThrows(IOException.class, () -> journal.verifyPublic(client, plan));
            assertEquals(Stage.PUBLISHING, journal.history().getLast().receipt().stage());
            metadata.set("prereserve_doi", reserved);
            reserved.put("recid", 123);
            assertEquals(Stage.VERIFIED, journal.verifyPublic(client, plan).stage());
            assertTrue(server.requests.stream().skip(sent).allMatch(r -> r.startsWith("GET /api/records/123")));
        }
    }

    @Test void seriesCannotChangeDuringUploadEvenWhenTheOldReceiptOmittedTheSeriesDoi(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            Receipt old = publish(client, plan(client, home, null));
            Receipt prior = new Receipt(old.site(), old.paperId(), old.version(), old.sha256(), old.stage(),
                    old.depositId(), old.doi(), "");
            var next = plan(client, home, prior);
            assertThrows(IOException.class, () -> client.publish(next, new Review(next.sha256(), "a", "b", true),
                    Confirmation.PUBLIC_RELEASE, checkpoint -> {
                        if (checkpoint.stage() == Stage.UPLOADED) {
                            server.draft.put("conceptrecid", "121").put("conceptdoi", "10.5072/zenodo.121");
                        }
                    }));
            assertFalse(server.requests.contains("POST /api/deposit/depositions/124/actions/publish"));
        }
    }

    @Test void mixedSiteAndUnexpectedInheritedFilesBlockAllChangesToTheNewDraft(@TempDir Path home) throws Exception {
        for (String issue : List.of("site", "attachments", "metadata", "series", "state")) {
            var server = new Sandbox();
            server.unsafe = issue.equals("site");
            server.extras = issue.equals("attachments");
            server.edited = issue.equals("metadata");
            server.changedSeries = issue.equals("series");
            server.parentEditing = issue.equals("state");
            try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
                var first = publish(client, plan(client, home, null));
                assertThrows(IOException.class, () -> publish(client, plan(client, home, first)));
                assertFalse(server.requests.contains("PUT /api/deposit/depositions/124"));
                assertFalse(server.requests.contains("PUT /api/files/124/main.pdf"));
                assertFalse(server.requests.contains("POST /api/deposit/depositions/124/actions/publish"));
            }
        }
    }

    @Test void editedParentWithoutALatestDraftLinkStillBlocksNewVersion(@TempDir Path home) throws IOException {
        var server = new Sandbox();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var first = publish(client, plan(client, home, null));
            // Editing a published deposit can leave submitted=true while its metadata is unlocked.
            server.draft.put("state", "inprogress");
            server.requests.clear();
            var next = plan(client, home, first);
            var journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX,
                    "paper", "v2", next.sha256());
            assertThrows(IOException.class, () -> journal.publish(client, next,
                    new Review(next.sha256(), "work", "audit", true), Confirmation.PUBLIC_RELEASE));
            assertTrue(journal.history().isEmpty());
            assertEquals(List.of("GET /api/deposit/depositions/123"), server.requests);
        }
    }

    @Test void missingSubmittedFlagCannotTurnAnInProgressDepositIntoAVerifiedReceipt(@TempDir Path home)
            throws IOException {
        var server = new Sandbox();
        server.lost = true;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var original = plan(client, home, null);
            var journal = new PublicationJournal(home.resolve("journal"), "account", Site.SANDBOX,
                    "paper", "v1", original.sha256());
            assertThrows(IOException.class, () -> journal.publish(client, original,
                    new Review(original.sha256(), "work", "audit", true), Confirmation.PUBLIC_RELEASE));
            var interrupted = journal.history();
            server.requests.clear();
            // Anonymous readback can expose the reserved DOI and matching files before publication.
            server.draft.remove("submitted");
            server.draft.put("state", "inprogress");
            assertEquals(Stage.PUBLISHING, journal.verifyPublic(client, original).stage());
            assertEquals(interrupted, journal.history());
            assertEquals(List.of("GET /api/records/123"), server.requests);
            server.draft.put("state", "error");
            assertThrows(IOException.class, () -> journal.verifyPublic(client, original));
            assertEquals(interrupted, journal.history());
            server.draft.put("state", "done");
            assertEquals(Stage.VERIFIED, journal.verifyPublic(client, original).stage());
            assertTrue(server.requests.stream().allMatch(action -> action.startsWith("GET /api/records/123")));
        }
    }

    @Test void failedDraftCannotBeListedOrConfirmedAfterALostCreateReply(@TempDir Path home) throws IOException {
        var server = new Sandbox();
        server.unknown = true;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var original = plan(client, home, null);
            assertThrows(IOException.class, () -> publish(client, original));
            server.requests.clear();
            server.draft.put("state", "error");
            assertFalse(client.locateDrafts(original).contains("[123]"));
            assertThrows(IOException.class, () -> client.inspectDraft(original, 123));
            server.draft.put("state", "inprogress");
            assertTrue(client.locateDrafts(original).contains("[123]"));
            assertTrue(server.requests.stream().allMatch(action -> action.startsWith("GET ")));
        }
    }

    @Test void existingDraftIsDetectedBeforeReservingAndConcurrentReplacementStopsTheUpload(@TempDir Path home)
            throws Exception {
        var server = new Sandbox();
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var prior = publish(client, plan(client, home, null));
            var next = plan(client, home, prior);
            var links = (ObjectNode) server.draft.path("links");
            links.put("latest_draft", "https://sandbox.zenodo.org/api/deposit/depositions/125");
            List<Receipt> saved = new ArrayList<>();
            assertThrows(IOException.class, () -> client.publish(next, new Review(next.sha256(), "a", "b", true),
                    Confirmation.PUBLIC_RELEASE, saved::add));
            assertTrue(saved.isEmpty());
            assertFalse(server.requests.contains("POST /api/deposit/depositions/123/actions/newversion"));
            links.remove("latest_draft");
            server.switched = true;
            assertThrows(IOException.class, () -> publish(client, next));
            assertTrue(server.requests.contains("PUT /api/deposit/depositions/124"));
            assertFalse(server.requests.contains("PUT /api/files/124/main.pdf"));
        }
    }
}
