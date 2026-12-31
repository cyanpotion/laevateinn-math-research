package com.xenoamess.cyan_potion.laevateinn.provider;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;

final class ChatDocumentTest {
    @TempDir Path home;

    @Test void clipboardImageFreezesOnlyPixelsAndUsesTheEncodedPngDigest() throws Exception {
        var image = new BufferedImage(31, 17, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(2, 1, 0x7f123456);
        var screenshot = ChatDocument.screenshot(image);
        assertEquals(ChatDocument.Kind.IMAGE, screenshot.kind());
        assertEquals("剪贴板截图.png", screenshot.title());
        assertEquals(screenshot.digest(), ChatDocument.screenshot(image).digest());
        image.setRGB(2, 1, Color.RED.getRGB());
        assertNotEquals(screenshot.digest(), ChatDocument.screenshot(image).digest());
        var bytes = Base64.getDecoder().decode(screenshot.image(1).substring("data:image/png;base64,".length()));
        assertEquals(sha(bytes), screenshot.digest());
        var saved = ImageIO.read(new ByteArrayInputStream(bytes));
        assertEquals(31, saved.getWidth());
        assertEquals(17, saved.getHeight());
        assertEquals(0x7f123456, saved.getRGB(2, 1));
        checkBounds(screenshot);
    }

    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static void checkBounds(ChatDocument document) {
        for (int page : List.of(0, -1, document.pages() + 1)) {
            assertThrows(IOException.class, () -> document.text(page));
            assertThrows(IOException.class, () -> document.image(page));
        }
    }

    @Test void selectedUtf8FilesPreserveTheWholePaperWithoutReopeningIt() throws Exception {
        String body = "\\author{Example}\\email{author@example.org}\r\n"
                + "定义 f:\\mathbb{R}\\to\\mathbb{R} 🧮\n".repeat(6000) + "\t#check Nat\n";
        for (String suffix : List.of(".lean", ".md", ".tex", "")) {
            Path file = Files.writeString(home.resolve("定理" + suffix), body);
            var document = ChatDocument.file(file);
            assertEquals(sha(Files.readAllBytes(file)), document.digest());
            Files.delete(file);
            assertEquals(ChatDocument.Kind.TEXT, document.kind());
            assertEquals(file.getFileName().toString(), document.title());
            assertEquals(1, document.page());
            assertEquals(1, document.pages());
            assertEquals(body, document.text(1));
            assertEquals("", document.image(1));
            checkBounds(document);
            var book = ChatDocument.text("C:\\private\\drafts/笔记\n一", body);
            assertEquals("笔记 一", book.title());
            assertEquals(document.digest(), book.digest());
            assertEquals(body, book.text(1));
        }
    }

    @Test void refusesNonRegularFilesInvalidEncodingsAndCredentialsWithoutExposingPathsOrData() throws Exception {
        var privateFolder = Files.createDirectory(home.resolve("private-location"));
        var file = privateFolder.resolve("private-name.tex");
        for (var path : List.of(privateFolder, file, Files.writeString(privateFolder.resolve(".env.local"), "test"),
                Files.write(privateFolder.resolve("binary"), new byte[]{0, 1, 2}),
                Files.write(privateFolder.resolve("bad.md"), new byte[]{(byte) 0xc3, 0x28}),
                Files.writeString(privateFolder.resolve("bad.PDF"), "private-name"),
                Files.writeString(privateFolder.resolve("bad.JPG"), "private-name"))) {
            var error = assertThrows(IOException.class, () -> ChatDocument.file(path));
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("private-"));
        }
        for (String value : List.of("API_KEY=fixture", "{\"access_token\":\"fixture\"}", "Bearer fixture",
                "-----BEGIN OPENSSH PRIVATE KEY-----", "密\u200b码：fixture", "sk-testsynthetic012345")) {
            Files.writeString(file, value);
            assertThrows(IOException.class, () -> ChatDocument.file(file));
            var error = assertThrows(IOException.class, () -> ChatDocument.text("draft", value));
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains(value));
        }
        assertThrows(IOException.class, () -> ChatDocument.pdf("book", pdf("password=fixture"), 1));
        assertThrows(IOException.class, () -> ChatDocument.text("secret=fixture", "hello"));
    }

    @Test void emptyQuotedMetadataIsNotAPasswordAndCannotHideAnotherValue() throws Exception {
        for (var field : List.of("password: \"\",", "\"password\": \"\";", "password = ''", "password='';  ")) {
            var book = ChatDocument.pdf("book", pdf(field), 1);
            assertTrue(book.text(2).contains("password"));
            assertThrows(ChatDocument.SensitiveContent.class,
                    () -> ChatDocument.text("notes", field + "\r\npassword: example"));
        }
        for (var field : List.of("password=\"example\",", "password: ''suffix", "password=' '",
                "password: \"',", "password: \"\", secret=private")) {
            assertThrows(ChatDocument.SensitiveContent.class, () -> ChatDocument.text("notes", field));
        }
    }

    @Test void refusesHardLinks() throws Exception {
        var original = Files.writeString(home.resolve("original"), "hello");
        var alias = Files.createLink(home.resolve("alias"), original);
        assertThrows(IOException.class, () -> ChatDocument.file(alias));
    }

    @Test void refusesRedirectedDirectories() throws Exception {
        var folder = Files.createDirectory(home.resolve("folder"));
        var file = Files.writeString(folder.resolve("note.md"), "hello");
        var parent = home.resolve("parent");
        if (java.io.File.separatorChar == '\\') {
            var link = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", "parent", "folder")
                    .directory(home.toFile()).start();
            assertEquals(0, link.waitFor());
        } else {
            var alias = Files.createSymbolicLink(home.resolve("alias"), file);
            assertThrows(IOException.class, () -> ChatDocument.file(alias));
            Files.createSymbolicLink(parent, folder);
        }
        try {
            assertThrows(IOException.class, () -> ChatDocument.file(parent.resolve("note.md")));
        } finally {
            Files.delete(parent);
        }
    }

    private static BufferedImage red() {
        var pixels = new BufferedImage(16, 8, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 16; x++) for (int y = 0; y < 8; y++) pixels.setRGB(x, y, Color.RED.getRGB());
        return pixels;
    }

    private static BufferedImage decode(String url) throws IOException {
        assertTrue(url.startsWith("data:image/png;base64,"));
        var data = Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1));
        assertFalse(new String(data, ISO_8859_1).contains("private-camera"));
        return ImageIO.read(new ByteArrayInputStream(data));
    }

    @Test void imagesContainDecodedPixelsWithoutTheOriginalMetadata() throws Exception {
        for (String format : List.of("png", "jpeg")) {
            var output = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(red(), format, output));
            byte[] data = output.toByteArray();
            if (format.equals("jpeg")) {
                byte[] metadata = "Exif\0\0private-camera".getBytes(ISO_8859_1);
                output.reset();
                output.write(data, 0, 2);
                output.write(new byte[]{(byte) 0xff, (byte) 0xe1, 0, (byte) (metadata.length + 2)});
                output.write(metadata);
                output.write(data, 2, data.length - 2);
                data = output.toByteArray();
            }
            var file = Files.write(home.resolve("scan." + format), data);
            var picture = ChatDocument.file(file);
            Files.delete(file);
            assertEquals(sha(data), picture.digest());
            assertEquals(ChatDocument.Kind.IMAGE, picture.kind());
            assertEquals("", picture.text(1));
            var pixels = decode(picture.image(1));
            assertEquals(16, pixels.getWidth());
            assertEquals(8, pixels.getHeight());
            assertTrue(new Color(pixels.getRGB(0, 0)).getRed() > 240);
            checkBounds(picture);
        }
    }

    private static byte[] pdf(String text) throws IOException {
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14);
                stream.newLineAtOffset(72, 700);
                stream.showText(text);
                stream.endText();
            }
            var scan = new PDPage();
            document.addPage(scan);
            try (var stream = new PDPageContentStream(document, scan)) {
                stream.drawImage(LosslessFactory.createFromImage(document, red()), 0, 0, 612, 792);
            }
            var out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test void pdfPageNumbersSurviveBlankPagesScansAndMutationOfTheCallersBuffer() throws Exception {
        byte[] data = pdf("Proposition 2");
        var file = Files.write(home.resolve("paper.pdf"), data);
        var selected = ChatDocument.file(file);
        var book = ChatDocument.pdf("/private/volume.pdf", data, 2);
        assertThrows(IOException.class, () -> ChatDocument.pdf("test", data, 0));
        assertThrows(IOException.class, () -> ChatDocument.pdf("test", data, 4));
        assertEquals(sha(data), book.digest());
        Arrays.fill(data, (byte) 0);
        Files.delete(file);
        assertEquals(ChatDocument.Kind.PDF, book.kind());
        assertEquals("volume.pdf", book.title());
        assertEquals(3, book.pages());
        assertEquals(2, book.page());
        assertEquals(1, selected.page());
        assertEquals(book.digest(), selected.digest());
        assertEquals("", book.text(1));
        assertEquals("Proposition 2", book.text(2).strip());
        assertEquals("", book.text(3));
        assertEquals(Color.RED.getRGB(), decode(book.image(3)).getRGB(100, 100));
        assertEquals(Color.WHITE.getRGB(), decode(selected.image(1)).getRGB(100, 100));
        checkBounds(book);
    }

    @Test void bookSnapshotsDoNotInheritTheExchangePageLimit() throws Exception {
        var output = new ByteArrayOutputStream();
        try (var document = new PDDocument()) {
            for (int i = 0; i <= PaperPdf.MAX_PAGES; i++) document.addPage(new PDPage());
            document.save(output);
        }
        int last = PaperPdf.MAX_PAGES + 1;
        var book = ChatDocument.pdf("Collected notes", output.toByteArray(), last);
        assertEquals(last, book.pages());
        assertEquals("", book.text(last));
    }
}
