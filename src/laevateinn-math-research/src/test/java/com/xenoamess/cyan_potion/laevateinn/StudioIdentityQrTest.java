package com.xenoamess.cyan_potion.laevateinn;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class StudioIdentityQrTest {
    private static String scan(BufferedImage image) throws Exception {
        assertEquals(400, image.getWidth());
        assertEquals(400, image.getHeight());
        int[] rgb = image.getRGB(0, 0, 400, 400, null, 0, 400);
        var source = new RGBLuminanceSource(400, 400, rgb);
        return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source))).getText();
    }

    @Test void aScannerReadsAllTwentyFiveFieldsInTemplateOrderWithoutExtraMetadata() throws Exception {
        String expected = """
                别名=通信卡
                英文署名=Zoë O’Neil
                机构=Example University
                邮箱=author+id=1@example.invalid
                ORCID=0000-0000-0000-001X
                Title=Dr.
                地址=12 Example St. #2
                名=Zoë
                姓=O’Neil
                原文姓名=佐伊
                署名顺序=2
                院系=数学系
                实验室=图论组
                其他机构=School B
                机构地址=North Campus
                职务=研究员
                独立研究者=否
                通信作者=是
                城市=東京
                州省=Québec
                邮编=01234
                国家或地区=Canada
                昵称=🧮
                莱雯婷专用称呼=小佐
                英文称呼=Z.""";
        var values = new LinkedHashMap<String, String>();
        for (String line : expected.lines().toList().reversed()) {
            int split = line.indexOf('=');
            values.put(line.substring(0, split), line.substring(split + 1));
        }
        assertEquals(25, values.size());
        values.put("path", "not-for-export");
        values.put("# 请保留卡片版本", "not-for-export");
        assertEquals(expected, scan(StudioIdentityQr.render(values)));
    }

    @Test void scanningAnEditedLegacyCardShowsOnlyTheNewLabel(@TempDir Path profile) throws Exception {
        var book = new IdentityBook(profile);
        book.save("别名=甲\nTitle=博士\n博士专用称呼=林博士");
        var fields = new StudioIdentityFields(book);
        assertEquals("别名=甲\nTitle=博士\n莱雯婷专用称呼=林博士", scan(StudioIdentityQr.render(fields.preview())));
        fields.set("莱雯婷专用称呼", "博士专用称呼=原文");
        assertEquals("别名=甲\nTitle=博士\n莱雯婷专用称呼=博士专用称呼=原文", scan(StudioIdentityQr.render(fields.preview())));
    }

    @Test void scannedPreviewPreservesTheTypedSpellingButOmitsInheritedAndEmptyValues(@TempDir Path profile)
            throws Exception {
        var book = new IdentityBook(profile);
        var fields = new StudioIdentityFields(book);
        assertEquals("身份卡（空白）", scan(StudioIdentityQr.render(fields.preview())));
        fields.set("英文署名", "  A = B  ");
        fields.set("ORCID", "0000-0000-0000-001X");
        fields.set("邮箱", "a@example.invalid");
        fields.set("地址", "\u200c\u00a0");
        assertEquals("英文署名=  A = B  \n邮箱=a@example.invalid\nORCID=0000-0000-0000-001X",
                scan(StudioIdentityQr.render(fields.preview())));
        fields.save();
        fields.set("别名", "另一张");
        fields.set("英文署名", "New Author");
        fields.set("ORCID", "0000-0000-0000-001X");
        assertEquals("别名=另一张\n英文署名=New Author", scan(StudioIdentityQr.render(fields.preview())));
    }

    @Test void modulesAreSharpCenteredAndSurroundedByAQuietZone() throws Exception {
        var image = StudioIdentityQr.render(Map.of("Title", "Dr."));
        assertEquals("Title=Dr.", scan(image));
        int left = 400, top = 400, right = -1, bottom = -1;
        for (int y = 0; y < 400; y++) {
            for (int x = 0; x < 400; x++) {
                int pixel = image.getRGB(x, y);
                if (pixel == 0xffffffff) continue;
                assertEquals(0xff000000, pixel);
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
        }
        int run = 0;
        while (image.getRGB(left + run, top) == 0xff000000) run++;
        assertEquals(0, run % 7); // The top-left finder pattern is seven modules wide.
        assertTrue(left >= 4 * (run / 7));
        assertEquals(left, top);
        assertEquals(right, bottom);
        assertTrue(Math.abs(399 - right - left) <= 1);
    }

    @Test void aLargeFieldIsEitherIntactOrRejectedWithoutEchoingIt() throws Exception {
        String longText = "研究".repeat(450);
        assertEquals("地址=" + longText, scan(StudioIdentityQr.render(Map.of("地址", longText))));
        var tooLarge = assertThrows(IllegalArgumentException.class,
                () -> StudioIdentityQr.render(Map.of("地址", "private " + longText.repeat(2))));
        assertTrue(tooLarge.getMessage().contains("超出二维码容量"));
        assertFalse(tooLarge.getMessage().contains("private"));
    }
}
