package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Keep picker entries as paths. Never put a private path or a raw picker error in a status message. */
final class StudioPdfImport {
    private static final String PICK_FAILED = "未能选择 PDF，请检查系统文件选择器或重新选择 PDF 文件。";
    private static final String IMPORT_FAILED = "未能导入 PDF。请重新选择可读、未加密的本机原件，并检查论文目录能否写入。";

    private StudioPdfImport() {}

    @FunctionalInterface interface Open { void accept(Paper paper) throws IOException; }

    private record Visit(Notebook notebook, Path collection) {
        boolean current(ResearchSession room) {
            return room.notebook == notebook && collection.equals(room.collection)
                    && room.screen == ResearchSession.Screen.LIBRARY && !room.quitting()
                    && room.progress.isEmpty() && !room.formOpen() && !room.approval.showing()
                    && !room.picker.showing() && !room.handoff.showing() && !room.drawVisible();
        }
    }

    static void choose(ResearchSession room, Consumer<StudioCollectionSwitch.Shelf> refresh, Open open) {
        var visit = new Visit(room.notebook, room.collection);
        if (room.pdfImportVisit != null || room.pathVisit != null || !visit.current(room)) return;
        room.pdfImportVisit = visit;
        try {
            room.pdfImportChooser.accept((paths, warning) -> {
                var selected = paths == null ? List.<Path>of() : new ArrayList<>(paths);
                boolean skipped = paths == null || warning != null && !warning.isBlank();
                room.accountUpdate(() -> {
                    if (room.pdfImportVisit != visit) return;
                    room.pdfImportVisit = null;
                    if (!visit.current(room)) return;
                    if (selected.isEmpty()) {
                        room.message = skipped ? PICK_FAILED : "已取消选择，未导入文档。";
                        return;
                    }
                    archive(room, visit, selected, refresh, open, skipped);
                });
            });
        } catch (RuntimeException | LinkageError | java.awt.AWTError unavailable) {
            room.pdfImportVisit = null;
            room.message = PICK_FAILED;
        }
    }

    private static Path selectedPdf(Path file) {
        if (file == null || !file.isAbsolute() || file.getFileName() == null
                || !file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf")
                || file.toString().codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
        return file.normalize();
    }

    private static void archive(ResearchSession room, Visit visit, List<Path> entries,
                                Consumer<StudioCollectionSwitch.Shelf> refresh, Open open, boolean skippedByPicker) {
        boolean single = entries.size() == 1;
        room.async("正在导入 " + entries.size() + " 份 PDF 的只读副本…", () -> {
            var seen = new HashSet<Path>();
            int imported = 0;
            Paper last = null;
            for (Path entry : entries) {
                if (Thread.interrupted()) throw new InterruptedException();
                try {
                    Path file = selectedPdf(entry);
                    if (!seen.add(file)) continue;
                    last = visit.notebook.importPdf(file);
                    imported++;
                } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
                    // The other files have independent read-only archives.
                }
            }
            if (Thread.interrupted()) throw new InterruptedException();
            if (single && last == null) return () -> {
                if (visit.current(room)) room.message = IMPORT_FAILED;
            };
            Paper selected = single ? last : null;
            int skipped = entries.size() - imported;
            String notice = skippedByPicker ? "另有不符合要求的选择项已跳过。" : "";
            String summary = "已导入 " + imported + " 份只读 PDF，跳过 " + skipped + " 项。"
                    + (skipped > 0 ? "请核对重复路径、文件和目录权限。" : "") + notice;
            StudioCollectionSwitch.Shelf shelf;
            try {
                shelf = StudioCollectionSwitch.Shelf.read(visit.notebook);
            } catch (IOException unavailable) {
                return () -> {
                    if (visit.current(room)) room.message = summary + "书架未能刷新，请重新打开。";
                };
            }
            return () -> {
                if (!visit.current(room)) return;
                refresh.accept(shelf);
                if (selected == null) room.message = summary;
                else try {
                    open.accept(selected);
                    room.message += notice;
                } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
                    room.message = "只读 PDF 已导入，预览未能打开。请从书架重新打开。" + notice;
                }
            };
        });
    }
}
