package com.xenoamess.cyan_potion.laevateinn.claims;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.claims.ClaimStore.digest;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Inert per-edition proposal. Activation requires an unchanged, explicitly confirmed preview. */
final class ClaimDeskDraft {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).build();
    private static final int MAX = 2 * 1024 * 1024;
    private static final int MAX_CHALLENGE = 100 * 1024;
    private static final int MAX_SOLUTION = 1024 * 1024;
    private static final String SOURCES = "lean-sources-v1";
    private static final Pattern UNSAFE = Pattern.compile("(?!\\n|\\r\\n)[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final String QUOTE = "# │ ";
    private static final String ENABLE = "# 启用候选=";
    private static final String CHALLENGE = "lean/Challenge.lean";
    // The declaration file that can be approved is installed last, after its companion inputs.
    private static final List<String> INPUTS = List.of("lean/lake-manifest.json", "lean/comparator.json",
            "lean/Solution.lean", CHALLENGE);

    private record Candidate(String manuscript, String rows, List<ProofDraft.Declaration> declarations) { }

    // Only the two module bodies come from the workspace. Never accept paths, a dependency
    // manifest, an axiom list or a comparator configuration from an untrusted candidate.
    private record Sources(String format, String manuscript, String rows, String challenge, String solution) {
        private static final String MANIFEST = """
                {"version":"1.2.0","name":"LocalReplay","lakeDir":".lake","packagesDir":".lake/packages","packages":[],"fixedToolchain":false}
                """;

        Map<String, byte[]> files(List<String> targets) throws IOException {
            ProofDraft.validateTargets(targets);
            byte[] question = module(challenge, MAX_CHALLENGE);
            byte[] answer = module(solution, MAX_SOLUTION);
            // Check the quoted bodies even when a conflict hides the preview or the Git
            // candidate was edited externally. The desk also checks the complete player form.
            if (rows.length() + quotedLength(challenge) + quotedLength(solution) > ClaimDesk.MAX_FORM)
                throw new IOException("本版候选源码无法完整预览。");
            var config = JSON.createObjectNode().put("challenge_module", "Challenge").put("solution_module", "Solution");
            targets.forEach(config.putArray("theorem_names")::add);
            config.putArray("definition_names");
            config.putArray("permitted_axioms").add("Classical.choice").add("Quot.sound").add("propext");
            byte[] comparator = JSON.writeValueAsBytes(config);
            if (comparator.length > 65536) throw new IOException("本版比较配置过长。");
            return Map.of(CHALLENGE, question, "lean/Solution.lean", answer,
                    "lean/lake-manifest.json", MANIFEST.getBytes(UTF_8), "lean/comparator.json", comparator);
        }

        private static int quotedLength(String text) {
            return text.lines().mapToInt(line -> QUOTE.length() + line.length() + 1).sum();
        }

        private static byte[] module(String text, int max) throws IOException {
            if (text == null || text.length() > max || text.isBlank() || UNSAFE.matcher(text).find())
                throw new IOException("候选源码为空、过长或含无法安全预览的字符。");
            byte[] bytes = text.getBytes(UTF_8);
            if (bytes.length > max) throw new IOException("本版候选源码过长。");
            return bytes;
        }

        @Override public String toString() { return "Unverified Lean sources"; }
    }

    private static final String CATEGORY = "proof-activations";
    private static final String CHANGED = "候选、原件或启用记录已变化，请重新打开核对。";

    // Keep only one small, private pointer per collection and paper. Git already keeps the old bytes.
    // An unfinished install may resume only on the exact prefix written in INPUTS order.
    private record Activation(int edition, String candidate, List<String> inputs, int pendingEdition, String pending) {
        private static final Activation EMPTY = new Activation(0, "", List.of(), 0, "");

        boolean active() { return edition > 0; }
        boolean interrupted() { return pendingEdition > 0; }

        byte[] encode(String name) throws IOException {
            if (equals(EMPTY)) return null;
            String json = JSON.writeValueAsString(this);
            return (digest(name + "\n" + json) + "\n" + json).getBytes(UTF_8);
        }
    }

    private record Journal(Path profile, String name) {
        static Journal of(Notebook notebook, Path profile, String id) {
            Path player = profile.toAbsolutePath().normalize();
            String key = player + "\n" + notebook.collection().toAbsolutePath().normalize() + "\n" + id;
            return new Journal(player, digest(key) + ".txt");
        }

        Activation read() throws IOException {
            var saved = ProfileFiles.read(profile, CATEGORY, name, 2048);
            if (saved.isEmpty()) return Activation.EMPTY;
            try {
                String text = decode(saved.get());
                Activation a = JSON.readValue(text.substring(65), Activation.class);
                if (a.edition >= 0 && a.pendingEdition >= 0
                        && (a.active() ? hash(a.candidate) && a.inputs.size() == INPUTS.size()
                        && a.inputs.stream().allMatch(ClaimDeskDraft::hash) : a.candidate.isEmpty() && a.inputs.isEmpty())
                        && (a.interrupted() ? hash(a.pending) && a.pendingEdition >= a.edition : a.pending.isEmpty())
                        && Arrays.equals(saved.get(), a.encode(name))) return a;
            } catch (IOException | RuntimeException invalid) {
                // Do not expose any malformed private record in the error.
            }
            throw new IOException("本机候选启用记录无法核对，原件已保留。");
        }

        void replace(Activation expected, Activation next) throws IOException {
            ProfileFiles.update(profile, CATEGORY, name, current -> {
                if (!Arrays.equals(current.orElse(null), expected.encode(name))) throw new IOException(CHANGED);
                return next.encode(name);
            });
        }
    }

    private final String key;
    private final List<ClaimForm.Entry> rows;
    private final Map<String, byte[]> files;
    private final String token;
    private final Journal journal;
    private final Activation before;
    private final Map<String, byte[]> original;
    private final State state;

    private ClaimDeskDraft(String key, List<ClaimForm.Entry> rows, Map<String, byte[]> files, String token,
                           Journal journal, Activation before, Map<String, byte[]> original, int edition)
            throws IOException {
        this.key = key;
        this.rows = rows;
        this.files = files;
        this.token = token;
        this.journal = journal;
        this.before = before;
        this.original = original;
        this.state = classify(edition);
    }

    private static boolean hash(String text) { return text.matches("[0-9a-f]{64}"); }

    private static String decode(byte[] bytes) throws IOException {
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static String location(int edition) {
        return "research/proofs/candidates/v" + edition + ".json";
    }

    private static Map<String, byte[]> inputs(PaperStore store, String id, boolean committed) throws IOException {
        var result = new HashMap<String, byte[]>();
        for (String name : INPUTS) {
            var bytes = committed ? store.readCommittedEvidence(id, name, MAX) : store.readEvidence(id, name, MAX);
            bytes.ifPresent(value -> result.put(name, value));
        }
        return result;
    }

    private static List<String> hashes(Map<String, byte[]> values) throws IOException {
        var hashes = new ArrayList<String>();
        for (String name : INPUTS) hashes.add(values.containsKey(name) ? digest(decode(values.get(name))) : "");
        return List.copyOf(hashes);
    }

    private static boolean identical(Map<String, byte[]> left, Map<String, byte[]> right) {
        return INPUTS.stream().allMatch(name -> Arrays.equals(left.get(name), right.get(name)));
    }

    static byte[] declarations(String key, String rows, ProofDraft draft) throws IOException {
        return encode(new Candidate(digest(key), rows, draft.declarations()));
    }

    static byte[] sources(String key, String rows, String challenge, String solution) throws IOException {
        var candidate = new Sources(SOURCES, digest(key), rows, challenge, solution);
        // Check the original Java strings before serialization can replace an invalid surrogate.
        Sources.module(challenge, MAX_CHALLENGE);
        Sources.module(solution, MAX_SOLUTION);
        return encode(candidate);
    }

    private static byte[] encode(Object candidate) throws IOException {
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(candidate);
        if (bytes.length > MAX) throw new IOException("本版候选证明过长。");
        return bytes;
    }

    static void stage(Notebook notebook, Path profile, String id, int edition, String key,
                      byte[] bytes, String record) throws IOException {
        var store = notebook.store();
        String path = location(edition);
        var previous = store.readCommittedEvidence(id, path, MAX);
        if (Arrays.equals(bytes, previous.orElse(null))) return;

        var journal = Journal.of(notebook, profile, id);
        var active = journal.read();
        if (active.interrupted() || active.edition > edition) throw new IOException(CHANGED);
        // Reuse the same Git path on retry only if the proposal being retired was itself enabled.
        // An unconsumed, hand-edited or foreign proposal is never displaced.
        if (previous.isPresent() || active.edition == edition) {
            if (active.edition != edition || previous.isEmpty()
                    || !active.candidate.equals(digest(decode(previous.get())))
                    || !active.inputs.equals(hashes(inputs(store, id, true)))) {
                throw new IOException("本版已有不同的证明候选。请核对原记录。");
            }
        }
        store.saveEvidenceIf(id, path, previous, bytes, () ->
                current(notebook, id, edition, key) && journal.read().equals(active)
                        && record.equals(new ClaimStore(profile).read(id, edition))
                        && (previous.isEmpty() || active.inputs.equals(hashes(inputs(store, id, false)))));
    }

    static Optional<ClaimDeskDraft> read(Notebook notebook, Path profile, String id, int edition, String key, int lines)
            throws IOException {
        var store = notebook.store();
        String path = location(edition);
        if (store.readEvidence(id, path, MAX).isEmpty()) return Optional.empty();
        byte[] source = store.readCommittedEvidence(id, path, MAX).orElseThrow(() -> new IOException(CHANGED));
        return Optional.of(parse(notebook, profile, id, edition, key, lines, source));
    }

    static ClaimDeskDraft parse(Notebook notebook, Path profile, String id, int edition, String key, int lines,
                                byte[] source) throws IOException {
        try {
            String text = decode(source);
            var candidate = JSON.readTree(text);
            if (!digest(key).equals(candidate.path("manuscript").textValue())) throw new IOException();
            var entries = ClaimForm.parse(candidate.path("rows").textValue(), lines);
            var journal = Journal.of(notebook, profile, id);
            return new ClaimDeskDraft(key, entries, files(candidate, entries), digest(text),
                    journal, journal.read(), inputs(notebook.store(), id, false), edition);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("本版候选证明与稿件不符或格式无效，请核对原记录。");
        }
    }

    private static Map<String, byte[]> files(JsonNode candidate, List<ClaimForm.Entry> entries) throws IOException {
        var targets = entries.stream().map(ClaimForm.Entry::lean).toList();
        if (!candidate.has("format")) {
            var legacy = JSON.treeToValue(candidate, Candidate.class);
            return ProofDraft.assemble(targets, JSON.valueToTree(legacy.declarations())).files();
        }
        if (!SOURCES.equals(candidate.path("format").textValue())
                || !candidate.path("challenge").isTextual() || !candidate.path("solution").isTextual()
                || !ClaimForm.format(entries).equals(candidate.path("rows").textValue())) throw new IOException();
        return JSON.treeToValue(candidate, Sources.class).files(targets);
    }

    // An empty Optional blocks approval. An empty token denotes a manually managed declaration.
    // A moved approval can still require its original candidate. This never grants permission to
    // overwrite a file: only the journal for this exact profile and collection can do that.
    static Optional<String> approvalToken(Notebook notebook, Path profile, String id, int edition, int lines,
                                          String challenge, String token) throws IOException {
        var active = Journal.of(notebook, profile, id).read();
        if (active.interrupted()) return Optional.empty();
        if (active.active() && active.inputs.getLast().equals(challenge)) {
            if (active.edition != edition || !token.isEmpty() && !active.candidate.equals(token)) return Optional.empty();
            token = active.candidate;
        }
        if (token.isEmpty()) return Optional.of("");
        var source = notebook.store().readEvidence(id, location(edition), MAX);
        if (source.isEmpty()) return Optional.empty();
        try {
            String text = decode(source.get());
            if (!token.equals(digest(text))) return Optional.empty();
            var candidate = JSON.readTree(text);
            // Approval of unrestricted modules covers the exact four files shown, even in a
            // relocated collection without the activation journal of the original library.
            if (candidate.has("format")) {
                var entries = ClaimForm.parse(candidate.path("rows").textValue(), lines);
                if (!identical(files(candidate, entries), inputs(notebook.store(), id, false))) return Optional.empty();
            }
            return Optional.of(token);
        } catch (IOException | RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    String token() { return token; }

    List<ClaimForm.Entry> rows() { return rows; }

    String challenge() { return digest(new String(files.get(CHALLENGE), UTF_8)); }

    enum State { READY, ACTIVE, UNTRACKED, CONFLICT }

    State state() { return state; }

    private State classify(int edition) throws IOException {
        if (before.interrupted()) {
            if (before.pendingEdition != edition || !before.pending.equals(token)) return State.CONFLICT;
            var actual = hashes(original);
            var next = hashes(files);
            boolean remaining = false;
            for (int i = 0; i < INPUTS.size(); i++) {
                String old = before.active() ? before.inputs.get(i) : "";
                if (actual.get(i).equals(old)) {
                    if (!next.get(i).equals(old)) remaining = true;
                } else if (remaining || !actual.get(i).equals(next.get(i))) return State.CONFLICT;
            }
            return State.READY;
        }
        if (before.active()) {
            if (before.edition > edition || !before.inputs.equals(hashes(original))) return State.CONFLICT;
            if (before.edition != edition || !before.candidate.equals(token)) return State.READY;
            return identical(original, files) ? State.ACTIVE : State.CONFLICT;
        }
        for (var entry : original.entrySet()) {
            if (!Arrays.equals(entry.getValue(), files.get(entry.getKey()))) return State.CONFLICT;
        }
        return original.size() == INPUTS.size() ? State.UNTRACKED : State.READY;
    }

    String preview(boolean enabled) throws IOException {
        String binding = digest(token + "\n" + journal.name + "\n" + before + "\n" + hashes(original));
        var out = new StringBuilder("# 本版有未验证的 Lean 候选。请逐项核对声明、证明与下方结论。预览不可编辑。\n");
        if (before.interrupted()) out.append("# 上次启用未完成。请重新核对并确认后续写，完成前不能全文核定。\n");
        if (before.active()) {
            out.append("# 将「启用候选」改为是，才更新上次由本机启用的证明文件。原件保留在本篇 Git 历史中。\n");
        } else {
            out.append("# 将「启用候选」改为是才向本篇 lean 目录写入缺少的文件。保留否可只保存笔记。\n");
        }
        out.append("# 清单可保留原顺序。请按声明名逐项核对英文结论与正文行号。\n")
                .append("# 「全文核定」独立决定，可在本次一并确认。两项都不会直接运行证明。\n")
                .append(ENABLE).append(enabled ? "是 " : "否 ").append(binding).append('\n');
        for (String name : INPUTS) {
            out.append("# 文件 ").append(name).append('\n');
            new String(files.get(name), UTF_8).lines().forEach(line -> out.append(QUOTE).append(line).append('\n'));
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
        if (!form.replace("\r\n", "\n").contains(preview(true))) {
            throw new IOException("候选文件或预览已变化，请重新打开后逐项核对。");
        }
        if (!matchesClaims(entries)) throw new IOException("请按声明名与候选逐项对应，保留每项的英文结论和正文行号。");
    }

    // A player can retain manuscript order and local IDs. Match each target once to the
    // proposed occurrence, even if assigning the wrong names would reproduce the Lean order.
    private boolean matchesClaims(List<ClaimForm.Entry> entries) {
        if (entries.size() != rows.size()) return false;
        var remaining = new HashMap<String, ClaimForm.Entry>();
        for (var row : rows) remaining.put(row.lean(), row);
        for (var entry : entries) {
            var row = remaining.remove(entry.lean());
            if (row == null || !entry.statement().equals(row.statement())
                    || !entry.lines().containsAll(row.lines())) return false;
        }
        return remaining.isEmpty();
    }

    private static boolean current(Notebook notebook, String id, int edition, String key) throws IOException {
        return !Thread.currentThread().isInterrupted() && notebook.kind(id) == Notebook.Kind.NOTES
                && notebook.store().open(id).versions().size() == edition
                && key.equals(id + "\n" + edition + "\n" + digest(notebook.store().readDraft(id)));
    }

    private Activation pending(int edition) {
        // Filling gaps alongside pre-existing manual files never grants authority to replace those files.
        if (!before.active() && !before.interrupted() && !original.isEmpty()) return before;
        return new Activation(before.edition, before.candidate, before.inputs, edition, token);
    }

    private boolean unchanged(Notebook notebook, String id, int edition, String record, Activation marker,
                              Map<String, byte[]> expected, boolean committed) throws IOException {
        var store = notebook.store();
        if (!current(notebook, id, edition, key) || !marker.equals(journal.read())
                || !record.equals(new ClaimStore(journal.profile).read(id, edition))) return false;
        var source = committed ? store.readCommittedEvidence(id, location(edition), MAX)
                : store.readEvidence(id, location(edition), MAX);
        return source.isPresent() && token.equals(digest(decode(source.get())))
                && identical(expected, inputs(store, id, committed));
    }

    void install(Notebook notebook, String id, int edition, String record) throws IOException {
        if (state != State.READY || !unchanged(notebook, id, edition, record, before, original, true)) {
            throw new IOException(CHANGED);
        }
        var pending = pending(edition);
        if (!pending.equals(before)) journal.replace(before, pending);
        var expected = new HashMap<>(original);
        for (String name : INPUTS) {
            byte[] old = original.get(name);
            byte[] replacement = files.get(name);
            if (Arrays.equals(old, replacement)) continue;
            notebook.store().saveEvidenceIf(id, name, Optional.ofNullable(old), replacement,
                    () -> unchanged(notebook, id, edition, record, pending, expected, false));
            expected.put(name, replacement);
        }
        if (!unchanged(notebook, id, edition, record, pending, files, true)) throw new IOException(CHANGED);
    }

    // Publish ownership only after the player's new annotations and optional fresh approval were saved.
    void finish(Notebook notebook, String id, int edition, String record) throws IOException {
        var pending = pending(edition);
        if (!pending.interrupted()) return;
        if (!unchanged(notebook, id, edition, record, pending, files, false)) throw new IOException(CHANGED);
        journal.replace(pending, new Activation(edition, token, hashes(files), 0, ""));
    }
}
