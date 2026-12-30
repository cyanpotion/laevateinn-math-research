package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import javax.imageio.ImageIO;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic pixels and a stand-in for the modal dialog. Never opens a desktop window. */
@Timeout(15)
@Execution(ExecutionMode.SAME_THREAD) // One process-wide picker, including in parallel test runs.
final class StudioIdentityExportTest {
    @TempDir Path directory;

    private static BufferedImage card() {
        var image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 3, 2, new int[]{0x00123456, 0x01020304, 0x80818283,
                0xffabcdef, 0xff000000, 0xffffffff}, 0, 3);
        var properties = new Hashtable<String, Object>();
        properties.put("Comment", "private-form-content");
        return new BufferedImage(image.getColorModel(), image.getRaster(), false, properties);
    }

    private static String choose(Supplier<String> dialog) throws Exception {
        var reply = new CompletableFuture<String>();
        StudioIdentityExport.choose(card(), reply::complete, dialog);
        return reply.get(5, TimeUnit.SECONDS);
    }

    @Test void exportUsesThePixelsAtClickTimeAndNoSourceMetadata() throws Exception {
        var image = card();
        var expected = image.getRGB(0, 0, 3, 2, null, 0, 3);
        var selected = directory.resolve("我的 身份卡 𝑥");
        var destination = directory.resolve("我的 身份卡 𝑥.png");
        var reply = new CompletableFuture<String>();
        var dialogOnEdt = new AtomicBoolean();
        var callbackOnEdt = new AtomicBoolean();
        EventQueue.invokeAndWait(() -> {
            StudioIdentityExport.choose(image, result -> {
                callbackOnEdt.set(EventQueue.isDispatchThread());
                reply.complete(result);
            }, () -> {
                dialogOnEdt.set(EventQueue.isDispatchThread());
                return selected.toString();
            });
            assertFalse(dialogOnEdt.get());
            image.setRGB(0, 0, 0xff000000);
        });
        assertTrue(reply.get(5, TimeUnit.SECONDS).contains(destination.toString()));
        assertTrue(dialogOnEdt.get());
        assertFalse(callbackOnEdt.get());
        try (var files = Files.list(directory)) {
            assertEquals(List.of(destination), files.toList());
        }
        byte[] png = Files.readAllBytes(destination);
        var restored = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(3, restored.getWidth());
        assertEquals(2, restored.getHeight());
        assertArrayEquals(expected, restored.getRGB(0, 0, 3, 2, null, 0, 3));
        try (var input = new DataInputStream(new ByteArrayInputStream(png))) {
            assertEquals(0x89504e470d0a1a0aL, input.readLong());
            while (input.available() > 0) {
                int size = input.readInt();
                String type = new String(input.readNBytes(4), US_ASCII);
                assertTrue(Set.of("IHDR", "IDAT", "IEND").contains(type), type);
                input.skipNBytes(size + 4L);
            }
        }
    }

    @Test void fullCardMatchesThePreviewWithPrivateContactHidden() throws Exception {
        var preview = StudioIdentityCard.render(Map.of("原文姓名", "合成研究员", "邮箱", "hidden@example.test"), false);
        var publicOnly = StudioIdentityCard.render(Map.of("原文姓名", "合成研究员"), false);
        var file = directory.resolve("展示卡.png");
        var reply = new CompletableFuture<String>();
        StudioIdentityExport.choose(preview, reply::complete, file::toString);
        assertTrue(reply.get(5, TimeUnit.SECONDS).contains(file.toString()));
        var saved = ImageIO.read(file.toFile());
        int width = preview.getWidth(), height = preview.getHeight();
        assertEquals(width, saved.getWidth());
        assertEquals(height, saved.getHeight());
        for (int y = 0; y < height; y++) {
            var row = saved.getRGB(0, y, width, 1, null, 0, width);
            assertArrayEquals(preview.getRGB(0, y, width, 1, null, 0, width), row);
            assertArrayEquals(publicOnly.getRGB(0, y, width, 1, null, 0, width), row);
        }
    }

    @Test void preservesAnExistingPngSuffixAndNeverReplacesAFileAfterAppendingOne() throws Exception {
        var mixed = directory.resolve("另存.PnG");
        assertTrue(choose(mixed::toString).contains(mixed.toString()));
        assertTrue(Files.isRegularFile(mixed));
        assertFalse(Files.exists(directory.resolve("另存.PnG.png")));

        var existing = Files.writeString(directory.resolve("private-name.png"), "keep");
        for (String name : List.of("private-name", "private-name.png")) {
            String result = choose(() -> directory.resolve(name).toString());
            assertTrue(result.contains("未覆盖"));
            assertFalse(result.contains("private-name"));
            assertEquals("keep", Files.readString(existing));
        }
    }

    @Test void cancellationAndErrorsLeaveNoFilesAndDoNotExposePathsOrExceptionDetails() throws Exception {
        assertTrue(choose(() -> null).contains("取消"));
        String error = choose(() -> { throw new IllegalStateException("private-name"); });
        assertTrue(error.contains("无法打开"));
        assertFalse(error.contains("private-name"));
        for (String name : List.of("private-name", directory.resolve("missing/private-name").toString(),
                directory + "/private-name\ninjected", directory + "/private-name/../card")) {
            String result = choose(() -> name);
            assertFalse(result.contains("private-name"));
            assertFalse(result.contains(directory.toString()));
            assertFalse(result.contains("取消"));
        }
        if (GraphicsEnvironment.isHeadless()) {
            var reply = new CompletableFuture<String>();
            StudioIdentityExport.choose(card(), reply::complete);
            assertTrue(reply.get(5, TimeUnit.SECONDS).contains("无法打开"));
        }
        try (var files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test void doubleClickCannotQueueAnotherDialogAndCancellingReleasesThePicker() throws Exception {
        var first = new CompletableFuture<String>();
        var second = new CompletableFuture<String>();
        var opened = new AtomicInteger();
        Supplier<String> cancel = () -> {
            opened.incrementAndGet();
            return null;
        };
        EventQueue.invokeAndWait(() -> {
            StudioIdentityExport.choose(card(), first::complete, cancel);
            StudioIdentityExport.choose(card(), second::complete, cancel);
            assertEquals(0, opened.get());
        });
        assertTrue(first.get(5, TimeUnit.SECONDS).contains("取消"));
        assertTrue(second.get(5, TimeUnit.SECONDS).contains("上一次"));
        assertEquals(1, opened.get());
        assertTrue(choose(cancel).contains("取消"));
        assertEquals(2, opened.get());
    }
}
