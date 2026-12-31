package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.preprints.ResearchSupplement;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Two same-size archives of one edition. Only the initial author checks use synthetic evidence. */
@Timeout(120)
class ZenodoSupplementRecoveryDeskTest {
    private static final String CREATE = "POST /api/deposit/depositions";
    private static final String DRAFT = "GET /api/deposit/depositions/123";
    private static final String ZIP = "/api/files/123/research.zip";
    private static final String KEY = "synthetic-only";
    private final ZenodoVersionTest.Sandbox remote = new ZenodoVersionTest.Sandbox();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile byte[] staleDownload;
    private int port;
    @TempDir Path home;

    private ZenodoClient connect(Site site, char[] token) {
        assertEquals(SANDBOX, site);
        return new ZenodoClient(site, token, (request, limit) -> {
            String path = request.uri().getRawPath();
            assertEquals(SANDBOX.origin + path, request.uri().toString());
            assertEquals(path.startsWith("/api/records/") ? "" : "Bearer " + KEY,
                    request.headers().firstValue("Authorization").orElse(""));
            // Only the synthetic body, content type and response budget go to the loopback listener.
            var local = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(15)).header("X-Test-Limit", Integer.toString(limit))
                    .method(request.method(), request.bodyPublisher().orElseThrow());
            request.headers().firstValue("Content-Type").ifPresent(type -> local.header("Content-Type", type));
            try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
                var reply = http.send(local.build(), HttpResponse.BodyHandlers.ofByteArray());
                return new ZenodoApi.Reply(reply.statusCode(), reply.body());
            }
        });
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String action = exchange.getRequestMethod() + " " + path;
            requests.add(action);
            byte[] body = exchange.getRequestBody().readAllBytes();
            if (requests.size() == 1 && CREATE.equals(action)) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            // Keep the existing in-memory sandbox's checks on the actual bytes received over HTTP.
            var synthetic = HttpRequest.newBuilder(URI.create(SANDBOX.origin + path))
                    .method(exchange.getRequestMethod(), HttpRequest.BodyPublishers.ofByteArray(body));
            if (!path.startsWith("/api/records/")) synthetic.header("Authorization", "mock");
            var headers = exchange.getRequestHeaders();
            if (headers.containsKey("Content-Type")) synthetic.header("Content-Type", headers.getFirst("Content-Type"));
            var reply = remote.send(synthetic.build(), Integer.parseInt(headers.getFirst("X-Test-Limit")));
            if (action.equals("PUT " + ZIP)) {
                // The draft now has both files. Close before delivering the promised response body.
                exchange.sendResponseHeaders(201, 1);
                return;
            }
            byte[] stale = staleDownload;
            byte[] bytes = action.equals("GET " + ZIP) && stale != null ? stale : reply.body();
            exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length != 0) exchange.getResponseBody().write(bytes);
        }
    }

    private ResearchSession desktop(Path profile) throws ReflectiveOperationException {
        // Cross the two package-private constructor seams without enabling the default HTTPS client.
        var type = ResearchSession.class.getDeclaredField("zenodoCredentials").getType();
        var vault = type.getDeclaredConstructor(BiFunction.class);
        var room = ResearchSession.class.getDeclaredConstructor(Path.class, Path.class, boolean.class, Advisor.class, type);
        vault.setAccessible(true);
        room.setAccessible(true);
        BiFunction<Site, char[], ZenodoClient> factory = this::connect;
        return room.newInstance(home, profile, false, null, vault.newInstance(factory));
    }

    private static void click(ResearchSession room, String id) throws InterruptedException {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        while (!room.formOpen() && room.state().path("busy").asBoolean()) {
            Thread.sleep(10);
            room.tick();
        }
        // The worker may open the password panel after the last frame. Let the game thread
        // observe its new input scope before looking up buttons on the cached canvas.
        room.tick();
    }

    private static void open(ResearchSession room) throws InterruptedException {
        room.nativeEditor();
        for (String id : List.of("library", "book_0", "research_record", "preprint_open")) click(room, id);
        assertEquals(1, room.state().path("edition").asInt());
    }

    private String attempt(PublicationJournal journal, String id, PreprintDesk.Publication pub, ResearchSupplement zip)
            throws IOException {
        try (var client = connect(SANDBOX, KEY.toCharArray())) {
            var plan = client.prepare(id, "v1", pub.pdf(), pub.metadata()).withSupplement(zip.zip());
            var review = new ZenodoClient.Review(pub.sha256(), "synthetic", "checked", true);
            var history = journal.history();
            return assertThrows(IOException.class, () -> journal.publish(client, plan, review,
                    ZenodoClient.Confirmation.PUBLIC_RELEASE, history)).getMessage();
        }
    }

    @Test void reopeningTheDeskChecksOnlyTheSecondArchiveAfterItsUploadReplyIsLost() throws Exception {
        remote.pending = true;
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/", this::serve);
        server.start();
        port = server.getAddress().getPort();
        try {
            var profile = home.resolve("player");
            var book = new Notebook(home, profile);
            String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
            book.store().saveDraft(id, "Two vertices.", PaperPdf.draft("Trees", "Two vertices."));
            var form = PreprintDesk.template(book, id, 1, home, profile)
                    .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                    .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                    .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                    .replace("作者=", "作者=Test, Alice|Example Lab");
            try (var room = desktop(profile)) {
                open(room);
                click(room, "preprint_edit");
                room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
                room.chatText(form);
                click(room, "form_confirm");
                click(room, "zenodo_credentials");
                click(room, "secret_cancel");
                assertFalse(room.formOpen());
                assertTrue(requests.isEmpty(), "Saving a draft and cancelling setup must stay local");
            }
            var before = SubmissionHistory.readPreprints(home, book.collection(), id);
            assertEquals("DRAFT", before.entries().getLast().kind());
            var pub = PreprintDesk.publication(book, id, 1, profile);
            var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", pub.sha256());
            var csv = Files.writeString(home.resolve("trees.csv"), "n,m\n2,1\n");
            var first = ResearchSupplement.build(book, id, 1, List.of(csv));
            ProfileFiles.savePublicationZip(profile, first.sha256(), first.zip());
            assertTrue(attempt(journal, id, pub, first).contains("403"));
            assertEquals(Stage.CREATE_REJECTED, journal.history().getLast().receipt().stage());

            Files.writeString(csv, "n,m\n3,2\n");
            var second = ResearchSupplement.build(book, id, 1, List.of(csv));
            assertEquals(first.zip().length, second.zip().length);
            assertNotEquals(first.sha256(), second.sha256());
            ProfileFiles.savePublicationZip(profile, second.sha256(), second.zip());
            assertTrue(attempt(journal, id, pub, second).contains("通信失败"));
            var interrupted = journal.history();
            assertEquals(List.of(Stage.CREATING, Stage.CREATE_REJECTED, Stage.CREATING, Stage.DRAFT),
                    interrupted.stream().map(row -> row.receipt().stage()).toList());
            assertEquals(List.of(first.sha256(), first.sha256(), second.sha256(), second.sha256()),
                    interrupted.stream().map(PublicationJournal.Checkpoint::supplementSha256).toList());
            assertEquals(123, interrupted.getLast().receipt().depositId());
            assertEquals(second.sha256(), journal.supplementSha256());
            assertArrayEquals(second.zip(), remote.uploadedSupplement());
            assertEquals(List.of(CREATE, CREATE, DRAFT, "PUT /api/files/123/main.pdf", DRAFT, "PUT " + ZIP), requests);

            // Both cache entries still exist and the source file now contains the denied data again.
            // The first recovery also receives that older archive under the newer checksum.
            Files.writeString(csv, "n,m\n2,1\n");
            for (boolean stale : List.of(true, false)) {
                staleDownload = stale ? first.zip() : null;
                int sent = requests.size();
                try (var room = desktop(profile)) {
                    open(room);
                    click(room, "zenodo_credentials");
                    room.chatText(KEY);
                    click(room, "secret_save");
                    click(room, "zenodo_publish");
                    assertEquals(sent, requests.size());
                    room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
                    room.chatText("仅查询沙盒 " + pub.sha256().substring(0, 12));
                    click(room, "form_confirm");
                }
                var reads = List.of("GET /api/records/123", DRAFT, "GET /api/files/123/main.pdf", "GET " + ZIP, DRAFT);
                assertEquals(stale ? reads.subList(0, 4) : reads, requests.subList(sent, requests.size()));
                assertEquals(interrupted, journal.history());
                var after = SubmissionHistory.readPreprints(home, book.collection(), id);
                assertEquals(before.entries(), after.entries().subList(0, before.size()));
                var added = after.entries().subList(before.size(), after.size());
                assertEquals(List.of("PUBLISH", "RESULT"), added.stream().map(SubmissionHistory.Entry::kind).toList());
                assertTrue(added.getFirst().text().contains("只读核对"));
                String result = added.getLast().text();
                assertEquals(stale, result.contains("未完成"), result);
                assertTrue(result.contains("已有草稿"), result);
                assertEquals(stale, result.contains("附件校验结果与本次预览不符。"), result);
                assertFalse(result.contains("缺少 research.zip") || result.contains("尚无附件"));
                assertFalse(result.contains("草稿中的 research.zip 与预览不符") || result.contains(ZIP)
                        || result.contains("://") || result.contains(home.toString()));
                assertFalse(result.contains("DOI") || result.contains(KEY));
                before = after;
            }
        } finally {
            server.stop(0);
        }
    }
}
