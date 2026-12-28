package com.xenoamess.cyan_potion.laevateinn.budget;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32C;

import static com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog.UNLIMITED;
import static com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.*;
import static org.junit.jupiter.api.Assertions.*;

final class BudgetReconnectTest {
    @TempDir Path profile;
    private static final String LEDGER = "research-budget/requests.bin";
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private static final Usage UNKNOWN = new Usage(Outcome.UNKNOWN, -1, -1);
    private static final Usage DONE = new Usage(Outcome.COMPLETED, 12, 7);
    private final UUID owner = UUID.randomUUID(), first = UUID.randomUUID(), next = UUID.randomUUID();

    private Request post(UUID id) {
        return BudgetLog.request(owner, "paper", 4, false, "model", id);
    }

    private static void checksum(byte[] bytes) {
        var crc = new CRC32C();
        crc.update(bytes, 0, bytes.length - 4);
        ByteBuffer.wrap(bytes).putInt(bytes.length - 4, (int) crc.getValue());
    }

    // Standalone v1 fixture. Historical interrupted sends have no recorded relationship.
    private byte[] legacy() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(0x52425101);
            out.writeLong(0);
            out.writeLong(1);
            for (int i = 0; i < 3; i++) out.writeInt(Integer.MAX_VALUE);
            out.writeInt(0);
            out.writeInt(2);
            for (var id : List.of(first, next)) {
                for (var key : List.of(id, owner)) {
                    out.writeLong(key.getMostSignificantBits());
                    out.writeLong(key.getLeastSignificantBits());
                }
                out.writeUTF("paper");
                out.writeByte(4);
                out.writeBoolean(false);
                out.writeUTF("model");
                for (int i = 0; i < 2; i++) {
                    out.writeLong(0);
                    out.writeInt(0);
                }
                out.writeByte(3);
                out.writeLong(-1);
                out.writeLong(-1);
            }
            out.writeInt(0);
        }
        byte[] encoded = bytes.toByteArray();
        checksum(encoded);
        return encoded;
    }

    @Test void firstLinkUpgradesOldLedgerAtomicallyAndBackupIsSelfContained() throws Exception {
        var path = profile.resolve(LEDGER);
        Files.createDirectory(path.getParent());
        byte[] v1 = legacy();
        Files.write(path, v1);
        var old = BudgetLog.load(profile);
        assertEquals(2, old.receipts().size());
        assertTrue(old.receipts().stream().allMatch(r -> r.reconnectOf() == null && r.usage().equals(UNKNOWN)));
        old.replace(profile, old);
        assertArrayEquals(v1, Files.readAllBytes(path));
        var meter = new ResearchBudget(old.room(), old.receipts(), CLOCK);
        meter.bind("paper", post(first).owner());
        var start = UUID.randomUUID();
        var prior = meter.begin(post(start));
        prior.close();
        var target = post(UUID.randomUUID());
        var permit = meter.begin(target, prior);
        var draft = new BudgetLog(old.revision(), old.room(), old.papers(), meter.checkpoint());
        draft.replace(profile, old);
        assertThrows(IOException.class, () -> old.replace(profile, old));
        assertEquals(draft, BudgetLog.load(profile));
        assertEquals(UNKNOWN, draft.receipts().getLast().usage());
        assertEquals(start, draft.receipts().getLast().reconnectOf());
        assertEquals(old.receipts(), draft.receipts().subList(0, 2));
        Path backup = Files.createDirectory(profile.resolve("backup"));
        Files.createDirectory(backup.resolve("research-budget"));
        Files.copy(path, backup.resolve(LEDGER));
        var saved = BudgetLog.load(backup);
        assertEquals(draft, saved);
        var restored = new ResearchBudget(saved.room(), saved.receipts(), CLOCK);
        restored.bind("paper", target.owner());
        assertEquals(0, restored.summary(Scope.ROOM).concurrent());
        assertEquals(4, restored.summary(Scope.ROOM).unresolved());
        assertEquals(4, restored.summary(Scope.ROOM).missingInputs());
        assertThrows(Denied.class, () -> restored.begin(target));
        assertThrows(IllegalArgumentException.class, () -> restored.begin(post(UUID.randomUUID()), permit));
        assertTrue(restored.settle(target, DONE));
        assertTrue(restored.settle(post(start), DONE));
        var resolved = new BudgetLog(saved.revision(), saved.room(), saved.papers(), restored.checkpoint());
        resolved.replace(backup, saved);
        assertEquals(start, BudgetLog.load(backup).receipts().getLast().reconnectOf());
        assertEquals(draft, BudgetLog.load(profile));
        permit.close();

        byte[] damaged = Files.readAllBytes(path);
        damaged[damaged.length - 5] ^= 1;
        checksum(damaged);
        Files.write(path, damaged);
        assertThrows(IOException.class, () -> BudgetLog.load(profile));
    }

    @Test void aLivePredecessorCannotCrossScopesBranchOrFollowACompletedToolExchange() throws Exception {
        var meter = new ResearchBudget(UNLIMITED);
        meter.bind("paper", post(first).owner());
        var initial = meter.begin(post(first));
        assertThrows(IllegalArgumentException.class, () -> meter.begin(post(next), initial));
        initial.close();
        var other = BudgetLog.request(owner, "paper", 4, true, "model", next);
        assertThrows(IllegalArgumentException.class, () -> meter.begin(other, initial));
        var connected = meter.begin(post(next), initial);
        connected.finish(DONE);
        assertThrows(IllegalArgumentException.class, () -> meter.begin(post(UUID.randomUUID()), initial));
        assertThrows(IllegalArgumentException.class, () -> meter.begin(post(UUID.randomUUID()), connected));
        assertEquals(2, meter.summary(Scope.ROOM).requests());
    }

    @Test void rejectInvalidChainsEvenAtEqualTimestamps() {
        var before = new Receipt(post(first), Instant.EPOCH, Instant.EPOCH, UNKNOWN);
        var retry = new Receipt(post(next), Instant.EPOCH, Instant.EPOCH, UNKNOWN, first);
        var branch = new Receipt(post(UUID.randomUUID()), Instant.EPOCH, Instant.EPOCH, DONE, first);
        var other = new Receipt(BudgetLog.request(UUID.randomUUID(), "paper", 4, false, "model", next),
                Instant.EPOCH, Instant.EPOCH, DONE, first);
        var overlap = new Receipt(post(first), Instant.EPOCH, Instant.EPOCH.plusSeconds(1), UNKNOWN);
        for (var invalid : List.of(List.of(retry, before), List.of(before, retry, branch),
                List.of(before, other), List.of(overlap, retry))) {
            assertThrows(IllegalArgumentException.class, () -> new BudgetLog(first, UNLIMITED, Map.of(), invalid));
            assertThrows(IllegalArgumentException.class, () -> new ResearchBudget(UNLIMITED, invalid, CLOCK));
        }
    }
}
