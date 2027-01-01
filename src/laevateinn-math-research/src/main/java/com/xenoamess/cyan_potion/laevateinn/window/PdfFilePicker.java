package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.i18n.I18n;
import com.xenoamess.cyan_potion.laevateinn.StudioLanguage;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.nfd.NFDFilterItem;

import java.awt.AWTError;
import java.awt.EventQueue;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.lwjgl.util.nfd.NativeFileDialog.*;

/** Single submission copy or multi-select shelf import. The importer remains responsible for validating the PDF. */
public final class PdfFilePicker {
    private static final AtomicBoolean OPEN = new AtomicBoolean();

    private PdfFilePicker() {}

    /** Deliver a normalized absolute path once, or null if no PDF was selected. */
    public static void choose(Consumer<Path> callback) {
        choose((path, warning) -> callback.accept(path));
    }

    /** Only an explicit cancellation has neither a path nor a warning. */
    @FunctionalInterface
    public interface Reply extends Consumer<Path> {
        void complete(Path path, String warning);
        @Override default void accept(Path path) { complete(path, ""); }
    }

    @FunctionalInterface
    public interface FilesReply {
        void complete(List<Path> paths, String warning);
    }

    public static void choose(Reply callback) {
        choose(StudioLanguage.chinese(), callback);
    }

    public static void choose(I18n texts, Reply callback) {
        choose(callback, () -> dialog(false, texts));
    }

    public static void chooseFiles(FilesReply callback) {
        chooseFiles(StudioLanguage.chinese(), callback);
    }

    public static void chooseFiles(I18n texts, FilesReply callback) {
        chooseFiles(callback, () -> dialog(true, texts));
    }

    private static Dialog dialog(boolean multiple, I18n texts) {
        if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
        return System.getProperty("os.name", "").startsWith("Windows")
                ? new WindowsDialog(multiple) : new NativeDialog(multiple, texts);
    }

    interface Dialog extends AutoCloseable {
        File[] select();
        @Override void close();
    }

    // AWT's single-select dialog on Windows can return a truncated non-path beyond MAX_PATH.
    // NFD uses the shell's single-file picker and returns the full UTF-8 path.
    private static final class WindowsDialog implements Dialog {
        private final boolean multiple;

        WindowsDialog(boolean multiple) {
            this.multiple = multiple;
            if (NFD_Init() != NFD_OKAY) throw new IllegalStateException();
        }

        @Override public File[] select() {
            try (var stack = MemoryStack.stackPush()) {
                var filter = NFDFilterItem.malloc(1, stack).name(stack.UTF8("PDF")).spec(stack.UTF8("pdf"));
                if (multiple) return WindowsFileSelection.multiple(stack, filter);
                var output = stack.callocPointer(1);
                int status = NFD_OpenDialog(output, filter, (CharSequence) null);
                if (status == NFD_CANCEL) return new File[0];
                if (status != NFD_OKAY || output.get(0) == 0) throw new IllegalStateException();
                long path = output.get(0);
                try {
                    return new File[]{new File(MemoryUtil.memUTF8(path))};
                } finally {
                    NFD_FreePath(path);
                }
            }
        }

        @Override public void close() { NFD_Quit(); }
    }

    private static final class NativeDialog implements Dialog {
        private final FileDialog dialog;

        NativeDialog(boolean multiple, I18n texts) {
            dialog = new FileDialog((Frame) null, texts.get(multiple ? "native.file.pdfs" : "native.file.pdf"), FileDialog.LOAD);
            dialog.setMultipleMode(multiple);
        }

        @Override public File[] select() {
            dialog.setFilenameFilter((directory, name) -> pdf(name));
            dialog.setVisible(true);
            return dialog.getFiles();
        }

        @Override public void close() { dialog.dispose(); }
    }

    private record Selection(List<Path> paths, String warning) {}
    private static final Selection UNAVAILABLE = new Selection(List.of(), "无法打开系统文件选择器，请重试。");

    static void choose(Reply callback, Supplier<Dialog> dialogs) {
        chooseFiles((paths, warning) -> {
            if (paths.size() > 1 || !paths.isEmpty() && !warning.isEmpty()) {
                callback.complete(null, "请选择一个 PDF 文件。");
            } else {
                callback.complete(paths.isEmpty() ? null : paths.getFirst(), warning);
            }
        }, dialogs);
    }

    static void chooseFiles(FilesReply callback, Supplier<Dialog> dialogs) {
        // A form can be discarded while its native window is still open. Claim the picker before
        // posting to the EDT so a new request cannot queue a second modal window behind it.
        if (!OPEN.compareAndSet(false, true)) {
            CompletableFuture.runAsync(() -> callback.complete(List.of(), "已有文件选择窗口，请先完成或取消选择。"));
            return;
        }
        var result = new CompletableFuture<Selection>();
        result.thenAccept(selected -> {
            OPEN.set(false);
            callback.complete(selected.paths(), selected.warning());
        });
        try {
            EventQueue.invokeLater(() -> result.complete(selection(dialogs)));
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            // The toolkit itself may be unavailable before an event can be posted.
            result.completeAsync(() -> UNAVAILABLE);
        }
    }

    private static Selection selection(Supplier<Dialog> dialogs) {
        try (var dialog = dialogs.get()) {
            var files = dialog.select();
            if (files == null) return UNAVAILABLE;
            var paths = new ArrayList<Path>(files.length);
            for (var file : files) {
                // Dialogs can ignore filters. One entry must never inject another line in the editable form.
                if (file == null || !pdf(file.getName()) || file.getPath().codePoints().anyMatch(Character::isISOControl))
                    continue;
                try {
                    paths.add(file.toPath().toAbsolutePath().normalize());
                } catch (java.nio.file.InvalidPathException invalid) {
                    // Keep the other selections.
                }
            }
            int skipped = files.length - paths.size();
            return new Selection(List.copyOf(paths), skipped == 0 ? "" : "已跳过 " + skipped + " 项，请选择有效的 PDF 文件。");
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            return UNAVAILABLE;
        }
    }

    private static boolean pdf(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".pdf");
    }
}
