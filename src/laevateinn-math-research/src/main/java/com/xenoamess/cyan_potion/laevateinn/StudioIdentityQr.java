package com.xenoamess.cyan_potion.laevateinn;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.EncodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.WriterException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.encoder.QRCode;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.EnumMap;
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
        String payload = text.toString();
        var hints = new EnumMap<EncodeHintType, Object>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 4);
        var writer = new QRCodeWriter();
        var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        try {
            // Some payloads mimic a finder pattern under the encoder's preferred mask.
            // Try that mask first, then change only the mask until a normal scan reads every field.
            for (int mask = -1; mask < QRCode.NUM_MASK_PATTERNS; mask++) {
                if (mask >= 0) hints.put(EncodeHintType.QR_MASK_PATTERN, mask);
                var matrix = writer.encode(payload, BarcodeFormat.QR_CODE, SIZE, SIZE, hints);
                for (int y = 0; y < SIZE; y++) {
                    for (int x = 0; x < SIZE; x++) pixels[y * SIZE + x] = matrix.get(x, y) ? 0 : 0xffffff;
                }
                var source = new RGBLuminanceSource(SIZE, SIZE, pixels);
                var bitmap = new BinaryBitmap(new HybridBinarizer(source));
                try {
                    if (payload.equals(new QRCodeReader().decode(bitmap).getText())) return image;
                } catch (ReaderException unreadable) {
                    // No private text or decoder diagnostics leave this local check.
                }
            }
            throw new IllegalArgumentException("无法完整读回身份卡二维码，请调整资料后重试。");
        } catch (WriterException tooLarge) {
            throw new IllegalArgumentException("身份卡内容超出二维码容量，请精简后重试。");
        }
    }
}
