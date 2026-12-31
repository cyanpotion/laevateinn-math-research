package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.Sources;
import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.TurnTimes;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatArchive.decode;
import static com.xenoamess.cyan_potion.laevateinn.StudioChatArchive.encode;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

final class StudioChatArchiveTest {
    private static final String PREFIX = "chat-history-v1\t";
    private static final int HEADER = PREFIX.length() + 65;
    private static final String PRIVATE = "local-private-marker";
    private static final String PAGE = "https://example.test/article";
    private static final Instant START = Instant.parse("2026-03-05T05:30:01.123456789Z");
    private static final Sources NONE = new Sources(List.of(), false);
    private static final Sources FOUND = new Sources(List.of(PAGE), true);
    private static final Turn TURN = new Turn("question", PRIVATE);

    private static Entry entry(Choice choice, Turn turn, Sources sources) {
        return new Entry(START, START.plusNanos(1), choice, true, false, List.of(turn), List.of(sources));
    }

    private static String header(byte[] bytes) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(bytes, HEADER, bytes.length - HEADER);
        return PREFIX + HexFormat.of().formatHex(hash.digest()) + "\n";
    }

    @Test void orderPreferencesAndSearchResultsAreLocalImmutableSnapshots() throws Exception {
        var pages = new ArrayList<>(List.of(PAGE, "http://example.test/other"));
        var turns = new ArrayList<>(List.of(TURN, TURN, TURN));
        var sources = new ArrayList<>(List.of(new Sources(pages, true), NONE, new Sources(List.of(), true)));
        var first = new Entry(START, START.plusSeconds(5), new Choice("gpt-6-astra", "medium"),
                false, true, turns, sources);
        turns.clear();
        sources.clear();
        pages.clear();
        var entries = List.of(first, entry(null, TURN, FOUND), entry(new Choice("", "xhigh"), TURN, NONE));
        byte[] bytes = encode(entries);
        assertEquals(header(bytes), new String(bytes, 0, HEADER, US_ASCII));
        var restored = decode(bytes);
        assertEquals(entries, restored);
        assertEquals(List.of(PAGE, "http://example.test/other"), restored.getFirst().sources().getFirst().pages());
        assertEquals(List.of(true, false, true), restored.getFirst().sources().stream().map(Sources::searched).toList());
        assertArrayEquals(bytes, encode(restored));
        assertThrows(UnsupportedOperationException.class, restored::clear);
        assertThrows(UnsupportedOperationException.class, restored.getFirst().turns()::clear);
        assertThrows(UnsupportedOperationException.class, restored.getFirst().sources()::clear);
        assertThrows(UnsupportedOperationException.class, restored.getFirst().sources().getFirst().pages()::clear);
        assertFalse(restored.toString().contains(PRIVATE));
        assertFalse(restored.toString().contains(PAGE));
        assertTrue(decode(encode(List.of())).isEmpty());
    }

    @Test void onlyIntactConversationsKeepTheirRecipientWhenMixedWithOlderHistory() throws Exception {
        var registration = UUID.randomUUID();
        var recipient = StudioChatArchive.recipient(registration);
        var event = new StudioChatActivity.Event("09:10:11", "完成", "已收到完整回复");
        var legacy = new Entry(START, START, null, true, true, List.of(TURN), List.of(NONE),
                List.of(TurnTimes.UNKNOWN), Set.of(), List.of(List.of(event)));
        byte[] v5 = encode(List.of(legacy));
        assertEquals("chat-history-v5\t", new String(v5, 0, PREFIX.length(), US_ASCII));
        assertNull(decode(v5).getFirst().recipient());

        var intact = new Entry(START, START, null, true, true, List.of(TURN), List.of(NONE),
                List.of(TurnTimes.UNKNOWN), Set.of(), List.of(List.of(event)), recipient);
        var unsafe = new Entry(START, START, null, true, true,
                List.of(TURN, new Turn("omitted", "password: hidden"), TURN), Collections.nCopies(3, NONE),
                Collections.nCopies(3, TurnTimes.UNKNOWN), Set.of(), Collections.nCopies(3, List.of()), recipient);
        byte[] v6 = encode(List.of(intact, legacy, unsafe));
        assertEquals("chat-history-v6\t", new String(v6, 0, PREFIX.length(), US_ASCII));
        assertFalse(new String(v6, US_ASCII).contains(registration.toString()));
        assertArrayEquals(v6, encode(decode(v6)));
        var recovered = StudioChatArchive.recover(v6);
        assertEquals(1, recovered.isolated());
        assertEquals(4, recovered.entries().size());
        assertEquals(intact, recovered.entries().getFirst());
        assertEquals(legacy, recovered.entries().get(1));
        for (var fragment : recovered.entries().subList(2, 4)) {
            assertNull(fragment.recipient());
            assertFalse(fragment.includeHistory());
        }
    }

    @Test void oldLinksStayUnconfirmedAndNewEvidenceStaysWithItsOriginalTurn() throws Exception {
        var legacy = entry(null, TURN, FOUND);
        var v1 = encode(List.of(legacy));
        assertEquals(PREFIX, new String(v1, 0, PREFIX.length(), US_ASCII));
        assertTrue(decode(v1).getFirst().sources().getFirst().opened().isEmpty());
        assertEquals(List.of(TurnTimes.UNKNOWN), decode(v1).getFirst().times());

        var source = new Sources(List.of(PAGE, PAGE + "/other"), true, Set.of(PAGE));
        var entries = List.of(legacy, entry(null, TURN, source));
        var v2 = encode(entries);
        assertEquals("chat-history-v2\t", new String(v2, 0, PREFIX.length(), US_ASCII));
        assertEquals(entries, decode(v2));
        assertEquals(List.of(TurnTimes.UNKNOWN), decode(v2).getLast().times());
        assertArrayEquals(v2, encode(decode(v2)));
        assertThrows(UnsupportedOperationException.class, source.opened()::clear);
        var stray = entry(null, TURN, new Sources(List.of(PAGE), true, Set.of(PAGE + "/hidden")));
        assertPrivate(assertThrows(IOException.class, () -> encode(List.of(stray))));
        v2[v2.length - 1] = 2;
        System.arraycopy(header(v2).replace("-v1", "-v2").getBytes(US_ASCII), 0, v2, 0, HEADER);
        assertPrivate(assertThrows(IOException.class, () -> decode(v2)));
    }

    @Test void repeatedMessagesKeepTheirOwnTimesAndSourceEvidenceInMixedArchives() throws Exception {
        var legacy = entry(null, TURN, FOUND);
        var asked = START.plusSeconds(1);
        var replied = asked.plusNanos(100);
        var known = new TurnTimes(asked, replied);
        var times = new ArrayList<>(List.of(TurnTimes.UNKNOWN, new TurnTimes(asked, null),
                new TurnTimes(null, replied), known));
        var opened = new Sources(List.of(PAGE), true, Set.of(PAGE));
        var timed = new Entry(START, START.plusSeconds(2), null, true, false,
                Collections.nCopies(times.size(), TURN), List.of(FOUND, opened, NONE, FOUND), times);
        times.clear();
        var bytes = encode(List.of(legacy, timed));
        assertEquals("chat-history-v3\t", new String(bytes, 0, PREFIX.length(), US_ASCII));
        var restored = decode(bytes);
        assertEquals(List.of(legacy, timed), restored);
        assertEquals(known, restored.getLast().times().getLast());
        assertThrows(UnsupportedOperationException.class, restored.getLast().times()::clear);
        assertArrayEquals(bytes, encode(restored));
        assertFalse(restored.getLast().times().toString().contains(asked.toString()));
    }

    @Test void malformedMessageTimesFailWithoutDisclosingThePair() throws Exception {
        for (var times : List.of(List.<TurnTimes>of(), List.of(new TurnTimes(Instant.MIN, null)),
                List.of(new TurnTimes(null, Instant.MAX)))) {
            var invalid = new Entry(START, START, null, false, true, List.of(TURN), List.of(NONE), times);
            assertPrivate(assertThrows(IOException.class, () -> encode(List.of(invalid))));
        }
        var valid = new Entry(START, START, null, false, true, List.of(TURN), List.of(NONE),
                List.of(new TurnTimes(START, START)));
        var bytes = encode(List.of(valid));
        int answered = bytes.length - Long.BYTES - Integer.BYTES - 1;
        for (var broken : List.of(ByteBuffer.wrap(bytes.clone()).put(answered, (byte) 2).array(),
                ByteBuffer.wrap(bytes.clone()).putLong(answered + 1, Instant.MAX.getEpochSecond()).array(),
                Arrays.copyOf(bytes, bytes.length - 1))) {
            System.arraycopy(header(broken).replace("-v1", "-v3").getBytes(US_ASCII), 0, broken, 0, HEADER);
            assertPrivate(assertThrows(IOException.class, () -> decode(broken)));
        }
    }

    @Test void longMessagesAndMoreThanAnUnsignedShortOfTurnsRoundTripVerbatim() throws Exception {
        var text = "作者：本地样例\t📚\r\n∀ x, x = x\n".repeat(10_000);
        var longEntry = entry(null, new Turn(text, text + PRIVATE), NONE);
        int count = 65_537;
        var many = new Entry(START, START, null, false, false,
                Collections.nCopies(count, TURN), Collections.nCopies(count, NONE));
        var entries = List.of(longEntry, many);
        assertEquals(entries, decode(encode(entries)));
    }

    @Test void longPublicPathsSurviveReadbackAndLateCredentialsStillFailValidation(@TempDir Path profile)
            throws Exception {
        String prefix = PAGE + "/volumes".repeat(9000) + "/%E6%96%87/";
        var entries = List.of(entry(null, TURN, new Sources(List.of(prefix + "paper"), true)));
        byte[] bytes = encode(entries);
        assertEquals(entries, decode(bytes));
        try (var store = new StudioChatStore(profile)) {
            store.save(entries);
        }
        try (var reopened = new StudioChatStore(profile)) {
            assertEquals(entries, reopened.load());
        }
        var unsafe = entry(null, TURN, new Sources(List.of(prefix + "token"), true));
        assertPrivate(assertThrows(IOException.class, () -> encode(List.of(unsafe))));
        byte[] tail = "token".getBytes(US_ASCII);
        System.arraycopy(tail, 0, bytes, bytes.length - tail.length, tail.length);
        invalidBody(bytes);
    }

    @Test void emptyConversationsIncompleteSourcesAndMalformedFieldsAreNotWritten() {
        for (var invalid : List.of(
                new Entry(START, START, null, true, true, List.of(), List.of()),
                new Entry(START, START, null, true, true, List.of(TURN), List.of()),
                new Entry(START, START, null, true, true, List.of(TURN), List.of(NONE, FOUND)),
                new Entry(START, START.minusNanos(1), null, true, true, List.of(TURN), List.of(NONE)),
                new Entry(Instant.MIN, START, null, true, true, List.of(TURN), List.of(NONE)),
                new Entry(START, Instant.MAX, null, true, true, List.of(TURN), List.of(NONE)),
                entry(new Choice("", "medium"), TURN, NONE),
                entry(new Choice("bad\nmodel", "high"), TURN, NONE),
                entry(new Choice("model", " "), TURN, NONE),
                entry(new Choice(null, "medium"), TURN, NONE),
                entry(null, new Turn("bad\uD800", PRIVATE), NONE),
                entry(null, new Turn("question", PRIVATE + "\uDC00"), NONE),
                entry(null, TURN, new Sources(List.of(PAGE), false)))) {
            assertPrivate(assertThrows(IOException.class, () -> encode(List.of(invalid))));
        }
        for (var url : List.of("file:///paper", "http://127.0.0.1/paper", "https://example.test/login",
                "https://example.test/a?token=" + PRIVATE, "https://user@example.test/paper",
                "https://example.test/a?query=" + PRIVATE, PAGE + "#fragment")) {
            var invalid = entry(null, TURN, new Sources(List.of(url), true));
            assertPrivate(assertThrows(IOException.class, () -> encode(List.of(invalid))));
        }
    }

    private static void assertPrivate(IOException error) {
        assertNull(error.getCause());
        assertFalse(error.toString().contains(PRIVATE));
        assertFalse(error.toString().contains(PAGE));
    }

    private static void invalidBody(byte[] bytes) throws Exception {
        // Recompute the checksum to exercise the parser independently of accidental damage.
        System.arraycopy(header(bytes).getBytes(US_ASCII), 0, bytes, 0, HEADER);
        assertPrivate(assertThrows(IOException.class, () -> decode(bytes)));
    }

    @Test void rejectsBadHeaderTruncationAndTrailingDataWithoutLoggingEitherMessage() throws Exception {
        byte[] valid = encode(List.of(entry(null, TURN, FOUND)));
        for (int i = 0; i < valid.length; i++) {
            var changed = valid.clone();
            changed[i] ^= 1;
            assertPrivate(assertThrows(IOException.class, () -> decode(changed)));
            var truncated = Arrays.copyOf(valid, i);
            if (i < HEADER) assertPrivate(assertThrows(IOException.class, () -> decode(truncated)));
            else invalidBody(truncated);
        }
        invalidBody(Arrays.copyOf(valid, valid.length + 1));
    }

    @Test void hostileCountsInvalidScalarsAndUnsafeLinksAreRejectedEvenWithTheRightChecksum() throws Exception {
        byte[] valid = encode(List.of(entry(null, TURN, FOUND)));
        int first = HEADER + Integer.BYTES;
        int choice = first + 2 * (Long.BYTES + Integer.BYTES);
        int turns = choice + 3;
        int question = turns + Integer.BYTES;
        int answer = question + Integer.BYTES + TURN.question().length();
        int searched = answer + Integer.BYTES + TURN.answer().length();
        int pages = searched + 1;
        int page = pages + Integer.BYTES;
        for (int i : List.of(HEADER, turns, question, answer, pages, page)) {
            for (int length : List.of(-1, Integer.MAX_VALUE)) {
                invalidBody(ByteBuffer.wrap(valid.clone()).putInt(i, length).array());
            }
        }
        for (int i : List.of(choice, choice + 1, choice + 2, searched)) {
            invalidBody(ByteBuffer.wrap(valid.clone()).put(i, (byte) 2).array());
        }
        invalidBody(ByteBuffer.wrap(valid.clone()).putInt(first + Long.BYTES, 1_000_000_000).array());
        invalidBody(ByteBuffer.wrap(valid.clone()).putLong(first, Long.MAX_VALUE).array());
        invalidBody(ByteBuffer.wrap(valid.clone()).put(searched, (byte) 0).array());
        invalidBody(ByteBuffer.wrap(valid.clone()).put(page + Integer.BYTES, (byte) 'x').array());
        for (int i : List.of(question, answer)) {
            invalidBody(ByteBuffer.wrap(valid.clone()).put(i + Integer.BYTES, (byte) 0xff).array());
            byte[] empty = valid.clone();
            Arrays.fill(empty, i + Integer.BYTES, i + Integer.BYTES + ByteBuffer.wrap(empty).getInt(i), (byte) ' ');
            invalidBody(empty);
        }
    }
}
