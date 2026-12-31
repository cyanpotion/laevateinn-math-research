package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.LocalReproduction;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Local desktop confirmation for the exact archived edition currently being read. */
final class StudioExport {
    private StudioExport() {}

    @FunctionalInterface
    interface Dialog {
        void edit(String title, String initial, ResearchSession.Edit accept);
    }

    static void request(ResearchSession s, StudioCanvas.Control anchor) {
        request(s, s::edit, s.editor == s.approval ? anchor : null);
    }

    static void request(ResearchSession s, Dialog dialog) {
        request(s, dialog, null);
    }

    private static void request(ResearchSession s, Dialog dialog, StudioCanvas.Control anchor) {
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
        var available = EnumSet.noneOf(Material.class);
        if (kind != Notebook.Kind.IMPORTED) available.add(Material.SOURCE);
        if (kind == Notebook.Kind.IMPORTED || paper.versions().get(edition - 1).pdf().isPresent()) {
            available.add(Material.PDF);
        }
        boolean choose = available.size() == 2;
        // Custom editors expect single-material failures before receiving their path prompt.
        var single = anchor == null && !choose ? preview(s, available) : null;
        if (anchor == null && !choose && single == null) return;
        s.message = "第 " + edition + " 稿尚未导出。核对清单并确认后才会保存到本机。";
        ResearchSession.Edit picked = value -> {
            if (!current.getAsBoolean()) {
                s.message = "当前稿件已切换，请重新选择导出版本。";
                return;
            }
            if (value == null) return;
            String[] lines = anchor == null ? value.replace("\r\n", "\n").stripTrailing().split("\n", -1)
                    : new String[]{value};
            Path target;
            Object folder;
            try {
                target = destination(lines[0], paper.directory().getParent());
                folder = directoryKey(target);
            } catch (InvalidPathException | IOException invalid) {
                s.message = "请在论文集合外已有的本机文件夹中选择新 ZIP 文件。";
                return;
            }
            if (!checkArchiveName(s, target)) return;
            Consumer<Set<Material>> review = selected -> {
                if (!current.getAsBoolean()) {
                    s.message = "当前稿件已切换，请重新选择导出版本。";
                    return;
                }
                // A private TeX comment must neither travel with a PDF-only export nor block it.
                var bundle = single == null ? preview(s, selected) : single;
                if (bundle == null) return;
                String summary = summary(bundle, selected, target);
                dialog.edit("授权导出原稿及可能包含的署名 · 不同意请取消", summary, approved -> {
                    if (!current.getAsBoolean() || !summary.equals(approved)) {
                        s.message = "稿件或确认内容已变化，未导出。请重新核对。";
                        return;
                    }
                    try {
                        if (!folder.equals(directoryKey(target))) throw new IOException();
                        bundle.export(target, new ReproductionBundle.Approval(bundle.receipt().archiveSha256(), true));
                        s.message = "第 " + edition + " 版原稿快照已在本机保存并核对。未上传，未运行复现实验。";
                    } catch (IOException failure) {
                        s.message = "导出未完成，本次确认已失效。请核对存档、文件名及权限后重新预览。";
                    }
                });
            };
            if (anchor != null && choose) {
                var scopes = List.of(available, Set.of(Material.PDF), Set.of(Material.SOURCE));
                s.picker.dropdown("选择导出材料", List.of("源码和 PDF", "仅 PDF", "仅源码"), 0, anchor,
                        index -> review.accept(scopes.get(index)));
            } else if (lines.length == 1) {
                review.accept(available);
            } else if (lines.length == 2) {
                var selected = switch (lines[1].strip().toUpperCase(Locale.ROOT)) {
                    case "仅 PDF", "仅PDF" -> Set.of(Material.PDF);
                    case "仅源码" -> Set.of(Material.SOURCE);
                    default -> Set.<Material>of();
                };
                if (selected.isEmpty()) {
                    s.message = "第二行请填写「仅 PDF」或「仅源码」。未确认材料范围，未导出。";
                } else if (!available.containsAll(selected)) {
                    s.message = "本版不提供所选材料，请核对版号和材料范围，未导出。";
                } else {
                    review.accept(selected);
                }
            } else {
                s.message = "请核对本版可导出的材料和输入行数，未导出。";
            }
        };
        if (anchor != null) {
            s.editPath("导出原稿快照", "", StudioPathPicker.Kind.SNAPSHOT_ZIP, picked);
        } else {
            String prompt = "导出原稿快照 · 首行填新 ZIP 绝对路径"
                    + (choose ? " · 默认两份，第二行可填「仅 PDF」或「仅源码」"
                    : available.contains(Material.PDF) ? " · 仅 PDF" : " · 仅源码");
            dialog.edit(prompt, "", picked);
        }
    }

    static void rebuild(ResearchSession s, Path home) {
        if (s.paper == null || s.edition < 1 || s.edition > s.paper.versions().size()
                || s.kind == Notebook.Kind.IMPORTED) {
            s.message = "请先选择已保存的英文稿。仅有 PDF 无法重新排版。";
            return;
        }
        var paper = s.paper;
        var book = s.notebook;
        int edition = s.edition;
        var origin = s.screen;
        s.message = "第 " + edition + " 版脱敏包尚未导出。核对正文并确认后才会重建。";
        s.editPath("脱敏复现包 · 在论文集合外选择新 ZIP 文件", "", StudioPathPicker.Kind.SAVE_ZIP, value -> {
            if (value == null || value.isBlank()) return;
            Path target;
            Object folder;
            try {
                target = destination(value, paper.directory().getParent());
                folder = directoryKey(target);
            } catch (IOException | InvalidPathException invalid) {
                s.message = "请在论文集合外已有的本机文件夹中选择新 ZIP 文件。";
                return;
            }
            if (!checkArchiveName(s, target)) return;
            runLocal(s, "正在核对本版排版材料…", () -> {
                var preview = LocalReproduction.preview(book, paper.id(), edition, home);
                String consent = "第 " + edition + " 版 · 仅在本机运行 pdfLaTeX，不联网，不执行包内脚本。\n"
                        + "导出英文说明、摘要清单、无署名的源码和新 PDF。源码尾注含同一标题和正文的编码。\n"
                        + "请核对下面的全部文字，确认没有个人资料、私人通信或凭据。自动检查可能遗漏正文中的身份。\n"
                        + "保持本页原样确认。如需更正，请取消，另存新稿。\n" + target
                        + "\n源码 SHA-256\n" + preview.sourceSha256() + "\n\n" + preview.draft().title()
                        + "\n" + preview.draft().body();
                return () -> {
                    if (s.paper != paper || s.notebook != book || s.edition != edition || s.screen != origin) {
                        s.message = "已离开原稿，未导出。";
                        return;
                    }
                    s.edit("授权本机重建及复编 · 核对全部正文后确认", consent, accepted -> {
                        if (!consent.equals(accepted)) {
                            s.message = "确认内容有变，未导出。";
                            return;
                        }
                        runLocal(s, "正在新目录重建并核对每页…", () -> {
                            if (!folder.equals(directoryKey(target))) throw new IOException();
                            String result = LocalReproduction.export(book, paper.id(), home, preview, target);
                            return () -> show(s, result);
                        });
                    });
                };
            });
        });
    }

    static void verify(ResearchSession s, Path home) {
        s.editPath("核验脱敏复现包 · 选择已有 ZIP 文件", "", StudioPathPicker.Kind.OPEN_ZIP, value -> {
            if (value == null || value.isBlank()) return;
            Path file;
            try {
                file = destination(value, null);
            } catch (InvalidPathException invalid) {
                s.message = "请选择已有的本机脱敏复现包 ZIP 文件。";
                return;
            }
            runLocal(s, "正在核对本机 ZIP 摘要…", () -> {
                String hash = LocalReproduction.archiveDigest(file);
                String consent = "请与原始 ZIP 摘要核对。确认后仅在新临时目录重编受限英文稿，"
                        + "不运行包内脚本，不联网，不改动原包或论文。\n仅支持脱敏复现包，不支持原稿快照。\n"
                        + file + "\nZIP SHA-256\n" + hash;
                return () -> s.edit("授权本机重编 · 保持摘要原样确认", consent, accepted -> {
                    if (!consent.equals(accepted)) {
                        s.message = "确认内容有变，未运行核验。";
                        return;
                    }
                    runLocal(s, "正在独立重编并比对 PDF…", () -> {
                        String result = LocalReproduction.verify(home, file, hash);
                        return () -> show(s, result);
                    });
                });
            });
        });
    }

    private static void runLocal(ResearchSession s, String status, ResearchSession.Job work) {
        s.async(status, () -> {
            try {
                return work.execute();
            } catch (LocalReproduction.Notice notice) {
                return () -> show(s, notice.getMessage());
            } catch (IOException | RuntimeException failure) {
                return () -> show(s, "未完成。请检查文件完整性、权限、路径及版本。需使用脱敏复现包，原稿快照无法重编。");
            }
        });
    }

    private static void show(ResearchSession s, String result) {
        s.reportFromHere(result);
        s.reportTitle = "本机排版复现";
    }

    private static ReproductionBundle preview(ResearchSession s, Set<Material> selected) {
        try {
            return ReproductionBundle.preview(s.notebook.store(), s.paper.id(), s.edition, selected);
        } catch (IOException failure) {
            // Never copy an exception into the room. It may contain paths or document fragments.
            s.message = "无法核对第 " + s.edition + " 稿。请检查疑似凭据、存档完整性与大小，未导出。";
            return null;
        }
    }

    private static boolean checkArchiveName(ResearchSession s, Path target) {
        try {
            ReproductionBundle.checkArchiveName(target);
            return true;
        } catch (IOException invalidName) {
            s.message = Files.isDirectory(target, NOFOLLOW_LINKS)
                    ? "ZIP 文件名与已有文件夹重名，未导出。请换一个文件名，原文件夹已保留。"
                    : "目标与文件或文件夹重名、文件名不适用或无法访问。请换一个较短的新文件名，原件会保留。";
            return false;
        }
    }

    static Object directoryKey(Path target) throws IOException {
        Path parent = target.getParent();
        // RecoveryFiles checks components below a volume root.
        return parent.equals(parent.getRoot()) ? Files.getFileStore(parent) : RecoveryFiles.fileKey(parent);
    }

    static Path destination(String input, Path collection) {
        String value = input.strip();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        Path file = Path.of(value);
        if (!file.isAbsolute() || !file.equals(file.normalize()) || value.startsWith("\\\\") || value.startsWith("//")
                || value.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR)
                || collection != null && file.startsWith(collection)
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
                .append(bundle.disclosure()).append("\n")
                .append("请另行阅读正文和图像。确认将保留所选文件中的原始信息。\n")
                .append("保存到 ").append(target).append("\n")
                .append("ZIP 的 SHA-256 摘要\n").append(receipt.archiveSha256()).append("\n\n")
                .append("论文 ID  ").append(manifest.paperId()).append("\n")
                .append("不记录源码提交，不另附参考文献库、图片、实验输入或证明环境。\n")
                .append("包内含 manifest.json 和以下文件。请核对文件大小和 SHA-256。\n");
        for (var file : manifest.files()) {
            text.append(file.path()).append("  ").append(file.bytes()).append(" 字节\n")
                    .append(file.sha256()).append('\n');
        }
        return text.append("\n仅核对文件完整性，未运行实验、编译源码或验证证明。请保持清单原样。").toString();
    }
}
