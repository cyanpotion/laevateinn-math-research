package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.laevateinn.StudioDrawSubject.*;
import static org.junit.jupiter.api.Assertions.*;

final class StudioSubjectArtTest {
    private static Card card(String field, String evidence) {
        return new Card("id", "图论", "[math.CO] question", field, "", "B", false, false, "",
                evidence, "[math.CO] reason", "", "");
    }

    @Test void everySubjectHasAnExactLeadingTagAndThreeLegacyFieldNames() {
        for (var subject : StudioDrawSubject.values()) {
            var tagged = card(subject == CO ? "数论" : "图论", "[" + subject.code() + "] verified source");
            assertSame(subject, StudioSubjectArt.subject(tagged));
            for (String field : List.of(subject.code(), subject.label, StudioDrawCast.english(subject))) {
                assertSame(subject, StudioSubjectArt.subject(card(field, "old card")), field);
            }
        }
        for (String field : List.of("枚举组合与图论", "图论", "组合数学", "Graph Theory", "枚举组合")) {
            assertSame(CO, StudioSubjectArt.subject(card(field, "")), field);
        }
    }

    @Test void unknownOrAmbiguousSubjectsAndFreeTextNeverSupplyAnImagePath() {
        for (String evidence : List.of(" [math.CO] source", "[math.CO]", "[math.CO]source", "[math.CO]\ttext",
                "[math.co] source", "[math.XY] source", "evidence [math.CO] text", "[math.CO/other] text")) {
            assertNull(StudioSubjectArt.subject(card("数学", evidence)), evidence);
        }
        for (String field : List.of("代数", "几何", "概率与统计", "图论与代数几何", "math.CO,math.PR", "CO", "")) {
            assertNull(StudioSubjectArt.portrait(card(field, "")), field);
        }
        assertNull(StudioSubjectArt.subject(card("图论", "[math.XX] mismatched")));
        assertNull(StudioSubjectArt.portrait((com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card) null));
    }

    @Test void manualPendingAndFrozenFacesKeepTheirOriginalArtworkEvenWithAMarker() {
        for (String grade : List.of("X", "待核", "冻结", "A")) {
            var topic = new Card("id", "title", "question", "图论", "", grade, grade.equals("A"), false, "",
                    "[math.CO] reference", "", "", "");
            assertNull(StudioSubjectArt.subject(topic), grade);
            assertNull(StudioSubjectArt.portrait(topic), grade);
        }
    }

    @Test @Timeout(30)
    void coldDeckOnlyLoadsVisibleSubjectsAndResumesWhenAnotherPageOpens() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(30, 20, BufferedImage.TYPE_INT_RGB), "png", output);
        var bytes = output.toByteArray();
        var workers = new LinkedBlockingQueue<Thread>();
        var paths = new ArrayList<String>();
        var cache = new StudioSubjectArt.Cache(path -> {
            workers.add(Thread.currentThread());
            paths.add(path);
            return new ByteArrayInputStream(bytes);
        });
        for (var subject : List.of(OC, NA)) {
            assertNull(cache.image(subject));
            var worker = workers.take();
            assertNotSame(Thread.currentThread(), worker);
            worker.join();
            assertTrue(workers.isEmpty());
            assertTrue(cache.changed());
            assertNotNull(cache.image(subject));
            assertFalse(cache.changed());
        }
        assertEquals(List.of("/art/draw-pools/OC.png", "/art/draw-pools/NA.png"), paths);
    }

    @Test @Timeout(30)
    void oneWorkerCropsOnlyTheUpperRightAndNeverRetriesMissingAssetsOnRepaint() throws Exception {
        var sample = new BufferedImage(300, 200, BufferedImage.TYPE_INT_RGB);
        var g = sample.createGraphics();
        try {
            g.setColor(Color.GREEN);
            g.fillRect(102, 0, 198, 99);
        } finally {
            g.dispose();
        }
        var output = new ByteArrayOutputStream();
        ImageIO.write(sample, "png", output);
        var bytes = output.toByteArray();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var worker = new AtomicReference<Thread>();
        var paths = new ArrayList<String>();
        var closed = new ArrayList<String>();
        var cache = new StudioSubjectArt.Cache(path -> {
            worker.set(Thread.currentThread());
            paths.add(path);
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            return path.endsWith("/CO.png") ? null : new ByteArrayInputStream(bytes) {
                @Override public void close() throws IOException {
                    closed.add(path);
                    super.close();
                }
            };
        });
        try {
            assertNull(cache.image(CO));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertNotSame(Thread.currentThread(), worker.get());
            for (var subject : StudioDrawSubject.values()) assertNull(cache.galleryImage(subject));
            assertNull(cache.image(OC));
            assertNull(cache.image(AC));
            assertNull(cache.image(OC));
            assertNull(cache.image(CO));
            assertFalse(cache.changed());
        } finally {
            release.countDown();
        }
        worker.get().join();
        assertEquals(List.of("/art/draw-pools/CO.png", "/art/draw-pools/OC.png", "/art/draw-pools/AC.png"),
                paths.subList(0, 3));
        assertEquals(paths.subList(1, paths.size()), closed);
        assertTrue(cache.changed());
        assertFalse(cache.changed());
        var image = cache.image(AC);
        assertSame(image, cache.galleryImage(AC));
        assertEquals(Color.GREEN.getRGB(), image.getRGB(0, 0));
        assertEquals(Color.GREEN.getRGB(), image.getRGB(image.getWidth() - 1, image.getHeight() - 1));
        for (int i = 0; i < 100; i++) {
            assertNull(cache.image(CO));
            assertSame(image, cache.image(AC));
            cache.warmup();
        }
        assertEquals(StudioDrawSubject.values().length, paths.size());
        assertEquals(paths.size(), new HashSet<>(paths).size());
        assertFalse(cache.changed());
    }

    @Test @Timeout(30)
    void allBundledPortraitsAreSmallTwoToOneTexturesReusedAcrossCards() throws Exception {
        StudioSubjectArt.warmup();
        var textures = new HashSet<BufferedImage>();
        for (var subject : StudioDrawSubject.values()) {
            var topic = card(subject.code(), "");
            BufferedImage image;
            while ((image = StudioSubjectArt.portrait(topic)) == null) Thread.sleep(5);
            assertEquals(384, image.getWidth());
            assertEquals(192, image.getHeight());
            assertTrue(textures.add(image), subject.code());
            assertSame(image, StudioSubjectArt.portrait(card("", "[" + subject.code() + "] reference")));
        }
        assertEquals(32, textures.size());
    }
}
