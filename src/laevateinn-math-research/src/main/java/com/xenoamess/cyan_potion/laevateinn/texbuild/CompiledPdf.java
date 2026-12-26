package com.xenoamess.cyan_potion.laevateinn.texbuild;

import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

/** Only for freshly compiled, validated, authorless articles. No import or publication path writes here. */
final class CompiledPdf {
    private static final String MIKTEX = "This is MiKTeX-pdfTeX [0-9.]+ \\([0-9.]+\\)";
    private static final String LIVE = "This is pdfTeX, Version [0-9.-]+ \\(TeX Live [0-9]{4}(?:/[A-Za-z0-9.-]+)?\\)"
            + "(?: kpathsea version [0-9.]+)?";

    private CompiledPdf() { }

    static byte[] finish(byte[] raw) throws IOException {
        // Never rewrite history, comments, attachments or other unexpected private data out of sight.
        var risks = PdfDisclosure.inspect(raw, List.of(), "", "", List.of());
        if (risks.stream().anyMatch(risk -> risk != PdfDisclosure.Risk.PROPERTIES)) throw unexpected();
        byte[] result;
        try (var source = new RandomAccessReadBuffer(raw);
             var document = new PDFParser(source).parse(false);
             var output = new ByteArrayOutputStream(raw.length)) {
            var trailer = document.getDocument().getTrailer();
            var info = trailer.getCOSDictionary(COSName.INFO);
            if (info == null && risks.isEmpty()) return raw;
            if (info == null) throw unexpected();
            // The fixed template supplies no user Info fields. Remove only known engine defaults,
            // including timestamps that would otherwise disclose the machine's time zone.
            for (var key : info.keySet()) {
                String text = info.getString(key, "");
                boolean generated = switch (key.getName()) {
                    case "Creator" -> "TeX".equals(text);
                    case "Producer" -> text.matches("(?:MiKTeX )?pdfTeX-[0-9.]+");
                    case "Trapped" -> "False".equals(info.getNameAsString(key));
                    case "CreationDate", "ModDate" -> text.matches("D:[0-9]{4,14}(?:Z|[+-][0-9]{2}'[0-9]{2}')?");
                    case "PTEX.Fullbanner" -> text.matches(MIKTEX) || text.matches(LIVE);
                    default -> false;
                };
                if (!generated) throw unexpected();
            }
            trailer.removeItem(COSName.INFO);
            document.save(output); // Full save. Incremental updates retain the original hidden fields.
            result = output.toByteArray();
        }
        if (!PdfDisclosure.inspect(result, List.of(), "", "", List.of()).isEmpty()) throw unexpected();
        return result;
    }

    private static IOException unexpected() {
        return new IOException("排版成品夹带意外属性，未保存。");
    }
}
