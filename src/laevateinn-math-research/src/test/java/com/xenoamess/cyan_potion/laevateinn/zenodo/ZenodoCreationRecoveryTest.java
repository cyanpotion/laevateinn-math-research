package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import org.apache.commons.logging.LogFactory;
import org.apache.fontbox.FontBoxFont;
import org.apache.log4j.Logger;
import org.apache.pdfbox.io.RandomAccessRead;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.slf4j.reload4j.Reload4jServiceProvider;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.*;
import static org.junit.jupiter.api.Assertions.*;

class ZenodoCreationRecoveryTest {
    private static final Metadata METADATA = new Metadata("Trees", "Two vertices.", "Editing only.",
            List.of(new Author("Example, Alice", "", "")), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");

    // Send only the method, path and synthetic body to the local listener. Never forward credentials.
    private static ZenodoClient connect(int port) {
        return connect(port, Site.SANDBOX);
    }

    private static ZenodoClient connect(int port, Site site) {
        String token = "mock-" + site.name();
        String host = site == Site.SANDBOX ? "sandbox.zenodo.org" : "zenodo.org";
        return new ZenodoClient(site, token.toCharArray(), (request, limit) -> {
            boolean anonymous = request.uri().getPath().startsWith("/api/records/");
            String expected = anonymous ? "" : "Bearer " + token;
            if (!request.uri().toString().startsWith("https://" + host + "/")
                    || !expected.equals(request.headers().firstValue("Authorization").orElse(""))) {
                throw new AssertionError("Wrong Zenodo destination or credential");
            }
            var uri = URI.create("http://127.0.0.1:" + port + request.uri().getRawPath()
                    + (request.uri().getRawQuery() == null ? "" : "?" + request.uri().getRawQuery()));
            var local = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
                    .method(request.method(), request.bodyPublisher().orElseThrow()).build();
            try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
                var result = http.send(local, HttpResponse.BodyHandlers.ofByteArray());
                return new ZenodoApi.Reply(result.statusCode(), result.body());
            }
        });
    }

    @ParameterizedTest
    @CsvSource({"SANDBOX, bucket", "PRODUCTION, bucket", "SANDBOX, self", "PRODUCTION, self"})
    void foreignDraftIdCannotEnterThisSitesJournalOrRecoveryResults(Site site, String link, @TempDir Path home)
            throws Exception {
        var other = site == Site.SANDBOX ? Site.PRODUCTION : Site.SANDBOX;
        var pdf = Files.write(home.resolve("paper.pdf"), PaperPdf.draft("Trees", "Two vertices."));
        var draft = JSON.createObjectNode().put("id", 123).put("owner", 55).put("submitted", false);
        draft.set("metadata", DepositMetadata.encode(METADATA));
        draft.putArray("files");
        String path = link.equals("bucket") ? "/api/files/abc" : ZenodoApi.DEPOSITS + "/123";
        draft.putObject("links").put(link, other.origin + path);
        var writes = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/", exchange -> {
            try (exchange) {
                String method = exchange.getRequestMethod();
                String resource = exchange.getRequestURI().getPath();
                if (!method.equals("GET")) writes.add(method + " " + resource);
                exchange.getRequestBody().readAllBytes();
                byte[] body = JSON.writeValueAsBytes(method.equals("GET") && resource.equals(ZenodoApi.DEPOSITS)
                        ? List.of(draft) : draft);
                exchange.sendResponseHeaders(method.equals("POST") ? 201 : 200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        try (var client = connect(port, site); var otherClient = connect(port, other)) {
            var plan = client.prepare("paper", "v1", pdf, METADATA);
            var otherPlan = otherClient.prepare("paper", "v1", pdf, METADATA);
            var folder = home.resolve("journal");
            var journal = new PublicationJournal(folder, "local", site, "paper", "v1", plan.sha256());
            var separate = new PublicationJournal(folder, "local", other, "paper", "v1", plan.sha256());
            var review = new Review(plan.sha256(), "human", "audit", true);
            assertThrows(IOException.class, () -> journal.publish(client, plan, review, Confirmation.PUBLIC_RELEASE));
            assertThrows(IOException.class, () -> separate.publish(client, plan, review, Confirmation.PUBLIC_RELEASE));
            assertThrows(IOException.class, () -> client.inspectDraft(otherPlan, 123));
            assertEquals(PublicationJournal.Recovery.CONFIRM_NEW, separate.recovery());
            assertTrue(otherClient.locateDrafts(otherPlan).contains("候选草稿编号 [123]"));
            assertTrue(otherClient.inspectDraft(otherPlan, 123).contains("尚无附件"));
            var reopened = new PublicationJournal(folder, "local", site, "paper", "v1", plan.sha256());
            assertAll(
                    () -> assertEquals(PublicationJournal.Recovery.LOCATE_DRAFT, reopened.recovery()),
                    () -> assertEquals(0, reopened.history().getLast().receipt().depositId()),
                    () -> assertFalse(client.locateDrafts(plan).contains("123")),
                    () -> assertThrows(IOException.class, () -> client.inspectDraft(plan, 123)),
                    () -> assertEquals(List.of("POST " + ZenodoApi.DEPOSITS), writes));
        } finally {
            server.stop(0);
        }
    }

    private static PublicationJournal journal(Path home, Plan plan) throws IOException {
        return new PublicationJournal(home.resolve("journal"), "local", Site.SANDBOX, "paper", "v1", plan.sha256());
    }

    private static void create(Path home, ZenodoClient client, Plan plan) throws IOException {
        journal(home, plan).publish(client, plan, new Review(plan.sha256(), "human", "audit", true),
                Confirmation.PUBLIC_RELEASE);
    }

    public static void main(String[] args) throws IOException {
        Path home = Path.of(args[0]);
        try (var client = connect(Integer.parseInt(args[1]))) {
            create(home, client, client.prepare("paper", "v1", home.resolve("paper.pdf"), METADATA));
        }
    }

    private static Process start(Path home, int port) throws Exception {
        var paths = new LinkedHashSet<String>();
        // The packaged PDFBox may resolve Commons Logging through jcl-over-slf4j.
        for (Class<?> type : List.of(ZenodoCreationRecoveryTest.class, ZenodoClient.class, PublicationJournal.class,
                ObjectMapper.class, JsonParser.class, JsonProperty.class, PDDocument.class, RandomAccessRead.class,
                FontBoxFont.class, LogFactory.class, LoggerFactory.class, Reload4jServiceProvider.class, Logger.class)) {
            paths.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        }
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + home, "-Duser.home=" + home, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", String.join(File.pathSeparator, paths),
                ZenodoCreationRecoveryTest.class.getName(),
                home.toString(), Integer.toString(port));
        for (var variable : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(variable, home.toString());
        return command.directory(home.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    private static void interruptAt(Path home, int port, CompletableFuture<?> reached, CountDownLatch release)
            throws Exception {
        var worker = start(home, port);
        worker.onExit().thenAccept(p -> reached.completeExceptionally(
                new IOException("Worker exited before the expected request: " + p.exitValue())));
        try {
            reached.get(25, TimeUnit.SECONDS);
            assertTrue(worker.isAlive());
        } finally {
            worker.destroyForcibly();
            release.countDown();
            assertTrue(worker.waitFor(10, TimeUnit.SECONDS));
        }
    }

    @Test void restartAfterServerAcceptedCreationCanOnlyLocateTheUnchangedDraft(@TempDir Path home) throws Exception {
        var pdf = Files.write(home.resolve("paper.pdf"), PaperPdf.draft("Trees", "Two vertices."));
        var accepted = new CompletableFuture<byte[]>();
        var release = new CountDownLatch(1);
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(ZenodoApi.DEPOSITS, exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                if (exchange.getRequestMethod().equals("POST")) {
                    var draft = (ObjectNode) JSON.readTree(exchange.getRequestBody());
                    draft.put("id", 123).put("owner", 55).put("submitted", false).putArray("files");
                    accepted.complete(JSON.writeValueAsBytes(List.of(draft)));
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return;
                }
                // Replace the reviewed local PDF while the second lookup is still in flight.
                if (requests.size() == 3) Files.write(pdf, PaperPdf.draft("Changed", "Three vertices."));
                var body = accepted.join();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            interruptAt(home, port, accepted, release);
            try (var client = connect(port)) {
                var plan = client.prepare("paper", "v1", pdf, METADATA);
                var history = journal(home, plan).history();
                assertEquals(1, history.size());
                assertEquals(Stage.CREATING, history.getFirst().receipt().stage());
                assertEquals(0, history.getFirst().receipt().depositId());
                assertThrows(IOException.class, () -> create(home, client, plan));
                assertTrue(client.locateDrafts(plan).contains("候选草稿编号 [123]"));
                var changed = assertThrows(IOException.class, () -> client.locateDrafts(plan));
                assertTrue(changed.getMessage().contains("PDF 已更改"));
                assertEquals(history, journal(home, plan).history());
            }
            String lookup = "GET /api/deposit/depositions?status=draft&size=100";
            assertEquals(List.of("POST /api/deposit/depositions", lookup, lookup), requests);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Stage.class, names = {"DRAFT", "UPLOADED"})
    void restartBeforeUploadAcknowledgementOrDuringVerificationCanOnlyInspectThePdf(Stage stage, @TempDir Path home)
            throws Exception {
        byte[] approved = PaperPdf.draft("Trees", "Two vertices.");
        var pdf = Files.write(home.resolve("paper.pdf"), approved);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(approved));
        String deposit = ZenodoApi.DEPOSITS + "/123";
        String file = "/api/files/123/main.pdf";
        String pauseAt = (stage == Stage.DRAFT ? "PUT " : "GET ") + file;
        var draft = JSON.createObjectNode().put("id", 123).put("owner", 55).put("submitted", false);
        draft.putObject("links").put("bucket", Site.SANDBOX.origin + "/api/files/123");
        var files = draft.putArray("files");
        var uploaded = new AtomicReference<byte[]>();
        var reached = new CompletableFuture<Void>();
        var release = new CountDownLatch(1);
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/", exchange -> {
            try (exchange) {
                String action = exchange.getRequestMethod() + " " + exchange.getRequestURI();
                requests.add(action);
                int status = 200;
                byte[] body;
                if (action.equals("POST " + ZenodoApi.DEPOSITS)) {
                    draft.set("metadata", JSON.readTree(exchange.getRequestBody()).get("metadata"));
                    status = 201;
                    body = JSON.writeValueAsBytes(draft);
                } else if (action.equals("GET " + deposit)) {
                    body = JSON.writeValueAsBytes(draft);
                } else if (action.equals("PUT " + file)) {
                    uploaded.set(exchange.getRequestBody().readAllBytes());
                    files.addObject().put("filename", "main.pdf").put("filesize", approved.length)
                            .put("checksum", "md5:" + checksum);
                    status = 201;
                    body = JSON.writeValueAsBytes(files.get(0));
                } else if (action.equals("GET " + file)) {
                    body = uploaded.get();
                } else if (action.equals("GET /api/records/123")) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                } else {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                if (action.equals(pauseAt) && reached.complete(null)) {
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    }
                    return;
                }
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            interruptAt(home, port, reached, release);
            assertArrayEquals(approved, uploaded.get());
            assertEquals(pauseAt, requests.getLast());
            int sent = requests.size();
            try (var client = connect(port)) {
                var plan = client.prepare("paper", "v1", pdf, METADATA);
                var original = journal(home, plan).history();
                var known = original.getLast().receipt();
                assertEquals(stage, known.stage());
                assertEquals(123, known.depositId());
                // The same account label, paper, edition and bytes on the other site have no upload in progress.
                var live = new PublicationJournal(home.resolve("journal"), "local", Site.PRODUCTION,
                        "paper", "v1", plan.sha256());
                assertEquals(PublicationJournal.Recovery.CONFIRM_NEW, live.recovery());
                try (var other = connect(port, Site.PRODUCTION)) {
                    var otherPlan = other.prepare("paper", "v1", pdf, METADATA);
                    assertThrows(IOException.class, () -> journal(home, plan).verifyPublic(other, otherPlan));
                    assertThrows(IOException.class, () -> live.verifyPublic(client, plan));
                }
                assertEquals(sent, requests.size());
                assertThrows(IOException.class, () -> create(home, client, plan));
                assertEquals(known, journal(home, plan).verifyPublic(client, plan));
                // A plausible filename, length and checksum alone must not confirm different bytes.
                byte[] changed = approved.clone();
                changed[10] ^= 1;
                uploaded.set(changed);
                assertThrows(IOException.class, () -> client.inspectDraft(plan, known.depositId()));
                uploaded.set(approved);
                assertTrue(client.inspectDraft(plan, known.depositId()).contains("唯一附件和主 PDF"));
                assertEquals(original, journal(home, plan).history());
            }
            assertEquals(List.of("POST " + ZenodoApi.DEPOSITS, "PUT " + file),
                    requests.stream().filter(r -> !r.startsWith("GET ")).toList());
            assertEquals(List.of("GET /api/records/123", "GET " + deposit, "GET " + file,
                    "GET " + deposit, "GET " + file, "GET " + deposit), requests.subList(sent, requests.size()));
        } finally {
            server.stop(0);
        }
    }
}
