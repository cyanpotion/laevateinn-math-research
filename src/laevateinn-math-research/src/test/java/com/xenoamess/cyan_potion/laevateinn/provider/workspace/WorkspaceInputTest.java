package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceInputTest {
    @Test void blockedWriteStaysChargedAndEofFollowsEveryAcceptedByte() throws Exception {
        var input = new WorkspaceInput(5);
        input.write("");
        input.write("树");
        var first = input.take();
        assertArrayEquals("树".getBytes(UTF_8), first);
        assertThrows(IOException.class, () -> input.write("树"));
        assertThrows(IOException.class, () -> input.write("\ud800"));
        input.write("xy");
        assertThrows(IOException.class, () -> input.write("z"));
        input.done(first);
        input.write("图");
        input.endInput();
        assertThrows(IOException.class, () -> input.write("x"));
        for (var text : new String[]{"xy", "图"}) {
            var bytes = input.take();
            assertArrayEquals(text.getBytes(UTF_8), bytes);
            input.done(bytes);
        }
        assertNull(input.take());
    }

    @Test void cancellationWakesTheWriterAndDiscardsTheUnsentTail() throws Exception {
        var input = new WorkspaceInput();
        var task = new FutureTask<>(input::take);
        Thread.startVirtualThread(task);
        input.clear();
        assertNull(task.get(2, TimeUnit.SECONDS));
        assertThrows(IOException.class, () -> input.write("late"));

        var blocked = new WorkspaceInput();
        blocked.write("one");
        blocked.write("two");
        var current = blocked.take();
        blocked.clear();
        blocked.done(current);
        assertNull(blocked.take());
    }
}
