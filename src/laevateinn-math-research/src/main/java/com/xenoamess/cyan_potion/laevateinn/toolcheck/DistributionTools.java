package com.xenoamess.cyan_potion.laevateinn.toolcheck;

import java.io.File;
import java.nio.file.Path;

/** The distribution launchers point to the tools beside their own Java runtime. */
public final class DistributionTools {
    private static final boolean WINDOWS = File.separatorChar == '\\';

    private DistributionTools() {}

    static Path root() {
        String value = System.getenv("LAEVATEINN_RUNTIME");
        if (value == null || value.isBlank()) return null;
        Path directory = Path.of(value);
        return directory.isAbsolute() && directory.equals(Path.of("").toAbsolutePath().resolve("runtime"))
                ? directory : null;
    }

    /** Explicit command for paper storage. Developer builds keep system Git. */
    public static String git() {
        Path root = root();
        return root == null ? "git" : root.resolve(WINDOWS ? "git/cmd/git.exe" : "git/bin/git").toString();
    }

    /** Optional TeX Live tree for the built-in article compiler. */
    public static String texHome() {
        Path root = root();
        return root == null ? null : root.resolve("texlive").toString();
    }

    static Path binary(ResearchTools.Tool tool) {
        if (root() == null) return null;
        return switch (tool) {
            case GIT -> Path.of(git());
            case TEX -> Path.of(texHome(), "bin", WINDOWS ? "windows/pdflatex.exe" : "x86_64-linux/pdflatex");
            default -> null;
        };
    }
}
