package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

class ZenodoReadbackConsistencyTest {
    private static final Metadata METADATA = new Metadata("Trees", "Leaves", "Editing only.",
            List.of(new Author("Example, A", "", "")), List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");
    @TempDir Path home;
    private Path pdf;
    private byte[] bytes;
    private ObjectNode record;

    @BeforeEach void prepareRecord() throws Exception {
        bytes = PaperPdf.draft("Trees", "Leaves");
        pdf = Files.write(home.resolve("draft.pdf"), bytes);
        record = JSON.createObjectNode().put("id", 124).put("owner", 8).put("submitted", true)
                .put("conceptrecid", 122).put("doi", "10.5072/zenodo.124");
        record.set("metadata", DepositMetadata.encode(METADATA));
        record.putArray("files").addObject().put("key", "main.pdf").put("size", bytes.length)
                .put("checksum", "md5:" + HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes)));
    }

    @Test void anonymousRecordCannotContradictTheApprovedMetadataTitle() throws IOException {
        var reads = new ArrayList<String>();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            assertEquals("GET", request.method());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            String path = request.uri().getPath();
            reads.add(path);
            return new ZenodoApi.Reply(200, path.endsWith("/content") ? bytes : JSON.writeValueAsBytes(record));
        })) {
            var plan = client.prepare("paper", "v2", pdf, METADATA);
            record.put("title", "private-other-title");
            var error = assertThrows(IOException.class, () -> client.verifyPublic(plan, 124));
            assertFalse(error.getMessage().contains("private-other-title"));
            assertEquals(List.of("/api/records/124"), reads);
            record.put("title", METADATA.title());
            assertEquals(Stage.VERIFIED, client.verifyPublic(plan, 124).stage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"subjects", "communities", "size", "checksum", "submitted"})
    void newVersionCannotOverwriteConflictingInheritedFields(String changed) throws IOException {
        var parent = record.deepCopy().put("id", 123).put("doi", "10.5072/zenodo.123");
        parent.putObject("links").put("bucket", Site.SANDBOX.origin + "/api/files/old");
        var result = parent.deepCopy();
        result.withObject("/links").put("latest_draft", Site.SANDBOX.origin + ZenodoApi.DEPOSITS + "/124");
        record.remove("doi");
        record.put("submitted", false).putObject("links").put("bucket", Site.SANDBOX.origin + "/api/files/new");
        var file = (ObjectNode) record.at("/files/0");
        switch (changed) {
            case "submitted" -> result.put("submitted", false);
            case "size" -> file.put("size", bytes.length + 1);
            case "checksum" -> file.put("checksum", "md5:" + "0".repeat(32));
            default -> record.withObject("/metadata").putArray(changed).add("private-edit");
        }
        var writes = new ArrayList<String>();
        try (var client = new ZenodoClient(Site.SANDBOX, "mock".toCharArray(), (request, limit) -> {
            String path = request.uri().getPath();
            if (!request.method().equals("GET")) writes.add(request.method() + " " + path);
            if (path.endsWith("/main.pdf")) return new ZenodoApi.Reply(200, bytes);
            if (path.endsWith("/newversion")) return new ZenodoApi.Reply(201, JSON.writeValueAsBytes(result));
            return new ZenodoApi.Reply(200, JSON.writeValueAsBytes(path.endsWith("/123") ? parent : record));
        })) {
            var old = client.prepare("paper", "v1", pdf, METADATA);
            var prior = new Receipt(Site.SANDBOX, "paper", "v1", old.sha256(), Stage.VERIFIED,
                    123, "10.5072/zenodo.123", "10.5072/zenodo.122");
            var plan = client.prepare("paper", "v2", pdf, METADATA, prior, () -> {});
            assertThrows(IOException.class, () -> client.publish(plan, new Review(plan.sha256(), "work", "audit", true),
                    Confirmation.PUBLIC_RELEASE, ignored -> {}));
            assertEquals(List.of("POST /api/deposit/depositions/123/actions/newversion"), writes);
        }
    }
}
