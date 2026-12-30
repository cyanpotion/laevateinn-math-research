package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.cos.COSString;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

import static com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material.PDF;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Check a schema 2 rebuild selected as public data without running a compiler or extracting files. */
public final class RebuiltAttachment {
    private static final Pattern HEADER = Pattern.compile(
            "\\{\"schema\":2,\"edition\":[0-9]+,\"engine\":\"[^\"]+\",\"rulesSha256\":\"");

    private RebuiltAttachment() {}

    /** This only routes the file to verification. A name or a header never authorizes a ZIP. */
    public static boolean recognizes(byte[] bytes) {
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K') return false;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes), UTF_8)) {
            var entry = zip.getNextEntry();
            // Inspect only the fixed header of the game's manifest, even for a compressed input.
            // Plain ZIPs with their own manifest are still handled by the ordinary data checks.
            return entry != null && "manifest.json".equals(entry.getName())
                    && HEADER.matcher(new String(zip.readNBytes(96), UTF_8)).lookingAt();
        } catch (IOException | IllegalArgumentException otherFormat) {
            return false;
        }
    }

    /** Require the canonical four entries and the exact, already checked manuscript and archived PDF. */
    public static void verify(Path file, String sha256, int edition, String source, byte[] archivedPdf) throws IOException {
        var archive = RebuiltZip.read(file, sha256);
        if (archive.edition != edition || !archive.source().equals(source)
                || !samePdf(archivedPdf, archive.pdf)
                || !ExportChecks.disclosure(Map.of(PDF, archive.pdf)).equals(ReproductionBundle.DISCLOSURE)) {
            throw new IOException("请核对本版脱敏复现包、源码和 PDF。");
        }
    }

    private static boolean samePdf(byte[] original, byte[] rebuilt) throws IOException {
        if (original.length != rebuilt.length) return false;
        if (Arrays.equals(original, rebuilt)) return true;
        // A fresh full save can change the two equal file identifiers in the xref stream.
        // Compare every other byte, including invisible text, metadata and all compressed streams.
        var field = identifier(original);
        return field.equals(identifier(rebuilt))
                && Arrays.equals(original, 0, field.start, rebuilt, 0, field.start)
                && Arrays.equals(original, field.end, original.length, rebuilt, field.end, rebuilt.length);
    }

    private record Identifier(int start, int end) {}

    private static Identifier identifier(byte[] pdf) throws IOException {
        return PaperPdf.readBook(pdf, document -> {
            var objects = document.getDocument();
            var ids = objects.getDocumentID();
            if (!objects.isXRefStream() || ids == null || ids.size() != 2
                    || !(ids.get(0) instanceof COSString first) || first.getBytes().length != 16
                    || !first.equals(ids.get(1))) throw new IOException();
            int offset = Math.toIntExact(objects.getStartXref());
            String trailer = new String(pdf, offset, pdf.length - offset, ISO_8859_1);
            String id = first.toHexString();
            String field = "/ID [<" + id + "> <" + id + ">]";
            int start = trailer.indexOf(field);
            int stream = trailer.indexOf("\nstream");
            if (start < 0 || start + field.length() > stream || trailer.indexOf("/ID") != start
                    || trailer.lastIndexOf("/ID", stream) != start) throw new IOException();
            return new Identifier(offset + start, offset + start + field.length());
        });
    }
}
