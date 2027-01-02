package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Locale;
import javax.imageio.ImageIO;

/** Row-major order in the five-column portrait atlas. Does not change the transcript or prompt. */
enum StudioMood {
    LISTENING, HAPPY, SHY, WINK, CALM,
    THINKING, FOCUSED, PUZZLED, INSIGHT, CURIOUS,
    WORRIED, FRUSTRATED, SAD, DETERMINED, TIRED,
    DELIGHTED, PROUD, RELIEVED, SLEEPY, ENCOURAGING;

    private static final class Atlas {
        static final BufferedImage IMAGE = read();

        static BufferedImage read() {
            try (var stream = StudioMood.class.getResourceAsStream("/art/studio-faces.png")) {
                if (stream == null) return null;
                return ImageIO.read(stream);
            } catch (IOException missing) {
                return null;
            }
        }
    }

    static StudioMood chat(StudioChat chat) {
        if (chat.attachments().open()) return FOCUSED;
        if (chat.history) return CALM;
        if (chat.busy()) return chat.partial.isEmpty() ? THINKING : FOCUSED;
        var turns = chat.dialogue.turns();
        return turns.isEmpty() ? LISTENING : reply(turns.getLast().answer());
    }

    static StudioMood reply(String line) {
        // Interpret only the opening of the displayed answer. An old quoted paragraph should not drive reactions.
        String text = line.substring(0, Math.min(line.length(), 180)).strip().toLowerCase(Locale.ROOT);
        if (has(text, "晚安", "好梦", "good night", "sleep well")) return SLEEPY;
        if (has(text, "休息一下", "累了", "take a break", "tired")) return TIRED;
        if (has(text, "害羞", "不好意思", "blushing", "flattered")) return SHY;
        if (has(text, "开个玩笑", "猜猜看", "just kidding", "take a guess")) return WINK;
        if (has(text, "哈哈", "太开心", "haha", "so happy")) return HAPPY;
        if (has(text, "抱歉", "很遗憾", "sorry", "unfortunately")) return SAD;
        if (has(text, "担心", "小心", "注意风险", "careful", "worried")) return WORRIED;
        if (has(text, "卡住", "又失败", "stuck", "failed again")) return FRUSTRATED;
        if (has(text, "不确定", "不太明白", "unclear", "not sure")) return PUZZLED;
        if (has(text, "太棒", "恭喜", "congratulations", "brilliant")) return DELIGHTED;
        if (has(text, "做到了", "证明完毕", "we did it", "proved it")) return PROUD;
        if (has(text, "终于", "解决了", "finally", "resolved")) return RELIEVED;
        if (has(text, "反例", "原来如此", "想到了", "counterexample", "aha!")) return INSIGHT;
        if (has(text, "没关系", "别急", "慢慢来", "no rush", "take your time")) return ENCOURAGING;
        if (has(text, "再试", "重新开始", "try again", "start over")) return DETERMINED;
        if (has(text, "为什么", "有意思", "what if", "interesting", "？", "?")) return CURIOUS;
        if (has(text, "想一想", "consider", "let’s think", "let's think")) return THINKING;
        if (has(text, "证明", "定理", "proof", "theorem")) return FOCUSED;
        return LISTENING;
    }

    private static boolean has(String text, String... phrases) {
        for (String word : phrases) if (text.contains(word)) return true;
        return false;
    }

    void paint(Graphics2D destination, int x, int y, int size) {
        var image = Atlas.IMAGE;
        if (image == null) return;
        var g = (Graphics2D) destination.create();
        try {
            var circle = new Ellipse2D.Double(x, y, size, size);
            var oldClip = g.getClip();
            g.clip(circle);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            int col = ordinal() % 5, row = ordinal() / 5;
            int w = image.getWidth(), h = image.getHeight();
            g.drawImage(image, x, y, x + size, y + size, col * w / 5 + 3, row * h / 4 + 3,
                    (col + 1) * w / 5 - 3, (row + 1) * h / 4 - 3, null);
            g.setClip(oldClip);
            g.setColor(new Color(0xe5bc75));
            g.setStroke(new BasicStroke(1.75f));
            g.draw(circle);
        } finally {
            g.dispose();
        }
    }
}
