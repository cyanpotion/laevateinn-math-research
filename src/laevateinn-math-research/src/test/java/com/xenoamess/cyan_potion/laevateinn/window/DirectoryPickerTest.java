package com.xenoamess.cyan_potion.laevateinn.window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the modal lifecycle without showing a window or accessing player directories. */
@Timeout(15)
@Execution(ExecutionMode.SAME_THREAD)
final class DirectoryPickerTest {
    @TempDir Path root;

    private record Result(Path path, String warning) {}

    private static Result choose(Supplier<String> dialog) throws Exception {
        var reply = new CompletableFuture<Result>();
        DirectoryPicker.choose((path, warning) -> reply.complete(new Result(path, warning)), dialog);
        return reply.get(5, TimeUnit.SECONDS);
    }

    @Test void modalSelectionIsDeferredAndPreservesTheFullUnicodeDirectory() throws Exception {
        var directory = Files.createDirectories(root.resolve("资料 𝑥/".repeat(46)).resolve("数学论文"));
        assertTrue(directory.toString().length() > 260);
        var result = new CompletableFuture<Result>();
        var opened = new AtomicBoolean();
        var onEdt = new AtomicBoolean();
        EventQueue.invokeAndWait(() -> {
            DirectoryPicker.choose((path, warning) -> result.complete(new Result(path, warning)), () -> {
                opened.set(true);
                onEdt.set(EventQueue.isDispatchThread());
                return directory.toString();
            });
            assertFalse(opened.get());
        });
        assertEquals(new Result(directory, ""), result.get(5, TimeUnit.SECONDS));
        assertTrue(onEdt.get());
        try (var entries = Files.list(directory)) {
            assertEquals(0, entries.count());
        }
    }

    @Test void onlyExplicitCancellationGivesAnEmptyWarningAndNoDirectory() throws Exception {
        assertEquals(new Result(null, ""), choose(() -> null));
        var unavailable = choose(() -> { throw new UnsatisfiedLinkError("private-name"); });
        assertNull(unavailable.path());
        assertFalse(unavailable.warning().isBlank());
        assertFalse(unavailable.warning().contains("private-name"));
        if (GraphicsEnvironment.isHeadless()) {
            var result = new CompletableFuture<Result>();
            DirectoryPicker.choose((path, warning) -> result.complete(new Result(path, warning)));
            assertEquals(unavailable, result.get(5, TimeUnit.SECONDS));
        }
        assertEquals(new Result(root, ""), choose(root::toString));
    }

    @Test void rejectsFilesMissingDirectoriesAndUnsafeInputWithoutCreatingAnything() throws Exception {
        Path file = Files.writeString(root.resolve("private-name.txt"), "keep");
        for (String name : List.of("", ".", "relative", file.toString(), root.resolve("missing").toString(),
                root.resolve("missing/..").toString(), root + "/private-name\nline", root + "/a\u2028b",
                "\\\\", "//")) {
            var result = choose(() -> name);
            assertNull(result.path());
            assertFalse(result.warning().isBlank());
            assertFalse(result.warning().contains("private-name"));
            assertFalse(result.warning().contains(root.toString()));
        }
        try (var entries = Files.list(root)) {
            assertEquals(List.of(file), entries.toList());
        }
        assertEquals("keep", Files.readString(file));
    }

    @Test void duplicateRequestDoesNotQueueASecondWindowOrReplaceTheFirstSelection() throws Exception {
        var first = new CompletableFuture<Result>();
        var second = new CompletableFuture<Result>();
        var opened = new AtomicInteger();
        Supplier<String> dialog = () -> {
            opened.incrementAndGet();
            return root.toString();
        };
        EventQueue.invokeAndWait(() -> {
            DirectoryPicker.choose((path, warning) -> first.complete(new Result(path, warning)), dialog);
            DirectoryPicker.choose((path, warning) -> second.complete(new Result(path, warning)), dialog);
            assertEquals(0, opened.get());
        });
        assertEquals(new Result(root, ""), first.get(5, TimeUnit.SECONDS));
        var duplicate = second.get(5, TimeUnit.SECONDS);
        assertNull(duplicate.path());
        assertTrue(duplicate.warning().contains("已有"));
        assertEquals(1, opened.get());
        assertEquals(new Result(null, ""), choose(() -> null));
    }
}
