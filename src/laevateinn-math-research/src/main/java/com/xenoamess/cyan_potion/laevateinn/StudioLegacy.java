package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;

/** Desktop-only selection and confirmation for read-only imports. No source program is started. */
final class StudioLegacy {
    private StudioLegacy() {}

    @FunctionalInterface
    interface Refresh { void shelf() throws IOException; }

    private static boolean available(ResearchSession s, Notebook expected) {
        return s.screen == ResearchSession.Screen.LIBRARY && s.notebook == expected && !s.researchInProgress();
    }

    static void request(ResearchSession s, Refresh refresh) {
        var book = s.notebook;
        if (!available(s, book)) return;
        s.editDirectory("批量导入研究项目  ·  选择含 papers 的旧工作区，或输入本机绝对路径。先只读扫描，选定并确认后才复制。",
                "", false, path -> {
                    if (!available(s, book)) return;
                    Path source = Path.of(path.strip().replaceAll("^\"|\"$", ""));
                    if (!source.isAbsolute()) throw new IllegalArgumentException();
                    s.async("只读核对旧工作区和书架，未导入…", () -> {
                        LegacyImport.Plan plan;
                        try {
                            plan = LegacyImport.plan(source, book, StudioMigration::report);
                        } catch (IOException | RuntimeException unavailable) {
                            return () -> s.message = "无法读取清单，请检查权限、来源目录及论文库是否相互独立。";
                        }
                        var rows = plan.rows();
                        if (rows.stream().noneMatch(LegacyImport.Row::selectable)) {
                            var report = new StringBuilder(rows.isEmpty()
                                    ? "未发现候选旧稿。请核对所选工作区是否包含 papers 目录及各篇原稿。"
                                    : "本次清单没有可选项。请按提示核对原件后重新扫描。");
                            for (var row : rows) {
                                report.append("\n#").append(row.number()).append("  ·  ").append(row.detail());
                            }
                            report.append("\n\n").append(plan.report());
                            return () -> {
                                if (!available(s, book)) return;
                                s.reportFromHere(report.toString());
                                s.reportTitle = "旧稿扫描";
                                s.message = "本次只读扫描，未导入旧稿。";
                            };
                        }
                        return () -> {
                            if (!available(s, book)) return;
                            s.edit("先看清单和检查结果。只改首行，例如「选择=1,3-5」，下一步核对复制范围。",
                                    plan.template(), form -> {
                                if (!available(s, book)) return;
                                LegacyImport.Selection selection;
                                try {
                                    selection = plan.selectForm(form);
                                } catch (IOException | IllegalArgumentException invalid) {
                                    s.message = "未导入。请只填可选的编号，保留清单原文并检查有无重复。";
                                    return;
                                }
                                String summary = selection.confirmation();
                                s.edit("确认本机复制  ·  只读收录，不推进研究或重用旧回执", summary, confirmation -> {
                                    if (!available(s, book) || !summary.equals(confirmation)) {
                                        s.message = "未导入。书架状态或确认内容有变动。";
                                        return;
                                    }
                                    copy(s, book, selection, refresh);
                                });
                            });
                        };
                    });
                });
    }

    private static void copy(ResearchSession s, Notebook book, LegacyImport.Selection selection, Refresh refresh) {
        s.async("逐篇复制并检查本机 Git，取消将在篇间生效…", () -> {
            String summary;
            try {
                summary = selection.run(Thread.currentThread()::isInterrupted).report();
            } catch (IOException | RuntimeException changed) {
                summary = "导入未完全确认。请重新预检后核对已收录篇目。原工作区保持不变。";
            }
            String report = summary;
            return () -> {
                if (s.notebook != book || s.screen != ResearchSession.Screen.LIBRARY) {
                    s.message = "请回到原论文书架核对已收录的篇目。";
                    return;
                }
                try {
                    refresh.shelf();
                } catch (IOException unreadable) {
                    s.message = "请重新打开书架检查导入结果。";
                    return;
                }
                s.reportFromHere(report);
                s.reportTitle = "旧稿收录";
                s.message = "只读保留旧资料。未运行旧脚本，历史记录不代表本机已核验。";
            };
        });
    }
}
