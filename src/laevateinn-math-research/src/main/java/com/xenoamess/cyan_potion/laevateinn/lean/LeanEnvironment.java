package com.xenoamess.cyan_potion.laevateinn.lean;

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

    /** A detected helper still requires a sandbox self-test for the selected Lake version. */
    public enum Sandbox {
        NATIVE_UNSUPPORTED, BUBBLEWRAP_MISSING, SELF_TEST_REQUIRED
    }

    /** Inspect the selected installation without changing the paper's lock or calling Elan. */
    public static LeanEnvironment inspect(Path paperRoot, LeanToolchains.Selection choice) throws IOException {
        String version = LeanToolchains.resolve(choice, LeanToolchains.offline())
                .orElseThrow(() -> new IllegalArgumentException("请先确定 Lean 版本"));
        var pin = LeanToolchains.readLock(paperRoot);
        if (pin.isPresent() && !version.equals(pin.get())) {
            throw new IOException("所选版本与论文锁定的 " + pin.get() + " 不一致");
        }
        Optional<Path> root = choice.localRoot().isEmpty()
                ? LeanToolchains.installed().stream()
                    .filter(entry -> choice.version().equals(entry.version()))
                    .map(entry -> Path.of(entry.localRoot())).findFirst()
                : Optional.of(Path.of(choice.localRoot()));
        Path project = paperRoot.resolve("lean");
        return new LeanEnvironment(version, root.flatMap(r -> binary(r, "lean")),
                root.flatMap(r -> binary(r, "lake")), root.flatMap(r -> binary(r, "leanexport")),
                Files.isRegularFile(project.resolve("lake-manifest.json"), NOFOLLOW_LINKS),
                mathlibPin(project), sandbox(System.getProperty("os.name"), System.getenv("PATH"),
                        System.getenv("COMPARATOR_BWRAP")));
    }

    private static Optional<String> mathlibPin(Path project) {
        Path packages = project.resolve(".lake/packages");
        if (!Files.isDirectory(project.resolve(".lake"), NOFOLLOW_LINKS)
                || !Files.isDirectory(packages, NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try {
            return LeanToolchains.readPin(packages.resolve("mathlib"));
        } catch (IOException ignored) {
            // An unreadable or floating dependency stays unverified without hiding Lean itself.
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

    /** Short status for the environment pane. Discovery never grants a replay receipt. */
    public String description() {
        var notes = new ArrayList<String>();
        notes.add(lean.isPresent() ? "发现 Lean，版本待核实" : "未找到所选 Lean");
        notes.add(lake.isPresent() ? "发现 Lake，构建待自检" : "缺少 Lake");
        if (!manifestPresent) {
            notes.add("缺少 lake-manifest.json");
        }
        if (mathlibToolchain.isEmpty()) {
            notes.add("Mathlib 工具链待核实");
        } else if (dependencyConflict()) {
            notes.add("Mathlib 版本冲突，要求 " + mathlibToolchain.get());
        }
        if (leanExport.isEmpty()) {
            notes.add("未找到 leanexport");
        }
        notes.add("Comparator 未执行，" + switch (sandbox) {
            case NATIVE_UNSUPPORTED -> "请配置本机 Linux 隔离环境并单独自检";
            case BUBBLEWRAP_MISSING -> "缺少可用的 bubblewrap";
            case SELF_TEST_REQUIRED -> "请自检 Lake 比较功能与 bubblewrap 隔离能力";
        });
        return String.join("。", notes);
    }
}
