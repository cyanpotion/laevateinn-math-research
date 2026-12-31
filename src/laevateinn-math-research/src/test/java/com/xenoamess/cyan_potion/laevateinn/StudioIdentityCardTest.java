package com.xenoamess.cyan_potion.laevateinn;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioIdentityCardTest {
    private static final Map<String, String> AUTHOR = Map.of(
            "原文姓名", "沈知微", "英文署名", "Zhiwei Shen", "机构", "星屿大学",
            "院系", "数学与计算科学学院", "职务", "副教授", "ORCID", "0000-0000-0000-0000",
            "邮箱", "zhiwei.shen@example.invalid");

    private static int[] pixels(Map<String, String> fields, boolean mail) {
        var image = StudioIdentityCard.render(fields, mail);
        return ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    }

    @Test void defaultCardNeverReadsPrivateFieldsOrTheMailbox() {
        var privateCard = new HashMap<>(AUTHOR) {
            @Override public String get(Object key) {
                assertTrue(Set.of("原文姓名", "英文署名", "机构", "院系", "职务", "ORCID").contains(key), key.toString());
                return super.get(key);
            }
        };
        for (var key : Set.of("别名", "昵称", "博士专用称呼", "莱雯婷专用称呼", "英文称呼", "名", "姓", "Title", "地址", "机构地址",
                "实验室", "其他机构", "城市", "州省", "国家或地区", "邮编", "署名顺序", "独立研究者", "通信作者")) {
            privateCard.put(key, "私人信息");
        }
        var publicCard = new HashMap<>(AUTHOR);
        publicCard.remove("邮箱");
        var expected = pixels(publicCard, false);
        assertTrue(Arrays.equals(expected, pixels(privateCard, false)));
        assertTrue(Arrays.equals(expected, pixels(publicCard, true)));
        assertFalse(Arrays.equals(expected, pixels(AUTHOR, true)));
    }

    @Test void onlyExplicitDisplayValuesAffectTheCard() {
        var reference = pixels(AUTHOR, true);
        var values = new HashMap<>(AUTHOR);
        values.put("ORCID", "https://orcid.org/" + AUTHOR.get("ORCID"));
        values.put("莱雯婷专用称呼", "私有称呼");
        values.put("别名", "本人私有别名");
        values.put("地址", "私人通信地址");
        assertTrue(Arrays.equals(reference, pixels(values, true)));
        for (var key : AUTHOR.keySet()) {
            var changed = new HashMap<>(AUTHOR);
            changed.put(key, switch (key) {
                case "ORCID" -> "0000-0000-0000-0001";
                case "邮箱" -> "other@example.invalid";
                default -> "另一份资料";
            });
            assertFalse(Arrays.equals(reference, pixels(changed, true)), key);
        }
    }

    @Test void absentNameUsesOnlyTheResearcherPlaceholder() {
        var blank = pixels(Map.of(), false);
        assertTrue(Arrays.equals(blank, pixels(Map.of("原文姓名", "研究员"), false)));
        assertTrue(Arrays.equals(blank, pixels(Map.of("别名", "秘密", "昵称", "私人昵称", "原文姓名", "\u00a0\u200d",
                "机构", "　", "ORCID", "", "邮箱", "  "), true)));
        assertFalse(Arrays.equals(blank, pixels(Map.of("英文署名", "A. Lin"), false)));
    }

    @Test void wholePngScansWithEveryFilledFieldEvenWhenThePrintedMailboxIsHidden() throws Exception {
        var fields = new LinkedHashMap<String, String>();
        for (var line : IdentityBook.blankTemplate().lines().toList()) {
            if (line.startsWith("#") || !line.endsWith("=")) continue;
            var key = line.substring(0, line.length() - 1);
            fields.put(key, AUTHOR.getOrDefault(key, "测试值" + fields.size()));
        }
        fields.put("ORCID", "https://orcid.org/" + AUTHOR.get("ORCID"));
        assertTrue(fields.containsKey("莱雯婷专用称呼"));
        assertFalse(fields.containsKey("博士专用称呼"));
        var preview = StudioIdentityCard.render(fields, false, true);
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(preview, "PNG", bytes));
        var exported = ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
        int w = exported.getWidth(), h = exported.getHeight();
        assertEquals(fields.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList(),
                scan(exported, Map.of()).lines().toList());

        // With the QR disabled, no private pixels should persist in either cached layout.
        var plain = StudioIdentityCard.render(fields, false, false);
        assertArrayEquals(pixels(AUTHOR, false), ((DataBufferInt) plain.getRaster().getDataBuffer()).getData());
        assertArrayEquals(plain.getRGB(550, 0, w - 550, h, null, 0, w - 550),
                exported.getRGB(550, 0, w - 550, h, null, 0, w - 550));
    }

    @Test void denseQrRetainsAllModulesAndItsQuietZone() throws Exception {
        var fields = Map.of("地址", "试".repeat(960));
        var card = StudioIdentityCard.render(fields, true, true);
        var qr = StudioIdentityQr.render(fields);
        assertArrayEquals(qr.getRGB(0, 0, 400, 400, null, 0, 400),
                card.getRGB(64, 482, 400, 400, null, 0, 400));
        // With two pixels per module, a quick scan can skip over the finder patterns.
        assertEquals("地址=" + fields.get("地址"), scan(card, Map.of(DecodeHintType.TRY_HARDER, true)));
    }

    private static String scan(BufferedImage image, Map<DecodeHintType, ?> hints) throws Exception {
        int w = image.getWidth(), h = image.getHeight();
        var source = new RGBLuminanceSource(w, h, image.getRGB(0, 0, w, h, null, 0, w));
        return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)), hints).getText();
    }

    @Test void oversizedQrRaisesAnErrorInsteadOfTruncatingTheFormOrFallingBack() {
        var fields = new HashMap<>(AUTHOR);
        fields.put("地址", "长".repeat(4096));
        assertThrows(IllegalArgumentException.class, () -> StudioIdentityCard.render(fields, true, true));
        assertArrayEquals(pixels(AUTHOR, true), pixels(fields, true));
    }

    @Test void oversizedFieldsStayOnPaperAndKeepTheEndOfALongMailbox() {
        var fields = new HashMap<>(AUTHOR);
        for (String key : Set.of("机构", "院系", "职务", "原文姓名")) fields.put(key, "应用数学研究".repeat(675));
        fields.put("英文署名", "Andre\u0301a".repeat(570));
        var prefix = "w".repeat(64) + "@" + ("w".repeat(63) + ".").repeat(2) + "w".repeat(60);
        fields.put("邮箱", prefix + "a");
        var longCard = pixels(fields, true);
        fields.put("邮箱", prefix + "z");
        assertFalse(Arrays.equals(longCard, pixels(fields, true)), "Last email character must remain visible");
        var blank = pixels(Map.of(), false);
        int changed = 0;
        for (int i = 0; i < longCard.length; i++) {
            if (longCard[i] == blank[i]) continue;
            changed++;
            int x = i % 1600, y = i / 1600;
            if (x < 580 || x > 1520 || y < 70 || y > 930) fail("Ink outside the writing area at " + x + ", " + y);
        }
        assertTrue(changed > 1000);
    }

    @Test void previewIsOpaqueAndExportCannotModifyTheNextCard() throws Exception {
        BufferedImage first = StudioIdentityCard.render(AUTHOR, false);
        assertEquals(1600, first.getWidth());
        assertEquals(1000, first.getHeight());
        assertFalse(first.getColorModel().hasAlpha());
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(first, "PNG", bytes));
        var exported = ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
        first.setRGB(82, 135, ~first.getRGB(82, 135));
        var next = StudioIdentityCard.render(AUTHOR, false);
        assertNotSame(next, first);
        assertNotEquals(first.getRGB(82, 135), next.getRGB(82, 135));
        for (int y = 0; y < next.getHeight(); y++) {
            assertTrue(Arrays.equals(exported.getRGB(0, y, 1600, 1, null, 0, 1600),
                    next.getRGB(0, y, 1600, 1, null, 0, 1600)));
        }
    }
}
