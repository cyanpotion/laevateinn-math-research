package com.xenoamess.cyan_potion.laevateinn.window;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.awt.AWTError;
import java.awt.EventQueue;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.lwjgl.util.nfd.NativeFileDialog.*;

/** Select mixed attachments without reading them. The chat importer checks file types and contents. */
public final class ChatFilePicker {
    private static final AtomicBoolean OPEN = new AtomicBoolean();
    private static final String UNAVAILABLE = "无法选择聊天附件，请重试。";

    private ChatFilePicker() {}

    @FunctionalInterface
    public interface Reply {
        /** Cancellation has no paths or warning. A failed selection has a warning and no paths. */
        void complete(List<Path> paths, String warning);
    }

    /** Reply once asynchronously. Queue any changes to the chat on the game thread. */
    public static void choose(Reply callback) {
        choose(callback, ChatFilePicker::select);
    }

    static void choose(Reply callback, Supplier<File[]> dialog) {
        // A modal window can outlive the draft that opened it. Reject duplicates before posting to the EDT.
        if (!OPEN.compareAndSet(false, true)) {
            CompletableFuture.runAsync(() -> callback.complete(List.of(), "已有附件选择窗口，请先完成或取消选择。"));
            return;
        }
        var result = new CompletableFuture<List<Path>>();
        result.whenComplete((paths, failure) -> {
            OPEN.set(false);
            if (failure == null) callback.complete(paths, "");
            else callback.complete(List.of(), UNAVAILABLE);
        });
        try {
            result.completeAsync(() -> {
                var files = dialog.get();
                var paths = new ArrayList<Path>(files.length);
                for (var file : files) {
                    if (file.getPath().isEmpty()) throw new IllegalStateException();
                    paths.add(file.toPath().toAbsolutePath().normalize());
                }
                return List.copyOf(paths);
            }, EventQueue::invokeLater);
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            // Toolkit startup itself can fail before the EDT accepts the operation.
            CompletableFuture.runAsync(() -> result.completeExceptionally(unavailable));
        }
    }

    private static File[] select() {
        if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
        if (System.getProperty("os.name", "").startsWith("Windows")) return selectWindows();
        var dialog = new FileDialog((Frame) null, "选择聊天附件（可多选）", FileDialog.LOAD);
        try {
            dialog.setMultipleMode(true);
            dialog.setVisible(true);
            return dialog.getFiles();
        } finally {
            dialog.dispose();
        }
    }

    // Use the shell's path set so long Unicode paths do not share a fixed-size AWT selection buffer.
    private static File[] selectWindows() {
        if (NFD_Init() != NFD_OKAY) throw new IllegalStateException();
        try (var stack = MemoryStack.stackPush()) {
            var output = stack.callocPointer(1);
            int status = NFD_OpenDialogMultiple(output, null, (CharSequence) null);
            if (status == NFD_CANCEL) return new File[0];
            long set = output.get(0);
            if (status != NFD_OKAY || set == 0) throw new IllegalStateException();
            try {
                var count = stack.callocInt(1);
                if (NFD_PathSet_GetCount(set, count) != NFD_OKAY || count.get(0) <= 0) {
                    throw new IllegalStateException();
                }
                var files = new File[count.get(0)];
                var path = stack.callocPointer(1);
                for (int i = 0; i < files.length; i++) {
                    path.put(0, 0);
                    if (NFD_PathSet_GetPath(set, i, path) != NFD_OKAY || path.get(0) == 0) {
                        throw new IllegalStateException();
                    }
                    try {
                        files[i] = new File(MemoryUtil.memUTF8(path.get(0)));
                    } finally {
                        NFD_PathSet_FreePath(path.get(0));
                    }
                }
                return files;
            } finally {
                NFD_PathSet_Free(set);
            }
        } finally {
            NFD_Quit();
        }
    }
}
