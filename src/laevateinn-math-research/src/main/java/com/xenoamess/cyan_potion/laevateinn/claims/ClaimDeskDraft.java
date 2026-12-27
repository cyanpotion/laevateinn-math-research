package com.xenoamess.cyan_potion.laevateinn.claims;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.xenoamess.cyan_potion.laevateinn.claims.ClaimStore.digest;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Inert per-edition proposal. Only the player's unchanged preview may populate absent proof inputs. */
final class ClaimDeskDraft {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).build();
    private static final int MAX = 2 * 1024 * 1024;
    private static final String ENABLE = "# 启用候选=";
    private static final String CHALLENGE = "lean/Challenge.lean";
    // The declaration file that can be approved is installed last, after its companion inputs.
    private static final List<String> INPUTS = List.of("lean/lake-manifest.json", "lean/comparator.json",
            "lean/Solution.lean", CHALLENGE);

    private record Candidate(String manuscript, String rows, List<ProofDraft.Declaration> declarations) { }

    private final String key;
    private final List<ClaimForm.Entry> rows;
    private final Map<String, byte[]> files;
    private final String token;

    private ClaimDeskDraft(String key, List<ClaimForm.Entry> rows, ProofDraft draft, String token) {
        this.key = key;
        this.rows = rows;
        this.files = draft.files();
        this.token = token;
    }

    private static String location(int edition) {
        return "research/proofs/candidates/v" + edition + ".json";
    }

    static void stage(PaperStore store, String id, int edition, String key, String rows, ProofDraft draft)
            throws IOException {
        var candidate = new Candidate(digest(key), rows, draft.declarations());
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(candidate);
        if (bytes.length > MAX) throw new IOException("本版候选证明过长。");
        String path = location(edition);
        var previous = store.readEvidence(id, path, MAX);
        if (previous.isEmpty()) store.saveEvidence(id, path, Optional.empty(), bytes);
        if (!Arrays.equals(bytes, store.readEvidence(id, path, MAX).orElse(null))) {
            throw new IOException("本版已有不同的证明候选。请核对原记录。");
        }
    }

    static Optional<ClaimDeskDraft> read(PaperStore store, String id, int edition, String key, int lines)
            throws IOException {
        var source = store.readEvidence(id, location(edition), MAX);
        if (source.isEmpty()) return Optional.empty();
        try {
            var candidate = JSON.readValue(source.get(), Candidate.class);
            if (candidate == null || !digest(key).equals(candidate.manuscript())) throw new IOException();
            var entries = ClaimForm.parse(candidate.rows(), lines);
            var draft = ProofDraft.assemble(entries.stream().map(ClaimForm.Entry::lean).toList(),
                    JSON.valueToTree(candidate.declarations()));
            return Optional.of(new ClaimDeskDraft(key, entries, draft, digest(new String(source.get(), UTF_8))));
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("本版候选证明与稿件不符或格式无效，请核对原记录。");
        }
    }

    List<ClaimForm.Entry> rows() { return rows; }

    String challenge() { return digest(new String(files.get(CHALLENGE), UTF_8)); }

    enum State { READY, ACTIVE, CONFLICT }

    State state(PaperStore store, String id) throws IOException {
        boolean missing = false;
        for (String name : INPUTS) {
            var existing = store.readEvidence(id, name, MAX);
            if (existing.isEmpty()) missing = true;
            else if (!Arrays.equals(existing.get(), files.get(name))) return State.CONFLICT;
        }
        return missing ? State.READY : State.ACTIVE;
    }

    String preview(boolean enabled) {
        var out = new StringBuilder("# 本版有未验证的 Lean 候选。请逐项核对声明、证明与下方结论。预览不可编辑。\n")
                .append("# 将「启用候选」改为是才向本篇 lean 目录写入缺少的文件。保留否可只保存笔记。\n")
                .append("# 「全文核定」独立决定，可在本次一并确认。两项都不会直接运行证明。\n")
                .append(ENABLE).append(enabled ? "是 " : "否 ").append(token).append('\n');
        for (String name : INPUTS) {
            out.append("# 文件 ").append(name).append('\n');
            new String(files.get(name), UTF_8).lines().forEach(line -> out.append("# │ ").append(line).append('\n'));
        }
        return out.append("# 候选文件预览结束\n").toString();
    }

    static boolean requested(String text) throws IOException {
        var controls = text.lines().filter(line -> line.stripLeading().startsWith(ENABLE)).toList();
        if (controls.isEmpty()) return false;
        if (controls.size() != 1) throw new IOException("请只保留一行候选启用选项。");
        var control = controls.getFirst();
        if (control.startsWith(ENABLE + "否 ")) return false;
        if (!control.startsWith(ENABLE + "是 ")) throw new IOException("请为启用候选填写是或否，保留其余内容。");
        return true;
    }

    void validate(String form, List<ClaimForm.Entry> entries) throws IOException {
        if (!form.replace("\r\n", "\n").contains(preview(true))
                || !entries.stream().map(ClaimForm.Entry::lean).toList()
                .equals(rows.stream().map(ClaimForm.Entry::lean).toList())) {
            throw new IOException("候选文件、预览或声明列表已变化，请重新打开后逐项核对。");
        }
    }

    void install(Notebook notebook, String id, int edition) throws IOException {
        var store = notebook.store();
        if (state(store, id) != State.READY) throw new IOException("候选已启用或本机已有不同文件，请重新核对。");
        for (String name : INPUTS) {
            if (Thread.currentThread().isInterrupted() || notebook.kind(id) != Notebook.Kind.NOTES
                    || store.open(id).versions().size() != edition
                    || !key.equals(id + "\n" + edition + "\n" + digest(store.readDraft(id)))) {
                throw new IOException("本版稿件已变化，请重新核对。");
            }
            var old = store.readEvidence(id, name, MAX);
            if (old.isEmpty()) store.saveEvidence(id, name, Optional.empty(), files.get(name));
            else if (!Arrays.equals(old.get(), files.get(name))) throw new IOException("本篇已有其他证明文件，已保留。");
        }
        if (state(store, id) != State.ACTIVE) throw new IOException("候选未完整写入，请核对本篇文件。");
    }
}
