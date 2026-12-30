package com.xenoamess.cyan_potion.laevateinn;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

/** One decoder and one bounded cache serve both pool scenes and individual portraits. */
final class StudioDrawArtwork {
    private static final int RETAINED = 3;

    @FunctionalInterface
    interface Resources {
        InputStream open(String path) throws IOException;
    }

    private final Resources resources;
    private final Consumer<String> warning;
    private final LinkedHashMap<Enum<?>, BufferedImage> recent = new LinkedHashMap<>(4, .75f, true);
    private final HashSet<Enum<?>> unavailable = new HashSet<>();
    private Enum<?> requested;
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

    BufferedImage image(StudioDrawSubject subject) { return request(subject); }

    BufferedImage scene(StudioDrawPool pool) { return request(pool); }

    private synchronized BufferedImage request(Enum<?> key) {
        if (requested != key) {
            requested = key;
            dirty = false;
        }
        if (key == null || unavailable.contains(key)) return null;
        var image = recent.get(key);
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
            Enum<?> key;
            synchronized (this) {
                key = requested;
                if (key == null || unavailable.contains(key) || recent.containsKey(key)) {
                    loading = false;
                    return;
                }
            }
            var image = read(key);
            synchronized (this) {
                if (image == null) {
                    // Bundled resources are immutable for this session. Don't retry on every frame.
                    unavailable.add(key);
                } else if (requested == key) {
                    recent.put(key, image);
                    if (recent.size() > RETAINED) recent.pollFirstEntry();
                    dirty = true;
                }
            }
        }
    }

    private BufferedImage read(Enum<?> key) {
        String directory = key instanceof StudioDrawPool ? "/art/draw-pools/scenes/" : "/art/draw-pools/";
        String path = directory + key.name() + ".png";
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
