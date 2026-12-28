package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatSourcesTest {
    private final StudioCanvas canvas = new StudioCanvas();
    private final List<URI> copied = new ArrayList<>(), opened = new ArrayList<>();
    private final StudioChatSources sources = new StudioChatSources(copied::add, opened::add);

    StudioChatSourcesTest() throws IOException { }

    @Test void onlyExplicitClicksUseCanonicalPublicAddressesFromTheOriginalReply() {
        var unsafe = Arrays.asList(null, "file:///test.pdf", "https://127.0.0.1/paper", "http://host.local/page",
                "https://example.test/login", "https://example.test/a?token=private", "https://a@example.test");
        sources.show(unsafe);
        assertFalse(sources.open());
        paint(sources);
        assertTrue(canvas.controls.isEmpty());

        var links = new ArrayList<>(unsafe);
        links.add("HTTPS://ExAmple.TEST:443/a%2fb?utm_source=sample#section");
        links.add("https://example.test/a%2Fb");
        links.add("http://paper.test:8080/资料");
        sources.show(links);
        links.clear();
        assertTrue(sources.open());
        sources.press("chat_sources_open_0");
        paint(sources);
        assertEquals(5, canvas.controls.size());
        assertTrue(copied.isEmpty() && opened.isEmpty());
        sources.press("chat_sources_copy_0");
        assertEquals(List.of(URI.create("https://example.test/a%2Fb")), copied);
        assertTrue(opened.isEmpty());
        sources.press("chat_sources_open_1");
        assertEquals(List.of(URI.create("http://paper.test:8080/%E8%B5%84%E6%96%99")), opened);
        sources.press("chat_sources_open_2");
        sources.press("chat_sources_open_01");
        sources.press("chat_sources_back");
        sources.press("chat_sources_open_0");
        assertFalse(sources.open());
        assertEquals(1, opened.size());
        assertEquals(1, copied.size());
    }

    @Test void pagingRejectsStaleAndOffscreenTargetsAndResetsBetweenReplies() {
        var links = IntStream.range(0, 13).mapToObj(i -> "https://example.test/" + i).toList();
        sources.show(links);
        sources.scroll(1);
        sources.scroll(Double.NaN);
        sources.scroll(0);
        paint(sources);
        assertNull(canvas.find("chat_sources_prev"));
        assertNotNull(canvas.find("chat_sources_next"));
        sources.press("chat_sources_open_6");
        sources.press("chat_sources_next");
        sources.press("chat_sources_open_6");
        paint(sources);
        assertNull(canvas.find("chat_sources_copy_0"));
        sources.press("chat_sources_open_0");
        assertTrue(opened.isEmpty());
        sources.press("chat_sources_copy_6");
        assertEquals(List.of(URI.create(links.get(6))), copied);
        sources.scroll(-1);
        sources.scroll(-1);
        paint(sources);
        assertNull(canvas.find("chat_sources_next"));
        assertEquals(4, canvas.controls.size());
        sources.press("chat_sources_open_12");
        assertEquals(List.of(URI.create(links.getLast())), opened);
        sources.press("chat_sources_prev");
        paint(sources);
        assertNotNull(canvas.find("chat_sources_open_11"));
        sources.scroll(1);
        paint(sources);
        assertNotNull(canvas.find("chat_sources_open_0"));
        sources.show(List.of("https://other.test/"));
        sources.press("chat_sources_open_0");
        assertEquals(1, opened.size());
        paint(sources);
        assertEquals(3, canvas.controls.size());
    }

    @Test void longOriginsAndPathsKeepDistinctEndingsAndLeaveThePortraitAndButtonsClear() {
        String domain = "https://" + "subdomain.".repeat(15);
        String path = "/papers/" + "volumes/".repeat(1024);
        var links = List.of(domain + "first.test" + path + "a", domain + "second.test" + path + "b");
        sources.show(List.of(links.getFirst() + "/%74oken/value", links.getLast() + "#X-Amz-Signature=private"));
        assertFalse(sources.open());
        sources.show(List.of(links.getFirst() + "?utm=tracking", links.getLast()));
        paint(sources);
        assertEquals(5, canvas.controls.size());
        int top = canvas.find("chat_sources_copy_0").y();
        int other = canvas.find("chat_sources_copy_1").y();
        assertFalse(Arrays.equals(pixels(130, top - 8, 452, 23), pixels(130, other - 8, 452, 23)));
        assertFalse(Arrays.equals(pixels(130, top + 23, 452, 23), pixels(130, other + 23, 452, 23)));
        assertTrue(Arrays.stream(pixels(870, 0, 570, 900)).allMatch(pixel -> pixel == 0));
        sources.press("chat_sources_copy_0");
        assertEquals(links.getFirst(), copied.getFirst().toASCIIString());
        sources.press("chat_sources_open_1");
        assertEquals(links.getLast(), opened.getFirst().toASCIIString());
    }

    @Test void pageLabelsFollowToolEvidenceOnlyEvenAfterThePlayerOpensTheLink() {
        var links = List.of("https://example.test/citation", "https://example.test/opened");
        sources.show(links, Set.of(links.getLast()));
        paint(sources);
        var hint = pixels(130, 228, 80, 26);
        var verified = pixels(130, 326, 80, 26);
        assertFalse(Arrays.equals(hint, verified));
        sources.press("chat_sources_open_0");
        paint(sources);
        assertEquals(List.of(URI.create(links.getFirst())), opened);
        assertArrayEquals(hint, pixels(130, 228, 80, 26));
        sources.show(links);
        paint(sources);
        assertArrayEquals(hint, pixels(130, 326, 80, 26));
    }

    @Test void unavailableDesktopActionsShowFeedbackWithoutExposingNativeDiagnostics() {
        var panel = new StudioChatSources(address -> { throw new IllegalStateException(address.toString()); },
                address -> { throw new IOException(address.toString()); });
        var notices = new ArrayList<int[]>();
        for (String site : List.of("one", "two")) {
            panel.show(List.of("https://" + site + ".test/"));
            for (String action : List.of("", "chat_sources_copy_0", "chat_sources_open_0")) {
                if (!action.isEmpty()) panel.press(action);
                paint(panel);
                notices.add(pixels(68, 139, 730, 36));
            }
            assertTrue(panel.open());
        }
        assertFalse(Arrays.equals(notices.get(0), notices.get(1)));
        assertFalse(Arrays.equals(notices.get(1), notices.get(2)));
        assertArrayEquals(notices.get(1), notices.get(4));
        assertArrayEquals(notices.get(2), notices.get(5));
    }

    private int[] pixels(int x, int y, int width, int height) {
        return canvas.frame.getRGB(x, y, width, height, null, 0, width);
    }

    private void paint(StudioChatSources panel) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            panel.paint(canvas);
        } finally {
            canvas.g.dispose();
        }
        for (var item : canvas.controls) {
            assertTrue(item.nativeOnly());
            assertTrue(item.id().matches("chat_sources_(back|next|prev|(copy|open)_[0-9]+)"));
            var box = new Rectangle(item.x(), item.y(), item.w(), item.h());
            assertTrue(new Rectangle(32, 28, 824, 844).contains(box));
            assertEquals(item.id(), canvas.hit((int) box.getCenterX(), (int) box.getCenterY()));
            assertTrue(canvas.controls.stream().filter(other -> item != other)
                    .noneMatch(other -> box.intersects(other.x(), other.y(), other.w(), other.h())));
        }
    }
}
