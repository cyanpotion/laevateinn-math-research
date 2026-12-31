package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Claim;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Replay;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class LocalProofVerifierTest {
    private static final String HEADER = "theorem Result.self (n : Nat) : n = n";
    private static final String CONFIG = """
            {"challenge_module":"Challenge","solution_module":"Solution","theorem_names":["Result.self"],
             "permitted_axioms":["propext","Classical.choice","Quot.sound"]}
            """;
    private static final String REPORT = """
            {"version":"0.2.0","sandboxed":true,"judgement":"accepted","report":{
             "resolve_dependencies":{"judgement":"success"},"check_axioms":{"judgement":"success"},
             "kernel_reports":{"Lean default":{"judgement":"success"}},%s}}
            """;
    private static final String LEAN = REPORT.formatted("\"build_report\":{\"judgement\":\"success\"}");
    private static final String COMPARATOR = REPORT.formatted("""
            "build_challenge":{"judgement":"success"},"build_solution":{"judgement":"success"},
            "export_challenge":{"judgement":"success"},"export_solution":{"judgement":"success"},
            "compare_statements":{"comparator":{"judgement":"success"}},"config":
            """ + CONFIG);
    private static final String AUDIT = "'Result.self' does not depend on any axioms";
    private static final String COMPILER = "Lean (version 4.29.0, x86_64-unknown-linux-gnu, Release)";
    private static final String LAKE = "Lake version 5.0.0-src+abc (Lean version 4.29.0)";
    private static final String HELP = "lake comparator [--config <FILE>] [--inadvisably-no-sandbox]\nrequires bwrap";
    private static final Map<String, String> OUTPUTS = Map.of("lean --version", COMPILER, "lake --version", LAKE,
            "lake help comparator", HELP + " [--json]",
            "lean Audit.lean", AUDIT, "lake check --json", LEAN, "lake comparator --json", COMPARATOR);

    @TempDir Path root;
    private Inventory inventory;

    @BeforeEach void freezeExample() throws IOException {
        LeanToolchains.lock(root, "4.29.0");
        String source = put("manuscript/main.tex", "Every natural number equals itself.");
        String claims = put("research/claims.json", """
                {"claims":[{"id":"A","target":"Result.self"}]}
                """);
        inventory = new Inventory("edition-1", "independent-session", claims, Map.of("main.tex", source),
                true, List.of(), List.of(new Claim("A", "Result.self", sha256(HEADER.getBytes(UTF_8)), true)));
        put("lean/Challenge.lean", HEADER + " := by sorry\n");
        put("lean/Solution.lean", HEADER + " := by\n  rfl\n");
        put("lean/lake-manifest.json", "{\"version\":\"1.2.0\",\"packages\":[]}");
        put("lean/comparator.json", CONFIG);
        put("lean/lakefile.lean", "this paper's build script must never run");
    }

    private String put(String relative, String value) throws IOException {
        Path path = root.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, value);
        return sha256(value.getBytes(UTF_8));
    }

    private static Observation ok(String value) {
        return new Observation(0, false, value);
    }

    private static String answer(List<String> command) {
        return java.util.Objects.requireNonNull(OUTPUTS.get(String.join(" ", command)));
    }

    private LocalProofVerifier.Outcome original() throws Exception {
        var original = LocalProofVerifier.verify(root, inventory, (args, _) -> ok(answer(args)));
        assertTrue(original.result().passed(), original.result()::report);
        for (byte[] record : List.of(original.inventoryBytes(), original.replayBytes())) {
            Files.write(Files.createDirectories(root.resolve("research/proofs"))
                    .resolve(sha256(record) + ".json"), record);
        }
        return original;
    }

    private Inventory revised() throws IOException {
        var source = put("manuscript/main.tex", "A revised title\nEvery natural number equals itself.");
        var registration = put("research/claims.json", """
                {"claims":[{"id":"V2C1","target":"Result.self"}]}
                """);
        var old = inventory.claims().getFirst();
        return new Inventory("edition-2", "second-session", registration, Map.of("main.tex", source), true, List.of(),
                List.of(new Claim("V2C1", old.target(), old.statementSha256(), true)));
    }

    @Test void newReceiptLinksTheOriginalAndOnlyRunsVersionProbes() throws Exception {
        var first = original();
        var second = revised();
        var calls = new ArrayList<String>();
        var result = ProofReuse.check(null, root, second, null, first.inventoryBytes(), first.replayBytes(),
                (args, _) -> {
                    calls.add(String.join(" ", args));
                    return ok(answer(args));
                }).orElseThrow();
        assertEquals(List.of("lean --version", "lake --version"), calls);
        assertTrue(result.result().reused());
        assertTrue(result.result().summary().contains("沿用"));
        assertEquals(java.util.Set.of("V2C1"), result.result().both());
        assertTrue(result.result().receipts().stream().allMatch(receipt -> second.session().equals(receipt.source())
                && second.revision().equals(receipt.revision())));
        var execution = JSON.readTree(ProofExecution.evidence(result.inventoryBytes(), result.replayBytes()));
        assertEquals(sha256(first.replayBytes()), execution.path("reusedFrom").textValue());
        assertEquals(JSON.readTree(first.replayBytes()).at("/runs/0/output"), execution.at("/runs/0/output"));

        var tampered = JSON.readTree(result.replayBytes());
        ((com.fasterxml.jackson.databind.node.ObjectNode) tampered.at("/runs/0")).put("isolated", false);
        assertFalse(Formalization.verify(root, second.revision(), second.session(), result.inventoryBytes(),
                JSON.writeValueAsBytes(tampered)).passed());
        Files.delete(root.resolve("research/proofs/" + sha256(first.inventoryBytes()) + ".json"));
        assertFalse(Formalization.verify(root, second.revision(), second.session(), result.inventoryBytes(),
                result.replayBytes()).passed());
    }

    @Test void changedVersionManifestConfigOrSolutionNeverBorrowsAnOldRun() throws Exception {
        var first = original();
        var second = revised();
        assertTrue(ProofReuse.check(null, root, second, null, first.inventoryBytes(), first.replayBytes(),
                (args, _) -> ok(answer(args).replace("5.0.0-src+abc", "5.0.0-src+def"))).isEmpty());
        assertTrue(ProofReuse.check(null, root, second, null, first.inventoryBytes(), first.replayBytes(),
                (args, _) -> ok(answer(args).replace("Release", "Other build"))).isEmpty());
        for (String name : List.of("Solution.lean", "Challenge.lean", "lake-manifest.json", "comparator.json")) {
            String path = "lean/" + name;
            String source = Files.readString(root.resolve(path));
            put(path, source + "\n");
            assertTrue(ProofReuse.check(null, root, second, null, first.inventoryBytes(), first.replayBytes(),
                    (_, _) -> fail("changed file must invalidate reuse before version probes")).isEmpty(), name);
            put(path, source);
        }
        assertTrue(ProofReuse.check(null, root, second, null, first.inventoryBytes(), first.replayBytes(),
                (args, _) -> {
                    if (args.getFirst().equals("lake")) put("lean/Solution.lean", HEADER + " := by sorry");
                    return ok(answer(args));
                }).isEmpty());
    }

    @Test void fullInventoryCanFreezeAndReadBothSyntheticReportsBeyondTwentyThousandClaims() throws Exception {
        var rows = JSON.createObjectNode();
        var registered = rows.putArray("claims");
        var claims = new ArrayList<Claim>();
        var challenge = new StringBuilder();
        var solution = new StringBuilder();
        var audit = new StringBuilder();
        for (int i = 1; i <= 20_001; i++) {
            String name = "Result.identity" + i;
            String header = HEADER.replace("Result.self", name);
            registered.addObject().put("id", "C" + i).put("target", name);
            claims.add(new Claim("C" + i, name, sha256(header.getBytes(UTF_8)), true));
            challenge.append(header).append(" := by sorry\n");
            solution.append(header).append(" := by\n  rfl\n");
            audit.append(AUDIT.replace("Result.self", name)).append('\n');
        }
        var targets = claims.stream().map(Claim::target).toList();
        String config = CONFIG.replace("[\"Result.self\"]", JSON.writeValueAsString(targets));
        put("lean/comparator.json", config);
        put("lean/Challenge.lean", challenge.toString());
        put("lean/Solution.lean", solution.toString());
        String registration = put("research/claims.json", rows.toString());
        var full = new Inventory(inventory.revision(), inventory.session(), registration, inventory.manuscriptSha256(),
                true, List.of(), claims);
        assertEquals(20_001, ProofDraft.validateTargets(targets).size());
        var outcome = LocalProofVerifier.verify(root, full, (command, _) -> ok(switch (String.join(" ", command)) {
            case "lean Audit.lean" -> audit.toString();
            case "lake comparator --json" -> COMPARATOR.replace(CONFIG, config);
            default -> answer(command);
        }));
        assertTrue(outcome.result().passed(), outcome.result()::summary);
        assertEquals(20_001, outcome.result().both().size());
        assertTrue(Formalization.verify(root, full.revision(), full.session(),
                outcome.inventoryBytes(), outcome.replayBytes()).passed());
    }

    @Test void realSubprocessPipesCarryOnlyFrozenInputsAndReplayBothLocalChecks() throws Exception {
        var seen = new ArrayList<String>();
        var outcome = LocalProofVerifier.verify(root, inventory, (command, bytes) -> {
            String key = String.join(" ", command);
            seen.add(key);
            var files = new String(bytes, UTF_8).lines()
                    .map(line -> new String(Base64.getDecoder().decode(line), UTF_8)).toList();
            assertEquals(6, files.size());
            assertTrue(files.getFirst().contains("defaultTargets = [\"Solution\"]"));
            assertEquals(Files.readString(root.resolve("lean/Solution.lean")), files.get(3));
            assertEquals(CONFIG, files.get(4));
            assertTrue(files.getLast().endsWith("#print axioms Result.self\n"));
            assertFalse(files.toString().contains("build script must never run"));
            return ProofSandbox.execute(probe(key), bytes, Duration.ofSeconds(15));
        });
        assertEquals(List.of("lean --version", "lake --version", "lake help comparator", "lean Audit.lean",
                "lake check --json", "lake comparator --json"), seen);
        assertTrue(outcome.result().passed(), outcome.result()::report);
        assertTrue(outcome.result().summary().contains("官方核验未执行"));
        assertEquals(2, outcome.result().receipts().size());
        assertTrue(Formalization.verify(root, inventory.revision(), inventory.session(),
                outcome.inventoryBytes(), outcome.replayBytes()).passed());
        var replay = JSON.readValue(outcome.replayBytes(), Replay.class);
        assertEquals(2, replay.runs().size());
        assertEquals(sha256(outcome.inventoryBytes()), replay.inventorySha256());
        assertFalse(Files.exists(root.resolve("lean/.lake")));
    }

    @Test void structuredAndLegacyLakeProtocolsRequireTheirOwnCompleteTrace() throws Exception {
        var structured = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> ok(answer(argv)
                .replace("0.2.0", "0.1.0")
                .replace("{\"comparator\":{\"judgement\":\"success\"}}", "{\"judgement\":\"success\"}")));
        assertTrue(structured.result().passed(), structured.result()::report);
        String kernel = "Running Lean default kernel on solution\nLean default kernel accepts the solution\n";
        String trace = "Resolving dependencies\nBuilding Challenge\nExporting #[True, Result.self] from Challenge\n"
                + "Building Solution\nExporting #[True, Result.self] from Solution\n" + kernel + "Your solution is okay!";
        for (String names : List.of("[]", "[\"Result.self\",\"Result.self\"]")) {
            var config = JSON.readTree(CONFIG.replace("[\"Result.self\"]", names));
            var report = JSON.readTree(COMPARATOR.replace("[\"Result.self\"]", names));
            assertFalse(LocalProofVerifier.accepted(report, Formalization.Tool.COMPARATOR, config));
            assertFalse(LocalProofVerifier.acceptedProgress(trace, Formalization.Tool.COMPARATOR, config));
        }
        for (String comparison : List.of(trace, trace.replace("Result.self", "Another.target"),
                trace.replace("Result.self] from Challenge", "Result.self, Result.self] from Challenge"),
                trace.replace("Result.self] from Solution", "Result.self from Solution"),
                trace.replace("Building Solution", "Building Solution\nExporting #[Other] from Challenge"),
                trace.replace(kernel, "Exporting #[Other] from Solution\n" + kernel),
                trace.replace("Building Solution", "Skipped"), trace.replace(kernel, ""), "Your solution is okay!")) {
            var legacy = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> ok(switch (String.join(" ", argv)) {
                case "lake help comparator" -> HELP;
                case "lake check" -> "Resolving dependencies\nBuilding and exporting\n" + kernel + "Uses no axioms";
                case "lake comparator" -> comparison;
                default -> answer(argv);
            }));
            assertEquals(trace.equals(comparison), legacy.result().passed(), legacy.result()::report);
        }
    }

    @Test void completeReportsWithoutSandboxStillEarnLocalReceipts() throws Exception {
        var outcome = LocalProofVerifier.verify(root, inventory, (command, bytes) -> ok(answer(command)
                .replace("\"sandboxed\":true", "\"sandboxed\":false")
                .replace(HELP, "lake comparator [--config <FILE>]")));
        assertTrue(outcome.result().passed(), outcome.result()::report);
        assertEquals(Formalization.Isolation.NO, outcome.result().isolation());
        assertTrue(outcome.result().summary().contains("未隔离"));
        assertEquals(2, outcome.result().receipts().size());
        assertTrue(JSON.readValue(outcome.replayBytes(), Replay.class).runs().stream().noneMatch(Formalization.Run::isolated));
        assertTrue(Formalization.verify(root, inventory.revision(), inventory.session(),
                outcome.inventoryBytes(), outcome.replayBytes()).passed());
    }

    @Test void aSuccessWordExitOrIncompleteComparisonCannotAdvance() throws Exception {
        var bad = List.of(ok("Your solution is okay!"), ok(COMPARATOR.replace("\"sandboxed\":true", "\"sandboxed\":1")),
                ok(COMPARATOR.replace("Result.self", "Other.theorem")),
                ok(COMPARATOR.replace("success", "skipped")),
                ok(COMPARATOR.replace("0.2.0", "future-format")),
                ok(COMPARATOR.replace("\"challenge_module\":", "\"external_kernels\":\"hidden\",\"challenge_module\":")),
                ok(COMPARATOR.replace("comparator", "different")),
                ok(COMPARATOR.replace("Lean default", "unknown")),
                ok(COMPARATOR + "{}"), new Observation(7, false, COMPARATOR), new Observation(-1, true, COMPARATOR));
        for (var result : bad) {
            var attempt = LocalProofVerifier.verify(root, inventory, (command, bytes) ->
                    command.get(1).equals("comparator") ? result : ok(answer(command)));
            assertFalse(attempt.result().passed());
            assertTrue(attempt.result().lean().contains("A"));
            assertTrue(attempt.result().both().isEmpty());
            assertTrue(attempt.result().receipts().stream().noneMatch(r -> r.check() == StepReport.Check.LOCAL_PROOFS));
        }
    }

    @Test void malformedOrUnpinnedToolsAndFailedAxiomAuditsDoNotRunLakeChecks() throws Exception {
        for (var bad : Map.of("lean --version", COMPILER.replace("4.29.0", "4.29.0-rc1"),
                "lake --version", LAKE + "\n" + LAKE, "lean Audit.lean", "'Result.self' depends on axioms: [sorryAx]").entrySet()) {
            var attempt = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> {
                assertFalse(argv.contains("--json"));
                return ok(String.join(" ", argv).equals(bad.getKey()) ? bad.getValue() : answer(argv));
            });
            assertFalse(attempt.result().passed());
            assertTrue(attempt.result().lean().isEmpty());
        }
        var hidden = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> {
            throw new IOException("Secret token and private path。");
        });
        assertFalse(hidden.result().report().contains("Secret"));
        assertFalse(hidden.result().passed());
    }

    @Test void untrustedCommandsOrMismatchedStatementsAreRejectedBeforeProcessCreation() throws Exception {
        for (var bad : Map.of("lean/comparator.json", CONFIG.replace("{", "{\"external_kernels\":{\"x\":[\"tool\"]},"),
                "lean/Solution.lean", HEADER + " := by sorry",
                "lean/Challenge.lean", "theorem Result.self : True := by sorry",
                "lean/lake-manifest.json", "{\"version\":\"1.2.0\",\"packages\":[{\"name\":\"remote\"}]}",
                "manuscript/main.tex", "Another theorem").entrySet()) {
            String original = Files.readString(root.resolve(bad.getKey()));
            put(bad.getKey(), bad.getValue());
            var outcome = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> fail("unexpected invocation"));
            assertFalse(outcome.result().passed());
            put(bad.getKey(), original);
        }
    }

    @Test void incompatibleSchemaNeverStartsAProcessAndLegacyVersionBytesReachTheSandboxUnchanged() throws Exception {
        for (String invalid : List.of("{\"packages\":[]}", "{\"version\":\"2.0.0\",\"packages\":[]}",
                "{\"schemaVersion\":4,\"packages\":[]}", "{\"version\":null,\"packages\":[]}")) {
            put("lean/lake-manifest.json", invalid);
            var outcome = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> fail("unexpected invocation"));
            assertTrue(outcome.result().report().contains("格式版本"));
            assertTrue(JSON.readValue(outcome.replayBytes(), Replay.class).runs().isEmpty());
            assertFalse(outcome.result().passed());
        }
        String legacy = "{\"schemaVersion\":6, \"packages\":[]}\n";
        put("lean/lake-manifest.json", legacy);
        var outcome = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> {
            String encoded = new String(bytes, UTF_8).lines().skip(1).findFirst().orElseThrow();
            assertArrayEquals(legacy.getBytes(UTF_8), Base64.getDecoder().decode(encoded));
            return ok(answer(argv));
        });
        assertTrue(outcome.result().passed(), outcome.result()::report);
        for (var run : JSON.readValue(outcome.replayBytes(), Replay.class).runs()) {
            assertEquals(sha256(legacy.getBytes(UTF_8)), run.inputs().manifestSha256());
        }
    }

    @Test void replacementDuringTheRunInvalidatesTheFrozenReceipt() throws Exception {
        var outcome = LocalProofVerifier.verify(root, inventory, (argv, bytes) -> {
            if (argv.get(1).equals("comparator")) put("lean/Solution.lean", HEADER + " := by sorry");
            return ok(answer(argv));
        });
        assertFalse(outcome.result().passed());
        assertTrue(outcome.result().both().isEmpty());
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeWindowsWillNotStartAnUnselectedLinuxEnvironment() throws Exception {
        String previous = System.clearProperty("laevateinn.proof.wsl");
        String previousTools = System.clearProperty("laevateinn.proof.toolchain");
        try {
            assertThrows(LocalProofVerifier.Diagnostic.class, () -> ProofSandbox.open(root, "4.29.0"));
        } finally {
            if (previous != null) System.setProperty("laevateinn.proof.wsl", previous);
            if (previousTools != null) System.setProperty("laevateinn.proof.toolchain", previousTools);
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void selectsNativeWithoutWslAndNeverOverridesAnExplicitSetting() throws Exception {
        var nativeRoot = NativeProofReplay.ROOT;
        var props = List.of(nativeRoot, "laevateinn.proof.wsl", "laevateinn.proof.toolchain");
        var original = props.stream().map(System::clearProperty).toList();
        try {
            assertTrue(NativeProofReplay.selected(null, root));
            System.setProperty("laevateinn.proof.wsl", "Selected");
            assertFalse(NativeProofReplay.selected(null, root));
            System.setProperty("laevateinn.proof.toolchain", "/opt/lean");
            assertFalse(NativeProofReplay.selected(null, root));
            System.setProperty(nativeRoot, root.toString());
            assertThrows(LocalProofVerifier.Diagnostic.class, () -> NativeProofReplay.selected(null, root));
        } finally {
            for (int i = 0; i < props.size(); i++) {
                if (original.get(i) == null) System.clearProperty(props.get(i));
                else System.setProperty(props.get(i), original.get(i));
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeKernelRejectsAnInvalidProofEvenWithMatchingHeaders(@TempDir Path paper) throws Exception {
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        LeanToolchains.lock(paper, version);
        var declarations = JSON.createArrayNode();
        declarations.addObject().put("target", "trial").put("statement", ": (2 : Nat) + 2 = 5").put("proof", "rfl");
        var draft = ProofDraft.assemble(List.of("trial"), declarations);
        for (var file : draft.files().entrySet()) Files.write(paper.resolve(file.getKey()), file.getValue());
        byte[] tex = "Two plus two equals five.".getBytes(UTF_8);
        byte[] claims = "{\"claims\":[{\"id\":\"A\",\"target\":\"trial\"}]}".getBytes(UTF_8);
        Files.write(Files.createDirectories(paper.resolve("manuscript")).resolve("main.tex"), tex);
        Files.write(Files.createDirectories(paper.resolve("research")).resolve("claims.json"), claims);
        var claim = new Claim("A", "trial", sha256("theorem trial : (2 : Nat) + 2 = 5".getBytes(UTF_8)), true);
        var reviewed = new Inventory("bad", "test", sha256(claims), Map.of("main.tex", sha256(tex)),
                true, List.of(), List.of(claim));
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verify(paper, reviewed);
            assertTrue(outcome.result().inventoryVerified());
            assertFalse(outcome.result().passed());
            assertEquals(List.of(StepReport.Check.INVENTORY),
                    outcome.result().receipts().stream().map(StepReport.Receipt::check).toList());
            assertTrue(outcome.result().report().contains("（solution）"), outcome.result()::report);
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void hungOrOversizedSubprocessCannotReportSuccess() {
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            var stopped = ProofSandbox.execute(probe("hang"), new byte[1024 * 1024], Duration.ofMillis(250));
            assertTrue(stopped.timedOut());
            assertFalse(stopped.ok());
            assertThrows(IOException.class, () -> ProofSandbox.execute(probe("oversize"), new byte[0],
                    Duration.ofSeconds(12)));
        });
    }

    private static List<String> probe(String command) {
        var launcher = Path.of(System.getProperty("java.home"), "bin", java.io.File.separatorChar == '\\' ? "java.exe" : "java");
        var classes = Path.of(java.net.URI.create(Probe.class.getProtectionDomain().getCodeSource().getLocation().toString()));
        return List.of(launcher.toString(), "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "-Duser.home=" + System.getProperty("java.io.tmpdir"), "-cp", classes.toString(),
                Probe.class.getName(), command, Base64.getEncoder().encodeToString(
                        OUTPUTS.getOrDefault(command, "").getBytes(UTF_8)));
    }

    /** Process fixture only. Returns deterministic synthetic observations and never parses or executes paper code. */
    public static final class Probe {
        public static void main(String[] args) throws Exception {
            if (args[0].equals("hang")) Thread.sleep(60000);
            if (args[0].equals("oversize")) {
                System.out.write(new byte[600000]);
                return;
            }
            if (System.in.readAllBytes().length == 0) throw new IOException("empty payload");
            System.out.write(Base64.getDecoder().decode(args[1]));
        }
    }
}
