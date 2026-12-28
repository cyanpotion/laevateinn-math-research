package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Same statement and axiom calls as Lake 4.37.1's verifyMatch. Kernel replay is a separate mandatory step. */
public final class WindowsLakeComparator {
    private static final String INVALID = "无法核实本机 Lake 对全部定理和许可公理的比较。";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern NAME = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9']*(?:\\.[a-zA-Z_][a-zA-Z_0-9']*)*");
    private static final List<String> AXIOMS = List.of("propext", "Quot.sound", "Classical.choice");
    static final List<String> PRIMITIVES = List.of("Nat.add", "Nat.sub", "Nat.mul", "Nat.pow",
            "Nat.gcd", "Nat.div", "Nat.mod", "Nat.beq", "Nat.ble", "Nat.land", "Nat.lor", "Nat.xor",
            "Nat.shiftLeft", "Nat.shiftRight", "String.ofList", "Char.ofNat", "List", "eagerReduce",
            "Nat", "String", "String.mk", "Char", "optParam", "autoParam", "semiOutParam", "outParam",
            "Quot", "Quot.mk", "Quot.lift", "Quot.ind");

    private WindowsLakeComparator() {}

    public static List<String> command() {
        return List.of("lean.exe", "--plugin=tools/bin/libLake_shared.dll=initialize_Lake", "--run", "Driver.lean");
    }

    // No part of the paper, including declaration names, enters this source. Exports are parsed as data.
    // Upstream reference: leanprover/lean4 v4.37.1, src/lake/Lake/CLI/Check.lean, verifyMatch.
    private static final String DRIVER = """
            namespace LeanExport
            opaque ExportedEnv : Type
            @[extern "l_LeanExport_parseStream"]
            opaque parseStream (input : IO.FS.Stream) : IO ExportedEnv
            end LeanExport

            namespace Lake.Check
            @[extern "l_Lake_Check_compareAt"]
            opaque compareAt (challenge solution : LeanExport.ExportedEnv)
                (theorems definitions primitives : Array Lean.Name) : Except String Unit
            @[extern "l_Lake_Check_checkAxioms"]
            opaque checkAxioms (solution : LeanExport.ExportedEnv)
                (theorems definitions accepted : Array Lean.Name) : Except String Unit
            end Lake.Check

            def names (v : String) : Array Lean.Name :=
              if v.isEmpty then #[] else
                ((v.splitOn " ").map (fun s => (s.splitOn ".").foldl Lean.Name.str Lean.Name.anonymous)).toArray

            def main : IO Unit := do
              unless Lean.versionString == "4.37.1" do throw (IO.userError "Unexpected Lean version")
              let [digest, text] := (← IO.FS.readFile "Theorems.txt").splitOn "\\n"
                | throw (IO.userError "Invalid theorem list")
              let targets := names text
              if targets.isEmpty then throw (IO.userError "Empty theorem list")
              let axioms := names (← IO.FS.readFile "Axioms.txt")
              let primitives := names "%s"
              let challenge ← LeanExport.parseStream (.ofHandle (← IO.FS.Handle.mk "Challenge.ndjson" .read))
              let solution ← LeanExport.parseStream (.ofHandle (← IO.FS.Handle.mk "Solution.ndjson" .read))
              IO.ofExcept <| Lake.Check.compareAt challenge solution (targets ++ axioms) #[] primitives
              IO.ofExcept <| Lake.Check.checkAxioms solution targets #[] axioms
              IO.println s!"Lake.Check v4.37.1 compareAt=ok checkAxioms=ok theorems={targets.size} axioms={axioms.size} binds={digest}"
            """.formatted(String.join(" ", PRIMITIVES));

    private record Inputs(String theorems, String permitted, String digest) {
        @Override public String toString() { return "Lake comparison targets"; }
    }

    private static Inputs inputs(List<String> targets, Set<String> allowed) throws IOException {
        require(targets != null && !targets.isEmpty() && allowed != null);
        for (String axiom : allowed) require(axiom != null && AXIOMS.contains(axiom));
        var seen = new HashSet<String>();
        for (String target : targets) {
            require(target != null && target.length() <= 240 && NAME.matcher(target).matches()
                    && !PRIMITIVES.contains(target) && !AXIOMS.contains(target) && seen.add(target));
        }
        String names = String.join(" ", targets);
        String axioms = String.join(" ", AXIOMS.stream().filter(allowed::contains).toList());
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            sha.update(names.getBytes(UTF_8));
            sha.update((byte) '\n');
            return new Inputs(names, axioms, HexFormat.of().formatHex(sha.digest(axioms.getBytes(UTF_8))));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static Map<String, byte[]> files(byte[] config) throws IOException {
        require(config != null);
        JsonNode root;
        try {
            root = JSON.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(config)).toString());
        } catch (IOException malformed) {
            throw new IOException(INVALID);
        }
        require(root != null && root.isObject() && root.size() == (root.has("definition_names") ? 5 : 4)
                && "Challenge".equals(root.path("challenge_module").textValue())
                && "Solution".equals(root.path("solution_module").textValue())
                && (!root.has("definition_names")
                    || root.path("definition_names").isArray() && root.path("definition_names").isEmpty())
                && root.path("theorem_names").isArray() && root.path("permitted_axioms").isArray());
        var targets = new ArrayList<String>();
        for (var target : root.path("theorem_names")) targets.add(target.textValue());
        var allowed = new HashSet<String>();
        for (var axiom : root.path("permitted_axioms")) require(axiom.isTextual() && allowed.add(axiom.textValue()));
        Inputs data = inputs(targets, allowed);
        return Map.of("Driver.lean", DRIVER.getBytes(UTF_8),
                "Theorems.txt", (data.digest + "\n" + data.theorems).getBytes(UTF_8),
                "Axioms.txt", data.permitted.getBytes(UTF_8));
    }

    /** Bind replay to the exact target order and permitted set. Extra diagnostics never indicate success. */
    public static void verify(String output, List<String> targets, Set<String> axioms) throws IOException {
        Inputs data = inputs(targets, axioms);
        String expected = "Lake.Check v4.37.1 compareAt=ok checkAxioms=ok theorems=" + targets.size()
                + " axioms=" + axioms.size() + " binds=" + data.digest;
        require(expected.equals(output) || (expected + "\n").equals(output) || (expected + "\r\n").equals(output));
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException(INVALID);
    }
}
