package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDFormContentStream;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class ScannedBookTest {
    @Test void aJbig2ScanAfterTheFrontMatterRendersInsideItsMargins() throws IOException {
        // A single embedded JBIG2 page information segment. Its default pixel is black.
        byte[] black = ByteBuffer.allocate(30)
                .putInt(1).put((byte) 48).put((byte) 0).put((byte) 1).putInt(19)
                .putInt(32).putInt(32).putInt(0).putInt(0).put((byte) 4).putShort((short) 0).array();
        byte[] book = book(black);
        var scan = PaperPdf.previewBook(book, 3, 100);
        assertEquals(5, scan.pageCount());
        assertEquals(Color.BLACK.getRGB(), scan.image().getRGB(50, 50));
        assertEquals(Color.WHITE.getRGB(), scan.image().getRGB(5, 5));
    }

    @Test void aBrokenScanInsideAFormCannotPassAsABlankPage() throws IOException {
        byte[] book = book(new byte[]{0, 0, 0, 1});
        assertThrows(PaperPdf.ImageUnavailable.class, () -> PaperPdf.previewBook(book, 3, 100));
        var blank = PaperPdf.previewBook(book, 4, 100);
        assertEquals(Color.WHITE.getRGB(), blank.image().getRGB(50, 50));
    }

    private static byte[] book(byte[] encoded) throws IOException {
        try (var document = new PDDocument()) {
            for (int i = 0; i < 5; i++) document.addPage(new PDPage(new PDRectangle(100, 100)));
            var image = new PDImageXObject(document, new ByteArrayInputStream(encoded),
                    COSName.JBIG2_DECODE, 32, 32, 1, PDDeviceGray.INSTANCE);
            var form = new PDFormXObject(document);
            form.setResources(new PDResources());
            form.setBBox(new PDRectangle(100, 100));
            try (var content = new PDFormContentStream(form)) {
                content.drawImage(image, 10, 10, 80, 80);
            }
            try (var content = new PDPageContentStream(document, document.getPage(3))) {
                content.drawForm(form);
            }
            var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }
}
