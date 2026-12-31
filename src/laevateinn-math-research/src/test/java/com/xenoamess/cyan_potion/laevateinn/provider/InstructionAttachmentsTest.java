package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class InstructionAttachmentsTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String READ = "read_research_attachment";
    private final UUID group = UUID.randomUUID();
    private final Map<UUID, List<ChatDocument>> groups = new HashMap<>();
    private final ResearchTools writer = new ResearchTools(List.of(new ResearchTools.Definition("run_shell",
            "Test workspace", JSON.createObjectNode().put("type", "object"))), (name, _) -> name, true, true);

    private ResearchTools attachments() {
        return writer.withInstructionFiles(id -> groups.getOrDefault(id, List.of()), () -> true);
    }

    private ObjectNode read(int document, String format, int... pages) {
        var args = JSON.createObjectNode().put("group", group.toString()).put("document", document)
                .put("format", format).putNull("cursor");
        var numbers = args.putArray("pages");
        for (int page : pages) numbers.add(page);
        return args;
    }

    @Test void liveGroupsExposeOnlyTheRequestedContentsAndRecheckNewReads() throws Exception {
        var tools = attachments();
        var definition = tools.definitions().getLast();
        assertEquals(READ, definition.name());
        var schema = definition.inputSchema();
        assertEquals(JSON.valueToTree(List.of("group", "document", "pages", "format", "cursor")), schema.get("required"));
        assertFalse(schema.path("additionalProperties").asBoolean(true));
        assertFalse(schema.toString().contains(group.toString()));
        var query = read(0, "auto");
        assertTrue(tools.invoke("before", READ, query).text().contains("无法读取"));
        var bytes = new ByteArrayOutputStream();
        try (var pdf = new PDDocument()) {
            pdf.addPage(new PDPage());
            pdf.addPage(new PDPage());
            pdf.save(bytes);
        }
        var book = ChatDocument.pdf("local/folder/scans.pdf", bytes.toByteArray(), 2);
        groups.put(group, List.of(ChatDocument.text("local/notes", "private note"), book));
        var listed = tools.invoke("list", READ, query);
        assertTrue(listed.images().isEmpty());
        assertEquals(JSON.readTree("""
                [{"document":1,"title":"notes","type":"TEXT","pages":1,"currentPage":1},
                 {"document":2,"title":"scans.pdf","type":"PDF","pages":2,"currentPage":2}]
                """), JSON.readTree(listed.text()));
        var text = tools.invoke("one", READ, read(1, "auto", 1));
        assertEquals("private note", JSON.readTree(text.text()).at("/0/text").textValue());
        var detail = tools.invoke("two", READ, read(2, "image", 2));
        assertEquals(List.of(book.image(2)), detail.images());
        assertEquals(2, JSON.readTree(detail.text()).at("/0/page").intValue());
        var overview = tools.invoke("overview", READ, read(2, "overview", 2, 1));
        assertEquals(1, overview.images().size());
        assertEquals(JSON.readTree("[2,1]"), JSON.readTree(overview.text()).at("/0/pages"));
        groups.clear();
        assertTrue(tools.invoke("after", READ, read(2, "image", 2)).images().isEmpty());
    }

    @Test void onlyWritersCanGrantAttachmentsAndAllViewsShareCallIdsAndRetainTheirPermissions() throws Exception {
        var doc = ChatDocument.text("notes", "material");
        groups.put(group, List.of(doc));
        var docs = Map.of("claims.json", "[]");
        var updates = new PublicationUpdates((_, _) -> fail(), () -> true);
        for (var grant : List.of(ResearchTools.reviewEvidence(docs, () -> true),
                ResearchTools.citationReview(updates, () -> true), new ChatMaterials(List.of(doc), () -> {}).tools())) {
            assertThrows(IllegalStateException.class, () -> grant.withInstructionFiles(groups::get, () -> true));
            assertFalse(grant.supportsImages(READ));
            assertThrows(IOException.class, () -> grant.invoke("denied", READ, read(1, "text", 1)));
        }
        var original = attachments();
        var forged = new ResearchTools(original.definitions(), (_, _) -> "text");
        assertFalse(forged.supportsImages(READ));
        assertThrows(IllegalArgumentException.class, () -> original.withInstructionFiles(groups::get, () -> true));
        var before = original.withEvidence(docs, () -> true).withPublicationUpdates(updates);
        var after = writer.withPublicationUpdates(updates).withEvidence(docs, () -> true)
                .withInstructionFiles(groups::get, () -> true);
        int counter = 0;
        for (var combined : List.of(before, after)) {
            String id = "id" + counter++;
            assertFalse(combined.chatAttachments());
            assertFalse(combined.readOnlyReview());
            assertTrue(combined.supportsImages(READ));
            assertFalse(combined.supportsImages("run_shell"));
            assertTrue(combined.proofInventory() && combined.proofSubmission());
            var args = read(1, "text", 1);
            assertThrows(IOException.class, () -> combined.call("plain" + id, READ, args));
            assertTrue(combined.invoke(id, READ, args).text().contains("material"));
            assertThrows(IOException.class, () -> writer.call(id, "run_shell", args));
            assertEquals("run_shell", combined.call(id + "shell", "run_shell", args));
            assertThrows(IOException.class, () -> original.invoke(id + "shell", READ, args));
            assertEquals("[]", combined.call(id + "ev", "read_evidence", JSON.createObjectNode().put("path", "claims.json")));
            assertFalse(combined.call(id + "pub", "publication_updates", JSON.createObjectNode()).isBlank());
        }
    }

    @Test void pageAndDirectoryContinuationsBelongToOneGrantGroupAndSnapshot() throws Exception {
        String source = "草稿𝔸\"".repeat(14000);
        var docs = List.of(ChatDocument.text(source, source));
        var peer = UUID.randomUUID();
        groups.put(group, docs);
        groups.put(peer, docs);
        for (int document : List.of(0, 1)) {
            var tools = attachments();
            var field = document == 0 ? "title" : "text";
            var query = document == 0 ? read(0, "auto") : read(1, "text", 1);
            StringBuilder actual = new StringBuilder();
            int index = 0;
            while (true) {
                var response = tools.invoke(document + "-part-" + index++, READ, query);
                assertTrue(response.text().getBytes(UTF_8).length <= CodexToolBudget.TEXT_BYTES);
                var entries = JSON.readTree(response.text());
                actual.append(entries.get(0).required(field).textValue());
                if (index > 1)
                    assertTrue(tools.invoke(UUID.randomUUID().toString(), READ, query).text().contains("无效"));
                if (!entries.at("/0/partial").asBoolean()) break;
                query = (ObjectNode) entries.at("/1/next");
                assertEquals(group.toString(), query.get("group").textValue());
                assertTrue(query.get("pages").isEmpty());
                if (index == 1) {
                    String id = document + "-";
                    assertTrue(attachments().invoke(id + "grant", READ, query).text().contains("无效"));
                    var other = query.deepCopy().put("group", peer.toString());
                    assertTrue(tools.invoke(id + "group", READ, other).text().contains("无效"));
                    groups.put(group, List.of(ChatDocument.text(source, "different")));
                    assertTrue(tools.invoke(id + "changed", READ, query).text().contains("无效"));
                    groups.put(group, docs);
                }
            }
            assertTrue(index > 1);
            assertEquals(source, actual.toString());
        }
    }

    @Test void malformedInputAndLoaderErrorsNeverExposeLocalData() throws Exception {
        var tools = writer.withInstructionFiles(_ -> fail(), () -> true);
        var missing = read(1, "text", 1);
        missing.remove("cursor");
        for (var invalid : List.of(missing, read(1, "text", 1).put("group", "1-1-1-1-1"),
                read(1, "text", 1).put("group", "../private"), read(1, "text", 1).put("path", "private"),
                read(1, "text", 1).put("document", 4294967296L))) {
            var result = tools.invoke(UUID.randomUUID().toString(), READ, invalid);
            assertTrue(result.images().isEmpty());
            assertFalse(result.text().contains("private"));
        }
        var failed = writer.withInstructionFiles(_ -> { throw new IOException("private path"); }, () -> true);
        assertFalse(failed.invoke("missing", READ, read(0, "auto")).text().contains("private"));
    }

    @Test void authorizationFailureBeforeDuringOrAfterAPageReadCannotReturnOrReplayIt() throws Exception {
        var calls = new AtomicInteger();
        var args = read(1, "auto", 1);
        var off = writer.withInstructionFiles(_ -> fail(), () -> { throw new IllegalStateException("private"); });
        assertFalse(assertThrows(CancellationException.class, () -> off.invoke("before", READ, args))
                .getMessage().contains("private"));
        var allowed = new AtomicBoolean(true);
        var during = writer.withInstructionFiles(_ -> {
            calls.incrementAndGet();
            allowed.set(false);
            return List.of(ChatDocument.text("notes", "material"));
        }, allowed::get);
        assertThrows(CancellationException.class, () -> during.invoke("during", READ, args));
        allowed.set(true);
        assertThrows(IOException.class, () -> during.invoke("during", READ, args));
        assertEquals(1, calls.get());
        var checks = new AtomicInteger();
        var after = writer.withInstructionFiles(_ -> List.of(ChatDocument.text("notes", "material")),
                () -> checks.incrementAndGet() < 5);
        assertThrows(CancellationException.class, () -> after.invoke("after", READ, args));
    }
}
