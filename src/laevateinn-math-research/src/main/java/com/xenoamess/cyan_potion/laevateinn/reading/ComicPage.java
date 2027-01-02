package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

/** A CBZ is a naturally sorted collection of local still images. Only the first frame is shown. */
final class ComicPage {
    private static final Set<String> IMAGES = Set.of("png", "jpg", "jpeg", "bmp", "gif");

    private ComicPage() {}

    static List<String> pages(Set<String> names) throws IOException {
        var pages = names.stream()
                .filter(name -> !name.startsWith("__MACOSX/") && !name.startsWith(".") && !name.contains("/."))
                .filter(name -> IMAGES.contains(BookReader.extension(name)))
                .sorted(ComicPage::compare)
                .toList();
        if (pages.isEmpty()) throw new IOException("No comic pages.");
        return pages;
    }

    // Compare digit runs by magnitude without converting an untrusted number to an integer.
    private static int compare(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            if (digit(a.charAt(i)) && digit(b.charAt(j))) {
                while (i < a.length() && a.charAt(i) == '0') i++;
                while (j < b.length() && b.charAt(j) == '0') j++;
                int start = i, other = j;
                while (i < a.length() && digit(a.charAt(i))) i++;
                while (j < b.length() && digit(b.charAt(j))) j++;
                int length = Integer.compare(i - start, j - other);
                if (length != 0) return length;
                for (; start < i; start++, other++) {
                    int order = a.charAt(start) - b.charAt(other);
                    if (order != 0) return order;
                }
            } else {
                int order = Character.toLowerCase(a.charAt(i++)) - Character.toLowerCase(b.charAt(j++));
                if (order != 0) return order;
            }
        }
        int order = Integer.compare(a.length() - i, b.length() - j);
        return order == 0 ? a.compareTo(b) : order;
    }

    private static boolean digit(char value) {
        return value >= '0' && value <= '9';
    }

    static void checkCover(ZipFile zip, String name) throws IOException {
        decode(zip, name, 0);
    }

    static BufferedImage render(ZipFile zip, String name, int width) throws IOException {
        return decode(zip, name, width);
    }

    private static BufferedImage decode(ZipFile zip, String name, int width) throws IOException {
        int budget = Math.min(64 * 1024 * 1024, PaperPdf.bookByteBudget() / 3);
        byte[] data = BookArchive.read(zip, name, budget);
        var codecs = ImageIO.getImageReadersBySuffix(BookReader.extension(name));
        if (!codecs.hasNext()) throw new IOException("Unsupported image.");
        var reader = codecs.next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            reader.setInput(input, true, true);
            int w = reader.getWidth(0), h = reader.getHeight(0);
            if (w < 1 || h < 1 || w > 65536 || h > 65536 || (long) w * h > 100_000_000L) {
                throw new IOException("Invalid comic dimensions.");
            }
            if (width == 0) return null;
            double scale = Math.min((double) width / w, 8192.0 / h);
            scale = Math.min(scale, Math.sqrt(24_000_000.0 / ((long) w * h)));
            int targetW = Math.max(1, (int) Math.round(w * scale));
            int targetH = Math.max(1, (int) Math.round(h * scale));
            var params = reader.getDefaultReadParam();
            int step = Math.max(1, (int) (1.0 / scale));
            // Bound the intermediate raster too, even for sources just under twice the preview size.
            while ((long) Math.ceilDiv(w, step) * Math.ceilDiv(h, step) > 24_000_000L) step++;
            params.setSourceSubsampling(step, step, 0, 0);
            BookReader.checkInterrupted();
            BufferedImage source = reader.read(0, params);
            var result = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
            var g = result.createGraphics();
            try {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, targetW, targetH);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.drawImage(source, 0, 0, targetW, targetH, null);
            } finally {
                g.dispose();
            }
            return result;
        } finally {
            reader.dispose();
        }
    }
}
