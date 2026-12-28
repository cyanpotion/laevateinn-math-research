package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Profile-local recovery only. A partial declaration list never approves a claim or issues a receipt. */
final class ProofBatchStore {
    private static final String CATEGORY = "proof-batches";
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final String DAMAGED = "本版分批声明草稿无法核对，请检查本机档案。";
    private static final String CHANGED = "本版分批声明草稿或论文库已变化，请重新打开核对。";

    private ProofBatchStore() {}

    record Snapshot(String key, List<ClaimDesk.Row> draft, ArrayNode prefix) {
        @Override public String toString() { return "ProofBatchStore.Snapshot"; }
    }

    private record Binding(String key, Object collection, List<ClaimDesk.Row> draft) {
        void check(Stage.Context c) throws IOException {
            if (!collection.equals(RecoveryFiles.fileKey(c.notebook().collection()))) throw new IOException(CHANGED);
        }

        ArrayNode validate(ArrayNode prefix) throws IOException {
            var targets = draft.stream().map(ClaimDesk.Row::target).toList();
            if (prefix == null || prefix.isEmpty() || prefix.size() >= targets.size()) throw new IOException(DAMAGED);
            return ProofBatch.append(targets, JSON.createArrayNode(), prefix);
        }

        @Override public String toString() { return "ProofBatchStore.Binding"; }
    }

    private static Binding bind(Stage.Context c, String rules, List<ClaimDesk.Row> rows) throws IOException {
        Path collection = c.notebook().collection();
        var entry = RecoveryFiles.inspect(collection);
        if (!entry.attributes().isDirectory()) throw new IOException(CHANGED);
        rows = List.copyOf(rows);
        // Row omits dependencies from the historical review digest. Bind the ordered edges separately.
        var dependencies = rows.stream().map(ClaimDesk.Row::dependencies).toList();
        var data = List.of("proof-batch-v1", collection.toString(), entry.key().toString(), c.id(),
                c.edition(), c.revision(), rules, rows, dependencies);
        // Bind the original suggestions even if two different reserved words get the same local name.
        // Preserve the existing key for inventories that needed no repair.
        var draft = ProofBatch.draftRows(rows);
        Object identity = draft.equals(rows) ? data : List.of(data, draft.stream().map(ClaimDesk.Row::target).toList());
        return new Binding(hash(JSON.writeValueAsBytes(identity)), entry.key(), draft);
    }

    private static Path profile(Stage.Context c) throws IOException {
        Path profile = c.profile().toAbsolutePath().normalize();
        Path collection = c.notebook().collection();
        if (profile.startsWith(collection) || collection.startsWith(profile.resolve(CATEGORY))) {
            throw new IOException("请将分批声明草稿保存在独立的玩家档案中。");
        }
        return profile;
    }

    static Snapshot load(Stage.Context c, String rules, List<ClaimDesk.Row> rows) throws IOException {
        var binding = bind(c, rules, rows);
        var data = ProfileFiles.read(profile(c), CATEGORY, binding.key() + ".json", LIMIT);
        var prefix = data.isEmpty() ? JSON.createArrayNode() : decode(binding, data.get());
        binding.check(c);
        return new Snapshot(binding.key(), binding.draft(), prefix);
    }

    static void save(Stage.Context c, String rules, List<ClaimDesk.Row> rows, ArrayNode prefix) throws IOException {
        save(c, rules, rows, prefix, null);
    }

    /** A verified migration may only create a new record at the exact, previously checked destination. */
    static void save(Stage.Context c, String rules, List<ClaimDesk.Row> rows, ArrayNode prefix,
                     String emptyDestination) throws IOException {
        var binding = bind(c, rules, rows);
        if (emptyDestination != null && !emptyDestination.equals(binding.key())) throw new IOException(CHANGED);
        var checked = binding.validate(prefix);
        byte[] bytes = encode(binding, checked);
        ProfileFiles.update(profile(c), CATEGORY, binding.key() + ".json", current -> {
            if (current.isPresent()) {
                if (emptyDestination != null) throw new IOException(CHANGED);
                var saved = decode(binding, current.get());
                if (saved.isEmpty() || saved.size() > checked.size()) throw new IOException(CHANGED);
                for (int i = 0; i < saved.size(); i++) {
                    if (!saved.get(i).equals(checked.get(i))) throw new IOException(CHANGED);
                }
            }
            binding.check(c);
            return bytes;
        });
        binding.check(c);
    }

    /** A local edit may replace proofs only in the exact partial batch the player inspected. */
    static void repair(Stage.Context c, String rules, List<ClaimDesk.Row> rows, Snapshot expected,
                       ArrayNode replacement) throws IOException {
        replace(c, rules, rows, expected, replacement, 0);
    }

    /** A declaration edit is restricted to one explicitly selected, one-based row. */
    static void repairDeclaration(Stage.Context c, String rules, List<ClaimDesk.Row> rows, Snapshot expected,
                                  int number, ArrayNode replacement) throws IOException {
        if (number < 1) throw new IOException(CHANGED);
        replace(c, rules, rows, expected, replacement, number);
    }

    private static void replace(Stage.Context c, String rules, List<ClaimDesk.Row> rows, Snapshot expected,
                                ArrayNode replacement, int declaration) throws IOException {
        if (c.run().step() != 4 || c.run().pending() != null || c.edition() < 1
                || expected == null || expected.prefix() == null || replacement == null) throw new IOException(CHANGED);
        var binding = bind(c, rules, rows);
        if (!binding.key().equals(expected.key()) || !binding.draft().equals(expected.draft()))
            throw new IOException(CHANGED);
        var before = expected.prefix().deepCopy();
        var checked = binding.validate(replacement.deepCopy());
        if (before.isEmpty() || before.size() != checked.size() || declaration > before.size())
            throw new IOException(CHANGED);
        for (int i = 0; i < checked.size(); i++) {
            var saved = before.get(i);
            var edited = checked.get(i);
            if (!saved.path("target").equals(edited.path("target"))) throw new IOException(CHANGED);
            if (declaration == 0) {
                if (!saved.path("statement").equals(edited.path("statement"))) throw new IOException(CHANGED);
            } else if (i + 1 != declaration && !saved.equals(edited)) throw new IOException(CHANGED);
        }
        byte[] bytes = encode(binding, checked);
        // Notebook checks can acquire paper locks. Never nest them inside the profile update.
        c.ensureCurrent();
        ProfileFiles.update(profile(c), CATEGORY, binding.key() + ".json", current -> {
            if (current.isEmpty() || !before.equals(decode(binding, current.get()))) throw new IOException(CHANGED);
            binding.check(c);
            return bytes;
        });
        binding.check(c);
        c.ensureCurrent();
    }

    private static byte[] encode(Binding binding, ArrayNode checked) throws IOException {
        var record = JSON.createObjectNode().put("key", binding.key()).put("sha256", digest(binding.key(), checked));
        record.set("prefix", checked);
        byte[] bytes = JSON.writeValueAsBytes(record);
        if (bytes.length > LIMIT) throw new IOException("本版分批声明草稿过长。");
        return bytes;
    }

    private static String digest(String key, ArrayNode prefix) throws IOException {
        return hash(JSON.writeValueAsBytes(List.of(key, prefix)));
    }

    private static ArrayNode decode(Binding binding, byte[] bytes) throws IOException {
        if (bytes.length > LIMIT) throw new IOException(DAMAGED);
        try {
            var record = JSON.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            if (!record.isObject() || record.size() != 3 || !record.path("key").isTextual()
                    || !record.path("sha256").isTextual() || !(record.path("prefix") instanceof ArrayNode prefix)) {
                throw new IOException(DAMAGED);
            }
            if (!binding.key().equals(record.get("key").textValue())) return JSON.createArrayNode();
            var checked = binding.validate(prefix);
            if (!digest(binding.key(), checked).equals(record.get("sha256").textValue())) {
                throw new IOException(DAMAGED);
            }
            return checked;
        } catch (IOException | IllegalArgumentException invalid) {
            // Parser diagnostics may contain private statements or proof text.
            throw new IOException(DAMAGED);
        }
    }
}
