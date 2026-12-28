package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Claim;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inputs;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Tool;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Frozen files for a fresh, offline core-Lean project. Never copy a paper's build script or binaries. */
record ProofSource(Inputs inputs, JsonNode config, byte[] payload) {
    private static final String PROJECT = """
            name = "LocalReplay"
            defaultTargets = ["Solution"]
            [[lean_lib]]
            name = "Challenge"
            [[lean_lib]]
            name = "Solution"
            """;
    private static final Set<String> CONFIG_KEYS = Set.of("challenge_module", "solution_module",
            "theorem_names", "definition_names", "permitted_axioms");
    private static final Set<String> MANIFEST_KEYS = Set.of("version", "schemaVersion", "packages", "packagesDir", "name",
            "lakeDir", "fixedToolchain");
    private static final Pattern TARGET = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9']*(?:\\.[a-zA-Z_][a-zA-Z_0-9']*)*");
    private static final Pattern LINE = Pattern.compile("([^\\r\\n]*+)(?:\\r\\n?|\\n|\\z)");
    private static final Set<String> PREAMBLE = Set.of("module", "import Init", "import Std", "public section",
            "public import Init", "public import Std");
    private static final int MAX_TARGET = 240;
    private static final String THEOREM = "theorem ";
    // Permit @name for explicit arguments. Check only its first character so the full name
    // still passes through the forbidden-word scan, including @sorryAx and qualified names.
    private static final Pattern COMMAND = Pattern.compile(
            "(?U)\\b(?:axiom|sorry|admit|sorryAx|native_decide|run_tac|run_cmd|elab|elab_rules|macro|macro_rules|syntax|"
                    + "unsafe|implemented_by|initialize|builtin_initialize|set_option|def|example|import|"
                    + "partial|theorem|lemma|attribute|opaque|instance|structure|inductive)\\b"
                    + "|@(?![\\p{L}_])|[#\"\\x60]|/-|--");
    private static final String MISSING_PROOF = "Solution 中有定理只写了 by，请为每条声明补齐证明策略。";
    private static final String UNSUPPORTED = "请逐项提供同名、声明头一致的独立 Challenge 和 Solution，"
            + "声明续行和证明策略须缩进，仅使用普通 theorem 证明，不含额外命令或占位。";
    private static final String MISMATCH = "定理与独立清单的目标、声明头或摘要不一致。";
    private static final String COVERAGE = "Challenge 和 Solution 必须逐条覆盖本版独立清单。";
    private static final String TOO_LARGE = "本机重放输入超出单次核验上限。";

    static ProofSource freeze(ProofInputs files, Inventory inventory) throws IOException {
        String lock;
        try {
            lock = files.toolchainLock();
        } catch (IOException invalid) {
            throw new LocalProofVerifier.Diagnostic("无法确认版本锁，请在研究记录中固定本篇 Lean 版本并重新核对。");
        }
        byte[] manifest = required(files, "lake-manifest.json");
        byte[] challenge = required(files, "Challenge.lean");
        byte[] solution = required(files, "Solution.lean");
        byte[] config = required(files, "comparator.json");
        require(manifest.length <= 65536, TOO_LARGE);
        var inputs = new Inputs(lock, sha256(manifest), "Challenge", sha256(challenge),
                "Solution", sha256(solution), sha256(config));
        Map<String, Claim> claims = new HashMap<>();
        Map<String, String> statements = new HashMap<>();
        for (var claim : inventory.claims()) {
            require(claim.target().length() <= MAX_TARGET && TARGET.matcher(claim.target()).matches(), UNSUPPORTED);
            require(claims.putIfAbsent(claim.id(), claim) == null
                    && statements.putIfAbsent(claim.target(), claim.statementSha256()) == null, MISMATCH);
        }
        var deps = JSON.readTree(manifest);
        require(ProofInputs.compatibleManifest(deps), ProofInputs.VERSION_HINT + "。");
        files.checkInputs(Tool.COMPARATOR, inputs, claims);
        var cfg = JSON.readTree(config);
        require(CONFIG_KEYS.containsAll(cfg.properties().stream().map(Map.Entry::getKey).toList())
                && cfg.path("definition_names").isEmpty(), "比较配置仅允许定理目标、模块和公理清单，不能覆盖工具命令。");
        require(deps.path("packages").isEmpty()
                && MANIFEST_KEYS.containsAll(deps.properties().stream().map(Map.Entry::getKey).toList())
                && deps.path("packagesDir").asText(".lake/packages").equals(".lake/packages")
                && deps.path("lakeDir").asText(".lake").equals(".lake"),
                "当前本机重放仅支持无外部依赖、使用默认目录的本篇 Lake 清单。");
        // Older reviewed solutions may order their proofs differently. Bind each digest by target as before.
        var headers = matchingHeaders(challenge, solution, false);
        require(headers.keySet().equals(statements.keySet()), COVERAGE);
        require(headers.equals(statements), MISMATCH);
        var audit = new StringBuilder(new String(solution, UTF_8)).append('\n');
        for (var claim : inventory.claims()) audit.append("#print axioms ").append(claim.target()).append('\n');
        var bytes = new ByteArrayOutputStream();
        for (byte[] file : List.of(PROJECT.getBytes(UTF_8), manifest, challenge, solution, config,
                audit.toString().getBytes(UTF_8))) {
            bytes.writeBytes(Base64.getEncoder().encode(file));
            bytes.write('\n');
        }
        return new ProofSource(inputs, cfg, bytes.toByteArray());
    }

    private static byte[] required(ProofInputs files, String name) throws IOException {
        try {
            return files.read("lean/" + name);
        } catch (IOException missing) {
            throw new LocalProofVerifier.Diagnostic("请检查本篇 lean 目录下的 " + name + " 是否存在、可读且没有链接。");
        }
    }

    Inputs forTool(Tool tool) {
        return tool == Tool.COMPARATOR ? inputs : new Inputs(inputs.toolchain(), inputs.manifestSha256(),
                inputs.challengeModule(), inputs.challengeSha256(), inputs.solutionModule(), inputs.solutionSha256(), "");
    }

    static Map<String, String> challengeHeaders(byte[] challenge) throws IOException {
        require(challenge != null, TOO_LARGE);
        return headers(ProofPrelude.body(challenge), true);
    }

    static Map<String, String> matchingHeaders(byte[] challenge, byte[] solution, boolean sameOrder) throws IOException {
        require(challenge != null && solution != null, TOO_LARGE);
        // Only declaration parsing skips bundled definitions. Digests, audit and replay cover both full files.
        byte[] challengeBody = ProofPrelude.body(challenge);
        byte[] solutionBody = ProofPrelude.body(solution);
        require(Arrays.equals(challenge, 0, challenge.length - challengeBody.length,
                solution, 0, solution.length - solutionBody.length), UNSUPPORTED);
        var expected = headers(challengeBody, true);
        var actual = headers(solutionBody, false);
        require(expected.keySet().equals(actual.keySet()), COVERAGE);
        if (sameOrder) require(List.copyOf(expected.keySet()).equals(List.copyOf(actual.keySet())), MISMATCH);
        require(expected.equals(actual), MISMATCH);
        return expected;
    }

    private enum Part { DECLARATION, HEADER, BY, TACTIC, PROOF }

    // A type may contain named arguments, default values and dependent let/have bindings.
    // Keep those assignments in the signed header. Stop before inspecting any tactic text.
    private static final class Header {
        private static final String OPEN = "([{⟨⦃⟦";
        private static final String CLOSE = ")]}⟩⦄⟧";
        private static final Pattern TOKEN = Pattern.compile(
                "(?U)(?<![\\w'.])(?:let|have)I?(?![\\w'])|:=|[()\\[\\]{}⟨⟩⦃⦄⟦⟧]");
        private final StringBuilder stack = new StringBuilder();
        private int bindings;

        int separator(String line, int offset) throws IOException {
            var tokens = TOKEN.matcher(line).region(offset, line.length());
            while (tokens.find()) {
                char ch = line.charAt(tokens.start());
                int opening = OPEN.indexOf(ch);
                if (opening >= 0) {
                    stack.append(CLOSE.charAt(opening));
                } else if (CLOSE.indexOf(ch) >= 0) {
                    require(!stack.isEmpty() && stack.charAt(stack.length() - 1) == ch, UNSUPPORTED);
                    stack.setLength(stack.length() - 1);
                } else if (stack.isEmpty()) {
                    if (ch != ':') bindings++;
                    else if (bindings == 0) return tokens.start();
                    else bindings--;
                }
            }
            return -1;
        }
    }

    // Slice the original text so internal line breaks, indentation and spaces all count toward the digest.
    private static Map<String, String> headers(byte[] bytes, boolean challenge) throws IOException {
        String source = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var result = new LinkedHashMap<String, String>();
        Part part = Part.DECLARATION;
        var boundary = new Header();
        int start = -1;
        var lines = LINE.matcher(source);
        while (lines.find() && lines.start() < source.length()) {
            String raw = lines.group(1);
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("--")) continue;
            boolean indented = !raw.equals(raw.stripLeading());
            if (part == Part.TACTIC || (part == Part.PROOF && indented)) {
                require(indented, challenge ? UNSUPPORTED : MISSING_PROOF);
                require(challenge ? line.equals("sorry") : !COMMAND.matcher(line).find(), UNSUPPORTED);
                part = challenge ? Part.DECLARATION : Part.PROOF;
                continue;
            }
            String proof = line;
            if (part != Part.BY) {
                if (part == Part.HEADER) {
                    require(indented || line.startsWith(":="), UNSUPPORTED);
                } else {
                    if (result.isEmpty() && PREAMBLE.contains(line)) continue;
                    require(line.startsWith(THEOREM) || line.startsWith("public " + THEOREM), UNSUPPORTED);
                    start = lines.start() + raw.indexOf(THEOREM);
                }
                int separator = boundary.separator(raw, Math.max(0, start - lines.start()));
                if (separator < 0) {
                    part = Part.HEADER;
                    continue;
                }
                String header = source.substring(start, lines.start() + separator).stripTrailing();
                addHeader(result, header);
                proof = raw.substring(separator + 2).strip();
                if (proof.isEmpty()) {
                    part = Part.BY;
                    continue;
                }
            }
            if (proof.equals("by")) {
                part = Part.TACTIC;
            } else {
                require(challenge ? proof.equals("by sorry")
                        : proof.startsWith("by ") && !COMMAND.matcher(proof).find(), UNSUPPORTED);
                part = challenge ? Part.DECLARATION : Part.PROOF;
            }
        }
        if (!challenge) require(part != Part.TACTIC, MISSING_PROOF);
        require(!result.isEmpty() && (part == Part.DECLARATION || part == Part.PROOF), UNSUPPORTED);
        return Collections.unmodifiableMap(result);
    }

    private static void addHeader(Map<String, String> result, String header) throws IOException {
        require(header.length() > THEOREM.length(), MISMATCH);
        int limit = THEOREM.length() + MAX_TARGET;
        var name = TARGET.matcher(header).region(THEOREM.length(), Math.min(limit + 1, header.length()));
        require(name.lookingAt() && name.end() <= limit && name.end() < header.length()
                && " :({[\r\n".indexOf(header.charAt(name.end())) >= 0
                && header.indexOf(':', name.end()) >= 0 && !header.endsWith(":")
                && !COMMAND.matcher(header.substring(THEOREM.length())).find()
                && result.putIfAbsent(name.group(), sha256(header.getBytes(UTF_8))) == null, MISMATCH);
    }

    @Override public String toString() { return "Frozen local proof"; }
}
