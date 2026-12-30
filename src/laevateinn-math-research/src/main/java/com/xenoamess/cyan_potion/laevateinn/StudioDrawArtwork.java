package com.xenoamess.cyan_potion.laevateinn;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

/** One decoder follows the latest subject. Painting never waits for a resource or a PNG decode. */
final class StudioDrawArtwork {
    private static final int RETAINED = 3;

    @FunctionalInterface
    interface Resources {
        InputStream open(String path) throws IOException;
    }

    private final Resources resources;
    private final Consumer<String> warning;
    private final LinkedHashMap<StudioDrawSubject, BufferedImage> recent = new LinkedHashMap<>(4, .75f, true);
    private final EnumSet<StudioDrawSubject> unavailable = EnumSet.noneOf(StudioDrawSubject.class);
    private StudioDrawSubject requested;
    private boolean loading, dirty;

    StudioDrawArtwork() { this(StudioDrawArtwork.class::getResourceAsStream); }

    StudioDrawArtwork(Resources resources) {
        this(resources, message -> System.getLogger(StudioDrawArtwork.class.getName())
                .log(System.Logger.Level.WARNING, message));
    }

    StudioDrawArtwork(Resources resources, Consumer<String> warning) {
        this.resources = resources;
        this.warning = warning;
    }

    synchronized BufferedImage image(StudioDrawSubject subject) {
        if (requested != subject) {
            requested = subject;
            dirty = false;
        }
        if (subject == null || unavailable.contains(subject)) return null;
        var image = recent.get(subject);
        if (image == null && !loading) {
            loading = true;
            Thread.ofVirtual().name("draw-pool-art").start(this::load);
        }
        return image;
    }

    synchronized boolean changed() {
        boolean refresh = dirty;
        dirty = false;
        return refresh;
    }

    private void load() {
        for (;;) {
            StudioDrawSubject subject;
            synchronized (this) {
                subject = requested;
                if (subject == null || unavailable.contains(subject) || recent.containsKey(subject)) {
                    loading = false;
                    return;
                }
            }
            var image = read(subject);
            synchronized (this) {
                if (image == null) {
                    // Bundled resources are immutable for this session. Don't retry on every frame.
                    unavailable.add(subject);
                } else if (requested == subject) {
                    recent.put(subject, image);
                    if (recent.size() > RETAINED) recent.pollFirstEntry();
                    dirty = true;
                }
            }
        }
    }

    private BufferedImage read(StudioDrawSubject subject) {
        String path = "/art/draw-pools/" + subject.name() + ".png";
        String reason;
        try (var input = resources.open(path)) {
            var image = input == null ? null : ImageIO.read(input);
            if (image != null) return image;
            reason = input == null ? "缺少资源" : "无法识别图片格式";
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            reason = failure.getClass().getSimpleName();
        }
        warning.accept("抽卡立绘加载失败 " + path + "（" + reason + "）");
        return null;
    }
}
