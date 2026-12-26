package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Freeze a numbered edition without consulting Git, running TeX or revealing manuscript text. */
final class ReviewRevision {
    private static final JsonMapper JSON = new JsonMapper();

    private ReviewRevision() {}

    private record Materials(String source, String pdf) {
        String key(String paperId, int edition) {
            String fields = paperId + "\n" + edition + "\n" + source + "\n" + pdf;
            return "v" + edition + "-" + digest(fields);
        }
    }

    static String revision(Notebook notebook, String paperId, int edition) throws IOException {
        return read(notebook, paperId, edition, false).key(paperId, edition);
    }

    static String current(Notebook notebook, String paperId, int edition) throws IOException {
        return read(notebook, paperId, edition, true).key(paperId, edition);
    }

    static String compare(Notebook notebook, String paperId, int previousEdition, int edition) throws IOException {
        if (previousEdition > edition) throw new IOException("上轮稿件晚于所选版本，请核对审稿顺序。");
        var before = read(notebook, paperId, previousEdition, false);
        var after = previousEdition == edition ? before : read(notebook, paperId, edition, false);
        String label = "第 " + previousEdition + " 版 → 第 " + edition + " 版 · ";
        if (before.equals(after)) {
            return label + "归档材料内容相同。仍须独立审阅并核对证据及未结意见。";
        }
        String pdf = after.pdf.isEmpty() ? "本版未附 PDF" : before.pdf.equals(after.pdf) ? "PDF 未变" : "PDF 已变";
        if (before.source.equals(after.source)) {
            return label + "源码未变，" + pdf + "。请复查排版、页码与引文定位。";
        }
        return label + "源码已变，" + pdf + "。请重核引用、评分依据与修订意见。"
                + "若命题、依赖或证明有变，须重做受影响的本机形式化检查。";
    }

    private static Materials read(Notebook notebook, String id, int edition, boolean latest) throws IOException {
        if (edition < 1) throw new IOException("请先选择已保存的论文版本。");
        try {
            var store = notebook.store();
            var paper = store.open(id);
            if (edition > paper.versions().size() || latest && edition != paper.versions().size()) throw new IOException();
            var version = paper.versions().get(edition - 1);
            var saved = registered(paper.directory(), id, edition);
            String source = digest(version.source());
            String pdf = version.pdf().isPresent() ? digest(version.pdf().get()) : "";
            if (!source.equals(saved.source) || !pdf.equals(saved.pdf)) throw new IOException();
            if (latest && (!source.equals(digest(store.readDraft(id)))
                    || !pdf.isEmpty() && !pdf.equals(digest(store.pdf(id, 0).orElseThrow(IOException::new)))
                    || store.open(id).versions().size() != edition)) throw new IOException();
            return saved;
        } catch (IOException | SecurityException failure) {
            throw new IOException(latest ? "请打开最新稿，确认工作副本与归档源码、PDF 一致。"
                    : "请核对论文编号、版号及归档源码与 PDF 是否完整。");
        }
    }

    // PaperStore exposes an empty PDF for both source-only and damaged archives.
    // Use the registered digest to distinguish those cases before accepting a review.
    private static Materials registered(Path directory, String id, int edition) throws IOException {
        try (var input = Files.newInputStream(directory.resolve("paper.json"), NOFOLLOW_LINKS)) {
            var manifest = JSON.readTree(input);
            if (manifest == null || !id.equals(manifest.path("paper_id").textValue())) throw new IOException();
            var row = manifest.path("versions").path(edition - 1);
            if (row.path("number").asInt() != edition) throw new IOException();
            return new Materials(row.path("sourceSha256").textValue(), row.path("pdfSha256").asText(""));
        }
    }

    private static String digest(Path file) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) == 0) throw new IOException();
        var sha = sha256();
        try (var stream = new DigestInputStream(Files.newInputStream(file, NOFOLLOW_LINKS), sha)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static String digest(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
