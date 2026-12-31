package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.Sources;
import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.TurnTimes;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

final class StudioChatStoreTest {
    @TempDir Path profile;
    private static final Instant NOW = Instant.parse("2026-11-09T04:08:17Z");
    private static final Choice CHOICE = new Choice("model", "high");
    private static final Sources NONE = new Sources(List.of(), false);
    private static final Turn FIRST = new Turn("第一问", "第一答");
    private static final Turn LAST = new Turn("最后一问", "最后一答");
    private static final String PAGE = "https://example.test/paper";
    private static final Sources OPENED = new Sources(List.of(PAGE), true, Set.of(PAGE));
    private static final TurnTimes TIMES = new TurnTimes(NOW, NOW.plusSeconds(1));

    private static Entry thread(Turn... turns) {
        return new Entry(NOW, NOW.plusSeconds(10), CHOICE, true, true, List.of(turns),
                Collections.nCopies(turns.length, NONE));
    }

    @Test void isolatedPairsLeaveIndependentReadableFragmentsWithoutReplayingOrRewritingPrivateData()
            throws Exception {
        var badQuestion = new Turn("password: sensitive", "不单独显示的回答");
        var badAnswer = new Turn("不单独显示的提问", "token: sensitive");
        var damaged = new Entry(NOW, NOW.plusSeconds(5), CHOICE, true, false,
                List.of(FIRST, badQuestion, badAnswer, LAST), List.of(NONE, OPENED, NONE, OPENED),
                List.of(TurnTimes.UNKNOWN, TIMES, TIMES, TIMES));
        var intact = thread(new Turn("另一个话题", "保留本段"));
        byte[] original = StudioChatArchive.encode(List.of(thread(badAnswer), damaged, intact));
        ProfileFiles.updateChats(profile, _ -> original);
        var dialogue = new StudioDialogue();
        dialogue.attach(profile);
        try {
            assertTrue(dialogue.storageNotice().contains("隔离"));
            assertTrue(dialogue.storageNotice().contains("只读"));
            assertFalse(dialogue.storageNotice().contains("sensitive"));
            var history = dialogue.threads();
            assertEquals(List.of("另一个话题", "最后一问", "第一问"),
                    history.stream().map(StudioDialogue.ThreadInfo::title).toList());
            assertTrue(dialogue.select(history.getFirst().id()));
            assertTrue(dialogue.includeHistory());
            assertEquals(intact.turns(), dialogue.context());
            assertTrue(dialogue.select(history.get(1).id()));
            assertEquals(List.of(LAST), dialogue.turns());
            assertEquals(OPENED.opened(), dialogue.openedPages(0));
            assertEquals(TIMES, dialogue.times(0));
            assertEquals(CHOICE, dialogue.choice());
            assertFalse(dialogue.autoSearch());
            assertFalse(dialogue.includeHistory());
            dialogue.toggleHistory();
            assertEquals(List.of(LAST), dialogue.context());
            dialogue.remove();
            assertTrue(dialogue.select(history.getLast().id()));
            assertFalse(dialogue.includeHistory());
            assertEquals(List.of(FIRST), dialogue.context());
            assertEquals(TurnTimes.UNKNOWN, dialogue.times(0));
            assertTrue(dialogue.sources(0).isEmpty());
        } finally {
            dialogue.clear();
        }
        assertArrayEquals(original, ProfileFiles.readChats(profile).orElseThrow());
    }

    private static byte[] reseal(byte[] bytes) throws Exception {
        int prefix = "chat-history-v1\t".length(), header = prefix + 65;
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(bytes, header, bytes.length - header);
        System.arraycopy(HexFormat.of().formatHex(hash.digest()).getBytes(US_ASCII), 0, bytes, prefix, 64);
        return bytes;
    }

    @Test void onlyBoundedDamagedFieldsCanBeSkippedWithoutWeakeningStrictDecoding() throws Exception {
        var middle = new Turn("middle", "reply");
        var entry = new Entry(NOW, NOW, CHOICE, true, true, List.of(FIRST, middle, LAST),
                List.of(NONE, OPENED, NONE), List.of(TurnTimes.UNKNOWN, TIMES, TurnTimes.UNKNOWN));
        byte[] bytes = StudioChatArchive.encode(List.of(entry));
        String wire = new String(bytes, US_ASCII);
        int page = wire.indexOf(PAGE), question = wire.indexOf("middle");
        int nanos = page + PAGE.length() + 2 + Long.BYTES;
        for (var broken : List.of(ByteBuffer.wrap(bytes.clone()).put(page, (byte) 'x').array(),
                ByteBuffer.wrap(bytes.clone()).put(question, (byte) 0xff).array(),
                ByteBuffer.wrap(bytes.clone()).putInt(nanos, 1_000_000_000).array(),
                ByteBuffer.wrap(bytes.clone()).put(page + PAGE.length(), (byte) 2).array())) {
            reseal(broken);
            assertThrows(IOException.class, () -> StudioChatArchive.decode(broken));
            ProfileFiles.updateChats(profile, _ -> broken);
            try (var store = new StudioChatStore(profile)) {
                assertEquals(List.of(List.of(FIRST), List.of(LAST)), store.load().stream().map(Entry::turns).toList());
                store.save(List.of());
            }
            assertArrayEquals(broken, ProfileFiles.readChats(profile).orElseThrow());
        }
        byte[] corrupt = bytes.clone();
        corrupt[question] ^= 1;
        byte[] unknownLength = ByteBuffer.wrap(bytes.clone()).putInt(question - 4, -1).array();
        for (var broken : List.of(corrupt, reseal(unknownLength))) {
            ProfileFiles.updateChats(profile, _ -> broken);
            try (var store = new StudioChatStore(profile)) {
                assertTrue(store.load().isEmpty());
                assertTrue(store.notice().contains("读取失败"));
                store.save(List.of());
            }
            assertArrayEquals(broken, ProfileFiles.readChats(profile).orElseThrow());
        }
    }

    @Test void v1AndV2PrivacyFailuresDoNotChangeOtherThreadsOrEmptyTheArchive() throws Exception {
        var good = thread(FIRST);
        for (var source : List.of(NONE, OPENED)) {
            var bad = new Entry(NOW, NOW, null, false, false,
                    List.of(new Turn("私密", "password: sensitive")), List.of(source));
            byte[] original = StudioChatArchive.encode(List.of(bad, good));
            ProfileFiles.updateChats(profile, _ -> original);
            try (var store = new StudioChatStore(profile)) {
                assertEquals(List.of(good), store.load());
                store.save(List.of());
            }
            assertArrayEquals(original, ProfileFiles.readChats(profile).orElseThrow());
        }
    }

    @Test void unsafeSavedActivityIsIsolatedWithoutLosingItsAnswerOrAlteringEvidence() throws Exception {
        var query = new StudioChatActivity.Event("11:43:08", "检索", "public-query");
        var visible = new StudioChatActivity.Event("11:43:09", "进度说明", "正在核对公开资料");
        var good = new Entry(NOW, NOW, CHOICE, true, false, List.of(FIRST), List.of(OPENED),
                List.of(TIMES), Set.of(), List.of(List.of(query, visible)));
        byte[] bytes = StudioChatArchive.encode(List.of(good));
        int position = new String(bytes, US_ASCII).indexOf(query.detail());
        byte[] secret = "token: value".getBytes(US_ASCII);
        assertEquals(query.detail().length(), secret.length);
        System.arraycopy(secret, 0, bytes, position, secret.length);
        reseal(bytes);
        assertThrows(IOException.class, () -> StudioChatArchive.decode(bytes));
        ProfileFiles.updateChats(profile, _ -> bytes);
        try (var store = new StudioChatStore(profile)) {
            var saved = store.load().getFirst();
            assertEquals(List.of(FIRST), saved.turns());
            assertEquals(List.of(OPENED), saved.sources());
            assertEquals(List.of(List.of(visible)), saved.activities());
            assertTrue(store.notice().contains("隔离"));
            assertFalse(store.notice().contains("token"));
            store.save(List.of());
        }
        assertArrayEquals(bytes, ProfileFiles.readChats(profile).orElseThrow());
    }
}
