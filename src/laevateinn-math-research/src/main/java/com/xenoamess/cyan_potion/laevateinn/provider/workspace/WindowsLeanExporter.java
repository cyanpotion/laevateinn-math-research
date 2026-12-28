package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Fixed 4.37.1 exporter. Only the symbol file grows with the inventory, never the process command line. */
public final class WindowsLeanExporter {
    private static final String INVALID = "无法核实原生导出的模块名或符号表。";
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*");

    // This minimal toolchain has Init but no Lean.olean. The declarations below bind the same
    // 4.37.1 native functions used by src/LeanExport.lean. Match the default Import and empty
    // Options layouts in stage0/stdlib/{LeanExport,Lean/Data/Options}.c. Only the empty map
    // constructor is used. withImportModules keeps loadExts disabled and frees the imported regions.
    private static final String DRIVER = """
            namespace Lean
            structure Import where
              module : Lean.Name
              importAll : Bool := false
              isExported : Bool := true
              isMeta : Bool := false
            opaque Environment : Type
            inductive NameMap where
              | inner (key : Lean.Name) (value : Nat) (left right : NameMap)
              | leaf
            structure Options where
              entries : NameMap := .leaf
              hasTrace : Bool := false
            def empty : Options := {}
            @[extern "l_Lean_withImportModules"]
            opaque withImportModules {α : Type} (imports : Array Import) (opts : Options)
                (act : Environment → IO α) (trust : UInt32) : IO α
            end Lean
            namespace LeanExport
            @[extern "l_LeanExport_dumpEnv"]
            opaque dumpEnv (env : Lean.Environment) (constants : Option (List Lean.Name)) (opts : List String) : IO Unit
            end LeanExport

            def main : IO Unit := do
              unless Lean.versionString == "4.37.1" do throw (IO.userError "Unexpected Lean version")
              let symbols := (← IO.FS.lines "Symbols.txt").toList.map fun s =>
                (s.splitOn ".").foldl Lean.Name.str Lean.Name.anonymous
              Lean.withImportModules #[{ module := Lean.Name.str .anonymous "%s" }] Lean.empty
                (fun env => LeanExport.dumpEnv env (some symbols) []) 0
            """;

    private WindowsLeanExporter() {}

    public static List<String> command(String module) {
        if (!"Challenge".equals(module) && !"Solution".equals(module)) throw new IllegalArgumentException(INVALID);
        return List.of("lean.exe", "--plugin=tools/bin/libLake_shared.dll=initialize_LeanExport_Basic",
                "--run", "Export" + module + ".lean");
    }

    public static byte[] symbols(List<String> symbols) throws IOException {
        if (symbols == null || symbols.isEmpty()) throw new IOException(INVALID);
        var text = new StringBuilder();
        var seen = new HashSet<String>();
        for (var name : symbols) {
            if (name == null || name.length() > 240 || !NAME.matcher(name).matches() || !seen.add(name))
                throw new IOException(INVALID);
            text.append(name).append('\n');
        }
        return text.toString().getBytes(UTF_8);
    }

    // No caller-provided bytes are ever interpolated into Lean code. Only the two module literals vary.
    static Map<String, byte[]> files(String module, byte[] input) throws IOException {
        if (input == null || input.length == 0 || !"Challenge".equals(module) && !"Solution".equals(module))
            throw new IOException(INVALID);
        var text = UTF_8.newDecoder().decode(ByteBuffer.wrap(input)).toString();
        var canonical = symbols(text.lines().toList());
        if (!Arrays.equals(input, canonical)) throw new IOException(INVALID);
        return Map.of(command(module).getLast(), DRIVER.formatted(module).getBytes(UTF_8),
                "Symbols.txt", canonical);
    }
}
