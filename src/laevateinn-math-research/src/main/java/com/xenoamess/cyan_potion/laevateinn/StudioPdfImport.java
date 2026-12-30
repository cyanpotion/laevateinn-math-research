package com.xenoamess.cyan_potion.laevateinn;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

/** Each confirmed line names one source. Never echo a local path in a public status message. */
final class StudioPdfImport {
    private StudioPdfImport() {}

    static Path path(String line) {
        String value = line.strip();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        Path path = Path.of(value);
        if (!path.isAbsolute()) throw new IllegalArgumentException();
        return path.normalize();
    }

    static void batch(ResearchSession room, List<String> entries, Consumer<StudioCollectionSwitch.Shelf> refresh) {
        var book = room.notebook;
        room.async("正在导入 " + entries.size() + " 份 PDF 的只读副本…", () -> {
            var seen = new HashSet<Path>();
            int imported = 0;
            for (String entry : entries) {
                if (Thread.interrupted()) throw new InterruptedException();
                try {
                    Path file = path(entry);
                    if (!seen.add(file)) continue;
                    book.importPdf(file);
                    imported++;
                } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
                    // The other files have independent read-only archives.
                }
            }
            int skipped = entries.size() - imported;
            String summary = "已导入 " + imported + " 份只读 PDF，跳过 " + skipped + " 项。"
                    + (skipped > 0 ? "请核对重复路径、文件和目录权限。" : "");
            StudioCollectionSwitch.Shelf shelf;
            try {
                shelf = StudioCollectionSwitch.Shelf.read(book);
            } catch (IOException unavailable) {
                return () -> room.message = summary + "书架未能刷新，请重新打开。";
            }
            return () -> {
                if (room.notebook != book) return;
                refresh.accept(shelf);
                room.message = summary;
            };
        });
    }
}
