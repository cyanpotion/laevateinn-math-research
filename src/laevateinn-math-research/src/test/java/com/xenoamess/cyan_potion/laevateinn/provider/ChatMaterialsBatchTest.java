package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ChatMaterialsBatchTest {
    private static final JsonMapper JSON = new JsonMapper();

    private static final class Progress implements ResponseActivity {
        final List<Integer> seen = new ArrayList<>();
        final List<String> notices = new ArrayList<>();
        @Override public void attachmentPage(int document, int page, int total, boolean image) { seen.add(page); }
        @Override public void chatActivity(String action, String detail) { notices.add(detail); }
        @Override public void activity(Phase phase) { fail(); }
        @Override public void accept(String text) { fail(); }
    }

    @Test void indexSuggestsRelevantPagesFirstWithoutCopyingUnrequestedText() throws Exception {
        var hints = ChatPageIndex.index(new String[]{"Contents\n", "1. Introduction", "", "",
                "第二章 路径计数\n不可见内容", "Appendix"}, 3, "请核对路径计数");
        assertEquals("1", hints.get("contentsPages").asText());
        assertEquals("2,5-6", hints.get("sectionPages").asText());
        assertEquals("3-4", hints.get("noTextPages").asText());
        assertEquals("5", hints.get("relevantPages").asText());
        assertEquals(JSON.readTree("[5,1,2,6,3]"), hints.get("suggestedOverview"));
        assertFalse(hints.toString().contains("不可见内容"));
    }

    @Test void aDensePageContinuesOnCodePointBoundariesWithAnExactSingleUseGrant() throws Exception {
        var progress = new Progress();
        String source = "数学\t𝔸🎲\n\"\\\r".repeat(7100);
        var docs = List.of(ChatDocument.text("a", source), ChatDocument.text("b", "unrelated"));
        var materials = new ChatMaterials(docs, () -> {}, progress);
        var tools = materials.tools();
        JsonNode request = JSON.readTree("""
                {"document":1,"format":"text","pages":[1],"cursor":null}
                """);
        var actual = new StringBuilder();
        int batch = 0;
        while (true) {
            var result = tools.invoke("part-" + batch++, "read_attachment", request);
            assertTrue(result.text().getBytes(UTF_8).length <= CodexToolBudget.TEXT_BYTES);
            assertTrue(result.images().isEmpty());
            var entries = JSON.readTree(result.text());
            var text = entries.at("/0/text").asText();
            assertFalse(text.isEmpty());
            assertEquals(text, new String(text.getBytes(UTF_8), UTF_8));
            actual.append(text);
            if (!entries.at("/0/partial").asBoolean()) break;
            assertTrue(progress.seen.isEmpty());
            assertTrue(entries.at("/1/notice").asText().contains("输出预算"));
            var next = (ObjectNode) entries.at("/1/next");
            assertTrue(next.path("pages").isEmpty());
            if (batch == 1) {
                var other = new ChatMaterials(docs, () -> {});
                assertTrue(other.read(next).text().contains("无效"));
                assertTrue(materials.read(next.deepCopy().put("document", 2)).text().contains("无效"));
                assertTrue(materials.read(next.deepCopy().put("format", "auto")).text().contains("无效"));
                assertTrue(materials.read(next.deepCopy().set("pages", JSON.readTree("[1]"))).text().contains("无效"));
            } else assertTrue(materials.read(request).text().contains("无效"));
            request = next;
        }
        assertTrue(batch > 1);
        assertEquals(source, actual.toString());
        assertEquals(List.of(1), progress.seen);
        assertTrue(progress.notices.stream().noneMatch(s -> s.contains("数学")));
        assertTrue(materials.read(request).text().contains("无效"));
    }

    @Test void aPdfBatchResumesThePartialPageThenContinuesInRequestedOrder() throws Exception {
        ChatDocument book;
        try (var pdf = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int page = 1; page <= 3; page++) {
                var sheet = new PDPage();
                pdf.addPage(sheet);
                try (var stream = new PDPageContentStream(pdf, sheet)) {
                    stream.beginText();
                    stream.setFont(font, 8);
                    stream.newLineAtOffset(10, 710);
                    stream.showText(Integer.toString(page).repeat(page == 3 ? 100 : 25000));
                    stream.endText();
                }
            }
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            book = ChatDocument.pdf("mixed.pdf", bytes.toByteArray(), 3);
        }
        var progress = new Progress();
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        var materials = new ChatMaterials(List.of(book), () -> {
            if (!active.get()) throw new CancellationException();
        }, progress);
        var first = JSON.readTree(materials.read(JSON.readTree("""
                {"document":1,"format":"auto","pages":[2,1,2,3]}
                """)).text());
        assertEquals(List.of(2), progress.seen);
        assertTrue(first.at("/1/partial").asBoolean());
        assertEquals(book.text(2), first.at("/0/text").asText());
        assertTrue(progress.notices.stream().anyMatch(s -> s.contains("尚未按需提供 1,3")));
        var next = first.at("/2/next");
        active.set(false);
        assertThrows(CancellationException.class, () -> materials.read(next));
        active.set(true);
        var last = JSON.readTree(materials.read(next).text());
        assertEquals(book.text(1), first.at("/1/text").asText() + last.at("/0/text").asText());
        assertEquals(book.text(3), last.at("/1/text").asText());
        assertEquals(List.of(2, 1, 3), progress.seen);
        assertTrue(progress.notices.getLast().contains("尚未按需提供 无"));
    }
}
