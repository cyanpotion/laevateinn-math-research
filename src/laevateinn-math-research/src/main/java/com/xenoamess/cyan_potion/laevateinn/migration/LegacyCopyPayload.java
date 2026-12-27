package com.xenoamess.cyan_potion.laevateinn.migration;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Item;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Kind;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Inspect each item independently. Only a selected main text and a single PDF reach the notebook. */
final class LegacyCopyPayload {
    private static final JsonFactory JSON = new JsonFactory();
    private static final Pattern PRIVATE = Pattern.compile(
            "(?iu)\\b(?:token|authorization|client[_-]?secret|remote[_-]?url|account[_-]?id|ssh[_-]?key)"
                    + "[\"']?\\s*[:=]|\\b(?:file:/{1,3}|ssh://|git@)|https?://[^\\s/]+@");
    String source;
    byte[] pdf;

    void accept(LegacyCopyIndex index, Item item, byte[] bytes) throws IOException {
        String name = item.path().toLowerCase(Locale.ROOT);
        if (name.endsWith(".pdf")) {
            PaperPdf.validate(bytes);
            String title;
            try (var buffer = new RandomAccessReadBuffer(bytes); var doc = new PDFParser(buffer).parse(false)) {
                title = doc.getDocumentInformation().getTitle();
            }
            if (title == null) title = index.title();
            text(title);
            if (!PdfDisclosure.inspect(bytes, List.of(), title, "", List.of()).isEmpty()) throw new IOException();
            if (item.kind() == Kind.PDF) pdf = bytes;
            return;
        }
        if (item.kind() == Kind.PDF) throw new IOException();
        if (name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".dat")) {
            if (item.kind() != Kind.ATTACHMENT) throw new IOException();
            var check = new CollectionHistory.CredentialCheck();
            for (int i = 0; i < bytes.length; i += 65536) {
                int n = Math.min(65536, bytes.length - i);
                check.accept(java.util.Arrays.copyOfRange(bytes, i, i + n), n);
            }
            return;
        }
        boolean utf16 = bytes.length >= 2 && ((bytes[0] == -1 && bytes[1] == -2) || (bytes[0] == -2 && bytes[1] == -1));
        var charset = utf16 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8;
        if (item.kind() != Kind.MAIN) {
            // Historical logs and data sets can be tens of MiB. Scan in overlapping chunks instead
            // of materializing several Unicode copies of every file alongside the paper and PDF.
            try (var in = new InputStreamReader(new ByteArrayInputStream(bytes), charset.newDecoder())) {
                var block = new char[32 * 1024];
                String tail = "";
                for (int count; (count = in.read(block)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException();
                    String value = tail + new String(block, 0, count);
                    text(value);
                    tail = value.substring(Math.max(0, value.length() - 512));
                }
            }
            if (name.endsWith(".json") || name.endsWith(".ipynb")) checkJson(bytes);
            return;
        }
        String value = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if (value.startsWith("\uFEFF")) value = value.substring(1);
        text(value);
        if (value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > (4 << 20)) throw new IOException();
        source = value;
    }

    // Escaped JSON keys can conceal credentials or contact fields from a scan of the raw text.
    private static void checkJson(byte[] bytes) throws IOException {
        try (var parser = JSON.createParser(bytes)) {
            for (JsonToken token; (token = parser.nextToken()) != null;) {
                if (token == JsonToken.FIELD_NAME) {
                    String key = parser.currentName();
                    if (key.matches("(?iu)authors?|affiliation|orcid|email|address|credentials?|private[_-]?key")) {
                        throw new IOException();
                    }
                    text(key + "=");
                } else if (token == JsonToken.VALUE_STRING) text(parser.getText());
            }
        }
    }

    private static void text(String value) throws IOException {
        if (value.indexOf('\0') >= 0 || PRIVATE.matcher(value).find() || ProfileRecords.contains(value)) {
            throw new IOException();
        }
        OutboundMaterial.check(value, true);
    }
}
