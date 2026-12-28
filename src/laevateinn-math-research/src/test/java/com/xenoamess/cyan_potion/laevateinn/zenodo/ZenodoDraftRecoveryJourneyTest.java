package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.*;
import static org.junit.jupiter.api.Assertions.*;

/** Reopen the same interrupted upload through private draft inspection and later anonymous DOI lookup. */
class ZenodoDraftRecoveryJourneyTest {
    @TempDir Path home;

    private PublicationJournal reopen(String digest) throws IOException {
        return new PublicationJournal(home.resolve("journal"), "local", Site.SANDBOX, "paper", "v1", digest);
    }

    @Test void onlyAPublishedRecordWithTheSingleOriginalPdfCanResolveAnInterruptedUpload() throws Exception {
        var metadata = new Metadata("Trees", "Two vertices.", "Editing only.",
                List.of(new Author("Test, Alice", "", "")), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");
        byte[] bytes = PaperPdf.draft("Trees", "Two vertices.");
        var pdf = Files.write(home.resolve("archive.pdf"), bytes);
        var server = new ZenodoVersionTest.Sandbox();
        server.uploadLost = true;
        server.pending = true;
        String digest;
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var plan = client.prepare("paper", "v1", pdf, metadata);
            digest = plan.sha256();
            var journal = reopen(digest);
            assertThrows(IOException.class, () -> journal.publish(client, plan,
                    new Review(digest, "human", "audit", true), Confirmation.PUBLIC_RELEASE));
        }
        var interrupted = reopen(digest).history();
        var draft = interrupted.getLast().receipt();
        assertEquals(Stage.DRAFT, draft.stage());
        assertEquals(123, draft.depositId());
        assertTrue(draft.doi().isEmpty());
        try (var client = server.apply(Site.SANDBOX, "mock".toCharArray())) {
            var plan = client.prepare("paper", "v1", pdf, metadata);
            assertEquals(draft, reopen(digest).verifyPublic(client, plan));
            assertTrue(client.inspectDraft(plan, draft.depositId()).contains("唯一附件和主 PDF"));
        }
        assertEquals(interrupted, reopen(digest).history());
        assertEquals(List.of("POST /api/deposit/depositions", "PUT /api/files/123/main.pdf"),
                server.requests.stream().filter(r -> !r.startsWith("GET ")).toList());

        // The owner handles publication off-client. Only the anonymous record is visible from here on.
        String recordPath = "/api/records/123";
        String download = recordPath + "/files/main.pdf/content";
        String doi = "10.5072/zenodo.123";
        var record = JSON.createObjectNode().put("id", 123).put("submitted", false).put("doi", doi)
                .put("conceptrecid", 122).put("conceptdoi", "10.5072/zenodo.122");
        var fields = DepositMetadata.encode(metadata);
        fields.putObject("prereserve_doi").put("recid", 123).put("doi", doi);
        record.set("metadata", fields);
        var files = record.putArray("files");
        files.addObject().put("key", "main.pdf").put("size", bytes.length)
                .put("checksum", "md5:" + HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes)));
        var reads = new ArrayList<String>();
        ZenodoApi.Transport anonymous = (request, limit) -> {
            assertEquals("GET", request.method());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            assertEquals("sandbox.zenodo.org", request.uri().getHost());
            String path = request.uri().getPath();
            reads.add(path);
            if (path.equals(download)) return new ZenodoApi.Reply(200, bytes);
            assertEquals(recordPath, path);
            return new ZenodoApi.Reply(200, JSON.writeValueAsBytes(record));
        };
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), anonymous)) {
            var plan = client.prepare("paper", "v1", pdf, metadata);
            assertEquals(draft, reopen(digest).verifyPublic(client, plan));
            record.put("submitted", true);
            files.addObject().put("key", "private-notes.txt");
            var failure = assertThrows(IOException.class, () -> reopen(digest).verifyPublic(client, plan));
            assertFalse(failure.getMessage().contains("private-notes"));
            assertEquals(interrupted, reopen(digest).history());
        }
        files.remove(1);
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), anonymous)) {
            var verified = reopen(digest).verifyPublic(client, client.prepare("paper", "v1", pdf, metadata));
            assertEquals(Stage.VERIFIED, verified.stage());
            assertEquals(doi, verified.doi());
            assertEquals("10.5072/zenodo.122", verified.conceptDoi());
            assertEquals(verified, reopen(digest).history().getLast().receipt());
        }
        assertEquals(List.of(recordPath, recordPath, recordPath, download), reads);
    }
}
