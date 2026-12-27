package com.xenoamess.cyan_potion.laevateinn;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

/** A, B, C, D, X and the back share a sheet. Each skin has a separate discard face. */
final class StudioSkinAtlas {
    static final int WIDTH = 224;
    static final int HEIGHT = 278;
    private static final ConcurrentHashMap<StudioCardSkin, BufferedImage> SHEETS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<StudioCardSkin, BufferedImage> DISCARDS = new ConcurrentHashMap<>();

    private static final int PAD = 10;
    private static final ConcurrentHashMap<StudioCardSkin, BufferedImage> SHADOWS = new ConcurrentHashMap<>();

    private StudioSkinAtlas() { }

    static void draw(Graphics2D g, StudioCardSkin skin, String badge, int x, int y) {
        if ("F".equals(badge)) {
            var discard = DISCARDS.computeIfAbsent(skin, style -> read("discard/" + style.key(), 1));
            g.drawImage(discard, x, y, null);
            return;
        }
        int index = switch (badge) {
            case "A" -> 0;
            case "B" -> 1;
            case "C" -> 2;
            case "D" -> 3;
            case "X" -> 4;
            default -> 5;
        };
        var sheet = SHEETS.computeIfAbsent(skin, style -> read(style.key(), 6));
        int sx = index * WIDTH;
        g.drawImage(sheet, x, y, x + WIDTH, y + HEIGHT, sx, 0, sx + WIDTH, HEIGHT, null);
    }

    private static BufferedImage read(String key, int columns) {
        String name = "/art/topic-cards/" + key + ".png";
        try (var stream = StudioSkinAtlas.class.getResourceAsStream(name)) {
            var image = stream == null ? null : ImageIO.read(stream);
            if (image == null || image.getWidth() != columns * WIDTH || image.getHeight() != HEIGHT
                    || columns == 1 && !image.getColorModel().hasAlpha()) {
                throw new IOException("缺少卡牌图片或图片格式无效 " + name);
            }
            return image;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static void shadow(Graphics2D g, StudioCardSkin skin, int x, int y) {
        g.drawImage(SHADOWS.computeIfAbsent(skin, StudioSkinAtlas::shadow), x + 2 - PAD, y + 5 - PAD, null);
    }

    // Follow the silhouette of the matching back, including arched glass and perforated paper.
    private static BufferedImage shadow(StudioCardSkin skin) {
        var mask = new BufferedImage(StudioSkinAtlas.WIDTH + PAD * 2, StudioSkinAtlas.HEIGHT + PAD * 2,
                BufferedImage.TYPE_INT_ARGB_PRE);
        var g = mask.createGraphics();
        try {
            StudioSkinAtlas.draw(g, skin, "", PAD, PAD);
            g.setComposite(AlphaComposite.SrcIn);
            g.setColor(new Color(36, 22, 6, 97));
            g.fillRect(0, 0, mask.getWidth(), mask.getHeight());
        } finally {
            g.dispose();
        }
        float[] blur = {.01f, .04f, .08f, .13f, .16f, .16f, .16f, .13f, .08f, .04f, .01f};
        var horizontal = new ConvolveOp(new Kernel(blur.length, 1, blur)).filter(mask, null);
        return new ConvolveOp(new Kernel(1, blur.length, blur)).filter(horizontal, mask);
    }
}
