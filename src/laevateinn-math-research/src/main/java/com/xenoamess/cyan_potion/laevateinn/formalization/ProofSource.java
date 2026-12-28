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
import java.util.HashMap;
import java.util.HashSet;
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
    private static final Pattern COMMAND = Pattern.compile(
            "(?U)\\b(?:axiom|sorry|admit|sorryAx|native_decide|run_tac|run_cmd|elab|macro|syntax|"
                    + "unsafe|implemented_by|initialize|builtin_initialize|set_option|def|example|import|"
                    + "partial|theorem|lemma|attribute|opaque|instance|structure|inductive)\\b|[#\"@\\x60]|/-|--");
    private static final String MISSING_PROOF = "Solution 中有定理只写了 by，请为每条声明补齐证明策略。";
    private static final String UNSUPPORTED = "请逐项提供同名、同一行声明头的独立 Challenge 和 Solution，"
            + "仅使用 Lean 核心库与普通 theorem 证明，不含额外命令或占位。";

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
        require(challenge.length <= 100 * 1024 && solution.length <= 1024 * 1024
                && manifest.length <= 65536 && config.length <= 65536, "本机重放输入超出单次核验上限。");
        var inputs = new Inputs(lock, sha256(manifest), "Challenge", sha256(challenge),
                "Solution", sha256(solution), sha256(config));
        Map<String, Claim> claims = new HashMap<>();
        Map<String, String> statements = new HashMap<>();
        for (var claim : inventory.claims()) {
            require(claim.target().length() <= 240 && TARGET.matcher(claim.target()).matches(), UNSUPPORTED);
            claims.put(claim.id(), claim);
            statements.put(claim.target(), claim.statementSha256());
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
        // Only declaration parsing skips the bundled definitions. Digests, audit and replay cover both full files.
        byte[] challengeBody = ProofPrelude.body(challenge);
        byte[] solutionBody = ProofPrelude.body(solution);
        require(Arrays.equals(challenge, 0, challenge.length - challengeBody.length,
                solution, 0, solution.length - solutionBody.length), UNSUPPORTED);
        checkDeclarations(challengeBody, statements, true);
        checkDeclarations(solutionBody, statements, false);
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

    // This narrow textual check binds the trusted statement digest. Only the Lean kernel can judge proofs.
    private static void checkDeclarations(byte[] bytes, Map<String, String> statements, boolean challenge)
            throws IOException {
        String source = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var seen = new HashSet<String>();
        boolean awaitingTactic = false;
        int count = 0;
        for (var lines = source.lines().iterator(); lines.hasNext();) {
            String raw = lines.next();
            require(++count <= (challenge ? 1000 : 10000), UNSUPPORTED);
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("--")) continue;
            if (seen.isEmpty() && Set.of("module", "import Init", "import Std", "public section",
                    "public import Init", "public import Std").contains(line)) continue;
            if (!challenge && !seen.isEmpty() && !raw.equals(raw.stripLeading())) {
                require(!COMMAND.matcher(line).find(), UNSUPPORTED);
                awaitingTactic = false;
                continue;
            }
            require(!awaitingTactic, MISSING_PROOF);
            if (line.startsWith("public theorem ")) line = line.substring(7);
            int separator = line.indexOf(":=");
            require(separator > 8, UNSUPPORTED);
            String header = line.substring(0, separator).stripTrailing();
            require(header.startsWith("theorem "), UNSUPPORTED);
            var name = TARGET.matcher(header.substring(8, Math.min(249, header.length())));
            require(name.lookingAt() && seen.add(name.group()) && name.end() + 8 < header.length()
                    && " :({[".indexOf(header.charAt(name.end() + 8)) >= 0 && !COMMAND.matcher(header.substring(8)).find()
                    && sha256(header.getBytes(UTF_8)).equals(statements.get(name.group())),
                    "定理与独立清单的目标、声明头或摘要不一致。");
            String proof = line.substring(separator + 2).strip();
            awaitingTactic = proof.equals("by");
            require(challenge ? proof.equals("by sorry")
                    : (awaitingTactic || proof.startsWith("by ")) && !COMMAND.matcher(proof).find(), UNSUPPORTED);
        }
        require(!awaitingTactic, MISSING_PROOF);
        require(seen.equals(statements.keySet()), "Challenge 和 Solution 必须逐条覆盖本版独立清单。");
    }

    @Override public String toString() { return "Frozen local proof"; }
}
