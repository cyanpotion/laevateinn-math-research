package com.xenoamess.cyan_potion.laevateinn.lean;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Passive inventory only. No proof, dependency, version, or isolation checks are marked passed
 * until a separately approved replay has actually run.
 */
public record LeanEnvironment(String requestedVersion, Optional<Path> lean, Optional<Path> lake,
                              Optional<Path> leanExport, boolean manifestPresent,
                              Optional<String> mathlibToolchain, Sandbox sandbox) {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final int MANIFEST_LIMIT = 1024 * 1024;

    /** Passive isolation inventory. The actual replay records whether it used isolation. */
    public enum Sandbox {
        NATIVE_UNSUPPORTED, BUBBLEWRAP_MISSING, SELF_TEST_REQUIRED;

        /** File discovery does not verify the toolchain or issue a replay receipt. */
        public String description() {
            return switch (this) {
                case NATIVE_UNSUPPORTED -> "Windows 可原生检查受限草案，也可选用 WSL 2 隔离";
                case BUBBLEWRAP_MISSING -> "未发现 bubblewrap，可用可信工具链原生检查受限草案";
                case SELF_TEST_REQUIRED -> "已发现 bubblewrap，仍需自检隔离能力";
            };
        }
    }

    private static String requestedVersion(Path paperRoot, LeanToolchains.Selection choice) throws IOException {
        var pin = LeanToolchains.readLock(paperRoot);
        String version = LeanToolchains.resolve(choice, LeanToolchains.offline()).or(() -> pin)
                .orElseThrow(() -> new IllegalArgumentException("请先确定 Lean 版本"));
        if (pin.isPresent() && !version.equals(pin.get())) {
            throw new IOException("所选版本与论文锁定的 " + pin.get() + " 不一致");
        }
        return version;
    }

    /** Inspect paper-local dependency metadata only. Windows host tools do not describe a WSL runtime. */
    public static Optional<String> workspaceMathlib(Path paperRoot, LeanToolchains.Selection choice) throws IOException {
        String version = requestedVersion(paperRoot, choice);
        return dependencies(paperRoot.toAbsolutePath().normalize().resolve("lean"), version).mathlib();
    }

    /** Inspect the selected installation without changing the paper's lock or calling Elan. */
    public static LeanEnvironment inspect(Path paperRoot, LeanToolchains.Selection choice) throws IOException {
        String version = requestedVersion(paperRoot, choice);
        String tag = LeanToolchains.choose(version).version();
        Optional<Path> root = choice.localRoot().isEmpty()
                ? LeanToolchains.installed().stream()
                    .filter(entry -> tag.equals(entry.version()))
                    .map(entry -> Path.of(entry.localRoot())).findFirst()
                : Optional.of(Path.of(choice.localRoot()));
        if (root.isPresent()) checkInstallation(root.get(), version);
        Path project = paperRoot.toAbsolutePath().normalize().resolve("lean");
        var dependencies = dependencies(project, version);
        return new LeanEnvironment(version, root.flatMap(r -> binary(r, "lean")),
                root.flatMap(r -> binary(r, "lake")), root.flatMap(r -> binary(r, "leanexport")),
                dependencies.manifest(), dependencies.mathlib(), sandbox(System.getProperty("os.name"), System.getenv("PATH"),
                        System.getenv("COMPARATOR_BWRAP")));
    }

    // These are negative checks only. Even a matching installation name cannot attest its binaries.
    private static void checkInstallation(Path root, String version) throws IOException {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return;
        String name = root.getFileName() == null ? "" : root.getFileName().toString();
        String prefix = "leanprover--lean4---";
        // A different casing of the same Windows directory must not hide an RC or nightly.
        if (name.regionMatches(true, 0, prefix, 0, prefix.length())) {
            requireVersion("Elan 安装目录", name.substring(prefix.length()), version);
        }
        if (root.getParent() != null) {
            var declared = LeanToolchains.readPin(root);
            if (declared.isPresent()) requireVersion("本机工具链", declared.get(), version);
        }
    }

    /**
     * Compare exact compiler tags observed by a separately authorized self-test. The second value
     * identifies the compiler used by Lake, not Lake's own version. This does not issue a receipt.
     */
    public void checkCompilerVersions(String actualLean, String leanUsedByLake) throws IOException {
        requireVersion("Lean", actualLean, requestedVersion);
        requireVersion("Lake 使用的 Lean", leanUsedByLake, requestedVersion);
        if (dependencyConflict()) throw new IOException(conflictAction());
    }

    private static void requireVersion(String tool, String actual, String requested) throws IOException {
        try {
            var version = LeanToolchains.resolve(LeanToolchains.choose(actual), LeanToolchains.offline());
            if (version.isPresent() && version.get().equals(requested)) return;
        } catch (IllegalArgumentException ignored) {
            // Do not echo arbitrary local command output in the environment report.
        }
        throw new IOException(tool + " 版本不符或无法核实，请选择 " + requested + " 对应的本机工具链并重新自检");
    }

    private record Dependencies(boolean manifest, Optional<String> mathlib) { }

    private static Dependencies dependencies(Path project, String requested) {
        Path manifest = project.resolve("lake-manifest.json");
        if (Files.notExists(manifest, NOFOLLOW_LINKS)) {
            return new Dependencies(false, mathlibPin(project, ".lake/packages/mathlib")
                    .filter(pin -> !pin.equals(requested)));
        }
        try {
            var tree = JSON.readTree(RecoveryFiles.read(manifest, MANIFEST_LIMIT));
            if (tree.has("packagesDir") && !tree.path("packagesDir").isTextual()) {
                return new Dependencies(false, Optional.empty());
            }
            String dir = tree.path("packagesDir").asText(".lake/packages");
            String location = dir + "/mathlib";
            var packages = tree.path("packages");
            boolean found = false;
            for (var entry : packages) {
                if (!"mathlib".equals(entry.path("name").textValue())) continue;
                if (found) return new Dependencies(false, Optional.empty());
                found = true;
                switch (entry.path("type").asText()) {
                    case "path" -> location = entry.path("dir").textValue();
                    case "git" -> { }
                    default -> { return new Dependencies(false, Optional.empty()); }
                }
            }
            // An undeclared checkout can warn about a mismatch, but cannot confirm the active pin.
            var pin = mathlibPin(project, location);
            if (!found || !packages.isArray()) pin = pin.filter(tag -> !tag.equals(requested));
            return new Dependencies(packages.isArray(), pin);
        } catch (IOException ignored) {
            return new Dependencies(false, Optional.empty());
        }
    }

    // Never inspect external paths from a manuscript or let stale .lake files mask a custom path.
    private static Optional<String> mathlibPin(Path project, String location) {
        if (location == null || location.isBlank() || location.contains(":")) {
            return Optional.empty();
        }
        try {
            Path relative = Path.of(location.replace('\\', '/'));
            if (relative.getRoot() != null) return Optional.empty();
            Path dir = project;
            for (var part : relative) {
                if (part.toString().equals("..")) return Optional.empty();
                if (part.toString().equals(".")) continue;
                dir = dir.resolve(part);
                if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !dir.toRealPath().equals(dir)) return Optional.empty();
            }
            return dir.equals(project) ? Optional.empty() : LeanToolchains.readPin(dir);
        } catch (IOException | InvalidPathException ignored) {
            return Optional.empty();
        }
    }

    static Optional<Path> binary(Path root, String name) {
        Path path = root.resolve("bin").resolve(File.separatorChar == '\\' ? name + ".exe" : name);
        return executable(path) ? Optional.of(path) : Optional.empty();
    }

    private static boolean executable(Path path) {
        return Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.isExecutable(path);
    }

    static Sandbox sandbox(String os, String path, String override) {
        if (!"Linux".equalsIgnoreCase(os)) {
            return Sandbox.NATIVE_UNSUPPORTED;
        }
        try {
            Path helper = Path.of(override == null ? "bwrap" : override);
            if (helper.isAbsolute()) {
                return executable(helper) ? Sandbox.SELF_TEST_REQUIRED : Sandbox.BUBBLEWRAP_MISSING;
            }
            if (helper.getNameCount() == 1 && path != null) {
                for (String directory : path.split(File.pathSeparator)) {
                    Path dir = Path.of(directory);
                    if (dir.isAbsolute() && executable(dir.resolve(helper))) {
                        return Sandbox.SELF_TEST_REQUIRED;
                    }
                }
            }
        } catch (InvalidPathException ignored) {
            // An invalid helper path cannot establish local isolation.
        }
        return Sandbox.BUBBLEWRAP_MISSING;
    }

    /** True for an exact Mathlib pin differing from the requested compiler. Never auto-downgrade. */
    public boolean dependencyConflict() {
        return mathlibToolchain.isPresent() && !mathlibToolchain.get().equals(requestedVersion);
    }

    private String conflictAction() {
        return "Mathlib 版本冲突，要求 " + mathlibToolchain.orElseThrow() + "，本篇选择 " + requestedVersion
                + "。请核对兼容依赖，或在副本中改选版本并重放。也可等待兼容版本";
    }

    /** Short status for the environment pane. Discovery never grants a replay receipt. */
    public String description() {
        var notes = new ArrayList<String>();
        notes.add(lean.isPresent() ? "发现 Lean，版本待核实" : "未找到所选 Lean");
        notes.add(lake.isPresent() ? "发现 Lake，构建待自检" : "缺少 Lake");
        if (!manifestPresent) {
            notes.add("缺少或无法核对 lake-manifest.json，请先恢复本篇依赖清单");
        }
        if (mathlibToolchain.isEmpty()) {
            notes.add("Mathlib 工具链待核实，请检查实际依赖目录中的 lean-toolchain");
        } else if (dependencyConflict()) {
            notes.add(conflictAction());
        } else {
            notes.add("Mathlib 版本锁相同，仍需核实依赖并自检 Lean 与 Lake 的实际版本");
        }
        if (leanExport.isEmpty()) {
            notes.add("未找到 leanexport");
        }
        notes.add("Comparator 未执行，盘点不出具核验回执");
        notes.add(sandbox.description());
        return String.join("。", notes);
    }
}
