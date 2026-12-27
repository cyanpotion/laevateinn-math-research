package com.xenoamess.cyan_potion.laevateinn.notebook;

import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local build summary. Paths, credentials and compiler output containing manuscript lines stay out. */
record ArticleBuild(int schema, String paperId, int edition, String sourceSha256, String pdfSha256, String log) {
    private static final Set<String> LOG_FIELDS = Set.of("engine", "shellEscape", "sourceSha256",
            "pdfSha256", "pages", "exitCode", "passes");

    static ArticleBuild checked(String id, int edition, String source, byte[] pdf, String log) throws IOException {
        if (log == null || log.length() > 8192) throw new IOException("缺少可核对的本机排版记录。");
        var fields = new HashMap<String, String>();
        for (var lines = log.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            int index = line.indexOf('=');
            if (index < 1 || fields.putIfAbsent(line.substring(0, index), line.substring(index + 1)) != null) {
                throw new IOException("本机排版记录缺少字段或存在重复字段。");
            }
        }
        if (!LOG_FIELDS.equals(fields.keySet())) throw new IOException("本机排版记录字段不符。");
        var texHash = digest(source.getBytes(UTF_8));
        var pdfHash = digest(pdf);
        if (!texHash.equals(fields.get("sourceSha256")) || !pdfHash.equals(fields.get("pdfSha256"))
                || !"0".equals(fields.get("exitCode")) || !"disabled".equals(fields.get("shellEscape"))
                || !Set.of("MiKTeX-pdflatex", "TeX-Live-pdflatex").contains(fields.getOrDefault("engine", ""))
                || !fields.getOrDefault("passes", "").matches("[1-9][0-9]?")
                || !matchesPageCount(pdf, fields.get("pages"))) {
            throw new IOException("本机排版记录与源码、PDF 或编译状态不符。");
        }
        return new ArticleBuild(1, id, edition, texHash, pdfHash, log);
    }

    private static boolean matchesPageCount(byte[] pdf, String pages) {
        // Notebook has validated this snapshot's page tree. Read only its count, without rendering.
        try (var input = new RandomAccessReadBuffer(pdf); var document = new PDFParser(input).parse(false)) {
            int count = document.getNumberOfPages();
            return !document.isEncrypted() && count >= 1 && count <= 300 && Integer.toString(count).equals(pages);
        } catch (IOException | RuntimeException invalid) {
            // Parser diagnostics may contain manuscript content.
            return false;
        }
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }
}
