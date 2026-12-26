package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Local desktop confirmation for the exact archived edition currently being read. */
final class StudioExport {
    private StudioExport() {}

    @FunctionalInterface
    interface Dialog {
        void edit(String title, String initial, ResearchSession.Edit accept);
    }

    static void request(ResearchSession s) throws IOException {
        request(s, s::edit);
    }

    static void request(ResearchSession s, Dialog dialog) throws IOException {
        var paper = s.paper;
        int edition = s.edition;
        if (paper == null || edition < 1 || edition > paper.versions().size()) {
            s.message = "请先打开一份已存档的稿件。";
            return;
        }
        var notebook = s.notebook;
        var kind = s.kind;
        var screen = s.screen;
        BooleanSupplier current = () -> s.notebook == notebook && s.paper == paper && s.edition == edition
                && s.kind == kind && s.screen == screen;
        var selected = EnumSet.noneOf(Material.class);
        if (kind != Notebook.Kind.IMPORTED) selected.add(Material.SOURCE);
        if (kind == Notebook.Kind.IMPORTED || paper.versions().get(edition - 1).pdf().isPresent()) {
            selected.add(Material.PDF);
        }
        ReproductionBundle bundle;
        try {
            bundle = ReproductionBundle.preview(notebook.store(), paper.id(), edition, selected);
        } catch (IOException failure) {
            s.message = "无法核对第 " + edition + " 稿。请检查存档文件是否缺失、变更或过大。";
            return;
        }
        s.message = "第 " + edition + " 稿尚未导出。核对清单并确认后才会保存到本机。";
        dialog.edit("本机复现包 · 输入新 ZIP 文件的绝对路径", "", value -> {
            if (!current.getAsBoolean()) {
                s.message = "当前稿件已切换，请重新选择导出版本。";
                return;
            }
            Path target;
            try {
                target = destination(value, paper.directory().getParent());
            } catch (InvalidPathException invalid) {
                s.message = "请填写论文集合外的新 ZIP 绝对路径，目标文件夹须已存在。";
                return;
            }
            if (!Files.notExists(target, NOFOLLOW_LINKS)) {
                s.message = "目标文件已存在或不可访问。请换一个文件名，原文件会保留。";
                return;
            }
            String summary = summary(bundle, selected, target);
            dialog.edit("授权导出原稿及可能包含的署名 · 不同意请取消", summary, approved -> {
                if (!current.getAsBoolean() || !summary.equals(approved)) {
                    s.message = "稿件或确认内容已变化，未导出。请重新核对。";
                    return;
                }
                try {
                    bundle.export(target, new ReproductionBundle.Approval(bundle.receipt().archiveSha256(), true));
                    s.message = "第 " + edition + " 稿复现包已在本机保存并核对。未上传，未运行复现实验。";
                } catch (IOException failure) {
                    s.message = "导出未完成。请核对原稿、文件名冲突和目录写入权限。";
                }
            });
        });
    }

    private static Path destination(String input, Path collection) {
        String value = input.strip();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        Path file = Path.of(value);
        if (!file.isAbsolute() || !file.equals(file.normalize()) || value.startsWith("\\\\") || value.startsWith("//")
                || value.codePoints().anyMatch(Character::isISOControl) || file.startsWith(collection)
                || !value.toLowerCase(Locale.ROOT).endsWith(".zip") || !Files.isDirectory(file.getParent(), NOFOLLOW_LINKS)) {
            throw new InvalidPathException("", "请选择本机的新 ZIP 路径");
        }
        return file;
    }

    private static String summary(ReproductionBundle bundle, Set<Material> selected, Path target) {
        var receipt = bundle.receipt();
        var manifest = receipt.manifest();
        String scope = selected.size() == 2 ? "LaTeX 源码和 PDF"
                : selected.contains(Material.SOURCE) ? "仅 LaTeX 源码，无 PDF" : "仅 PDF，无源码";
        var text = new StringBuilder("第 ").append(manifest.version()).append(" 稿 · ").append(scope)
                .append(" · 仅存本机，不上传\n")
                .append(ReproductionBundle.DISCLOSURE).append("\n")
                .append("保存到 ").append(target).append("\n")
                .append("ZIP 的 SHA-256 摘要\n").append(receipt.archiveSha256()).append("\n\n")
                .append("论文 ID  ").append(manifest.paperId()).append("\n")
                .append("包内含 manifest.json 和以下文件。请核对文件大小和 SHA-256。\n");
        for (var file : manifest.files()) {
            text.append(file.path()).append("  ").append(file.bytes()).append(" 字节\n")
                    .append(file.sha256()).append('\n');
        }
        return text.append("\n仅核对文件完整性，未运行实验、编译源码或验证证明。请保持清单原样。").toString();
    }
}
