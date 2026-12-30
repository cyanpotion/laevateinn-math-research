package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.awt.Color;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Isolated("Checks the JVM renderer override at transcript construction")
final class StudioMarkdownRendererTest {
    private final StudioCanvas canvas = new StudioCanvas();

    StudioMarkdownRendererTest() throws IOException {}

    private void paint(StudioChatTranscript transcript, List<Turn> history, String partial) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setColor(Color.WHITE);
            canvas.g.fillRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
            transcript.paint(canvas, history, partial.isEmpty() ? "" : "Next", partial, !partial.isEmpty(), "");
        } finally {
            canvas.g.dispose();
        }
    }

    private int[] pixels() {
        return canvas.frame.getRGB(60, 145, 768, 493, null, 0, 768);
    }

    private String selectFirst(StudioChatTranscript transcript) {
        var footer = canvas.find("chat_copy_0");
        assertNotNull(footer);
        assertTrue(footer.nativeOnly());
        assertTrue(transcript.beginSelection(112, 275));
        transcript.drag(772, footer.y());
        return transcript.selectedText();
    }

    private StudioChatTranscript recording(String prefix, List<String> seen) {
        return new StudioChatTranscript((c, text, width) -> {
            assertSame(canvas, c);
            assertEquals(661, width);
            seen.add(text);
            return StudioChatMarkdown.layout(c, prefix + text, width);
        });
    }

    @Test void completedAndStreamingRowsShareOnlyTheirOwnRendererAndCache() {
        var first = new ArrayList<String>();
        var second = new ArrayList<String>();
        var left = recording("Left ", first);
        var right = recording("Right ", second);
        var history = List.of(new Turn("Q", "**one**"));
        paint(left, history, "tw");
        assertEquals("Left one", selectFirst(left));
        paint(right, history, "other");
        assertEquals("Right one", selectFirst(right));
        paint(left, history, "tw");
        paint(left, history, "two");
        // The finished text matches the last preview. Promoting that row needs no second parse.
        var finished = List.of(history.getFirst(), new Turn("Next", "two"));
        paint(left, finished, "");
        assertNotNull(canvas.find("chat_copy_1"));
        assertEquals(List.of("**one**", "tw", "two"), first);
        assertEquals(List.of("**one**", "other"), second);
        left.clear();
        paint(left, history, "");
        assertEquals("Left one", selectFirst(left));
        assertEquals("Right one", right.selectedText());
        assertEquals("**one**", history.getFirst().answer());
    }

    @Test void brokenLayoutsFallBackPerMessageWithoutReplacingTheRenderer() {
        var history = List.of(new Turn("Q", "**original**"));
        var legacy = new StudioChatTranscript(StudioMarkdownRenderer.LEGACY);
        paint(legacy, history, "pending");
        var expected = pixels();
        var controls = List.copyOf(canvas.controls);
        var injected = new StudioChatTranscript((c, text, width) -> switch (text) {
            case "**original**" -> throw new IllegalArgumentException("private parser diagnostic");
            case "pending" -> throw new StackOverflowError();
            case "missing" -> throw new NoClassDefFoundError();
            default -> StudioChatMarkdown.layout(c, "Recovered", width);
        });
        paint(injected, history, "pending");
        assertArrayEquals(expected, pixels());
        assertEquals(controls, canvas.controls);
        assertEquals("original", selectFirst(injected));
        injected.clear();
        paint(injected, List.of(new Turn("Q", "missing")), "");
        assertEquals("missing", selectFirst(injected));
        paint(injected, List.of(new Turn("Q", "next")), "");
        assertEquals("Recovered", selectFirst(injected));
    }

    @Test void defaultUsesCommonMarkAndUnknownOverridesStayOnLegacy() {
        String key = "laevateinn.markdown";
        String previous = System.clearProperty(key);
        try {
            var transcript = new StudioChatTranscript();
            System.setProperty(key, "unknown");
            assertSame(StudioMarkdownRenderer.LEGACY, StudioMarkdownRenderer.configured());
            paint(transcript, List.of(new Turn("Q", "Default\n=======")), "");
            assertEquals("Default", selectFirst(transcript));
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    private static StudioChat configuredChat(Clipboard clipboard, String name) {
        String key = "laevateinn.markdown";
        String previous = System.setProperty(key, name);
        try {
            return new StudioChat(clipboard);
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test void rendererIsFixedBeforeFirstPaintAndFullCopyKeepsTheArchivedSource(@TempDir Path home) throws Exception {
        String source = "Bridge\r\n======\r\n";
        var archive = home.resolve("archive");
        try (var store = new StudioChatStore(archive)) {
            store.save(List.of(new StudioChatArchive.Entry(Instant.EPOCH, Instant.EPOCH, null, true, false,
                    List.of(new Turn("Q", source)), List.of(new StudioDialogue.Sources(List.of(), false)))));
        }
        var clipboard = new Clipboard("isolated");
        var legacy = configuredChat(clipboard, "legacy");
        var common = configuredChat(clipboard, "commonmark");
        // Both overrides have been restored before either transcript reads the same local history.
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            for (var chat : List.of(common, legacy)) {
                chat.dialogue.attach(archive);
                chat.open(room);
                chat.press(room, "chat_history");
                chat.press(room, "chat_pick_" + chat.dialogue.threads().getFirst().id());
                paint(chat.transcript, chat.dialogue.turns(), "");
                assertEquals(chat == common ? "Bridge" : "Bridge\n======", selectFirst(chat.transcript));
                clipboard.setContents(new StringSelection("unchanged"), null);
                chat.press(room, "chat_copy_0");
                assertEquals(source, clipboard.getData(DataFlavor.stringFlavor));
                assertEquals(source, chat.dialogue.context().getFirst().answer());
                chat.clear();
            }
        }
    }
}
