package com.xenoamess.cyan_potion.laevateinn.window;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.awt.AWTError;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.lwjgl.util.nfd.NativeFileDialog.*;

/** Select an existing local directory. The caller still validates its intended use. */
public final class DirectoryPicker {
    private static final AtomicBoolean OPEN = new AtomicBoolean();
    private static final Selection INVALID = new Selection(null, "请选择已存在的本机目录。");
    private static final String UNAVAILABLE = "无法打开目录选择器，请填写本机目录的绝对路径。";

    private DirectoryPicker() {}

    /** Reply once asynchronously. Only cancellation returns both a null path and an empty warning. */
    public static void choose(PdfFilePicker.Reply reply) {
        choose(reply, DirectoryPicker::select);
    }

    static void choose(PdfFilePicker.Reply reply, Supplier<String> dialog) {
        // A form can close while the native picker still owns a modal window.
        if (!OPEN.compareAndSet(false, true)) {
            CompletableFuture.runAsync(() -> reply.complete(null, "已有目录选择窗口，请先完成或取消选择。"));
            return;
        }
        var selected = new CompletableFuture<String>();
        selected.thenApplyAsync(DirectoryPicker::check).whenCompleteAsync((value, failure) -> {
            OPEN.set(false);
            if (failure != null) reply.complete(null, UNAVAILABLE);
            else reply.complete(value.path(), value.warning());
        });
        try {
            selected.completeAsync(dialog, EventQueue::invokeLater);
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            selected.completeExceptionally(unavailable);
        }
    }

    private record Selection(Path path, String warning) {}

    private static Selection check(String text) {
        if (text == null) return new Selection(null, "");
        // Reject shares before probing the filesystem, and keep a selection on one editable line.
        if (text.startsWith("\\\\") || text.startsWith("//")
                || text.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
            return INVALID;
        }
        try {
            Path path = Path.of(text);
            if (!path.isAbsolute() || path.toString().startsWith("\\\\") || !path.equals(path.normalize())
                    || !Files.isDirectory(path, NOFOLLOW_LINKS)) return INVALID;
            return new Selection(path, "");
        } catch (InvalidPathException | SecurityException unavailable) {
            return INVALID;
        }
    }

    // NFD provides the Windows shell picker and the Linux GTK or desktop portal picker.
    private static String select() {
        if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
        if (NFD_Init() != NFD_OKAY) throw new IllegalStateException();
        try (var stack = MemoryStack.stackPush()) {
            var output = stack.callocPointer(1);
            int status = NFD_PickFolder(output, (CharSequence) null);
            if (status == NFD_CANCEL) return null;
            long path = output.get(0);
            if (status != NFD_OKAY || path == 0) throw new IllegalStateException();
            try {
                return MemoryUtil.memUTF8(path);
            } finally {
                NFD_FreePath(path);
            }
        } finally {
            NFD_Quit();
        }
    }
}
