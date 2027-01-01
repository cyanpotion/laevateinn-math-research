package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.i18n.I18n;
import com.xenoamess.cyan_potion.laevateinn.StudioLanguage;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.nfd.NFDFilterItem;

import java.awt.AWTError;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.lwjgl.util.nfd.NativeFileDialog.*;

/** Select paths only. Reading, approval and exclusive creation remain with the importing or exporting action. */
public final class LocalFilePicker {
    public enum Kind { OPEN_ZIP, SAVE_ZIP, ATTACHMENTS }

    private static final AtomicBoolean OPEN = new AtomicBoolean();
    private static final Selection UNAVAILABLE = warning("无法打开系统文件选择器，请重试。");
    private static final Selection INVALID = warning("请选择有效的本机文件。");

    private LocalFilePicker() {}

    /** Reply once asynchronously. Only cancellation returns both an empty list and an empty warning. */
    public static void choose(Kind kind, PdfFilePicker.FilesReply reply) {
        choose(StudioLanguage.chinese(), kind, reply);
    }

    public static void choose(I18n texts, Kind kind, PdfFilePicker.FilesReply reply) {
        choose(kind, reply, () -> select(kind, texts));
    }

    static void choose(Kind kind, PdfFilePicker.FilesReply reply, Supplier<File[]> dialog) {
        if (!OPEN.compareAndSet(false, true)) {
            CompletableFuture.runAsync(() -> reply.complete(List.of(), "已有文件选择窗口，请先完成或取消选择。"));
            return;
        }
        var selected = new CompletableFuture<File[]>();
        selected.thenApplyAsync(files -> check(kind, files)).whenCompleteAsync((value, failure) -> {
            OPEN.set(false);
            var result = failure == null ? value : UNAVAILABLE;
            reply.complete(result.paths(), result.warning());
        });
        try {
            selected.completeAsync(dialog, EventQueue::invokeLater);
        } catch (RuntimeException | AWTError | LinkageError unavailable) {
            selected.completeExceptionally(unavailable);
        }
    }

    private record Selection(List<Path> paths, String warning) {}

    private static Selection warning(String message) {
        return new Selection(List.of(), message);
    }

    private static Selection check(Kind kind, File[] files) {
        if (files == null) return UNAVAILABLE;
        if (files.length == 0) return new Selection(List.of(), "");
        if (kind != Kind.ATTACHMENTS && files.length != 1) return warning("请只选择一个 ZIP 文件。");
        var paths = new ArrayList<Path>(files.length);
        try {
            for (File file : files) {
                // A selection becomes one editable line per path. Never insert a partial attachment set.
                if (file == null || !file.isAbsolute() || file.getPath().startsWith("\\\\")
                        || file.getPath().startsWith("//") || file.getPath().codePoints().anyMatch(c ->
                        Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) return INVALID;
                var path = file.toPath();
                if (path.getParent() == null || !path.equals(path.normalize())) return INVALID;
                String name = file.getName();
                boolean zip = name.toLowerCase(Locale.ROOT).endsWith(".zip");
                if (kind == Kind.SAVE_ZIP) {
                    if (!Files.isDirectory(path.getParent(), NOFOLLOW_LINKS) || Files.isDirectory(path, NOFOLLOW_LINKS)) {
                        return warning("请在已有的本机目录中填写新 ZIP 文件名。");
                    }
                    if (!zip) path = path.resolveSibling(name + ".zip");
                    if (!Files.notExists(path, NOFOLLOW_LINKS)) {
                        return warning("目标已存在或无法访问，请换一个新 ZIP 文件名。");
                    }
                } else {
                    if (kind == Kind.OPEN_ZIP && !zip) return warning("请选择已有的 ZIP 文件。");
                    if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return INVALID;
                }
                paths.add(path);
            }
        } catch (InvalidPathException | SecurityException unavailable) {
            return INVALID;
        }
        return new Selection(List.copyOf(paths), "");
    }

    private static File[] select(Kind kind, I18n texts) {
        if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
        if (NFD_Init() != NFD_OKAY) throw new IllegalStateException();
        try (var stack = MemoryStack.stackPush()) {
            if (kind == Kind.ATTACHMENTS) return WindowsFileSelection.multiple(stack, null);
            var filter = NFDFilterItem.malloc(1, stack).name(stack.UTF8("ZIP")).spec(stack.UTF8("zip"));
            var output = stack.callocPointer(1);
            int status = kind == Kind.SAVE_ZIP
                    ? NFD_SaveDialog(output, filter, null, texts.get("native.file.archive"))
                    : NFD_OpenDialog(output, filter, (CharSequence) null);
            if (status == NFD_CANCEL) return new File[0];
            long path = output.get(0);
            if (status != NFD_OKAY || path == 0) throw new IllegalStateException();
            try {
                return new File[]{new File(MemoryUtil.memUTF8(path))};
            } finally {
                NFD_FreePath(path);
            }
        } finally {
            NFD_Quit();
        }
    }
}
