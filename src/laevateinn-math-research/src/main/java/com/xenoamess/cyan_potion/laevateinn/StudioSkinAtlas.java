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

/** Immutable tiles in A, B, C, D, X, back order. Player content is always drawn separately. */
final class StudioSkinAtlas {
    static final int WIDTH = 224;
    static final int HEIGHT = 278;
    private static final ConcurrentHashMap<StudioCardSkin, BufferedImage> SHEETS = new ConcurrentHashMap<>();

    private static final int PAD = 10;
    private static final ConcurrentHashMap<StudioCardSkin, BufferedImage> SHADOWS = new ConcurrentHashMap<>();

    private StudioSkinAtlas() { }

    static void draw(Graphics2D g, StudioCardSkin skin, String badge, int x, int y) {
        int index = switch (badge) {
            case "A" -> 0;
            case "B" -> 1;
            case "C" -> 2;
            case "D" -> 3;
            case "X" -> 4;
            default -> 5;
        };
        var sheet = SHEETS.computeIfAbsent(skin, StudioSkinAtlas::read);
        int sx = index * WIDTH;
        g.drawImage(sheet, x, y, x + WIDTH, y + HEIGHT, sx, 0, sx + WIDTH, HEIGHT, null);
    }

    private static BufferedImage read(StudioCardSkin skin) {
        String name = "/art/topic-cards/" + skin.key() + ".png";
        try (var stream = StudioSkinAtlas.class.getResourceAsStream(name)) {
            var image = stream == null ? null : ImageIO.read(stream);
            if (image == null || image.getWidth() != 6 * WIDTH || image.getHeight() != HEIGHT) {
                throw new IOException("缺少卡牌图集或图集尺寸无效 " + name);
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
