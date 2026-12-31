package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker;
import java.awt.Color;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;

/** Each paper owns its draft snapshots, including completions arriving after a paper switch. */
final class StudioDeskAttachments {
    private static final Color INK = new Color(0x143e37), MUTED = new Color(0x52665c), WARM = new Color(0x794a15);
    private final StudioChatAttachments selection = new StudioChatAttachments();
    Consumer<ChatFilePicker.Reply> chooser = ChatFilePicker::choose;
    Clipboard clipboard;
    private String warning = "";
    private Preview preview;

    int size() { return selection.count(); }
    boolean busy() { return selection.busy(); }
    boolean open() { return selection.open(); }
    boolean privateContent() { return selection.privateContent(); }
    List<ChatDocument> documents() { return selection.documents(); }
    String summary() { return selection.summary(); }
    String notice() { return warning.isEmpty() ? selection.notice() : warning; }
    void add(ChatDocument document) { selection.add(document); }
    void close() { endPreview(); selection.close(); }
    void clear() { close(); warning = ""; selection.clear(); }
    void scroll(double offset) {
        if (!open() || busy() || !Double.isFinite(offset) || offset == 0) return;
        if (preview == null) selection.scroll(offset);
        else preview.turn(offset > 0 ? -1 : 1);
    }

    // File lists can also expose text paths. Let only ordinary text fall through to the editor.
    boolean paste(ResearchSession s) {
        try {
            var target = clipboard == null ? Toolkit.getDefaultToolkit().getSystemClipboard() : clipboard;
            var contents = target.getContents(null);
            if (contents == null) return false;
            boolean files = contents.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            if (!files && !contents.isDataFlavorSupported(DataFlavor.imageFlavor)) return false;
            if (busy()) return true;
            warning = "";
            endPreview();
            if (files) {
                var paths = new ArrayList<Path>();
                if (contents.getTransferData(DataFlavor.javaFileListFlavor) instanceof List<?> items) {
                    for (var item : items) {
                        if (!(item instanceof File file)) throw new IOException();
                        paths.add(file.toPath());
                    }
                }
                if (paths.isEmpty()) throw new IOException();
                selection.files(s, reply -> reply.complete(paths, ""));
            } else if (contents.getTransferData(DataFlavor.imageFlavor) instanceof Image image) {
                selection.screenshot(s, image);
            } else throw new IOException();
        } catch (java.awt.HeadlessException unavailable) {
            return false;
        } catch (UnsupportedFlavorException | IOException | RuntimeException | java.awt.AWTError unavailable) {
            warning = "无法读取剪贴板，请重新复制后粘贴。";
        }
        return true;
    }

    void press(ResearchSession s, String id) {
        if (id.equals("desk_attach")) { selection.show(); return; }
        if (!open()) return;
        if (id.equals("desk_attach_done")) { close(); return; }
        if (id.equals("desk_attach_back")) { endPreview(); return; }
        if (id.equals("desk_attach_next")) { scroll(-1); return; }
        if (id.equals("desk_attach_prev")) { scroll(1); return; }
        if (busy() || preview != null) return;
        switch (id) {
            case "desk_files" -> { warning = ""; selection.files(s, chooser); }
            case "desk_attach_clear" -> { warning = ""; selection.clear(); }
            default -> {
                if (id.matches("desk_attach_[0-5]")) selection.toggle(s, id.charAt(id.length() - 1) - '0');
                else if (id.matches("desk_attach_view_[0-5]")) {
                    var doc = selection.documentAt(id.charAt(id.length() - 1) - '0');
                    if (doc != null) preview = new Preview(doc);
                }
            }
        }
    }

    private void endPreview() {
        if (preview != null) preview.cancel();
        preview = null;
    }

    private static void pageButtons(StudioCanvas c, int page, int pages, int y) {
        if (pages < 2) return;
        if (page > 0) c.button("desk_attach_prev", "上一页", 279, y, 96, 36, false, true);
        String counter = (page + 1) + " / " + pages;
        c.text(counter, 460 - c.width(counter, 17) / 2, y + 25, 17, INK);
        if (page + 1 < pages) c.button("desk_attach_next", "下一页", 545, y, 96, 36, false, true);
    }

    void paint(StudioCanvas c, ResearchSession s) {
        c.accountPanel();
        if (preview != null) { preview.paint(c, s); return; }
        c.title("本篇附件 · " + size() + " 份", 76, 228, 29, INK);
        if (busy()) c.disabledButton("正在读取…", 493, 195, 209, 44);
        else c.button("desk_files", "＋ 选择本机文件", 493, 195, 209, 44, true, true);
        if (busy() || size() == 0) c.disabledButton("清空", 720, 195, 122, 44);
        else c.button("desk_attach_clear", "清空", 720, 195, 122, 44, false, true);
        c.text("可多选 PDF、PNG、JPEG 和 UTF-8 文本。按 Ctrl+V 可粘贴截图或文件。", 78, 268, 18, MUTED);
        var rows = selection.rows();
        if (rows.isEmpty()) {
            String hint = busy() ? "正在准备附件…" : "还没有附件";
            c.title(hint, 460 - c.width(hint, 26) / 2, 423, 26, INK);
            if (s.paper != null) c.lines(s.paper.title(), 110, 471, 700, 18, 2, MUTED);
        }
        for (int row = 0; row < rows.size(); row++) {
            int y = 287 + row * 49;
            c.g.setColor(new Color(0xfffdf6));
            c.g.fillRoundRect(74, y, 770, 44, 12, 12);
            c.lines(rows.get(row), 88, y + 29, 539, 18, 1, INK);
            if (busy()) continue;
            c.button("desk_attach_view_" + row, "查看", 642, y + 4, 87, 35, false, true);
            c.button("desk_attach_" + row, "移除", 743, y + 4, 87, 35, false, true);
        }
        if (!busy()) pageButtons(c, selection.page(), selection.pages(), 591);
        c.lines(notice(), 78, 650, 750, 17, 1, WARM);
        c.text("发送后主笔可读取附件。移除或清空不会删除本机原件。", 78, 692, 18, MUTED);
        c.button("desk_attach_done", "完成", 705, 663, 137, 44, false, true);
    }

    private static final class Preview {
        private static final int ROWS = 14;
        private final ChatDocument doc;
        private final StudioPreviewLayout text = new StudioPreviewLayout();
        private int page;
        private Image image;
        private Thread worker;
        private boolean failed;

        Preview(ChatDocument doc) {
            this.doc = doc;
            page = doc.page() - 1;
        }

        int pages() {
            return doc.kind() == ChatDocument.Kind.TEXT ? Math.max(1, Math.ceilDiv(text.rows().size(), ROWS)) : doc.pages();
        }

        void cancel() {
            text.cancel();
            if (worker != null) worker.interrupt();
            worker = null;
        }

        void turn(int step) {
            int next = page + step;
            if (next < 0 || next >= pages()) return;
            if (doc.kind() == ChatDocument.Kind.PDF) {
                cancel();
                image = null;
                failed = false;
            }
            page = next;
        }

        // Render only the visible page, without changing which PDF page the model receives.
        private void loadImage(ResearchSession s) {
            int number = page + 1;
            worker = Thread.ofVirtual().unstarted(() -> {
                Thread job = Thread.currentThread();
                try {
                    String data = doc.image(number);
                    var pixels = Base64.getDecoder().decode(data.substring(data.indexOf(',') + 1));
                    var loaded = new javax.swing.ImageIcon(pixels).getImage();
                    if (loaded.getWidth(null) <= 0 || loaded.getHeight(null) <= 0) throw new IOException();
                    s.accountUpdate(() -> publish(job, loaded));
                } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
                    s.accountUpdate(() -> publish(job, null));
                }
            });
            worker.start();
        }

        private void publish(Thread job, Image loaded) {
            if (worker != job) return;
            worker = null;
            image = loaded;
            failed = loaded == null;
        }

        private void prepare(StudioCanvas c, ResearchSession s) {
            if (failed || image != null || worker != null || text.ready()) return;
            if (doc.kind() != ChatDocument.Kind.TEXT) {
                loadImage(s);
                return;
            }
            try {
                text.prepare(c.metrics(18), "", doc.text(1), s::accountUpdate);
                failed = text.failed();
            } catch (IOException unavailable) {
                failed = true;
            }
        }

        void paint(StudioCanvas c, ResearchSession s) {
            prepare(c, s);
            c.lines(doc.title(), 78, 226, 750, 22, 1, INK);
            c.g.setColor(Color.WHITE);
            c.g.fillRoundRect(76, 247, 766, 389, 15, 15);
            if (image != null) {
                int width = image.getWidth(null), height = image.getHeight(null);
                double scale = Math.min(750.0 / width, 373.0 / height);
                int w = Math.max(1, (int) (width * scale)), h = Math.max(1, (int) (height * scale));
                c.g.drawImage(image, 76 + (766 - w) / 2, 247 + (389 - h) / 2, w, h, null);
            } else if (text.ready()) {
                int start = page * ROWS;
                for (int i = 0; i < ROWS && start + i < text.rows().size(); i++) {
                    c.text(text.rows().get(start + i), 92, 280 + i * 26, 18, INK);
                }
            } else c.text(failed ? "暂时无法显示此附件，请核对原件。" : "正在打开预览…", 94, 280, 18, MUTED);
            c.text("本机预览 · #" + doc.digest().substring(0, 8), 78, 692, 18, MUTED);
            pageButtons(c, page, pages(), 667);
            c.button("desk_attach_back", "返回清单", 705, 663, 137, 44, false, true);
        }
    }
}
