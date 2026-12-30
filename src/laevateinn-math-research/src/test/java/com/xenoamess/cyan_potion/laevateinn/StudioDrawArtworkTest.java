package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.StudioDrawPool.*;
import static com.xenoamess.cyan_potion.laevateinn.StudioDrawSubject.*;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawArtworkTest {
    private static final Duration WAIT = Duration.ofSeconds(5);

    @Test void scenesAndPortraitsShareOneDecoderAndOnlyPublishTheLatestChoice() throws Exception {
        var first = new CountDownLatch(1);
        var last = new CountDownLatch(1);
        var opened = new LinkedBlockingQueue<String>();
        var red = png(0xFFFF0000);
        var blue = png(0xFF0000FF);
        var caller = Thread.currentThread();
        var art = new StudioDrawArtwork(path -> {
            assertNotSame(caller, Thread.currentThread());
            opened.add(path);
            boolean mixed = path.endsWith("/MIXED.png");
            await(mixed ? first : last);
            return new ByteArrayInputStream(mixed ? red : blue);
        });
        try {
            assertNull(art.scene(MIXED));
            assertEquals("/art/draw-pools/scenes/MIXED.png", opened.poll(5, TimeUnit.SECONDS));
            assertNull(art.image(AC));
            assertNull(art.scene(ALGEBRA));
            assertNull(art.scene(GEOMETRY));
            assertTrue(opened.isEmpty());
            first.countDown();
            assertEquals("/art/draw-pools/scenes/GEOMETRY.png", opened.poll(5, TimeUnit.SECONDS));
            assertFalse(art.changed());
            assertNull(art.scene(GEOMETRY));
            last.countDown();
            var scene = publishedScene(art, GEOMETRY);
            assertEquals(0xFF0000FF, scene.getRGB(0, 0));
            assertSame(scene, art.scene(GEOMETRY));
            assertTrue(opened.isEmpty());
        } finally {
            first.countDown();
            last.countDown();
        }
    }

    @Test void scenesUseTheSameThreeImageBudgetAsPortraits() throws Exception {
        var bytes = png(0xFF26CF75);
        var art = new StudioDrawArtwork(path -> new ByteArrayInputStream(bytes));
        assertNull(art.scene(MIXED));
        var mixed = publishedScene(art, MIXED);
        assertNull(art.image(AC));
        var portrait = published(art, AC);
        assertNull(art.scene(ALGEBRA));
        var algebra = publishedScene(art, ALGEBRA);
        assertNotSame(algebra, portrait);
        assertSame(mixed, art.scene(MIXED));
        assertNull(art.scene(NUMBER));
        var number = publishedScene(art, NUMBER);
        assertSame(algebra, art.scene(ALGEBRA));
        assertSame(mixed, art.scene(MIXED));
        assertSame(number, art.scene(NUMBER));
        assertFalse(art.changed());
        assertNull(art.image(AC));
        assertNotSame(portrait, published(art, AC));
    }

    @Test void aMissingSceneWarnsOnlyOnceAndDoesNotDisableItsPortrait() throws Exception {
        var bytes = png(0xFF26CF75);
        var paths = new LinkedBlockingQueue<String>();
        var warnings = new LinkedBlockingQueue<String>();
        var art = new StudioDrawArtwork(path -> {
            paths.add(path);
            return path.contains("/scenes/") ? null : new ByteArrayInputStream(bytes);
        }, warnings::add);
        assertNull(art.scene(ALGEBRA));
        var warning = warnings.poll(5, TimeUnit.SECONDS);
        assertNotNull(warning);
        assertTrue(warning.contains("/art/draw-pools/scenes/ALGEBRA.png"));
        assertNull(art.image(AC));
        var portrait = published(art, AC);
        for (int frame = 0; frame < 30; frame++) assertNull(art.scene(ALGEBRA));
        assertSame(portrait, art.image(AC));
        assertEquals(List.of("/art/draw-pools/scenes/ALGEBRA.png", "/art/draw-pools/AC.png"), List.copyOf(paths));
        assertTrue(warnings.isEmpty());
        assertNull(art.scene(null));
    }

    @Test void rapidNavigationKeepsOneDecoderAndPublishesOnlyTheMostRecentSubject() throws Exception {
        var red = png(0xFFFF0000);
        var blue = png(0xFF0000FF);
        var opened = new LinkedBlockingQueue<String>();
        var first = new CountDownLatch(1);
        var last = new CountDownLatch(1);
        var caller = Thread.currentThread();
        var art = new StudioDrawArtwork(path -> {
            assertNotSame(caller, Thread.currentThread());
            opened.add(path);
            boolean initial = path.endsWith("/AC.png");
            await(initial ? first : last);
            return new ByteArrayInputStream(initial ? red : blue);
        });
        try {
            assertFalse(art.changed());
            assertNull(art.image(AC));
            assertEquals("/art/draw-pools/AC.png", opened.poll(5, TimeUnit.SECONDS));
            for (var subject : StudioDrawSubject.values()) assertNull(art.image(subject));
            assertNull(art.image(OC));
            assertTrue(opened.isEmpty());
            first.countDown();
            assertEquals("/art/draw-pools/OC.png", opened.poll(5, TimeUnit.SECONDS));
            assertFalse(art.changed());
            assertNull(art.image(OC));
            last.countDown();
            var image = published(art, OC);
            assertEquals(0xFF0000FF, image.getRGB(0, 0));
            assertSame(image, art.image(OC));
            assertTrue(opened.isEmpty());
        } finally {
            first.countDown();
            last.countDown();
        }
    }

    @Test void cachedSelectionOrLeavingForTheMixedPoolInvalidatesAnInFlightPortrait() throws Exception {
        var bytes = png(0xFF26CF75);
        for (boolean leave : List.of(false, true)) {
            var gate = new CountDownLatch(1);
            var started = new LinkedBlockingQueue<Thread>();
            var art = new StudioDrawArtwork(path -> {
                if (path.endsWith("/NT.png")) {
                    started.add(Thread.currentThread());
                    await(gate);
                }
                return new ByteArrayInputStream(bytes);
            });
            assertNull(art.image(AC));
            var cached = published(art, AC);
            assertNull(art.image(NT));
            var decoder = started.poll(5, TimeUnit.SECONDS);
            assertNotNull(decoder);
            try {
                if (leave) assertNull(art.image(null));
                else assertSame(cached, art.image(AC));
            } finally {
                gate.countDown();
            }
            assertTrue(decoder.join(WAIT));
            assertFalse(art.changed());
            assertSame(cached, art.image(AC));
        }
    }

    @Test void retainsOnlyTheCurrentPortraitAndTwoRecentlyUsedOnes() throws Exception {
        var bytes = png(0xFFAA22BB);
        var art = new StudioDrawArtwork(path -> new ByteArrayInputStream(bytes));
        assertNull(art.image(AC));
        var ac = published(art, AC);
        assertNull(art.image(CT));
        var ct = published(art, CT);
        assertNull(art.image(GR));
        var gr = published(art, GR);
        assertSame(ac, art.image(AC));
        assertFalse(art.changed());
        assertNull(art.image(KT));
        var kt = published(art, KT);
        assertSame(gr, art.image(GR));
        assertSame(ac, art.image(AC));
        assertSame(kt, art.image(KT));
        assertNull(art.image(CT));
        assertNotSame(ct, published(art, CT));
    }

    @Test void missingDamagedAndUnreadableResourcesAreRememberedWithoutDisablingOtherSubjects() throws Exception {
        var bytes = png(0xFFFFAA00);
        var attempts = new LinkedBlockingQueue<Thread>();
        var warnings = new LinkedBlockingQueue<String>();
        var art = new StudioDrawArtwork(path -> {
            attempts.add(Thread.currentThread());
            return switch (path) {
                case "/art/draw-pools/AC.png" -> null;
                case "/art/draw-pools/CT.png" -> new ByteArrayInputStream(new byte[]{1, 2, 3});
                case "/art/draw-pools/GR.png" -> throw new IOException("unreadable");
                default -> new ByteArrayInputStream(bytes);
            };
        }, warnings::add);
        for (var missing : List.of(AC, CT, GR)) {
            assertNull(art.image(missing));
            var decoder = attempts.poll(5, TimeUnit.SECONDS);
            assertNotNull(decoder);
            assertTrue(decoder.join(WAIT));
            assertTrue(warnings.remove().contains("/art/draw-pools/" + missing.name() + ".png"));
            assertFalse(art.changed());
            for (int frame = 0; frame < 30; frame++) assertNull(art.image(missing));
        }
        assertNull(art.image(QA));
        assertEquals(0xFFFFAA00, published(art, QA).getRGB(0, 0));
        assertEquals(1, attempts.size());
        assertTrue(warnings.isEmpty());
    }

    private static BufferedImage published(StudioDrawArtwork art, StudioDrawSubject subject) {
        awaitChange(art);
        var image = art.image(subject);
        assertNotNull(image);
        return image;
    }

    private static BufferedImage publishedScene(StudioDrawArtwork art, StudioDrawPool pool) {
        awaitChange(art);
        var image = art.scene(pool);
        assertNotNull(image);
        return image;
    }

    private static void awaitChange(StudioDrawArtwork art) {
        assertTimeoutPreemptively(WAIT, () -> {
            while (!art.changed()) Thread.sleep(2);
        });
        assertFalse(art.changed());
    }

    private static void await(CountDownLatch gate) throws IOException {
        try {
            if (!gate.await(5, TimeUnit.SECONDS)) throw new IOException("blocked decoder");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    private static byte[] png(int color) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, color);
        assertTrue(ImageIO.write(image, "png", bytes));
        return bytes.toByteArray();
    }
}
