package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsLeanExporter;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsLakeComparator;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.require;

/** Fixed native commands for regenerated, restricted declarations and two freshly compiled exports. */
final class NativeLeanCommands {
    private static final String INVALID = "请核对原生工具链根目录、定理目标和允许的公理。";
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    // Match the declaration grammar enforced by NativeProofInputs through ProofDraft.
    private static final Set<String> RESERVED = Set.of("axiom", "sorry", "admit", "sorryAx", "native_decide",
            "run_tac", "run_cmd", "elab", "macro", "syntax", "unsafe", "implemented_by", "initialize",
            "builtin_initialize", "set_option", "def", "example", "import", "partial", "theorem", "lemma",
            "attribute", "opaque", "instance", "structure", "inductive", "by", "where", "do", "let",
            "module", "namespace", "section", "open", "end", "private", "public", "extern", "IO", "Lean", "System");

    // Keep the required kernel primitives and their order aligned with tools/probe_native_lean.py.
    private static final List<String> PRIMITIVES = List.of("Nat.add", "Nat.sub", "Nat.mul", "Nat.pow",
            "Nat.gcd", "Nat.div", "Nat.mod", "Nat.beq", "Nat.ble", "Nat.land", "Nat.lor", "Nat.xor",
            "Nat.shiftLeft", "Nat.shiftRight", "String.ofList", "Char.ofNat", "List", "eagerReduce",
            "Nat", "String", "String.mk", "Char", "optParam", "autoParam", "semiOutParam", "outParam",
            "Quot", "Quot.mk", "Quot.lift", "Quot.ind");
    private static final List<String> AXIOM_ORDER = List.of("propext", "Quot.sound", "Classical.choice");

    private NativeLeanCommands() {}

    /** output is a fixed stdout destination in the fresh workspace, or empty for captured diagnostics. */
    record Invocation(String name, List<String> argv, String output) {
        Invocation {
            argv = List.copyOf(argv);
        }

        @Override public String toString() { return "Native Lean[" + name + "]"; }
    }

    /** The caller verifies the installation and prepares a fresh workspace. No file access here. */
    static List<Invocation> plan(Path tools, List<String> targets, Set<String> axioms) throws IOException {
        require(tools != null && tools.getFileSystem() == FileSystems.getDefault() && tools.isAbsolute()
                && tools.getParent() != null && tools.equals(tools.normalize()) && !tools.toString().startsWith("\\\\"),
                INVALID);
        for (Path part : tools) {
            String segment = part.toString();
            require(segment.length() <= 255 && !segment.endsWith(".") && !segment.endsWith(" ")
                    && segment.codePoints().noneMatch(c -> Character.isISOControl(c)
                    || "\"<>:|?*;\\/".indexOf(c) >= 0), INVALID);
        }
        return steps(tools.resolve("bin"), File.separatorChar == '\\', symbols(targets, axioms));
    }

    // The trace stores executable names only and may be read back on another platform.
    static List<Invocation> recordedPlan(boolean windows, List<String> targets, Set<String> axioms) throws IOException {
        return steps(Path.of(""), windows, symbols(targets, axioms));
    }

    private static List<Invocation> steps(Path bin, boolean windows, List<String> symbols) throws IOException {
        String suffix = windows ? ".exe" : "";
        String lean = bin.resolve("lean" + suffix).toString();
        String lake = bin.resolve("lake" + suffix).toString();
        String exporter = bin.resolve("leanexport" + suffix).toString();
        String checker = bin.resolve("leanchecker" + suffix).toString();
        var steps = List.of(
                new Invocation("leanVersion", List.of(lean, "--version"), ""),
                new Invocation("lakeVersion", List.of(lake, "--version"), ""),
                new Invocation("solution", List.of(lean, "-o", "Solution.olean", "Solution.lean"), ""),
                new Invocation("challenge", List.of(lean, "-o", "Challenge.olean", "Challenge.lean"), ""),
                new Invocation("audit", List.of(lean, "Audit.lean"), ""),
                export(exporter, "Challenge", symbols),
                export(exporter, "Solution", symbols),
                new Invocation("replay", List.of(checker, "--silent", "--from-export", "Solution.ndjson"), ""),
                // Lake compares these two exports. It must never evaluate the paper's Lake project.
                new Invocation("compare", List.of(lake, "comparator", "--json",
                        "--challenge-from-export", "Challenge.ndjson", "--solution-from-export", "Solution.ndjson",
                        "--inadvisably-no-sandbox"), ""));
        return steps;
    }

    // The DLL entry points take symbol/target files, so even very large manifests need no argv expansion.
    static List<Invocation> isolatedPlan(List<String> targets, Set<String> axioms) throws IOException {
        symbols(targets, axioms);
        var plan = new ArrayList<>(steps(Path.of(""), true, List.of()));
        for (String name : List.of("Challenge", "Solution")) {
            plan.set(name.equals("Challenge") ? 5 : 6, new Invocation("export" + name,
                    WindowsLeanExporter.command(name), name + ".ndjson"));
        }
        plan.set(8, new Invocation("compare", WindowsLakeComparator.command(), ""));
        return List.copyOf(plan);
    }

    /** Import only the solution built in this run. The target names have already passed symbols(). */
    static byte[] moduleAudit(List<String> targets) {
        var audit = new StringBuilder("import Solution\n");
        for (String target : targets) audit.append("#print axioms ").append(target).append('\n');
        return audit.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    static boolean library(List<String> command) {
        return WindowsLakeComparator.command().equals(command);
    }

    static boolean reservedTarget(String target) {
        return PRIMITIVES.contains(target) || Formalization.AXIOMS.contains(target);
    }

    static List<String> symbols(List<String> targets, Set<String> axioms) throws IOException {
        require(targets != null && !targets.isEmpty() && axioms != null, INVALID);
        var seen = new HashSet<String>();
        var symbols = new ArrayList<>(PRIMITIVES);
        for (String target : targets) {
            require(target != null && target.length() <= 240 && !reservedTarget(target) && seen.add(target), INVALID);
            for (String part : target.split("\\.", -1)) {
                require(SEGMENT.matcher(part).matches() && !RESERVED.contains(part), INVALID);
            }
            symbols.add(target);
        }
        for (String axiom : axioms) require(axiom != null && Formalization.AXIOMS.contains(axiom), INVALID);
        for (String axiom : AXIOM_ORDER) if (axioms.contains(axiom)) symbols.add(axiom);
        return symbols;
    }

    private static Invocation export(String program, String module, List<String> symbols) {
        var argv = new ArrayList<>(List.of(program, module, "--"));
        argv.addAll(symbols);
        return new Invocation("export" + module, argv, module + ".ndjson");
    }
}
