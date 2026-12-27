package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;

/** Explicit local WSL selection. These values are arguments to fixed programs, never command lines. */
public record ProofEnvironment(String distribution, String toolchainRoot) {
    private static final String WSL = "laevateinn.proof.wsl";
    private static final String TOOLS = "laevateinn.proof.toolchain";
    private static final String CATEGORY = "proof-machine";
    private static final String FILE = "wsl.json";
    private static final int MAX_BYTES = 4096;
    private static final String INVALID = "本机证明环境配置无效，请在研究设置中重新核对。";
    private static final String UNSET = "Windows 未配置专用 WSL 核验环境和本篇 Linux 工具链，未运行本机重放。";
    private static final Pattern PART = Pattern.compile("[a-zA-Z0-9_+][-a-zA-Z0-9._+]{0,254}");

    public ProofEnvironment {
        distribution = clean(distribution);
        toolchainRoot = clean(toolchainRoot);
        if (!distribution.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}"))
            throw new IllegalArgumentException("请填写专用 WSL 发行版名，限 64 个英文字符，以字母或数字开头。");
        if (toolchainRoot.length() > 1024 || !(toolchainRoot.startsWith("/opt/") || toolchainRoot.startsWith("/usr/local/")))
            throw new IllegalArgumentException("请填写 /opt/ 或 /usr/local/ 下的 Linux 工具链根目录。");
        for (String segment : toolchainRoot.substring(1).split("/", -1)) {
            if (!PART.matcher(segment).matches())
                throw new IllegalArgumentException("工具链目录含不支持的路径段，请核对目录名并去除末尾斜杠。");
        }
        if (toolchainRoot.endsWith("/bin") || toolchainRoot.endsWith("/lib"))
            throw new IllegalArgumentException("请填写包含 bin 和 lib 的工具链根目录。");
    }

    private static String clean(String value) {
        if (value == null || value.chars().anyMatch(c -> c < 32 || c > 126))
            throw new IllegalArgumentException("请填写可见的英文字符，不能粘贴换行符、制表符或命令。");
        return value.strip();
    }

    @Override public String toString() { return "ProofEnvironment[local WSL]"; }

    /** Startup properties have precedence as one pair. A partial pair never inherits the other saved value. */
    public static boolean overridden() {
        return System.getProperty(WSL) != null || System.getProperty(TOOLS) != null;
    }

    /** Read only the trusted player profile. Do not inspect WSL or paper contents. */
    public static Optional<ProofEnvironment> load(Path profile) throws IOException {
        checkLocation(profile);
        return decode(ProfileFiles.read(profile, CATEGORY, FILE, MAX_BYTES));
    }

    // A collection may share its parent with the profile. A paper named like the settings
    // category must never supply a launcher configuration, even for a different manuscript.
    private static void checkLocation(Path profile) throws IOException {
        if (profile == null || !profile.isAbsolute() || !profile.normalize().equals(profile)
                || profile.getParent() == null) throw new IOException(INVALID);
        for (Path dir = profile.resolve(CATEGORY); dir.getParent() != null; dir = dir.getParent()) {
            try {
                RecoveryFiles.attributes(dir.resolve("paper.json"));
                throw new IOException(INVALID);
            } catch (NoSuchFileException absent) {
                // No manuscript marker at this level.
            }
        }
    }

    /** Atomically replace the setting viewed by this editor. An empty update clears the saved pair. */
    public static void save(Path profile, Optional<ProofEnvironment> expected, Optional<ProofEnvironment> updated)
            throws IOException {
        checkLocation(profile);
        byte[] next = JSON.writeValueAsBytes(Map.of("schema", 1,
                "distribution", updated.map(ProofEnvironment::distribution).orElse(""),
                "toolchainRoot", updated.map(ProofEnvironment::toolchainRoot).orElse("")));
        ProfileFiles.update(profile, CATEGORY, FILE, existing -> {
            if (!decode(existing).equals(expected)) throw new IOException("本机证明环境已更改，请重新打开设置。");
            return next;
        });
    }

    private static Optional<ProofEnvironment> decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return Optional.empty();
        try {
            if (bytes.get().length > MAX_BYTES) throw new IOException();
            var node = JSON.readTree(bytes.get());
            if (node == null || !node.isObject() || node.size() != 3 || !node.path("schema").isInt()
                    || node.get("schema").intValue() != 1 || !node.path("distribution").isTextual()
                    || !node.path("toolchainRoot").isTextual()) throw new IOException();
            String name = node.get("distribution").textValue();
            String tools = node.get("toolchainRoot").textValue();
            if (name.isEmpty() && tools.isEmpty()) return Optional.empty();
            return Optional.of(new ProofEnvironment(name, tools));
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IOException(INVALID);
        }
    }

    static ProofEnvironment resolve(Path profile, Path paper) throws IOException {
        return select(profile, paper, System.getProperty(WSL), System.getProperty(TOOLS));
    }

    /** The source of the effective configuration only. No distribution, tool or sandbox has been probed. */
    public enum Status { UNSET, SAVED, OVERRIDE, PARTIAL_OVERRIDE, INVALID_OVERRIDE, UNREADABLE }

    /** Read the same pair the verifier would use, without returning private values to the report. */
    public static Status status(Path profile, Path paper) {
        String name = System.getProperty(WSL);
        String tools = System.getProperty(TOOLS);
        boolean override = name != null || tools != null;
        try {
            if (selection(profile, paper, name, tools).isEmpty()) return Status.UNSET;
            return override ? Status.OVERRIDE : Status.SAVED;
        } catch (IOException unavailable) {
            if (!override) return Status.UNREADABLE;
            return name == null || tools == null ? Status.PARTIAL_OVERRIDE : Status.INVALID_OVERRIDE;
        }
    }

    static ProofEnvironment select(Path profile, Path paper, String name, String tools) throws IOException {
        return selection(profile, paper, name, tools).orElseThrow(() -> new LocalProofVerifier.Diagnostic(UNSET));
    }

    private static Optional<ProofEnvironment> selection(Path profile, Path paper, String name, String tools)
            throws IOException {
        if (name != null || tools != null) {
            if (name == null || tools == null) throw new LocalProofVerifier.Diagnostic(UNSET);
            try {
                return Optional.of(new ProofEnvironment(name, tools));
            } catch (IllegalArgumentException malformed) {
                throw new LocalProofVerifier.Diagnostic(INVALID);
            }
        }
        if (profile == null) return Optional.empty();
        try {
            Path root = paper.toRealPath();
            if (profile.startsWith(root) || root.startsWith(profile.resolve(CATEGORY))) throw new IOException();
            return load(profile);
        } catch (IOException | SecurityException unsafe) {
            throw new LocalProofVerifier.Diagnostic(INVALID);
        }
    }
}
