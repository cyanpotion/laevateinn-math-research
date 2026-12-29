package com.xenoamess.cyan_potion.laevateinn.window;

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
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.lwjgl.util.nfd.NativeFileDialog.*;

/** Native single-file selection. The importer remains responsible for validating the PDF. */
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

    public static void choose(Reply callback) {
        choose(callback, () -> {
            if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
            return System.getProperty("os.name", "").startsWith("Windows") ? new WindowsDialog() : new NativeDialog();
        });
    }

    interface Dialog extends AutoCloseable {
        File[] select();
        @Override void close();
    }

    // AWT's single-select dialog on Windows can return a truncated non-path beyond MAX_PATH.
    // NFD uses the shell's single-file picker and returns the full UTF-8 path.
    private static final class WindowsDialog implements Dialog {
        WindowsDialog() {
            if (NFD_Init() != NFD_OKAY) throw new IllegalStateException();
        }

        @Override public File[] select() {
            try (var stack = MemoryStack.stackPush()) {
                var filter = NFDFilterItem.malloc(1, stack).name(stack.UTF8("PDF")).spec(stack.UTF8("pdf"));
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
        private final FileDialog dialog = new FileDialog((Frame) null, "选择 PDF 文件", FileDialog.LOAD);

        @Override public File[] select() {
            dialog.setMultipleMode(false);
            dialog.setFilenameFilter((directory, name) -> pdf(name));
            dialog.setVisible(true);
            return dialog.getFiles();
        }

        @Override public void close() { dialog.dispose(); }
    }

    private record Selection(Path path, String warning) {}
    private static final Selection UNAVAILABLE = new Selection(null, "无法使用文件选择器，请填写 PDF 的绝对路径。");

    static void choose(Reply callback, Supplier<Dialog> dialogs) {
        // A form can be discarded while its native window is still open. Claim the picker before
        // posting to the EDT so a new request cannot queue a second modal window behind it.
        if (!OPEN.compareAndSet(false, true)) {
            CompletableFuture.runAsync(() -> callback.complete(null, "已有文件选择窗口，请先完成或取消选择。"));
            return;
        }
        var result = new CompletableFuture<Selection>();
        result.thenAccept(selected -> {
            OPEN.set(false);
            callback.complete(selected.path(), selected.warning());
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
            if (files != null && files.length == 0) return new Selection(null, "");
            // Native dialogs can ignore filename filters or accept a directly typed path.
            if (files == null || files.length != 1 || files[0] == null || !pdf(files[0].getName())) {
                return new Selection(null, "请选择一个 PDF 文件，或填写 PDF 的绝对路径。");
            }
            return new Selection(files[0].toPath().toAbsolutePath().normalize(), "");
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            return UNAVAILABLE;
        }
    }

    private static boolean pdf(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".pdf");
    }
}
