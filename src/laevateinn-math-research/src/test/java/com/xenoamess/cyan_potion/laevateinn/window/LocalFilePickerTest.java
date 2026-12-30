package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/** Test only synthetic paths and dialog results. */
@Timeout(15)
@Execution(ExecutionMode.SAME_THREAD)
final class LocalFilePickerTest {
    @TempDir Path root;

    private record Result(List<Path> paths, String warning) {}

    private static Result choose(Kind kind, Supplier<File[]> dialog) throws Exception {
        var result = new CompletableFuture<Result>();
        LocalFilePicker.choose(kind, (paths, warning) -> result.complete(new Result(paths, warning)), dialog);
        return result.get(5, TimeUnit.SECONDS);
    }

    private static Result select(Kind kind, Path... paths) throws Exception {
        return choose(kind, () -> Arrays.stream(paths).map(Path::toFile).toArray(File[]::new));
    }

    private void rejected(Result result) {
        assertTrue(result.paths().isEmpty());
        assertFalse(result.warning().isBlank());
        assertFalse(result.warning().contains(root.toString()));
        assertFalse(result.warning().contains("private"));
    }

    @Test void openingChecksTheSingleZipPathAndLeavesContentValidationToTheImporter() throws Exception {
        var existing = Files.writeString(root.resolve("中文材料 𝑥.ZiP"), "checked later");
        var text = Files.writeString(root.resolve("private.txt"), "not an archive");
        var folder = Files.createDirectory(root.resolve("folder.zip"));
        assertEquals(new Result(List.of(existing), ""), select(Kind.OPEN_ZIP, existing));
        rejected(select(Kind.OPEN_ZIP, text));
        rejected(select(Kind.OPEN_ZIP, folder));
        rejected(select(Kind.OPEN_ZIP, root.resolve("missing.zip")));
        rejected(select(Kind.OPEN_ZIP, existing, existing));
        assertEquals("checked later", Files.readString(existing));
    }

    @Test void savingReturnsANewZipPathWithoutCreatingAnythingOrOverwritingAnExistingName() throws Exception {
        var names = Map.of("原稿", "原稿.zip", "附录.1", "附录.1.zip", "资料.ZIP", "资料.ZIP", "数据.zIp", "数据.zIp");
        for (var entry : names.entrySet()) {
            var selected = root.resolve(entry.getKey());
            var expected = root.resolve(entry.getValue());
            assertEquals(new Result(List.of(expected), ""), select(Kind.SAVE_ZIP, selected));
            assertTrue(Files.notExists(expected));
        }
        var existing = Files.writeString(root.resolve("private.zip"), "preserve");
        rejected(select(Kind.SAVE_ZIP, existing));
        rejected(select(Kind.SAVE_ZIP, root.resolve("private")));
        rejected(select(Kind.SAVE_ZIP, root.resolve("missing/file")));
        rejected(select(Kind.SAVE_ZIP, root.resolve("a"), root.resolve("b")));
        assertEquals("preserve", Files.readString(existing));
        try (var entries = Files.list(root)) {
            assertEquals(List.of(existing), entries.toList());
        }
    }

    @Test void arbitraryAttachmentsKeepOrderAndIdenticalBasenamesWithoutPartialOrInjectedLines() throws Exception {
        var first = Files.createFile(root.resolve("报告"));
        var table = Files.createFile(root.resolve("表格.csv"));
        var other = Files.createFile(Files.createDirectories(root.resolve("另一个目录")).resolve("报告"));
        var binary = Files.createFile(root.resolve("附件.bin"));
        var result = select(Kind.ATTACHMENTS, table, other, binary, first);
        assertEquals(new Result(List.of(table, other, binary, first), ""), result);
        assertThrows(UnsupportedOperationException.class, () -> result.paths().clear());
        rejected(select(Kind.ATTACHMENTS, first, root.resolve("missing"), table));
        rejected(select(Kind.ATTACHMENTS, table, root));
        rejected(choose(Kind.ATTACHMENTS, () -> new File[]{first.toFile(), null}));
        rejected(choose(Kind.ATTACHMENTS, () -> new File[]{new File(root.toFile(), "private\nextra")}));
    }

    @Test void cancellationIsSilentInAllModesAndNativeFailuresRemainPrivate() throws Exception {
        for (var kind : Kind.values()) {
            assertEquals(new Result(List.of(), ""), select(kind));
            rejected(choose(kind, () -> null));
            rejected(choose(kind, () -> { throw new UnsatisfiedLinkError("private"); }));
            if (GraphicsEnvironment.isHeadless()) {
                var result = new CompletableFuture<Result>();
                LocalFilePicker.choose(kind, (paths, warning) -> result.complete(new Result(paths, warning)));
                rejected(result.get(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test void anotherModeCannotQueueAModalDialogBehindAnOpenPicker() throws Exception {
        var first = new CompletableFuture<Result>();
        var second = new CompletableFuture<Result>();
        var count = new AtomicInteger();
        var onEdt = new AtomicBoolean();
        Supplier<File[]> cancel = () -> {
            onEdt.set(EventQueue.isDispatchThread());
            count.incrementAndGet();
            return new File[0];
        };
        EventQueue.invokeAndWait(() -> {
            LocalFilePicker.choose(Kind.SAVE_ZIP, (p, w) -> first.complete(new Result(p, w)), cancel);
            LocalFilePicker.choose(Kind.ATTACHMENTS, (p, w) -> second.complete(new Result(p, w)), cancel);
            assertEquals(0, count.get());
        });
        assertEquals(new Result(List.of(), ""), first.get(5, TimeUnit.SECONDS));
        rejected(second.get(5, TimeUnit.SECONDS));
        assertTrue(onEdt.get());
        assertEquals(1, count.get());
        assertEquals(new Result(List.of(), ""), select(Kind.OPEN_ZIP));
    }
}
