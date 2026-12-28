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
            // Re-render the full prefix from the recovered declarations before comparing any file.
            var draft = recover(ProofPrelude.body(decodeSolution(source.payload())));
            var files = draft.files();
            var expected = new NativeProofInputs(files, draft.declarations().stream()
                    .map(ProofDraft.Declaration::target).toList());
            byte[] manifest = files.get("lean/lake-manifest.json");
            checkPayload(source.payload(), PROJECT.getBytes(UTF_8), manifest, expected.challenge,
                    expected.solution, expected.config, expected.audit);
            require(JSON.readTree(expected.config).equals(source.config()), INVALID);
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

    // The fourth record is the only one needed to recover the declarations.
    private static byte[] decodeSolution(byte[] payload) throws IOException {
        int record = 0, start = 0;
        for (int i = 0; i < payload.length; i++) {
            if (payload[i] != '\n') continue;
            require(i > start, INVALID);
            if (++record == 4) return Base64.getDecoder().decode(Arrays.copyOfRange(payload, start, i));
            start = i + 1;
        }
        throw new LocalProofVerifier.Diagnostic(INVALID);
    }

    // Compare every byte of the six canonical records, including Base64 padding, separators and final LF.
    private static void checkPayload(byte[] payload, byte[]... files) throws IOException {
        int offset = 0;
        for (byte[] file : files) {
            byte[] line = Base64.getEncoder().encode(file);
            require(line.length < payload.length - offset && payload[offset + line.length] == '\n'
                    && Arrays.equals(payload, offset, offset + line.length, line, 0, line.length), INVALID);
            offset += line.length + 1;
        }
        require(offset == payload.length, INVALID);
    }

    // Recover data fields only. Leave statement, name and tactic validation to the original grammar.
    private static ProofDraft recover(byte[] solution) throws IOException {
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(solution)).toString();
        require(text.endsWith("\n"), INVALID);
        var targets = new ArrayList<String>();
        var declarations = JSON.createArrayNode();
        String prefix = "theorem ", suffix = " := by";
        for (int i = 0; i < text.length();) {
            int end = text.indexOf('\n', i);
            String header = text.substring(i, end);
            i = end + 1;
            int space = header.indexOf(' ', prefix.length());
            int stop = header.length() - suffix.length();
            require(header.startsWith(prefix) && header.endsWith(suffix)
                    && space > prefix.length() && space + 1 < stop, INVALID);
            String target = header.substring(prefix.length(), space);
            String statement = header.substring(space + 1, stop);
            var proof = new StringBuilder();
            while (text.startsWith("  ", i)) {
                end = text.indexOf('\n', i);
                require(end > i + 2, INVALID);
                if (!proof.isEmpty()) proof.append('\n');
                proof.append(text, i + 2, end);
                i = end + 1;
            }
            targets.add(target);
            declarations.addObject().put("target", target).put("statement", statement).put("proof", proof.toString());
        }
        return ProofDraft.assemble(targets, declarations);
    }
}
