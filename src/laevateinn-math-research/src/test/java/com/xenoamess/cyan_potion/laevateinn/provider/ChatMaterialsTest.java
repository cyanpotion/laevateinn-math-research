package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class ChatMaterialsTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String READ = "read_attachment";

    private static ObjectNode request(int document, String format, int... pages) {
        var args = JSON.createObjectNode().put("document", document).put("format", format);
        var numbers = args.putArray("pages");
        for (int page : pages) numbers.add(page);
        return args;
    }

    private static ChatDocument mixedBook() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var pdf = new PDDocument()) {
            var text = new PDPage(new PDRectangle(200, 80));
            pdf.addPage(text);
            try (var stream = new PDPageContentStream(pdf, text)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(10, 40);
                stream.showText("Lemma on page one");
                stream.endText();
            }
            var scan = new PDPage(new PDRectangle(200, 80));
            pdf.addPage(scan);
            try (var stream = new PDPageContentStream(pdf, scan)) {
                var pixels = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
                pixels.setRGB(1, 0, Color.RED.getRGB());
                stream.drawImage(LosslessFactory.createFromImage(pdf, pixels), 0, 0, 200, 80);
            }
            pdf.save(bytes);
        }
        return ChatDocument.pdf("shelf/book.pdf", bytes.toByteArray(), 2);
    }

    @Test void activityReportsEachRequestPageAndFailureWithoutPrivateContent() throws Exception {
        var events = new java.util.ArrayList<String>();
        var listener = new com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity() {
            @Override public void accept(String text) { fail(); }
            @Override public void activity(Phase phase) {}
            @Override public void chatActivity(String action, String detail) { events.add(action + " " + detail); }
            @Override public void attachmentPage(int document, int page, int total, boolean image) {
                events.add("page " + page);
            }
        };
        var materials = new ChatMaterials(List.of(mixedBook()), () -> {}, listener);
        materials.read(request(1, "overview", 1, 2));
        materials.read(request(1, "text", 1, 2));
        materials.read(request(1, "image", 2));
        materials.read(request(1, "private_argument", 2));
        assertEquals(11, events.size());
        assertTrue(events.get(0).contains("缩略索引") && events.get(0).contains("[1, 2]"));
        assertEquals(List.of("page 1", "page 2"), events.subList(1, 3));
        assertTrue(events.get(3).contains("仅缩略图 1-2"));
        assertTrue(events.get(4).contains("提取文字"));
        assertTrue(events.get(6).contains("第 2 页") && events.get(6).contains("无可提取文字"));
        assertTrue(events.get(7).contains("文字或页图 1") && events.get(7).contains("仅缩略图 2"));
        assertTrue(events.get(8).contains("完整页图"));
        assertTrue(events.get(10).startsWith("读取提示"));
        assertFalse(events.toString().matches("(?s).*(Lemma|shelf|book|private_argument).*"));
    }

    @Test void manifestAndToolIndexImagesSeparatelyAndAutoFallsBackOnlyForScannedPages() throws Exception {
        var book = mixedBook();
        var materials = new ChatMaterials(List.of(ChatDocument.text("notes", "提示"), book), () -> {});
        String prompt = materials.prompt("请核对两页");
        var manifest = JSON.readTree(prompt.lines().filter(line -> line.startsWith("[{")).findFirst().orElseThrow());
        assertEquals(2, manifest.size());
        assertEquals("提示", manifest.at("/0/text").textValue());
        assertFalse(manifest.get(0).has("image"));
        assertEquals(2, manifest.at("/1/document").intValue());
        assertEquals(2, manifest.at("/1/pages").intValue());
        assertEquals(2, manifest.at("/1/currentPage").intValue());
        assertEquals(1, manifest.at("/1/image").intValue());
        assertFalse(prompt.contains("Lemma on page one") || prompt.contains("shelf/"));
        assertEquals(List.of(book.image(2)), materials.images());
        var indexed = materials.prompt("Locate the lemma");
        var hints = JSON.readTree(indexed.lines().filter(line -> line.startsWith("[{")).findFirst().orElseThrow())
                .at("/1/pageIndex");
        assertEquals("2", hints.get("noTextPages").asText());
        assertEquals("1", hints.get("relevantPages").asText());
        assertEquals(JSON.readTree("[1,2]"), hints.get("suggestedOverview"));
        assertFalse(indexed.contains("Lemma on page one"));

        var tools = materials.tools();
        var mixed = tools.invoke("mixed", READ, request(2, "auto", 2, 1, 2));
        var entries = JSON.readTree(mixed.text());
        assertEquals(2, entries.size());
        assertEquals(JSON.readTree("""
                {"document":2,"page":2,"image":1}
                """), entries.get(0));
        assertEquals(1, entries.at("/1/page").intValue());
        assertEquals("Lemma on page one", entries.at("/1/text").textValue().strip());
        assertFalse(entries.get(1).has("image"));
        assertEquals(List.of(book.autoImage(2)), mixed.images());

        var textOnly = tools.invoke("text", READ, request(2, "text", 2));
        assertTrue(textOnly.images().isEmpty());
        assertTrue(JSON.readTree(textOnly.text()).get(0).hasNonNull("notice"));
        var imageOnly = tools.invoke("image", READ, request(2, "image", 1, 2));
        assertFalse(imageOnly.text().contains("Lemma"));
        assertEquals(List.of(book.image(1), book.image(2)), imageOnly.images());
        assertEquals(2, JSON.readTree(imageOnly.text()).at("/1/image").intValue());
        assertThrows(UnsupportedOperationException.class, () -> imageOnly.images().clear());
        var invalidRange = tools.invoke("range", READ, request(2, "auto", 2, 1, 3));
        assertTrue(invalidRange.images().isEmpty());
        assertFalse(invalidRange.text().contains("Lemma"));
    }

    @Test void selectedFileAndListRemainFrozenAndOnlyTheApprovedContentsAreReadable(@TempDir Path home)
            throws Exception {
        String body = "注释\r\n#check Nat\n\"pages\":[7]\t𝔸";
        var folder = Files.createDirectory(home.resolve("unshared-directory"));
        var selected = Files.writeString(folder.resolve("draft.lean"), body);
        var other = Files.writeString(folder.resolve("private.md"), "unapproved");
        var list = new ArrayList<>(List.of(ChatDocument.file(selected)));
        var materials = new ChatMaterials(list, () -> {});
        list.set(0, ChatDocument.file(other));
        Files.writeString(selected, "replaced");
        var prompt = materials.prompt("问题");
        assertTrue(prompt.contains("draft.lean"));
        assertFalse(prompt.contains("unshared-directory") || prompt.contains("unapproved") || prompt.contains("replaced"));
        assertTrue(materials.images().isEmpty());
        var tools = materials.tools();
        var args = request(1, "text", 1);
        var result = tools.invoke("read", READ, args);
        assertEquals(body, JSON.readTree(result.text()).at("/0/text").textValue());
        assertTrue(result.images().isEmpty());
        assertFalse(result.toString().contains("Nat") || materials.toString().contains("Nat"));
        assertThrows(IOException.class, () -> tools.invoke("read", READ, args));
        var rejected = tools.invoke("path", READ, args.deepCopy().put("path", other.toString()));
        assertFalse(rejected.text().contains("unshared-directory") || rejected.text().contains("unapproved")
                || rejected.text().contains("Nat"));
        assertTrue(rejected.images().isEmpty());
        var noImage = tools.invoke("picture", READ, request(1, "image", 1));
        assertTrue(noImage.images().isEmpty());
        assertTrue(JSON.readTree(noImage.text()).get(0).hasNonNull("notice"));
    }

    @Test void onlySelectedAttachmentsGrantTheMultimodalReader() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new ChatMaterials(List.of(), () -> {}));
        var tools = new ChatMaterials(List.of(ChatDocument.text("note", "selected")), () -> {}).tools();
        assertTrue(tools.chatAttachments());
        assertFalse(tools.readOnlyReview() || tools.reviewActive() || tools.proofInventory());
        var definitions = tools.definitions();
        assertEquals(1, definitions.size());
        assertEquals(READ, definitions.getFirst().name());
        var schema = definitions.getFirst().inputSchema();
        assertFalse(schema.path("additionalProperties").asBoolean(true));
        assertEquals(JSON.valueToTree(List.of("document", "pages", "format", "cursor")), schema.path("required"));
        assertEquals(JSON.valueToTree(List.of("string", "null")), schema.at("/properties/cursor/type"));
        assertEquals(JSON.valueToTree(List.of("auto", "text", "image", "overview")), schema.at("/properties/format/enum"));
        assertFalse(schema.path("properties").has("path"));
        assertFalse(new ResearchTools(definitions, (_, _) -> fail()).chatAttachments());
        assertThrows(IllegalStateException.class, () -> tools.withEvidence(Map.of("pages.txt", "extra"), () -> true));
        var updates = new PublicationUpdates((_, _) -> fail(), () -> true);
        assertThrows(IllegalStateException.class, () -> tools.withPublicationUpdates(updates));
        var args = request(1, "auto", 1);
        assertThrows(IOException.class, () -> tools.call("plain", READ, args));
        for (var name : List.of("read_file", "read_evidence", "write_file", "run_shell", "publication_updates")) {
            assertThrows(IOException.class, () -> tools.invoke(name, name, args));
        }
    }

    @Test void malformedArgumentsNeverReturnEvenTheValidPrefixOfAPageRange() throws Exception {
        var tools = new ChatMaterials(List.of(ChatDocument.text("note", "private-body")), () -> {}).tools();
        var valid = request(1, "auto", 1);
        int id = 0;
        for (var invalid : List.of(request(0, "auto", 1), request(2, "auto", 1), request(1, "file", 1),
                request(1, "auto"), request(1, "auto", 0), request(1, "auto", 1, -1), request(1, "auto", 1, 2),
                valid.deepCopy().put("document", "1"), valid.deepCopy().put("document", BigInteger.ONE.shiftLeft(64)),
                valid.deepCopy().put("pages", 1), valid.deepCopy().putNull("format"), JSON.createObjectNode(),
                valid.deepCopy().set("pages", JSON.createArrayNode().add(1).add(1.0)),
                valid.deepCopy().set("pages", JSON.createArrayNode().add(1).add("1")),
                valid.deepCopy().set("pages", JSON.createArrayNode().add(1).add(4294967297L)))) {
            var result = tools.invoke("invalid-" + ++id, READ, invalid);
            assertFalse(result.text().contains("private-body"), invalid::toString);
            assertFalse(result.text().isBlank());
            assertTrue(result.images().isEmpty());
        }
    }

    @Test void revocationStopsTheInitialSelectionAndEachReadIncludingBeforeReturningTheResult() throws Exception {
        var note = ChatDocument.text("notes", "approved");
        assertThrows(SecurityException.class, () -> new ChatMaterials(List.of(note), () -> {
            throw new SecurityException();
        }));
        var remaining = new AtomicInteger(100);
        var tools = new ChatMaterials(List.of(note), () -> {
            if (remaining.getAndDecrement() == 0) throw new SecurityException();
        }).tools();
        var args = request(1, "text", 1);
        for (int allowed : List.of(0, 1, 2)) {
            remaining.set(allowed);
            String id = "revoked-" + allowed;
            assertThrows(SecurityException.class, () -> tools.invoke(id, READ, args));
            remaining.set(100);
            assertThrows(IOException.class, () -> tools.invoke(id, READ, args));
        }
    }
}
