package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatTranscriptSourcesTest {
    private static final Turn FIRST = new Turn("第一问", "第一答");
    private static final Turn SECOND = new Turn("第二问", "第二答");
    private static final List<String> LINKS = List.of("https://example.org/a", "https://example.org/b");
    private final StudioChatTranscript transcript = new StudioChatTranscript();
    private final StudioCanvas canvas = new StudioCanvas();

    StudioChatTranscriptSourcesTest() throws IOException { }

    private void draw(List<Turn> turns, String pending, boolean busy, IntFunction<List<String>> sources) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            transcript.paint(canvas, turns, pending, pending.isEmpty() ? "" : "回复中", busy, "chat_sources_1", sources);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void sourcesFollowTheTurnAndRefreshWithoutReflowingCachedReplies() {
        var turns = List.of(FIRST, SECOND);
        draw(turns, "", false, i -> i == 1 ? LINKS : List.of());
        assertNull(canvas.find("chat_sources_0"));
        assertNotNull(canvas.find("chat_edit_1"));
        var copy = canvas.find("chat_copy_1");
        var source = canvas.find("chat_sources_1");
        assertNotNull(source);
        assertTrue(source.nativeOnly());
        assertEquals(copy.y(), source.y());
        assertTrue(copy.x() + copy.w() < source.x());
        assertEquals(source.id(), canvas.hit(source.x() + source.w() / 2, source.y() + source.h() / 2));

        draw(turns, "", false, _ -> Collections.nCopies(123, LINKS.getFirst()));
        assertTrue(canvas.find("chat_sources_1").w() > source.w());
        assertEquals(copy, canvas.find("chat_copy_1"));
        draw(turns, "", false, _ -> List.of());
        assertNull(canvas.find("chat_sources_1"));
        assertEquals("", canvas.hit(source.x(), source.y()));
    }

    @Test void streamingAndInterruptedPreviewsHaveNoSourceLookupOrHitTarget() {
        for (boolean busy : List.of(true, false)) {
            draw(List.of(FIRST), "第二问", busy, i -> {
                assertEquals(0, i);
                return LINKS;
            });
            assertNotNull(canvas.find("chat_sources_0"));
            assertNull(canvas.find("chat_sources_1"));
        }
    }

    @Test void aFooterClippedByOnePixelIsNotClickable() {
        var turns = List.of(FIRST, SECOND, new Turn("第三问", "第三答"), new Turn("第四问", "第四答"));
        transcript.restore(0);
        draw(turns, "", false, _ -> LINKS);
        var first = canvas.find("chat_sources_0");
        assertNotNull(first);
        transcript.restore(first.y() - 145 + 1);
        draw(turns, "", false, i -> {
            assertNotEquals(0, i);
            return LINKS;
        });
        assertNull(canvas.find("chat_copy_0"));
        assertNull(canvas.find("chat_sources_0"));
        assertNotNull(canvas.find("chat_sources_1"));
    }
}
