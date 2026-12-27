package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.AWTError;
import java.awt.EventQueue;
import java.awt.FileDialog;
import java.awt.Frame;
import java.io.File;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Native single-file selection. The importer remains responsible for validating the PDF. */
public final class PdfFilePicker {
    private PdfFilePicker() {}

    /** Deliver a normalized absolute path once, or null on cancellation or an unavailable desktop. */
    public static void choose(Consumer<Path> callback) {
        choose(callback, NativeDialog::new);
    }

    interface Dialog extends AutoCloseable {
        File[] select();
        @Override void close();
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

    static void choose(Consumer<Path> callback, Supplier<Dialog> dialogs) {
        var result = new CompletableFuture<Path>();
        result.thenAccept(callback);
        try {
            EventQueue.invokeLater(() -> result.complete(selection(dialogs)));
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            // The toolkit itself may be unavailable before an event can be posted.
            result.completeAsync(() -> null);
        }
    }

    private static Path selection(Supplier<Dialog> dialogs) {
        try (var dialog = dialogs.get()) {
            var files = dialog.select();
            // Native dialogs can ignore filename filters or accept a directly typed path.
            if (files == null || files.length != 1 || files[0] == null || !pdf(files[0].getName())) return null;
            return files[0].toPath().toAbsolutePath().normalize();
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            return null;
        }
    }

    private static boolean pdf(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".pdf");
    }
}
