package com.xenoamess.cyan_potion.laevateinn;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.nfd.NFDFilterItem;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.AWTError;
import java.awt.EventQueue;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.lwjgl.util.nfd.NativeFileDialog.*;

/** Exports only the visible pixels. Neither the form nor the selected path is stored in the profile. */
final class StudioIdentityExport {
    private static final AtomicBoolean OPEN = new AtomicBoolean();
    private static final String UNAVAILABLE = "无法打开另存为窗口，请重试。";
    private static final String FAILED = "身份卡保存失败，请检查文件名、目录权限和磁盘空间。";

    private StudioIdentityExport() {}

    /** Reply once off the game thread. The success message contains a private local path. */
    static void choose(BufferedImage card, Consumer<String> result) {
        choose(card, result, new StudioLanguage());
    }

    static void choose(BufferedImage card, Consumer<String> result, StudioLanguage language) {
        choose(card, message -> {
            String prefix = "身份卡已保存至 ";
            result.accept(message.startsWith(prefix)
                    ? language.texts().format("native.file.saved", "path", message.substring(prefix.length()))
                    : language.caption(message));
        }, () -> select(language));
    }

    static void choose(BufferedImage card, Consumer<String> result, Supplier<String> dialog) {
        if (!OPEN.compareAndSet(false, true)) {
            CompletableFuture.runAsync(() -> result.accept("正在保存身份卡，请先完成或取消上一次操作。"));
            return;
        }
        try {
            // The player may edit the form again while the native dialog is open.
            int width = card.getWidth(), height = card.getHeight();
            var snapshot = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            var pixels = ((DataBufferInt) snapshot.getRaster().getDataBuffer()).getData();
            card.getRGB(0, 0, width, height, pixels, 0, width);
            CompletableFuture.supplyAsync(dialog, EventQueue::invokeLater)
                    .handleAsync((selection, error) -> error == null ? save(snapshot, selection) : UNAVAILABLE)
                    .whenCompleteAsync((message, error) -> {
                        OPEN.set(false);
                        result.accept(error == null ? message : FAILED);
                    });
        } catch (RuntimeException | AWTError | LinkageError | OutOfMemoryError unavailable) {
            OPEN.set(false);
            CompletableFuture.runAsync(() -> result.accept(UNAVAILABLE));
        }
    }

    private static String select(StudioLanguage language) {
        if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
        if (System.getProperty("os.name", "").startsWith("Windows")) return selectWindows(language.texts().get("native.file.cardName"));
        var dialog = new FileDialog((Frame) null, language.texts().get("native.file.cardTitle"), FileDialog.SAVE);
        try {
            dialog.setFile(language.texts().get("native.file.cardName"));
            dialog.setFilenameFilter((directory, name) -> png(name));
            dialog.setVisible(true);
            var files = dialog.getFiles();
            return files.length == 0 ? null : files[0].getPath();
        } finally {
            dialog.dispose();
        }
    }

    // As in PdfFilePicker, use the Windows shell for full-length Unicode paths.
    private static String selectWindows(String name) {
        if (NFD_Init() != NFD_OKAY) throw new IllegalStateException();
        try (var stack = MemoryStack.stackPush()) {
            var filter = NFDFilterItem.malloc(1, stack).name(stack.UTF8("PNG")).spec(stack.UTF8("png"));
            var output = stack.callocPointer(1);
            int status = NFD_SaveDialog(output, filter, null, name);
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

    private static boolean png(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".png");
    }

    private static String save(BufferedImage snapshot, String selected) {
        if (selected == null) return "已取消保存身份卡。";
        if (selected.startsWith("\\\\") || selected.startsWith("//")
                || selected.codePoints().anyMatch(Character::isISOControl)) return "请选择本机文件名。";
        try {
            Path path = Path.of(selected);
            if (!path.isAbsolute() || path.getParent() == null || !path.normalize().equals(path)
                    || path.toString().startsWith("\\\\")) return "请选择本机目录和文件名。";
            String name = path.getFileName().toString();
            Path target = png(name) ? path : path.resolveSibling(name + ".png");
            // Keep the encoder cache in memory and reserve the final name without a check-then-write race.
            var bytes = new ByteArrayOutputStream();
            try (var out = new MemoryCacheImageOutputStream(bytes)) {
                if (!ImageIO.write(snapshot, "png", out)) return FAILED;
            }
            try (var file = Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                bytes.writeTo(file);
            }
            return "身份卡已保存至 " + target;
        } catch (FileAlreadyExistsException conflict) {
            return "同名文件已存在，未覆盖。请换一个文件名。";
        } catch (IOException | RuntimeException failure) {
            return FAILED;
        }
    }
}
