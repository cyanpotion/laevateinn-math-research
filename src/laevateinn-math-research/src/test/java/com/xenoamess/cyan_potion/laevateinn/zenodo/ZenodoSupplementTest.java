package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.*;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.plan;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.publish;
import static org.junit.jupiter.api.Assertions.*;

class ZenodoSupplementTest {
    private final Sandbox server = new Sandbox();
    @TempDir Path home;

    private static byte[] zip(int revision) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new ZipOutputStream(bytes)) {
            var entry = new ZipEntry("data.txt");
            entry.setTime(1_000_000_000_000L);
            stream.putNextEntry(entry);
            stream.write(revision);
        }
        return bytes.toByteArray();
    }

    private ZenodoClient session() {
        return server.apply(Site.SANDBOX, "mock".toCharArray());
    }

    private Plan reopen(ZenodoClient client) throws IOException {
        return client.prepare("paper", "v1", home.resolve("v1.pdf"), ZenodoVersionTest.metadata("v1"))
                .withSupplement(zip(1));
    }

    private List<String> writes() {
        return server.requests.stream().filter(s -> !s.startsWith("GET ")).toList();
    }

    @Test void previewFreezesExactArchiveAndBindsTheDepositToBothFiles() throws Exception {
        byte[] archive = zip(1);
        byte[] original = archive.clone();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            if (request.method().equals("PUT") && request.uri().getPath().endsWith("/research.zip"))
                assertArrayEquals(original, Sandbox.body(request));
            var reply = server.send(request, limit);
            if (request.uri().getPath().equals("/api/records/123")) {
                var record = (ObjectNode) JSON.readTree(reply.body());
                var files = record.withArray("files");
                files.add(files.remove(0));
                return new ZenodoApi.Reply(200, JSON.writeValueAsBytes(record));
            }
            return reply;
        })) {
            var pdf = plan(client, home, null);
            assertThrows(IOException.class, () -> pdf.withSupplement(null));
            assertThrows(IOException.class, () -> pdf.withSupplement(new byte[0]));
            assertThrows(IOException.class, () -> pdf.withPreviousSupplement("0".repeat(64)));
            var both = pdf.withSupplement(archive).withPreviousSupplement("");
            archive[0] ^= 1;
            assertTrue(server.requests.isEmpty());
            assertEquals("", pdf.supplementSha256());
            assertEquals(pdf.sha256(), both.sha256());
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original)),
                    both.supplementSha256());
            assertEquals(Stage.VERIFIED, publish(client, both).stage());
            assertEquals(List.of("POST /api/deposit/depositions", "PUT /api/files/123/main.pdf",
                    "PUT /api/files/123/research.zip", "POST /api/deposit/depositions/123/actions/publish"), writes());
            assertTrue(server.requests.contains("GET /api/files/123/research.zip"));
            assertTrue(server.requests.contains("GET /api/records/123/files/research.zip/content"));
            server.requests.clear();
            assertThrows(IOException.class, () -> client.verifyPublic(pdf, 123));
            assertThrows(IOException.class, () -> client.verifyPublic(both.withSupplement(zip(2)), 123));
            assertTrue(server.requests.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void eitherLostUploadReplyCanOnlyLeadToReadOnlyDraftInspection(boolean second) throws Exception {
        server.uploadLost = !second;
        server.supplementLost = second;
        var progress = new ArrayList<Stage>();
        try (var client = session()) {
            var both = plan(client, home, null).withSupplement(zip(1));
            assertThrows(IOException.class, () -> client.publish(both, new Review(both.sha256(), "human", "audit", true),
                    Confirmation.PUBLIC_RELEASE, row -> progress.add(row.stage())));
            assertEquals(List.of(Stage.CREATING, Stage.DRAFT), progress);
            assertThrows(IOException.class, () -> publish(client, both));
            assertEquals(second ? 3 : 2, writes().size());
            assertFalse(writes().stream().anyMatch(s -> s.endsWith("/publish")));
        }
        server.requests.clear();
        try (var restarted = session()) {
            var both = reopen(restarted);
            String candidates = restarted.locateDrafts(both);
            assertTrue(candidates.contains("[123]"));
            assertEquals(!second, candidates.contains("缺少 research.zip"));
            String message = restarted.inspectDraft(both, 123);
            assertTrue(message.contains(second ? "主 PDF 和 research.zip" : "缺少 research.zip"));
            assertEquals(second, server.requests.contains("GET /api/files/123/research.zip"));
            assertThrows(IOException.class, () -> publish(restarted, both));
            assertTrue(writes().isEmpty());
        }
    }

    @Test void lostPublishReplyRequiresAnonymousReadbackOfBothOriginalFiles() throws IOException {
        server.lost = true;
        try (var client = session()) {
            var both = plan(client, home, null).withSupplement(zip(1));
            assertThrows(IOException.class, () -> publish(client, both));
            assertEquals(1, writes().stream().filter(s -> s.endsWith("/publish")).count());
        }
        server.requests.clear();
        try (var changed = session()) {
            var other = reopen(changed).withSupplement(zip(2));
            assertThrows(IOException.class, () -> changed.verifyPublic(other, 123));
        }
        try (var restarted = session()) {
            var original = reopen(restarted);
            assertEquals(Stage.VERIFIED, restarted.verifyPublic(original, 123).stage());
            assertThrows(IOException.class, () -> publish(restarted, original));
            assertTrue(server.requests.stream().allMatch(s -> s.startsWith("GET /api/records/123")));
            assertTrue(server.requests.contains("GET /api/records/123/files/main.pdf/content"));
            assertTrue(server.requests.contains("GET /api/records/123/files/research.zip/content"));
        }
    }

    @Test void unplannedAttachmentAfterMainUploadBlocksSupplementAndPublication() throws IOException {
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            var reply = server.send(request, limit);
            if (request.uri().getPath().equals("/api/deposit/depositions/123")
                    && server.requests.contains("PUT /api/files/123/main.pdf")) {
                var row = (ObjectNode) JSON.readTree(reply.body());
                row.withArray("files").addObject().put("filename", "research.zip");
                return new ZenodoApi.Reply(200, JSON.writeValueAsBytes(row));
            }
            return reply;
        })) {
            var both = plan(client, home, null).withSupplement(zip(1));
            assertThrows(IOException.class, () -> publish(client, both));
            assertEquals(List.of("POST /api/deposit/depositions", "PUT /api/files/123/main.pdf"), writes());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "duplicate", "extra", "alias", "size", "checksum", "bytes"})
    void corruptFileSetBlocksPublicationAndAnonymousVerification(String change) throws Exception {
        for (boolean published : List.of(false, true)) {
            var api = new Sandbox();
            try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
                var reply = api.send(request, limit);
                String path = request.uri().getPath();
                if (!request.method().equals("GET") || !api.requests.contains("PUT /api/files/123/research.zip"))
                    return reply;
                if (change.equals("bytes")) {
                    if (path.equals(published ? "/api/records/123/files/research.zip/content"
                            : "/api/files/123/research.zip")) reply.body()[0] ^= 1;
                    return reply;
                }
                if (!path.equals(published ? "/api/records/123" : "/api/deposit/depositions/123")) return reply;
                var row = (ObjectNode) JSON.readTree(reply.body());
                var files = row.withArray("files");
                var supplement = (ObjectNode) files.get(1);
                switch (change) {
                    case "missing" -> files.remove(1);
                    case "duplicate" -> files.set(0, supplement);
                    case "extra" -> files.addObject().put("key", "other.txt");
                    case "alias" -> supplement.put("filename", "other.zip");
                    case "size" -> supplement.put("filesize", 1);
                    case "checksum" -> supplement.put("checksum", "md5:" + "0".repeat(32));
                    default -> fail();
                }
                return new ZenodoApi.Reply(200, JSON.writeValueAsBytes(row));
            })) {
                var both = plan(client, home, null).withSupplement(zip(1));
                var progress = new ArrayList<Stage>();
                assertThrows(IOException.class, () -> client.publish(both,
                        new Review(both.sha256(), "human", "audit", true), Confirmation.PUBLIC_RELEASE,
                        row -> progress.add(row.stage())));
                assertEquals(published ? Stage.PENDING : Stage.UPLOADED, progress.getLast());
                assertEquals(published, api.requests.stream().anyMatch(s -> s.endsWith("/publish")));
                api.requests.clear();
                assertThrows(IOException.class, () -> publish(client, both));
                assertTrue(api.requests.isEmpty());
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aNewVersionCanAddOrReplaceTheReviewedSupplement(boolean previousZip) throws IOException {
        try (var client = session()) {
            var old = plan(client, home, null);
            if (previousZip) old = old.withSupplement(zip(1));
            var first = publish(client, old);
            server.requests.clear();
            var next = plan(client, home, first).withPreviousSupplement(old.supplementSha256()).withSupplement(zip(2));
            var receipt = publish(client, next);
            assertEquals(Stage.VERIFIED, receipt.stage());
            assertEquals(first.conceptDoi(), receipt.conceptDoi());
            assertEquals(List.of("POST /api/deposit/depositions/123/actions/newversion",
                    "PUT /api/deposit/depositions/124", "PUT /api/files/124/main.pdf",
                    "PUT /api/files/124/research.zip", "POST /api/deposit/depositions/124/actions/publish"), writes());
        }
    }

    @Test void anUnreviewedOrOmittedParentSupplementCannotBeSilentlyRetainedOrDeleted() throws IOException {
        try (var client = session()) {
            var initial = plan(client, home, null).withSupplement(zip(1));
            var first = publish(client, initial);
            server.requests.clear();
            var next = plan(client, home, first);
            assertThrows(IOException.class, () -> next.withPreviousSupplement("invalid"));
            assertThrows(IOException.class, () -> publish(client, next.withPreviousSupplement(initial.supplementSha256())));
            assertThrows(IOException.class, () -> publish(client, next.withSupplement(zip(2))));
            assertTrue(writes().isEmpty());
            var wrong = next.withPreviousSupplement("0".repeat(64)).withSupplement(zip(2));
            assertThrows(IOException.class, () -> publish(client, wrong));
            assertEquals(List.of("POST /api/deposit/depositions/123/actions/newversion"), writes());
        }
    }

    @Test void aChangeInTheInheritedArchiveDuringThePdfTransferStopsReplacement() throws IOException {
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            var reply = server.send(request, limit);
            if (request.method().equals("GET") && request.uri().getPath().equals("/api/files/124/research.zip")
                    && server.requests.contains("PUT /api/files/124/main.pdf")) reply.body()[0] ^= 1;
            return reply;
        })) {
            var initial = plan(client, home, null).withSupplement(zip(1));
            var first = publish(client, initial);
            server.requests.clear();
            var next = plan(client, home, first).withSupplement(zip(2))
                    .withPreviousSupplement(initial.supplementSha256());
            assertThrows(IOException.class, () -> publish(client, next));
            assertEquals(List.of("POST /api/deposit/depositions/123/actions/newversion",
                    "PUT /api/deposit/depositions/124", "PUT /api/files/124/main.pdf"), writes());
        }
    }
}
