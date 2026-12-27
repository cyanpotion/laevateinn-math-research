package com.xenoamess.cyan_potion.laevateinn.lean;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains.Selection;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Passive Windows installation inventory. No executable, local path or proof receipt leaves this check. */
public record NativeLeanInventory(boolean lean, boolean lake, boolean leanexport, boolean leanchecker,
                                  boolean lib, Version version) {
    /** Local labels are hints only. A marker cannot establish the version of a binary. */
    public enum Version { NOT_FOUND, UNREADABLE, UNMARKED, LABEL_MATCH, CONFLICT }

    private static final String ELAN_PREFIX = "leanprover--lean4---";
    // A custom directory such as lean-local-windows carries no version label.
    private static final Pattern ARCHIVE = Pattern.compile(
            "(?i)lean-(v?\\d+\\..*|nightly-\\d.*|stable)-windows(?:_[a-z0-9_]+)?");
    private static final NativeLeanInventory NONE = absent(Version.NOT_FOUND);

    private static NativeLeanInventory absent(Version reason) {
        return new NativeLeanInventory(false, false, false, false, false, reason);
    }

    /** All four file names and the library directory exist in one root. Nothing has been executed. */
    public boolean filesPresent() {
        return lean && lake && leanexport && leanchecker && lib;
    }

    /** Inspect one explicitly chosen root against an exact paper lock, without launching any tools. */
    public static NativeLeanInventory inspect(Path toolchainRoot, String lockedVersion) {
        String tag = LeanToolchains.choose(lockedVersion).version();
        if (tag.equals("stable")) throw new IllegalArgumentException("须先固定本篇确切版本。");
        try {
            if (!RecoveryFiles.attributes(toolchainRoot).isDirectory()) return absent(Version.UNREADABLE);
        } catch (NoSuchFileException missing) {
            return NONE;
        } catch (IOException | SecurityException unsafe) {
            return absent(Version.UNREADABLE);
        }
        var bin = toolchainRoot.resolve("bin");
        boolean lib = directory(toolchainRoot.resolve("lib/lean"));
        Version version = markers(toolchainRoot, tag);
        // Elan proxies look like tool binaries but can download a toolchain on invocation.
        if (!directory(bin) || !Files.notExists(bin.resolve("elan.exe"), NOFOLLOW_LINKS)) {
            return new NativeLeanInventory(false, false, false, false, lib, version);
        }
        return new NativeLeanInventory(program(bin, "lean"), program(bin, "lake"),
                program(bin, "leanexport"), program(bin, "leanchecker"), lib, version);
    }

    private static boolean directory(Path path) {
        try {
            return RecoveryFiles.attributes(path).isDirectory();
        } catch (IOException | SecurityException unsafe) {
            return false;
        }
    }

    private static boolean program(Path bin, String name) {
        Path file = bin.resolve(name + ".exe");
        try {
            var attributes = RecoveryFiles.attributes(file);
            if (!attributes.isRegularFile() || attributes.size() == 0) return false;
            RecoveryFiles.fileKey(file); // reject hard links too
            return true;
        } catch (IOException | SecurityException unsafe) {
            return false;
        }
    }

    private static Version markers(Path root, String tag) {
        String folder = root.getFileName().toString();
        var archive = ARCHIVE.matcher(folder);
        String name = folder.regionMatches(true, 0, ELAN_PREFIX, 0, ELAN_PREFIX.length())
                ? folder.substring(ELAN_PREFIX.length()) : archive.matches() ? archive.group(1) : null;
        try {
            if (name != null && !tag.equals(LeanToolchains.choose(name).version())) return Version.CONFLICT;
            var pin = LeanToolchains.readPin(root);
            if (pin.isPresent() && !tag.equals(LeanToolchains.choose(pin.get()).version())) return Version.CONFLICT;
            return name == null && pin.isEmpty() ? Version.UNMARKED : Version.LABEL_MATCH;
        } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
            return Version.UNREADABLE;
        }
    }

    /** Prefer an explicit matching choice, then the pinned Elan directory, then an installation on PATH. */
    public static NativeLeanInventory discover(Path paperRoot, Selection preference, Selection lock) {
        String override = System.getenv("ELAN_HOME");
        Path elan = ResearchTools.searchDirectory(override == null || override.isBlank()
                ? System.getProperty("user.home") : override);
        if (elan != null && (override == null || override.isBlank())) elan = elan.resolve(".elan");
        return discover(paperRoot, preference, lock, elan, System.getenv("PATH"));
    }

    static NativeLeanInventory discover(Path paperRoot, Selection preference, Selection lock, Path elan, String path) {
        Path collection = paperRoot.toAbsolutePath().normalize().getParent();
        String tag = lock.version();
        if (tag.equals("stable") || collection == null) return NONE;
        if (preference.version().equals(tag) && !preference.localRoot().isEmpty()) {
            Path root = Path.of(preference.localRoot());
            return separate(root, collection) ? inspect(root, tag) : absent(Version.UNREADABLE);
        }
        if (elan != null) {
            Path root = elan.resolve("toolchains").resolve(ELAN_PREFIX + tag);
            if (separate(root, collection)) {
                var selected = inspect(root, tag);
                // Elan installations without the optional v are also accepted by LeanToolchains.installed.
                if (tag.startsWith("v4.") && !selected.lean && selected.version != Version.UNREADABLE
                        && Files.notExists(root.resolve("bin/lean.exe"), NOFOLLOW_LINKS)) {
                    Path alias = root.resolveSibling(ELAN_PREFIX + tag.substring(1));
                    if (separate(alias, collection)) {
                        var alternative = inspect(alias, tag);
                        if (alternative.lean || selected.version == Version.NOT_FOUND) selected = alternative;
                    }
                }
                if (selected.version != Version.NOT_FOUND) return selected;
            }
        }
        NativeLeanInventory fallback = NONE;
        for (String entry : (path == null ? "" : path).split(File.pathSeparator)) {
            Path bin = ResearchTools.searchDirectory(entry);
            if (bin == null || !"bin".equalsIgnoreCase(bin.getFileName().toString())) continue;
            Path root = bin.getParent();
            if (!separate(root, collection) || root.equals(elan) || !program(bin, "lean")) continue;
            var candidate = inspect(root, tag);
            if (!candidate.lean) continue;
            if (candidate.version == Version.LABEL_MATCH) return candidate;
            if (fallback == NONE) fallback = candidate;
        }
        return fallback;
    }

    private static boolean separate(Path root, Path collection) {
        return root.getParent() != null && !root.startsWith(collection) && !collection.startsWith(root);
    }

    /** Chinese report for the preparation screen. Names never include directories or private metadata. */
    public String summary() {
        var missing = new ArrayList<String>();
        if (!lean) missing.add("lean.exe");
        if (!lake) missing.add("lake.exe");
        if (!leanexport) missing.add("leanexport.exe");
        if (!leanchecker) missing.add("leanchecker.exe");
        if (!lib) missing.add("lib 下的 lean 目录");
        String files = filesPresent() ? "四个程序文件和 lib 下的 lean 目录均存在。"
                : "未找到或未能安全读取 " + String.join("、", missing) + "。";
        return files + switch (version) {
            case NOT_FOUND -> "未定位到独立的原生工具链。";
            case UNREADABLE -> "请核对本地目录及版本标记。";
            case UNMARKED -> "无可对照的版本标记。";
            case LABEL_MATCH -> "版本标记与本篇锁一致。";
            case CONFLICT -> "版本标记与本篇锁冲突。";
        } + "未运行程序，实际版本和编译能力未核实。";
    }
}
