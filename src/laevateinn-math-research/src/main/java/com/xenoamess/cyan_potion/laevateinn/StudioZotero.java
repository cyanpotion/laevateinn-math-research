package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibDesk;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.ZoteroBridge;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** A one-shot local search followed by a separate, optional import into the player's library. */
final class StudioZotero {
    private static final String CHANGED = "论文、版本或账号已变化。请重新打开文献库检索。";

    @FunctionalInterface
    interface Lookup {
        String preview(String query) throws IOException, InterruptedException;
    }

    private StudioZotero() {}

    static void open(ResearchSession s, Path home, Path profile) {
        open(s, home, profile, ZoteroBridge::preview);
    }

    static void open(ResearchSession s, Path home, Path profile, Lookup lookup) {
        if (!s.zoteroControls()) return;
        var from = new Origin(s.notebook, s.paper, s.edition, s.collection, s.advisor.selectedAccount(), s.report);
        s.editFields("Zotero 本机检索 · 确认后只读指定分类，不导入", ZoteroBridge.template(), query -> {
            if (!from.visible(s)) return;
            s.async("正在本机 Zotero 读取一页书目…", () -> {
                String preview;
                try {
                    if (!from.current(s)) return from.notice(s, CHANGED);
                    preview = lookup.preview(query);
                    if (!from.current(s)) return from.notice(s, CHANGED);
                } catch (ZoteroBridge.Notice notice) {
                    return from.notice(s, "本次未导入。" + notice.getMessage());
                } catch (IOException | RuntimeException failure) {
                    return from.notice(s, "未取得本机书目，本次未导入。请检查 Zotero 的本机通信设置与论文目录。");
                }
                return () -> {
                    if (!from.visible(s)) return;
                    s.edit("核对 Zotero 书目 · 可整条删除，确认后仅导入游戏文献库", preview, input -> {
                        if (!from.visible(s)) return;
                        String retained = selection(preview, input);
                        if (retained == null) {
                            s.message = "未导入。请仅删除不需要的整条书目。修改字段可另用「整理文献」。";
                        } else if (retained.isEmpty()) {
                            s.message = "没有保留书目，本机文献库未更改。";
                        } else {
                            s.async("正在核对并导入本机书目…", () -> from.save(s, home, profile, retained));
                        }
                    });
                };
            });
        });
    }

    // The bridge renders canonical BibTeX. An edited preview may only remove complete entries,
    // never inject a BibDesk query, change a generated key or introduce unreviewed fields.
    private static String selection(String preview, String input) {
        if (input.length() > 512 * 1024) return null;
        var offered = new HashSet<>(entries(preview));
        var chosen = entries(input);
        for (String entry : chosen) {
            if (!entry.startsWith("@") || !offered.remove(entry)) return null;
        }
        return String.join("\n\n", chosen);
    }

    private static List<String> entries(String form) {
        String text = form.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("%"))
                .collect(Collectors.joining("\n"));
        return text.isEmpty() ? List.of() : List.of(text.split("\n(?=@)"));
    }

    private record Origin(Notebook book, Paper paper, int edition, Path collection, Optional<UUID> account,
                          String report) {
        // UI state belongs to the game thread. Ignore replies even if a different report has the same text.
        boolean visible(ResearchSession s) {
            return s.zoteroControls() && s.report == report && s.notebook == book && s.paper == paper
                    && s.edition == edition && collection.equals(s.collection) && account.equals(s.advisor.selectedAccount());
        }

        boolean current(ResearchSession s) throws IOException {
            return paper.equals(book.store().open(paper.id())) && account.equals(s.advisor.selectedAccount())
                    && !Thread.currentThread().isInterrupted();
        }

        Runnable notice(ResearchSession s, String text) {
            return () -> {
                if (visible(s)) s.message = text;
            };
        }

        Runnable save(ResearchSession s, Path home, Path profile, String retained) {
            try {
                if (!current(s)) return notice(s, CHANGED);
                String feedback = ReportText.display(s.language, () -> BibDesk.save(book, paper.id(), edition, home, profile, retained));
                // Subsequent detail lines can contain private citation keys. Keep only the status summary.
                String summary = feedback.lines().findFirst().orElse("");
                String refreshed = ReportText.display(s.language, () -> BibDesk.report(book, paper.id(), edition, home, profile));
                return () -> {
                    if (!visible(s)) return;
                    s.report = refreshed + s.language.texts().get("assistants.importSummary") + summary;
                    s.reportPage = 0;
                    s.message = "请核对本机文献库的处理结果。未写入 Zotero。";
                };
            } catch (IOException | RuntimeException failure) {
                return notice(s, "无法确认本机导入结果，请重新打开文献库核对。未写入 Zotero。");
            }
        }

        @Override public String toString() { return "Zotero lookup"; }
    }
}
