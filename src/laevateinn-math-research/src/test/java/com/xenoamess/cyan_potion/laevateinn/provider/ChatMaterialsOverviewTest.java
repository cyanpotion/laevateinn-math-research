package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

final class ChatMaterialsOverviewTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String READ = "read_attachment";

    private record Seen(int document, int page, int total, boolean image) { }

    private static final class Progress implements ResponseActivity {
        final List<Seen> seen = new ArrayList<>();
        @Override public void attachmentPage(int document, int page, int total, boolean image) {
            seen.add(new Seen(document, page, total, image));
        }

        @Override public void activity(Phase phase) { fail("Reading pages is local"); }
        @Override public void accept(String text) { fail("A page event is not a model reply"); }
    }

    private static Color ink(int page) {
        return new Color(page * 20, 180, 220 - page * 14);
    }

    private static ChatMaterials materials(Progress progress, Runnable verify, int damaged) throws IOException {
        try (var pdf = new PDDocument()) {
            for (int n = 1; n <= 11; n++) {
                var page = new PDPage(new PDRectangle(100, 100));
                pdf.addPage(page);
                var marker = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
                marker.setRGB(0, 0, ink(n).getRGB());
                var scan = n == damaged ? new PDImageXObject(pdf, new ByteArrayInputStream(new byte[]{0, 0, 0, 1}),
                        COSName.JBIG2_DECODE, 32, 32, 1, PDDeviceGray.INSTANCE)
                        : LosslessFactory.createFromImage(pdf, marker);
                try (var content = new PDPageContentStream(pdf, page)) {
                    content.drawImage(scan, 0, 0, 100, 100);
                }
            }
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            return new ChatMaterials(List.of(ChatDocument.text("note", "private-note"),
                    ChatDocument.pdf("scans.pdf", bytes.toByteArray(), 1)), verify, progress);
        }
    }

    private static ObjectNode overview(int... numbers) {
        var args = JSON.createObjectNode().put("document", 2).put("format", "overview");
        var pages = args.putArray("pages");
        for (int page : numbers) pages.add(page);
        return args;
    }

    private static BufferedImage image(String url) throws IOException {
        assertTrue(url.startsWith("data:image/png;base64,"));
        return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1))));
    }

    @Test void pageOrderAndProgressSurviveDeduplicationAcrossTheSheetBoundary() throws Exception {
        var progress = new Progress();
        var materials = materials(progress, () -> {}, 0);
        var tools = materials.tools();
        assertTrue(progress.seen.isEmpty());
        assertEquals(1, materials.images().size());
        var request = overview(11, 4, 8, 1, 9, 5, 3, 2, 6, 4, 10, 11, 7, 7);
        var out = tools.invoke("first", READ, request);
        assertEquals(2, out.images().size());
        assertEquals(JSON.readTree("""
                [{"document":2,"pages":[11,4,8,1,9,5,3,2,6],"overview":1},
                 {"document":2,"pages":[10,7],"overview":2}]
                """), JSON.readTree(out.text()));
        var order = List.of(11, 4, 8, 1, 9, 5, 3, 2, 6, 10, 7);
        var first = image(out.images().getFirst());
        var last = image(out.images().getLast());
        for (int i = 0; i < order.size(); i++) {
            var sheet = i < 9 ? first : last;
            int slot = i % 9;
            assertEquals(ink(order.get(i)).getRGB(), sheet.getRGB(180 + slot % 3 * 360, 250 + slot / 3 * 480));
        }
        assertThrows(IOException.class, () -> tools.invoke("first", READ, request));
        assertEquals(order.stream().map(page -> new Seen(2, page, 11, true)).toList(), progress.seen);

        // A new request can read a particular scan, independently of the earlier index.
        var reread = tools.invoke("detail", READ, overview(7, 7).put("format", "auto"));
        assertEquals(1, reread.images().size());
        assertEquals(1024, image(reread.images().getFirst()).getWidth());
        assertEquals(12, progress.seen.size());
        assertEquals(new Seen(2, 7, 11, true), progress.seen.getLast());
    }

    @Test void aDamagedPageLeavesOtherThumbnailsAndTheirProgressIntact() throws Exception {
        var progress = new Progress();
        var tools = materials(progress, () -> {}, 4).tools();
        var out = tools.invoke("damaged", READ, overview(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11));
        var result = JSON.readTree(out.text());
        assertTrue(result.get(0).hasNonNull("notice"));
        assertEquals(JSON.readTree("[4]"), result.at("/0/unavailablePages"));
        assertEquals(1, result.at("/0/overview").intValue());
        assertEquals(2, result.at("/1/overview").intValue());
        assertEquals(2, out.images().size());
        assertEquals(ink(5).getRGB(), image(out.images().getFirst()).getRGB(540, 730));
        assertEquals(ink(10).getRGB(), image(out.images().getLast()).getRGB(180, 250));
        assertEquals(List.of(1, 2, 3, 5, 6, 7, 8, 9, 10, 11), progress.seen.stream().map(Seen::page).toList());
    }

    @Test void brokenCurrentPageIsIdentifiedAndDoesNotBlockReadingAnotherPage() throws Exception {
        var progress = new Progress();
        var selection = materials(progress, () -> {}, 1);
        assertTrue(selection.images().isEmpty());
        var manifest = JSON.readTree(selection.prompt("read").lines().filter(line -> line.startsWith("[{"))
                .findFirst().orElseThrow());
        assertTrue(manifest.at("/1/notice").asText().contains("第 1 页"));
        assertFalse(manifest.get(1).has("image"));
        var out = selection.tools().invoke("mixed", READ, overview(1, 2).put("format", "auto"));
        assertEquals(1, out.images().size());
        assertTrue(JSON.readTree(out.text()).get(0).hasNonNull("notice"));
        assertEquals(List.of(new Seen(2, 2, 11, true)), progress.seen);
    }

    @Test void unapprovedOrMalformedRangesCannotExposeEvenTheFirstCompleteSheet() throws Exception {
        var progress = new Progress();
        var tools = materials(progress, () -> {}, 0).tools();
        int id = 0;
        for (var bad : List.of(overview(1).put("document", 1), overview(), overview(1, 2, 0),
                overview(1, 2, 3, 4, 5, 6, 7, 8, 9, 12), overview(1).put("path", "unapproved.pdf"))) {
            var out = tools.invoke("invalid-" + id++, READ, bad);
            assertTrue(out.images().isEmpty());
            assertFalse(out.text().isBlank());
            assertFalse(out.text().contains("private-note") || out.text().contains("unapproved.pdf"));
        }
        assertTrue(progress.seen.isEmpty());
    }

    @Test void revocationBeforeTheLastGroupWithholdsAllOutputAndDoesNotReplayTheCall() throws Exception {
        var progress = new Progress();
        var tools = materials(progress, () -> {
            if (progress.seen.size() == 9) throw new CancellationException();
        }, 0).tools();
        var request = overview(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        assertThrows(CancellationException.class, () -> tools.invoke("revoked", READ, request));
        assertEquals(9, progress.seen.size());
        assertThrows(IOException.class, () -> tools.invoke("revoked", READ, request));
    }

    @Test void interruptingDuringTheFinalRenderCannotProduceAReadFailureNotice() throws Exception {
        for (String format : List.of("overview", "auto", "image")) {
            int delivered = format.equals("overview") ? 9 : 1;
            var progress = new Progress();
            var materials = materials(progress, () -> {
                if (progress.seen.size() == delivered) Thread.currentThread().interrupt();
            }, 0);
            var request = (delivered == 9 ? overview(1, 2, 3, 4, 5, 6, 7, 8, 9, 10) : overview(1, 2))
                    .put("format", format);
            try {
                assertThrows(InterruptedException.class, () -> materials.read(request), format);
                assertEquals(delivered, progress.seen.size());
            } finally {
                Thread.interrupted();
            }
        }
    }
}
