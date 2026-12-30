package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Card faces share the bundled character art. The game thread only reads small, completed textures. */
final class StudioSubjectArt {
    private static final int WIDTH = 384, HEIGHT = WIDTH / 2;
    private static final Map<String, StudioDrawSubject> FIELDS = fields();
    private static final Cache PORTRAITS = new Cache(StudioSubjectArt.class::getResourceAsStream);

    private StudioSubjectArt() {}

    private static Map<String, StudioDrawSubject> fields() {
        var names = new HashMap<String, StudioDrawSubject>();
        for (var subject : StudioDrawSubject.values()) {
            names.put(subject.code(), subject);
            names.put(subject.label, subject);
            names.put(StudioDrawCast.english(subject), subject);
        }
        return Map.copyOf(names);
    }

    static StudioDrawSubject subject(Card card) {
        if (card == null || card.manual() || card.pendingReview()
                || "冻结".equals(card.grade()) || "X".equals(card.grade())) return null;
        String evidence = card.evidence();
        if (evidence != null && evidence.startsWith("[math.")) {
            return evidence.startsWith("] ", 8) ? FIELDS.get(evidence.substring(1, 8)) : null;
        }
        String field = card.field();
        if (field == null) return null;
        return switch (field) {
            case "枚举组合与图论", "图论", "枚举组合", "组合与图论", "组合数学与图论", "组合学", "极值图论",
                 "Graph Theory", "Enumerative Combinatorics" -> StudioDrawSubject.CO;
            case "概率", "随机过程" -> StudioDrawSubject.PR;
            case "统计学", "数理统计" -> StudioDrawSubject.ST;
            case "偏微分方程" -> StudioDrawSubject.AP;
            case "常微分方程" -> StudioDrawSubject.CA;
            case "复分析" -> StudioDrawSubject.CV;
            case "初等数论", "解析数论", "代数数论" -> StudioDrawSubject.NT;
            case "数值计算" -> StudioDrawSubject.NA;
            case "最优化", "最优控制" -> StudioDrawSubject.OC;
            default -> FIELDS.get(field);
        };
    }

    static BufferedImage portrait(Card card) {
        var subject = subject(card);
        return subject == null ? null : PORTRAITS.image(subject);
    }

    // The mixed-pool banner shows every subject. Keep that pass behind individual card requests.
    static BufferedImage portrait(StudioDrawSubject subject) { return PORTRAITS.galleryImage(subject); }

    static void warmup() { PORTRAITS.warmup(); }
    static boolean changed() { return PORTRAITS.changed(); }

    /** One decoder at a time, with a single attempt per immutable resource. */
    static final class Cache {
        private final StudioDrawArtwork.Resources resources;
        private final AtomicReferenceArray<BufferedImage> images =
                new AtomicReferenceArray<>(StudioDrawSubject.values().length);
        private final AtomicBoolean dirty = new AtomicBoolean();
        private final EnumSet<StudioDrawSubject> remaining = EnumSet.allOf(StudioDrawSubject.class);
        private final ArrayDeque<StudioDrawSubject> visible = new ArrayDeque<>();
        private boolean warming, loading;

        Cache(StudioDrawArtwork.Resources resources) { this.resources = resources; }

        BufferedImage image(StudioDrawSubject subject) {
            var image = images.get(subject.ordinal());
            if (image == null) request(subject);
            return image;
        }

        BufferedImage galleryImage(StudioDrawSubject subject) {
            var image = images.get(subject.ordinal());
            if (image == null) warmup();
            return image;
        }

        private synchronized void request(StudioDrawSubject subject) {
            if (!remaining.remove(subject)) return;
            visible.addLast(subject);
            startWorker();
        }

        synchronized void warmup() {
            if (warming || remaining.isEmpty()) return;
            warming = true;
            startWorker();
        }

        private void startWorker() {
            if (loading) return;
            loading = true;
            Thread.ofVirtual().name("topic-card-portraits").start(this::load);
        }

        private synchronized StudioDrawSubject next() {
            if (!visible.isEmpty()) return visible.removeFirst();
            if (warming && !remaining.isEmpty()) {
                var subject = remaining.iterator().next();
                remaining.remove(subject);
                return subject;
            }
            loading = false;
            return null;
        }

        boolean changed() { return dirty.getAndSet(false); }

        private void load() {
            StudioDrawSubject subject;
            while ((subject = next()) != null) {
                String path = "/art/draw-pools/" + subject.name() + ".png";
                try (var stream = resources.open(path)) {
                    if (stream == null) throw new IOException("Missing portrait");
                    try (var input = new MemoryCacheImageInputStream(stream)) {
                        images.set(subject.ordinal(), read(input));
                        dirty.set(true);
                    }
                } catch (IOException | RuntimeException e) {
                    System.getLogger(StudioSubjectArt.class.getName()).log(System.Logger.Level.WARNING,
                            "题卡立绘不可用 " + path + "（" + e.getClass().getSimpleName() + "）");
                } catch (OutOfMemoryError exhausted) {
                    // Keep the original card face for the remaining subjects.
                    synchronized (this) {
                        remaining.clear();
                        visible.clear();
                        loading = false;
                    }
                    return;
                }
            }
        }
    }

    private static BufferedImage read(MemoryCacheImageInputStream input) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName("png").next();
        try {
            reader.setInput(input, true, true);
            int w = reader.getWidth(0), h = reader.getHeight(0);
            // The face sits near (0.67, 0.28). Keep the hairline, shoulders and room for the badge.
            int half = Math.min(h, Math.round(w * .33f));
            var params = reader.getDefaultReadParam();
            params.setSourceRegion(new Rectangle(w - half * 2, 0, half * 2, half));
            var crop = reader.read(0, params);
            var result = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
            var g = result.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.drawImage(crop, 0, 0, WIDTH, HEIGHT, null);
            } finally {
                g.dispose();
                crop.flush();
            }
            return result;
        } finally {
            reader.dispose();
        }
    }
}
