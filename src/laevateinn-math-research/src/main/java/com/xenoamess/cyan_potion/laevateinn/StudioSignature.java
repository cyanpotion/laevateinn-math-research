package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.identity.SignedFiles;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;

/** The native editor is the only surface that may show authors, disclosure fields and the private path. */
final class StudioSignature {
    private StudioSignature() {}

    static void request(ResearchSession s, Path profile) {
        if (!s.articleArchive || s.paper == null || s.edition < 1 || s.automating()
                || s.screen != ResearchSession.Screen.RESEARCH || !s.progress.isEmpty()) {
            s.message = "请在本篇空闲时打开已正式排版的稿件。";
            return;
        }
        var selection = new Selection(s.notebook, s.paper, s.edition, profile);
        s.async("正在本机核对匿名稿和排版记录…", () -> {
            try {
                String source = selection.manuscript();
                // The shelf keeps the opening topic even when the manuscript is retitled.
                String title = ArticleSource.read(source).orElseThrow().title();
                var book = new IdentityBook(profile);
                var bound = book.snapshot(selection.paper.id(), selection.edition);
                List<String> aliases = bound.anonymous() ? book.aliases() : List.of();
                return () -> {
                    if (!selection.current(s)) return;
                    if (!bound.anonymous()) selection.confirm(s, source, title, bound, null);
                    else if (aliases.isEmpty()) s.message = "请先在研究设置填写身份卡，再为本版选择作者。";
                    else {
                        String form = "# 本地别名  " + String.join("、", aliases)
                                + "\n# 示例格式  作者=别名|机构,ORCID\n" + book.disclosureTemplate();
                        s.edit("本版署名  ·  每位作者一行，只填写获准公开的字段", form, choices -> {
                            if (!selection.current(s)) return;
                            try {
                                Snapshot preview = book.preview(choices);
                                if (preview.anonymous()) s.message = "保留匿名稿，未生成署名文件。";
                                else selection.confirm(s, source, title, preview, choices);
                            } catch (IOException | IllegalArgumentException invalid) {
                                s.message = "请核对本地别名、英文署名和所选字段，每位作者只填写一次。";
                            }
                        });
                    }
                };
            } catch (OutOfMemoryError unavailable) {
                return () -> s.message = "本机内存不足，无法核对完整的署名稿。";
            } catch (IOException | RuntimeException failed) {
                return () -> s.message = "无法核对本版正式稿、排版记录或身份卡。未导出。";
            }
        });
    }

    private record Selection(Notebook notebook, Paper paper, int edition, Path profile) {
        @Override public String toString() { return "本地署名选择"; }

        private boolean current(ResearchSession s) {
            if (s.screen == ResearchSession.Screen.RESEARCH && s.notebook == notebook && s.paper == paper
                    && s.edition == edition && s.articleArchive && !s.automating() && s.progress.isEmpty()) return true;
            s.message = "稿件或研究状态已变化，请重新打开本版核对。";
            return false;
        }

        private String manuscript() throws IOException {
            if (!notebook.store().open(paper.id()).equals(paper) || notebook.kind(paper.id()) == Notebook.Kind.IMPORTED
                    || !notebook.articleBuildVerified(paper.id(), edition)) throw new IOException();
            return notebook.store().readVersion(paper.id(), edition);
        }

        private void confirm(ResearchSession s, String source, String title, Snapshot selected, String choices) {
            var models = ArticleSource.disclosedModels(source);
            String disclosure = models.isEmpty()
                    ? "本版未自动列出模型。如使用过 AI，请在公开前核对并补充说明。"
                    : "本版 AI 使用说明列出 Codex 和 " + String.join("、", models) + "。请核对是否有遗漏。";
            String preview = "第 " + edition + " 版 · " + title + "\n"
                    + (choices == null ? "使用本版已确认的署名，不读取新版身份卡。" : "仅本版固定以下字段。修改署名请另存新版。")
                    + "\n\n" + selected.preview() + "\n\n"
                    + disclosure + "\n"
                    + "在玩家档案中保存 main.tex、main.pdf 和校验清单，并打开本机目录。"
                    + "\n匿名原稿和论文 Git 保持不变。不上传或投稿。请另行核对分页、引用和 PDF 属性。";
            s.edit("署名预览  ·  确认后在本机导出，取消可返回", preview, input -> {
                if (!current(s)) return;
                if (!preview.equals(input.replace("\r\n", "\n"))) {
                    s.message = "预览内容已变化，未导出。请重新核对。";
                    return;
                }
                s.async("正在本机核对并生成署名副本，不会上传…", () -> {
                    try {
                        Path directory = export(source, selected, choices);
                        return () -> {
                            if (!current(s)) return;
                            try {
                                s.fileManager.open(directory);
                                s.message = "本版署名文件已核对。请查看打开的目录，另行核对分页与署名。";
                            } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
                                s.edit("已保存署名副本  ·  Ctrl+A 全选，再按 Ctrl+C 复制目录",
                                        directory.toString(), ignored -> s.message = "可在文件管理器中查看署名副本。");
                            }
                        };
                    } catch (OutOfMemoryError unavailable) {
                        return () -> s.message = "本机内存不足，无法完成署名副本。未上传。";
                    } catch (IOException | RuntimeException failed) {
                        return () -> s.message = "署名副本未完成。请核对本版、身份卡、英文排版环境和已有文件。未上传。";
                    }
                });
            });
        }

        private Path export(String source, Snapshot selected, String choices) throws IOException, InterruptedException {
            String signed = TexCompiler.signedSource(source, selected);
            if (!source.equals(manuscript())) throw new IOException();
            var book = new IdentityBook(profile);
            if (choices == null) {
                if (!book.snapshot(paper.id(), edition).equals(selected)) throw new IOException();
                try {
                    return SignedFiles.locate(profile, paper.id(), edition, signed);
                } catch (NoSuchFileException missing) {
                    // A previous export may have stopped after freezing the author choice.
                }
            }
            byte[] pdf = TexCompiler.compileSigned(source, selected).pdf();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (!source.equals(manuscript())) throw new IOException();
            if (choices != null) book.bind(paper.id(), edition, choices, selected);
            else if (!book.snapshot(paper.id(), edition).equals(selected)) throw new IOException();
            return SignedFiles.save(profile, paper.id(), edition, signed, pdf);
        }
    }
}
