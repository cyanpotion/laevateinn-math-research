package com.xenoamess.cyan_potion.laevateinn.reading;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookReaderTest {
    @TempDir Path folder;

    @Test
    void extensionOnlySelectsTheReader() throws IOException {
        for (String suffix : new String[]{"pdf", "epub", "cbz", "txt", "md"}) {
            assertTrue(BookReader.supports("书." + suffix));
        }
        assertFalse(BookReader.supports(null));
        assertFalse(BookReader.supports("pdf"));
        assertFalse(BookReader.supports("book.pdf.exe"));
        assertFalse(BookReader.supports("archive.zip"));
        Path bad = Files.writeString(folder.resolve("bad.pdf"), "This is text.");
        assertThrows(IOException.class, () -> BookReader.open(bad));
        try (var reader = BookReader.open(bad, "staged.TXT")) {
            assertEquals(1, reader.pageCount());
        }
    }

    @Test
    void pdfUsesBookValidationAndRendersPastTheManuscriptLimit() throws IOException {
        Path file = folder.resolve("Album.PDF");
        try (var doc = new PDDocument()) {
            for (int i = 0; i < 301; i++) doc.addPage(new PDPage(new PDRectangle(100, 150)));
            doc.save(file.toFile());
        }
        try (var reader = BookReader.open(file)) {
            assertEquals(301, reader.pageCount());
            var image = reader.render(300, 220);
            assertEquals(220, image.getWidth());
            assertEquals(330, image.getHeight());
        }
    }

    @Test
    void protectedPdfIsNotOpened() throws IOException {
        Path file = folder.resolve("locked.pdf");
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.protect(new StandardProtectionPolicy("owner", "user", new AccessPermission()));
            doc.save(file.toFile());
        }
        assertThrows(IOException.class, () -> BookReader.open(file));
    }

    @Test
    void plainTextPagesAreReadableAndStableAtDifferentZoomLevels() throws IOException {
        String text = "\uFEFF" + "中英混排 · A very long sentence, repeated. ".repeat(1100);
        Path file = Files.writeString(folder.resolve("全文.MD"), text);
        BookReader reader = BookReader.open(file);
        int pages = reader.pageCount();
        assertTrue(pages > 2);
        var first = reader.render(0, 450);
        assertEquals(600, first.getHeight());
        assertEquals(900, reader.render(pages - 1, 900).getWidth());
        assertEquals(pages, reader.pageCount());
        assertTrue(hasInk(first));
        assertThrows(IOException.class, () -> reader.render(-1, 100));
        assertThrows(IOException.class, () -> reader.render(pages, 100));
        assertThrows(IOException.class, () -> reader.render(0, 0));
        assertThrows(IOException.class, () -> reader.render(0, 4097));
        reader.close();
        reader.close();
        assertThrows(IOException.class, () -> reader.render(0, 100));
    }

    @Test
    void emptyBinaryOrInvalidUtf8TextIsRefused() throws IOException {
        Path text = folder.resolve("book.txt");
        for (byte[] bytes : new byte[][]{{}, {32, 10}, {0, 42}, {(byte) 0xff}}) {
            Files.write(text, bytes);
            assertThrows(IOException.class, () -> BookReader.open(text));
        }
    }

    @Test
    void comicUsesNaturalChapterAndPageOrderAndIgnoresMetadata() throws IOException {
        Path file = zip("comic.cbz", Map.of(
                "__MACOSX/._1.png", new byte[0],
                "ComicInfo.xml", new byte[0],
                "Chapter10/p1.png", png(4, 2, Color.BLUE),
                "Chapter2/p10.png", png(4, 4, Color.RED),
                "Chapter2/p02.PNG", png(4, 8, Color.GREEN)));
        try (var book = BookReader.open(file)) {
            assertEquals(3, book.pageCount());
            assertEquals(200, book.render(0, 100).getHeight());
            assertEquals(Color.GREEN.getRGB(), book.render(0, 100).getRGB(20, 20));
            assertEquals(Color.RED.getRGB(), book.render(1, 100).getRGB(20, 20));
            assertEquals(Color.BLUE.getRGB(), book.render(2, 100).getRGB(20, 20));
            assertEquals(50, book.render(2, 100).getHeight());
        }
    }

    @Test
    void comicDecodesSupportedStillImageFormats() throws IOException {
        var entries = new HashMap<String, byte[]>();
        for (String format : new String[]{"png", "jpg", "jpeg", "bmp", "gif"}) {
            entries.put("page." + format, image(72, 90, Color.BLUE, format));
        }
        try (var reader = BookReader.open(zip("formats.cbz", entries))) {
            assertEquals(entries.size(), reader.pageCount());
            for (int page = 0; page < reader.pageCount(); page++) {
                var image = reader.render(page, 36);
                assertEquals(45, image.getHeight());
                assertTrue(new Color(image.getRGB(18, 22)).getBlue() > 240);
            }
        }
    }

    @Test
    void comicBoundsNarrowImagesAndDoesNotReadAReplacementFile() throws IOException {
        Path file = zip("comic.cbz", Map.of("1.png", png(1, 1024, Color.BLACK)));
        try (var book = BookReader.open(file)) {
            var page = book.render(0, 4096);
            assertEquals(8192, page.getHeight());
            assertEquals(8, page.getWidth());
            zip("comic.cbz", Map.of("1.png", png(10, 4, Color.WHITE), "2.png", new byte[0]));
            assertThrows(IOException.class, () -> book.render(0, 100));
        }
    }

    @Test
    void comicRejectsBadCoverAndNeverExtractsArchiveMembers() throws IOException {
        Path bad = zip("broken.cbz", Map.of("1.png", new byte[15]));
        assertThrows(IOException.class, () -> BookReader.open(bad));
        Path unsafe = zip("unsafe.cbz", Map.of("../page.png", png(4, 4, Color.BLACK)));
        assertThrows(IOException.class, () -> BookReader.open(unsafe));
        assertFalse(Files.exists(folder.resolve("page.png")));
    }

    @Test
    void boundsTheZipDirectoryBeforeAllocatingOrInflating() throws IOException {
        Path file = zip("comic.cbz", Map.of("1.png", png(1, 1, Color.WHITE)));
        try (var channel = FileChannel.open(file)) {
            var directory = BookArchive.directory(channel, 1024, 1);
            assertEquals(1, directory.count());
            assertEquals(Files.size(file), directory.start() + directory.bytes() + ZipEntry.ENDHDR);
            assertThrows(BookArchive.TooLarge.class, () -> BookArchive.directory(channel, 1, 1));
            assertThrows(BookArchive.TooLarge.class, () -> BookArchive.directory(channel, 1024, 0));
        }
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(bytes, bytes.length - 1));
        assertThrows(IOException.class, () -> BookReader.open(file));
    }

    @Test
    void epubUsesContainerAndSpineOrderAndOnlyVisibleText() throws IOException {
        var entries = epub("""
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>Ignored</title></head>
                  <body><h2>第一章</h2><p>Some&nbsp;<b>words</b> &amp; more&hellip;</p>
                    <script>untrusted()</script><style>p {color:red}</style>
                    <iframe src="https://example.invalid/">ignored</iframe>
                    <div hidden=""><b>unused</b></div><a href="file:///ignored">Linked text</a>
                    <img src="https://example.invalid/cover" alt=" cover"/>
                  </body>
                </html>
                """);
        Path file = zip("reader.epub", entries);
        try (var zip = new ZipFile(file.toFile())) {
            assertEquals("第一章\nSome words & more…\nLinked text cover\n\nSecond chapter", EpubText.read(zip).strip());
        }
        try (var reader = BookReader.open(file)) {
            assertEquals(1, reader.pageCount());
            assertTrue(hasInk(reader.render(0, 450)));
        }
    }

    @Test
    void epubRejectsExternalEntitiesExternalChaptersAndProtectedBooks() throws IOException {
        Path secret = Files.writeString(folder.resolve("private.txt"), "private");
        Path entity = zip("entity.epub", epub("""
                <!DOCTYPE html [<!ENTITY inject SYSTEM "%s">]>
                <html><body>&inject;</body></html>
                """.formatted(secret.toUri())));
        assertThrows(IOException.class, () -> BookReader.open(entity));
        var entries = epub("<html><body>Chapter</body></html>");
        entries.put("META-INF/encryption.xml", "<encryption/>".getBytes(UTF_8));
        Path locked = zip("protected.epub", entries);
        assertThrows(IOException.class, () -> BookReader.open(locked));
        entries.remove("META-INF/encryption.xml");
        String pkg = new String(entries.get("OPS/book.opf"), UTF_8);
        for (String href : new String[]{"https://example.invalid/chapter", "../../chapter", "file:///chapter"}) {
            entries.put("OPS/book.opf", pkg.replace("../Part%201.xhtml", href).getBytes(UTF_8));
            Path file = zip("external.epub", entries);
            assertThrows(IOException.class, () -> BookReader.open(file));
        }
    }

    @Test
    void malformedEpubFailsWithoutShowingAPartialBook() throws IOException {
        Path file = zip("incomplete.epub", epub("<html><body>Visible text"));
        assertThrows(IOException.class, () -> BookReader.open(file));
        try (var zip = new ZipFile(file.toFile())) {
            assertThrows(IOException.class, () -> BookArchive.read(zip, "OPS/book.opf", 20));
        }
    }

    @Test
    void interruptedWorkerLeavesTheInterruptSet() throws IOException {
        Path file = Files.writeString(folder.resolve("book.txt"), "Title");
        try (var reader = BookReader.open(file)) {
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedIOException.class, () -> reader.render(0, 100));
                assertThrows(InterruptedIOException.class, () -> BookReader.open(file));
            } finally {
                assertTrue(Thread.interrupted());
            }
        }
    }

    private static boolean hasInk(BufferedImage image) {
        int paper = image.getRGB(0, 0);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (image.getRGB(x, y) != paper) return true;
            }
        }
        return false;
    }

    private static Map<String, byte[]> epub(String first) {
        var entries = new HashMap<String, byte[]>();
        entries.put("META-INF/container.xml", """
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles>
                </container>
                """.getBytes(UTF_8));
        entries.put("OPS/book.opf", """
                <package xmlns="http://www.idpf.org/2007/opf">
                  <manifest>
                    <item id="two" href="second.xhtml" media-type="application/xhtml+xml"/>
                    <item id="one" href="../Part%201.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="one"/><itemref idref="two"/></spine>
                </package>
                """.getBytes(UTF_8));
        entries.put("Part 1.xhtml", first.getBytes(UTF_8));
        entries.put("OPS/second.xhtml", "<html><body>Second chapter</body></html>".getBytes(UTF_8));
        return entries;
    }

    private Path zip(String name, Map<String, byte[]> entries) throws IOException {
        Path file = folder.resolve(name);
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return file;
    }

    private static byte[] png(int width, int height, Color color) throws IOException {
        return image(width, height, color, "png");
    }

    private static byte[] image(int width, int height, Color color, String format) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(color);
            g.fillRect(0, 0, width, height);
        } finally {
            g.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            assertTrue(ImageIO.write(image, format, output));
        }
        return bytes.toByteArray();
    }
}
