package com.xenoamess.cyan_potion.laevateinn.preprints;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Author;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

/** One selected archive, never the mutable preview. Clear only covers structural disclosures. */
record PreprintPdf(String sha256, int size, boolean clear, String summary) {
    static String digest(Notebook notebook, String paperId, int edition) throws IOException {
        return sha256(snapshot(notebook, paperId, edition));
    }

    static PreprintPdf inspect(Notebook notebook, String paperId, int edition, List<Author> authors)
            throws IOException {
        return inspect(notebook, paperId, edition, authors, "", "", List.of());
    }

    static PreprintPdf inspect(Notebook notebook, String paperId, int edition, List<Author> authors,
                               String title, String abstractText, List<String> keywords) throws IOException {
        // Parse, review and fingerprint the exact bytes verified by the archive.
        byte[] bytes = snapshot(notebook, paperId, edition);
        try {
            PaperPdf.readBook(bytes, document -> document.getNumberOfPages());
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("本版 PDF 无法解析。请核对文件格式、加密状态和页数。");
        }
        var risks = PdfDisclosure.inspect(bytes, authors.stream().map(Author::name).toList(),
                title, abstractText, keywords);
        String status = risks.isEmpty() ? reportText("PDF 结构检查未发现额外披露风险。")
                : reportText("PDF 待核对项包括") + risks.stream().map(risk -> reportText(risk.toString())).collect(Collectors.joining(reportText("、")))
                  + reportText("。请核对公开字段，清理未获准的内容后另存新版。");
        return new PreprintPdf(sha256(bytes), bytes.length, risks.isEmpty(), status + reportText("正文和图片仍需逐页人工核对。"));
    }

    private static byte[] snapshot(Notebook notebook, String id, int edition) throws IOException {
        if (edition < 1) throw new IOException("请选择已归档的论文版本。");
        try {
            return notebook.store().readPdf(id, edition);
        } catch (IOException | RuntimeException unsafe) {
            // Storage diagnostics can include a private path or identifier.
            throw new IOException("无法核对本版 PDF。请检查归档是否完整、文件是否可读，并核对摘要。");
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
