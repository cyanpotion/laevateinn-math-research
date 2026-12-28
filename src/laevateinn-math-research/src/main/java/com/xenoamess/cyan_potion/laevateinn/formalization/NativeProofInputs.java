package com.xenoamess.cyan_potion.laevateinn.formalization;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Data-only preflight. A canonical draft is neither a checked proof nor an isolated replay. */
final class NativeProofInputs {
    private static final String INVALID = "原生检查仅接受本版受限声明生成的完整题面、解答、配置与公理检查。请重新核对证明草案。";
    // Pin the first record of ProofSource's six-line protocol. It is never exposed as a build file.
    private static final String PROJECT = """
            name = "LocalReplay"
            defaultTargets = ["Solution"]
            [[lean_lib]]
            name = "Challenge"
            [[lean_lib]]
            name = "Solution"
            """;
    private static final int MAX_SOLUTION = 1024 * 1024;
    private static final int MAX_TARGETS = 1000;
    private static final int MAX_AUDIT = MAX_SOLUTION + 1 + MAX_TARGETS * ("#print axioms ".length() + 240 + 1);

    private final byte[] challenge;
    private final byte[] solution;
    private final byte[] audit;
    private final byte[] config;
    private final List<String> targets;

    // Only freshly rendered bytes enter the object. No reference to the supplied payload survives.
    private NativeProofInputs(Map<String, byte[]> files, List<String> targets) {
        this.challenge = files.get("lean/Challenge.lean");
        this.solution = files.get("lean/Solution.lean");
        this.config = files.get("lean/comparator.json");
        this.targets = List.copyOf(targets);
        var text = new StringBuilder(new String(solution, UTF_8)).append('\n');
        for (String target : targets) text.append("#print axioms ").append(target).append('\n');
        this.audit = text.toString().getBytes(UTF_8);
    }

    byte[] challenge() { return challenge.clone(); }
    byte[] solution() { return solution.clone(); }
    byte[] audit() { return audit.clone(); }
    byte[] config() { return config.clone(); }
    List<String> targets() { return targets; }
    Set<String> axioms() { return Formalization.AXIOMS; }

    static NativeProofInputs freeze(ProofSource source) throws IOException {
        require(source != null && source.inputs() != null && source.payload() != null, INVALID);
        try {
            byte[][] parts = unpack(source.payload());
            // Re-render the full prefix from the recovered declarations before comparing any file.
            var draft = recover(ProofPrelude.body(parts[3]));
            var files = draft.files();
            var expected = new NativeProofInputs(files, draft.declarations().stream()
                    .map(ProofDraft.Declaration::target).toList());
            byte[] manifest = files.get("lean/lake-manifest.json");
            require(Arrays.equals(parts[0], PROJECT.getBytes(UTF_8))
                    && Arrays.equals(parts[1], manifest)
                    && Arrays.equals(parts[2], expected.challenge)
                    && Arrays.equals(parts[3], expected.solution)
                    && Arrays.equals(parts[4], expected.config)
                    && Arrays.equals(parts[5], expected.audit)
                    && JSON.readTree(expected.config).equals(source.config()), INVALID);
            var inputs = source.inputs();
            require("Challenge".equals(inputs.challengeModule()) && "Solution".equals(inputs.solutionModule())
                    && sha256(manifest).equals(inputs.manifestSha256())
                    && sha256(expected.challenge).equals(inputs.challengeSha256())
                    && sha256(expected.solution).equals(inputs.solutionSha256())
                    && sha256(expected.config).equals(inputs.configSha256()), INVALID);
            return expected;
        } catch (IOException | IllegalArgumentException invalid) {
            // Never include any paper text, JSON or untrusted decoder diagnostics in the result.
            throw new LocalProofVerifier.Diagnostic(INVALID);
        }
    }

    private static byte[][] unpack(byte[] payload) throws IOException {
        require(payload.length <= 4 * 1024 * 1024, INVALID);
        String[] lines = new String(payload, US_ASCII).split("\n", 8);
        require(lines.length == 7 && lines[6].isEmpty(), INVALID);
        int[] limits = {PROJECT.length(), 65536, 100 * 1024, MAX_SOLUTION, 65536, MAX_AUDIT};
        var parts = new byte[limits.length][];
        for (int i = 0; i < parts.length; i++) {
            require(!lines[i].isEmpty() && lines[i].length() <= 4 * ((limits[i] + 2) / 3), INVALID);
            parts[i] = Base64.getDecoder().decode(lines[i]);
            require(parts[i].length <= limits[i] && Base64.getEncoder().encodeToString(parts[i]).equals(lines[i]), INVALID);
        }
        return parts;
    }

    // Recover data fields only. Leave statement, name and tactic validation to the original grammar.
    private static ProofDraft recover(byte[] solution) throws IOException {
        String[] lines = UTF_8.newDecoder().decode(ByteBuffer.wrap(solution)).toString().split("\n", 10002);
        int end = lines.length - 1;
        require(end > 0 && end <= 10000 && lines[end].isEmpty(), INVALID);
        var targets = new ArrayList<String>();
        var declarations = JSON.createArrayNode();
        String prefix = "theorem ", suffix = " := by";
        for (int i = 0; i < end;) {
            String header = lines[i++];
            int space = header.indexOf(' ', prefix.length());
            int stop = header.length() - suffix.length();
            require(targets.size() < MAX_TARGETS && header.startsWith(prefix) && header.endsWith(suffix)
                    && space > prefix.length() && space + 1 < stop, INVALID);
            String target = header.substring(prefix.length(), space);
            String statement = header.substring(space + 1, stop);
            var proof = new StringBuilder();
            while (i < end && lines[i].startsWith("  ")) {
                require(lines[i].length() > 2, INVALID);
                if (!proof.isEmpty()) proof.append('\n');
                proof.append(lines[i], 2, lines[i].length());
                i++;
            }
            targets.add(target);
            declarations.addObject().put("target", target).put("statement", statement).put("proof", proof.toString());
        }
        return ProofDraft.assemble(targets, declarations);
    }
}
