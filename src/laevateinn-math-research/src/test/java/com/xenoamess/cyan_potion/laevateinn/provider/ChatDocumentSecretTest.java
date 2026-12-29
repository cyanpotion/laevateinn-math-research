package com.xenoamess.cyan_potion.laevateinn.provider;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** All credentials, filenames and PDF pages are generated fixtures. */
final class ChatDocumentSecretTest {
    private static final String VALUE = "synthetic-only-7pj8Q-example";
    private static final String INTRO = "The path has three vertices.";
    @TempDir Path home;

    private void rejected(Executable select) {
        var error = assertThrows(IOException.class, select);
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
        assertFalse(error.toString().contains(VALUE));
        assertFalse(error.toString().contains(home.toString()));
        assertFalse(error.toString().contains("local-manuscript"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "token = \"%s\"", "{\"access_token\":\"%s\"}", "refresh_token=%s",
            "Bearer %s", "client_secret=%s", "https://reader:%s@example.invalid/paper",
            "令\u200b牌＝%s"
    })
    void pastedCredentialsBlockBothLocalFilesAndShelfText(String template) throws Exception {
        String body = INTRO + "\n\n" + template.formatted(VALUE);
        Path file = Files.writeString(home.resolve("local-manuscript.tex"), body);
        rejected(() -> ChatDocument.file(file));
        rejected(() -> ChatDocument.text("local-manuscript", body));
    }

    @ParameterizedTest
    @ValueSource(strings = {"id_ed25519", "credentials.json", "signing.KEY", "client.p12", ".netrc"})
    void privateFilenamesAloneBlockSelection(String name) throws Exception {
        Path file = Files.writeString(home.resolve(name), INTRO);
        rejected(() -> ChatDocument.file(file));
    }

    @Test void keyInTheTitleBlocksOtherwiseReadableTextAndPdf() throws Exception {
        String title = "local-manuscript API_KEY=" + VALUE;
        byte[] clean = book("Appendix A.");
        assertEquals(INTRO, ChatDocument.pdf("notes", clean, 1).text(1).strip());
        rejected(() -> ChatDocument.text(title, INTRO));
        rejected(() -> ChatDocument.pdf(title, clean, 1));
        Path file = Files.writeString(home.resolve(title + ".md"), INTRO);
        rejected(() -> ChatDocument.file(file));
    }

    @Test void aCredentialInTheLastAppendixRejectsTheWholePdfBeforeSharingPageOne() throws Exception {
        byte[] clean = book("Appendix A.");
        var control = ChatDocument.pdf("local-manuscript", clean, 1);
        assertEquals(INTRO, control.text(1).strip());
        assertEquals("Appendix A.", control.text(3).strip());
        byte[] data = book("access_token=" + VALUE);
        Path file = Files.write(home.resolve("local-manuscript.pdf"), data);
        rejected(() -> ChatDocument.file(file));
        rejected(() -> ChatDocument.pdf("local-manuscript", data, 1));
    }

    private static byte[] book(String appendix) throws IOException {
        try (var pdf = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String line : new String[]{INTRO, "A diagram follows.", appendix}) {
                var page = new PDPage();
                pdf.addPage(page);
                try (var out = new PDPageContentStream(pdf, page)) {
                    out.beginText();
                    out.setFont(font, 12);
                    out.newLineAtOffset(60, 700);
                    out.showText(line);
                    out.endText();
                }
            }
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            return bytes.toByteArray();
        }
    }
}
