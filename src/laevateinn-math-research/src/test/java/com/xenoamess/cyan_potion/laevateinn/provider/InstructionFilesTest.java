package com.xenoamess.cyan_potion.laevateinn.provider;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;

class InstructionFilesTest {
    @TempDir Path paper;
    final UUID group = UUID.randomUUID();

    private Path directory() {
        return paper.resolve("private/attachments").resolve(group.toString());
    }

    @Test void screenshotRestoresTheSelectedPixelsIncludingAlpha() throws Exception {
        var image = new BufferedImage(6, 8, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(2, 4, 0x7fac5312);
        var selected = ChatDocument.screenshot(image);
        image.setRGB(2, 4, 0xff111111);
        InstructionFiles.save(paper, group, List.of(selected));
        var stored = directory().resolve("1.png");
        assertEquals(0x7fac5312, ImageIO.read(stored.toFile()).getRGB(2, 4));
        var copy = InstructionFiles.read(paper, group).getFirst();
        assertEquals(selected.digest(), copy.digest());
        assertEquals(selected.image(1), copy.image(1));
    }

    @Test void portableFilesKeepOrderNamesPageAndOriginalDigestWithoutReopeningSources() throws Exception {
        var original = Files.createDirectory(paper.resolve("personal-location"));
        String body = "引理 🧮\r\nx = y\n";
        var text = ChatDocument.file(Files.writeString(original.resolve("草稿.tex"), body));
        var output = new ByteArrayOutputStream();
        try (var pdf = new PDDocument()) {
            pdf.addPage(new PDPage());
            pdf.addPage(new PDPage());
            pdf.save(output);
        }
        var book = ChatDocument.pdf("C:\\personal-location\\论文.pdf", output.toByteArray(), 2);
        Path scan = original.resolve("scan.jpeg");
        var image = new BufferedImage(16, 8, BufferedImage.TYPE_INT_RGB);
        image.setRGB(5, 5, 0xffff0000);
        assertTrue(ImageIO.write(image, "jpeg", scan.toFile()));
        Files.writeString(scan, "private-camera", java.nio.file.StandardOpenOption.APPEND);
        var picture = ChatDocument.file(scan);
        var docs = List.of(text, book, picture, ChatDocument.text("草稿.tex", "同名文件"));
        Files.delete(scan);
        Files.writeString(original.resolve("草稿.tex"), "later changes");

        InstructionFiles.save(paper, group, docs);
        Path folder = directory();
        assertEquals(body, Files.readString(folder.resolve("1.txt")));
        assertArrayEquals(output.toByteArray(), Files.readAllBytes(folder.resolve("2.pdf")));
        byte[] png = Files.readAllBytes(folder.resolve("3.png"));
        assertTrue(new String(png, ISO_8859_1).startsWith("\u0089PNG\r\n\u001a\n"));
        assertFalse(new String(png, ISO_8859_1).contains("private-camera"));
        assertNotEquals(picture.digest(), sha(png));
        assertEquals("同名文件", Files.readString(folder.resolve("4.txt")));
        assertFalse(Files.readString(folder.resolve("index.json")).contains("personal-location"));
        var restored = InstructionFiles.read(paper, group);
        assertEquals(docs.size(), restored.size());
        for (int i = 0; i < docs.size(); i++) {
            var doc = docs.get(i);
            var copy = restored.get(i);
            assertEquals(doc.title(), copy.title());
            assertEquals(doc.kind(), copy.kind());
            assertEquals(doc.digest(), copy.digest());
            assertEquals(doc.pages(), copy.pages());
            assertEquals(doc.page(), copy.page());
            assertEquals(doc.text(doc.page()), copy.text(copy.page()));
        }
        assertEquals(picture.image(1), restored.get(2).image(1));
        assertThrows(UnsupportedOperationException.class, restored::clear);
    }

    @Test void noOverwritingAndRollbackIsConfinedToOneCompleteGroup() throws Exception {
        var old = UUID.randomUUID();
        var draft = List.of(ChatDocument.text("a", "one"));
        var update = List.of(ChatDocument.text("b", "two"));
        InstructionFiles.save(paper, old, draft);
        assertThrows(IOException.class, () -> InstructionFiles.save(paper, old, update));
        assertThrows(IOException.class, () -> InstructionFiles.save(paper, group, List.of()));
        assertFalse(Files.exists(directory()));
        InstructionFiles.save(paper, group, update);
        Path extra = Files.writeString(directory().resolve("player.txt"), "other");
        assertThrows(IOException.class, () -> InstructionFiles.discard(paper, group));
        assertEquals("other", Files.readString(extra));
        Files.delete(extra);
        assertEquals("two", InstructionFiles.read(paper, group).getFirst().text(1));
        InstructionFiles.discard(paper, group);
        assertFalse(Files.exists(directory()));
        assertThrows(IOException.class, () -> InstructionFiles.read(paper, group));
        assertEquals("one", InstructionFiles.read(paper, old).getFirst().text(1));
    }

    @Test void detectChangesToPayloadMetadataAndGroupBindingBeforeReturningAnyDocument() throws Exception {
        InstructionFiles.save(paper, group, List.of(ChatDocument.text("a", "one"), ChatDocument.text("b", "two")));
        Path second = directory().resolve("2.txt");
        Files.writeString(second, "bad");
        assertThrows(IOException.class, () -> InstructionFiles.read(paper, group));
        assertThrows(IOException.class, () -> InstructionFiles.discard(paper, group));
        assertEquals("bad", Files.readString(second));
        Files.writeString(second, "two");
        Path index = directory().resolve("index.json");
        String original = Files.readString(index);
        Files.writeString(index, original + " ");
        assertThrows(IOException.class, () -> InstructionFiles.read(paper, group));
        for (var corrupt : List.of(original.replace(group.toString(), UUID.randomUUID().toString()),
                original.replace("2.txt", "../../outside.txt"), original.replace("\"b\"", "\"../private\""),
                "{\"secret\":\"private-camera\"}")) {
            assertNotEquals(original, corrupt);
            Files.writeString(index, corrupt);
            Files.writeString(directory().resolve("index.sha256"), sha(Files.readAllBytes(index)) + "  index.json\n");
            var error = assertThrows(IOException.class, () -> InstructionFiles.read(paper, group));
            assertFalse(error.getMessage().contains("private-camera"));
            assertNull(error.getCause());
        }
    }

    @Test void refuseHardLinksEvenIfTheBytesMatch() throws Exception {
        var external = Files.writeString(paper.resolve("external"), "one");
        InstructionFiles.save(paper, group, List.of(ChatDocument.text("a", "one")));
        Path stored = directory().resolve("1.txt");
        Files.delete(stored);
        Files.createLink(stored, external);
        assertThrows(IOException.class, () -> InstructionFiles.read(paper, group));
        assertThrows(IOException.class, () -> InstructionFiles.discard(paper, group));
        assertTrue(Files.isSameFile(external, stored));
        assertEquals("one", Files.readString(external));
    }

    @Test void rejectRedirectedPrivateParentWithoutWritingOutside() throws Exception {
        Path other = Files.createDirectory(paper.resolve("outside"));
        Path link = paper.resolve("private");
        if (java.io.File.separatorChar == '\\') {
            var junction = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", "private", "outside")
                    .directory(paper.toFile()).start();
            assertEquals(0, junction.waitFor());
        } else {
            Files.createSymbolicLink(link, other);
        }
        try {
            var docs = List.of(ChatDocument.text("a", "one"));
            assertThrows(IOException.class, () -> InstructionFiles.save(paper, group, docs));
            assertFalse(Files.exists(other.resolve("attachments")));
        } finally {
            Files.delete(link);
        }
    }

    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}
