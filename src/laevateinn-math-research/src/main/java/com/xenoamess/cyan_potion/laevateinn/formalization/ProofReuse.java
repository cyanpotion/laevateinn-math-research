package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Replay;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.Outcome;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.Runner;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;

/** Rebind a complete pair of trusted observations. A module export cannot certify a different subset. */
public final class ProofReuse {
    private ProofReuse() {}

    /** The caller has checked the previous profile pin, committed artifacts, review and manuscript dependencies. */
    public static Optional<Outcome> check(Path profile, Path root, Inventory current, AutomaticLeanTrial.Prepared prepared,
                                          byte[] priorInventory, byte[] priorReplay) throws IOException, InterruptedException {
        if (profile == null || !profile.isAbsolute() || !profile.equals(profile.normalize())) return Optional.empty();
        return check(profile, root, current, prepared, priorInventory, priorReplay, null);
    }

    static Optional<Outcome> check(Path profile, Path root, Inventory current, AutomaticLeanTrial.Prepared prepared,
                                   byte[] priorInventory, byte[] priorReplay, Runner fixture)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (prepared != null && !prepared.result().clean()) return Optional.empty();
        // Validate the actual diagnostics and both independent target lists, including the native journal.
        ProofExecution.evidence(priorInventory, priorReplay);
        var previous = JSON.readValue(priorInventory, Inventory.class);
        var document = JSON.readTree(priorReplay);
        var files = new ProofInputs(root);
        if (document.has("reusedFrom")) checkOrigin(files, previous, document);
        byte[] inventory = JSON.writeValueAsBytes(current);
        String origin = document.has("reusedFrom") ? document.path("reusedFrom").textValue() : sha256(priorReplay);
        var bound = bind(previous, document, current, sha256(inventory), origin);
        var source = ProofSource.freeze(files, current);
        var replay = JSON.treeToValue(bound, Replay.class);
        for (var run : replay.runs()) {
            if (!source.forTool(run.tool()).equals(run.inputs())) return Optional.empty();
        }
        if (!sameTools(profile, root, source, prepared, document, replay, fixture)) return Optional.empty();
        if (Thread.interrupted()) throw new InterruptedException();
        byte[] receipt = JSON.writeValueAsBytes(bound);
        var result = Formalization.verify(root, current.revision(), current.session(), inventory, receipt);
        return result.passed() ? Optional.of(new Outcome(result, inventory, receipt)) : Optional.empty();
    }

    private static boolean sameTools(Path profile, Path root, ProofSource source, AutomaticLeanTrial.Prepared prepared,
                                     JsonNode document, Replay replay, Runner fixture)
            throws IOException, InterruptedException {
        String lock = source.inputs().toolchain();
        var lean = replay.runs().getFirst();
        String host = File.separatorChar == '\\' ? "Windows" : "Linux";
        if (!host.equals(lean.host())) return false;
        boolean nativeRun = fixture == null && NativeProofReplay.selected(profile, root);
        if (nativeRun != document.has("nativeAudit")) return false;
        var start = prepared == null ? null : prepared.start;
        LocalProofVerifier.Versions measured;
        if (nativeRun) {
            Path installation = NativeProofReplay.locate(root, lock);
            var tools = NativeToolEvidence.capture(installation);
            if (!document.at("/nativeAudit/toolSha256").equals(JSON.valueToTree(tools.digests()))) return false;
            if (start != null) {
                if (!lean.isolated()) return false;
                measured = start.versions(root, installation, tools, source.inputs());
            } else if (lean.isolated()) {
                measured = WindowsProofReplay.versions(installation, lock);
            } else {
                measured = NativeLeanProcess.versions(installation, NativeProofInputs.freeze(source), lock);
            }
            if (!tools.equals(NativeToolEvidence.capture(installation))) return false;
        } else {
            if (start != null) return false;
            Runner runner = fixture == null ? ProofSandbox.open(root, lock, profile)::invoke : fixture;
            var compiler = runner.invoke(List.of("lean", "--version"), source.payload());
            var lake = runner.invoke(List.of("lake", "--version"), source.payload());
            measured = LocalProofVerifier.versions(compiler, lake, lock);
            // The release number alone can hide a different compiler build or platform.
            if (!lean.output().startsWith("lean --version\n" + compiler.output().strip()
                    + "\nlake --version\n" + lake.output().strip() + "\nlean Audit.lean\n")) return false;
        }
        return measured.lean().equals(lean.toolVersion()) && measured.lake().equals(lean.lakeVersion());
    }

    // Always link directly to the original execution. Never trust intermediate copies as a new observation.
    static void checkOrigin(ProofInputs files, Inventory current, JsonNode document) throws IOException {
        String origin = document.path("reusedFrom").textValue();
        var original = JSON.readTree(artifact(files, origin));
        if (original == null || original.has("reusedFrom")) throw new IOException();
        byte[] inventory = artifact(files, original.path("inventorySha256").textValue());
        var previous = JSON.readValue(inventory, Inventory.class);
        if (previous == null || !previous.revision().equals(original.path("revision").textValue())
                || !previous.session().equals(original.path("session").textValue())
                || !document.equals(bind(previous, original, current, document.path("inventorySha256").textValue(), origin)))
            throw new IOException();
    }

    private static byte[] artifact(ProofInputs files, String digest) throws IOException {
        if (digest == null || !digest.matches("[a-f0-9]{64}")) throw new IOException();
        var bytes = files.read("research/proofs/" + digest + ".json");
        if (!digest.equals(sha256(bytes))) throw new IOException();
        return bytes;
    }

    // Keep every observation, input, target name, statement digest and audit field intact.
    // Only the local inventory IDs and the receipt envelope belong to this new edition.
    private static ObjectNode bind(Inventory old, JsonNode document, Inventory current, String inventory, String origin)
            throws IOException {
        if (!old.complete() || !old.unresolved().isEmpty() || old.revision().equals(current.revision())
                || old.session().equals(current.session()) || old.claims().size() != current.claims().size()
                || !(document.deepCopy() instanceof ObjectNode copy) || !copy.path("runs").isArray()
                || copy.path("runs").size() != 2) throw new IOException();
        for (var run : copy.path("runs")) {
            var targets = run.path("targets");
            if (!targets.isArray() || targets.size() != current.claims().size()) throw new IOException();
            for (int i = 0; i < targets.size(); i++) {
                var before = old.claims().get(i);
                var after = current.claims().get(i);
                if (before == null || after == null || !before.exact() || !after.exact()
                        || !before.target().equals(after.target()) || !before.statementSha256().equals(after.statementSha256())
                        || !(targets.get(i) instanceof ObjectNode row) || !before.id().equals(row.path("id").textValue())
                        || !before.target().equals(row.path("target").textValue())
                        || !before.statementSha256().equals(row.path("statementSha256").textValue())) throw new IOException();
                row.put("id", after.id());
            }
        }
        return copy.put("revision", current.revision()).put("session", current.session())
                .put("inventorySha256", inventory).put("reusedFrom", origin);
    }
}
