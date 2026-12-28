package com.xenoamess.cyan_potion.laevateinn.notebook;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ArticleBuildReceiptTest {
    private static final String SOURCE = "A synthetic manuscript.";

    @Test void retainsBothV1EngineReceiptsAndTheirLineEndings() throws Exception {
        byte[] pdf = pdf(2);
        String original = log(pdf, 2);
        String windows = original.replace("TeX-Live", "MiKTeX").replace("\n", "\r\n");
        for (String receipt : List.of(original, windows)) {
            var build = ArticleBuild.checked("trees", 1, SOURCE, pdf, receipt);
            assertEquals(1, build.schema());
            assertEquals(receipt, build.log());
        }
    }

    @Test void rejectsAnIncorrectPageCountEvenWithMatchingDigests() throws Exception {
        byte[] pdf = pdf(2);
        for (int claimed : List.of(1, 3, 999)) {
            String receipt = log(pdf, claimed);
            assertThrows(IOException.class, () -> ArticleBuild.checked("trees", 1, SOURCE, pdf, receipt));
        }
    }

    @Test void checksTheActualPageCountAcrossTheImportBoundary() throws Exception {
        for (int pages : List.of(300, 301, 501)) {
            byte[] document = pdf(pages);
            String receipt = log(document, pages);
            assertEquals(receipt, ArticleBuild.checked("trees", 1, SOURCE, document, receipt).log());
            String invalid = log(document, pages - 1);
            assertThrows(IOException.class, () -> ArticleBuild.checked("trees", 1, SOURCE, document, invalid));
        }
    }

    @Test void rejectsAdditionalCompilerOutputWithoutEchoingIt() throws Exception {
        byte[] pdf = pdf(1);
        String receipt = log(pdf, 1) + "output=private-reviewer@example.invalid\n";
        var error = assertThrows(IOException.class,
                () -> ArticleBuild.checked("trees", 1, SOURCE, pdf, receipt));
        assertFalse(error.getMessage().contains("private-reviewer"));
        assertNull(error.getCause());
    }

    private static byte[] pdf(int pages) throws IOException {
        try (var document = new PDDocument()) {
            for (int i = 0; i < pages; i++) document.addPage(new PDPage());
            var out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private static String log(byte[] pdf, int pages) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        return "engine=TeX-Live-pdflatex\nshellEscape=disabled\nsourceSha256="
                + HexFormat.of().formatHex(hash.digest(SOURCE.getBytes(UTF_8))) + "\npdfSha256="
                + HexFormat.of().formatHex(hash.digest(pdf)) + "\npages=" + pages + "\nexitCode=0\npasses=1\n";
    }
}
