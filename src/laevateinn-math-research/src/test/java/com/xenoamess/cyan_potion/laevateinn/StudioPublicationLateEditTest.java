package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class StudioPublicationLateEditTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lateEditWaitsForHistoryAndOpensOnlyAnUnsentPreviewOnTheSameDesk(boolean stay, @TempDir Path home)
            throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var draft = new AtomicReference<Consumer<String>>();
            s.editor = (title, initial, done) -> draft.set(done);
            var reply = new CountDownLatch(1);
            var saving = new CountDownLatch(1);
            var saved = new CountDownLatch(1);
            var channel = new StudioPublicationTurn.Channel("test", (rules, question, delta) -> {
                reply.await();
                return "请核对署名。";
            }, () -> true, value -> fail("Must not steer a closed turn"));
            var previews = new ArrayList<String>();
            var active = new boolean[]{true};
            var turn = new StudioPublicationTurn(s, channel, () -> active[0],
                    (kind, text) -> fail("Must not persist an unsent draft"), text -> {
                        assertNull(s.publicationTurn);
                        assertTrue(s.progress.isEmpty());
                        previews.add(text);
                    });
            turn.start("核对中", (model, delta) -> {
                String answer = model.ask("", "请看一下。", delta);
                saving.countDown();
                saved.await();
                return answer;
            });
            turn.edit();
            assertNotNull(draft.get());
            reply.countDown();
            saving.await();
            assertFalse(turn.canSteer());
            draft.get().accept("先别提交，请检查许可。");
            assertTrue(previews.isEmpty());
            active[0] = stay;
            saved.countDown();
            while (!s.progress.isEmpty()) {
                s.tick();
                Thread.sleep(5);
            }
            s.tick();
            assertEquals(stay ? java.util.List.of("先别提交，请检查许可。") : java.util.List.of(), previews);
        }
    }
}
