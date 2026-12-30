package com.xenoamess.cyan_potion.laevateinn;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** Plain UTF-8 identity text. Only the approved card fields belong in the symbol. */
final class StudioIdentityQr {
    private static final int SIZE = 400;
    private static final List<String> FIELDS = IdentityBook.blankTemplate().lines()
            .filter(line -> !line.startsWith("#") && line.endsWith("="))
            .map(line -> line.substring(0, line.length() - 1)).toList();

    private StudioIdentityQr() {}

    static BufferedImage render(Map<String, String> fields) {
        var text = new StringJoiner("\n").setEmptyValue("身份卡（空白）");
        for (String key : FIELDS) {
            String value = fields.get(key);
            if (value != null && !value.isBlank()) text.add(key + "=" + value);
        }
        try {
            // QRCodeWriter centers whole modules and keeps a four-module quiet zone on every side.
            var matrix = new QRCodeWriter().encode(text.toString(), BarcodeFormat.QR_CODE, SIZE, SIZE,
                    Map.of(EncodeHintType.CHARACTER_SET, "UTF-8", EncodeHintType.MARGIN, 4));
            var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) image.setRGB(x, y, matrix.get(x, y) ? 0 : 0xffffff);
            }
            return image;
        } catch (WriterException tooLarge) {
            throw new IllegalArgumentException("身份卡内容超出二维码容量，请精简后重试。");
        }
    }
}
