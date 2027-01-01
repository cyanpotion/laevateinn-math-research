package com.xenoamess.cyan_potion.laevateinn.texbuild;

import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.DistributionTools;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Trusted installation roots only. Never search PATH, the paper or the current directory. */
record TexInstallation(Path executable, Path tree, Path format, Path fontMap, boolean miktex) {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final List<String> PACKAGES = List.of("base/article.cls", "base/size11.clo",
            "amsmath/amsmath.sty", "amsfonts/amsfonts.sty", "amsfonts/amssymb.sty", "l3backend/l3backend-pdftex.def");

    static TexInstallation find() throws IOException {
        return discover().getFirst();
    }

    static List<TexInstallation> discover() throws TexCompiler.Unavailable {
        var found = discover(System.getProperty("laevateinn.tex.home", DistributionTools.texHome()), System.getenv());
        if (found.isEmpty()) throw new TexCompiler.Unavailable();
        return found;
    }

    // The optional launcher setting names an installation root, never a command or an arbitrary binary.
    static List<TexInstallation> discover(String preferred, Map<String, String> environment) {
        var candidates = new LinkedHashSet<TexInstallation>();
        Path home = ResearchTools.searchDirectory(preferred);
        if (home != null) candidates.add(release(home));
        if (WINDOWS) {
            var local = ResearchTools.searchDirectory(environment.get("LOCALAPPDATA"));
            var programs = ResearchTools.searchDirectory(environment.getOrDefault("ProgramFiles", "C:\\Program Files"));
            var shared = ResearchTools.searchDirectory(environment.get("ProgramData"));
            if (home != null) {
                candidates.add(miktex(home, home));
                if (local != null) candidates.add(miktex(home, local.resolve("MiKTeX")));
            }
            if (local != null) candidates.add(miktex(local.resolve("Programs/MiKTeX"), local.resolve("MiKTeX")));
            if (programs != null) {
                var tree = programs.resolve("MiKTeX");
                if (local != null) candidates.add(miktex(tree, local.resolve("MiKTeX")));
                if (shared != null) candidates.add(miktex(tree, shared.resolve("MiKTeX")));
            }
            var windows = ResearchTools.searchDirectory(environment.getOrDefault("SystemRoot", "C:\\Windows"));
            if (windows != null) releases(candidates, windows.getRoot().resolve("texlive"));
        } else {
            candidates.add(live(Path.of("/usr/bin"), Path.of("/usr/share/texlive/texmf-dist"), Path.of("/var/lib/texmf")));
            releases(candidates, Path.of("/usr/local/texlive"));
            releases(candidates, Path.of("/opt/texlive"));
        }
        return candidates.stream().filter(tex -> {
            try {
                return tex.ready();
            } catch (IOException | SecurityException inaccessible) {
                return false; // One broken installation must not hide another.
            }
        }).toList();
    }

    private static TexInstallation miktex(Path tree, Path data) {
        return new TexInstallation(tree.resolve("miktex/bin/x64/pdflatex.exe"), tree,
                data.resolve("miktex/data/le/pdftex/pdflatex.fmt"), data.resolve("fonts/map/pdftex/pdftex.map"), true);
    }

    private static void releases(Set<TexInstallation> candidates, Path root) {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return;
        try (var dirs = Files.list(root)) {
            dirs.filter(p -> p.getFileName().toString().matches("[0-9]{4}") && Files.isDirectory(p, NOFOLLOW_LINKS))
                    .sorted(Comparator.reverseOrder()).map(TexInstallation::release).forEach(candidates::add);
        } catch (IOException | UncheckedIOException | SecurityException inaccessible) {
            // Continue with other distribution roots.
        }
    }

    static TexInstallation release(Path home) {
        String platform = WINDOWS ? "windows" : System.getProperty("os.name").startsWith("Mac") ? "universal-darwin"
                : System.getProperty("os.arch").equals("aarch64") ? "aarch64-linux" : "x86_64-linux";
        return live(home.resolve("bin/" + platform), home.resolve("texmf-dist"), home.resolve("texmf-var"));
    }

    private static TexInstallation live(Path bin, Path tree, Path data) {
        return new TexInstallation(bin.resolve(WINDOWS ? "pdflatex.exe" : "pdflatex"), tree,
                data.resolve("web2c/pdftex/pdflatex.fmt"), data.resolve("fonts/map/pdftex/updmap/pdftex.map"), false);
    }

    boolean ready() throws IOException {
        if (!executable.isAbsolute() || executable.toString().startsWith("\\\\")
                || !Files.isExecutable(executable) || !Files.isRegularFile(executable)
                || Files.size(executable) == 0) return false;
        // TeX Live dispatches on argv[0] via a pdflatex -> pdftex symlink.
        Path real = executable.toRealPath();
        if (miktex ? !real.equals(executable) : !real.getParent().equals(executable.getParent())
                || !real.getFileName().toString().matches(WINDOWS ? "pdf(?:la)?tex\\.exe" : "pdf(?:la)?tex")) return false;
        for (String name : PACKAGES) {
            Path file = tree.resolve("tex/latex/" + name);
            // TeX Live 2026 merged l3backend into l3kernel. Older installations retain its own directory.
            if (name.equals("l3backend/l3backend-pdftex.def") && Files.notExists(file)) {
                file = tree.resolve("tex/latex/l3kernel/l3backend-pdftex.def");
            }
            if (!Files.isRegularFile(file) || !Files.isReadable(file) || Files.size(file) == 0) return false;
        }
        return localFile(format, 128L << 20) && localFile(fontMap, 16L << 20);
    }

    private boolean localFile(Path file, long limit) throws IOException {
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) return false;
        Path real = file.toRealPath();
        // TeX Live's updmap can link pdftex.map to a sibling with the active font policy.
        boolean installedMap = !miktex && file.equals(fontMap) && real.getParent().equals(file.getParent())
                && real.getFileName().toString().matches("pdftex_[a-zA-Z0-9_-]+\\.map");
        return (real.equals(file) || installedMap) && Files.size(real) > 0 && Files.size(real) <= limit;
    }

    boolean permitsInput(Path work, Path file) throws IOException {
        if (file.startsWith(tree.resolve("tex")) || file.startsWith(tree.resolve("fonts"))) return true;
        if (miktex) return file.equals(work.resolve("pdflatex.fmt")) || file.equals(work.resolve("pdftex.map"));
        return file.equals(format) || file.equals(fontMap) || file.equals(Path.of("/etc/texmf/web2c/texmf.cnf"))
                || file.equals(Path.of("/usr/share/texmf/web2c/texmf.cnf"))
                || file.equals(tree.resolve("web2c/texmf.cnf"))
                || file.equals(tree.resolveSibling("texmf.cnf"))
                || Files.isSymbolicLink(fontMap) && file.equals(fontMap.toRealPath());
    }

    String name() {
        return miktex ? "MiKTeX-pdflatex" : "TeX-Live-pdflatex";
    }

    ProcessBuilder prepare(Path work) throws IOException {
        // Only accept a new build directory. Never overwrite or credit an earlier run's output.
        if (!Files.notExists(work.resolve("main.pdf"), NOFOLLOW_LINKS)) throw new IOException();
        List<String> command = new ArrayList<>(List.of(executable.toString()));
        if (miktex) {
            command.addAll(List.of("--miktex-disable-maintenance", "--miktex-disable-diagnose",
                    "--disable-installer", "--disable-write18", "--dont-parse-first-line"));
        } else {
            command.addAll(List.of("-no-shell-escape", "-no-parse-first-line", "-no-mktex=fmt",
                    "-no-mktex=pk", "-no-mktex=tfm", "-no-mktex=mf"));
        }
        command.addAll(List.of("-halt-on-error", "-file-line-error", "-interaction=nonstopmode", "-recorder", "main.tex"));
        var builder = new ProcessBuilder(command).directory(work.toFile())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        env.clear();
        for (String key : List.of("HOME", "USERPROFILE", "LOCALAPPDATA", "APPDATA", "TEMP", "TMP", "TMPDIR"))
            env.put(key, work.toString());
        env.put("PATH", executable.getParent().toString());
        Path config = Files.createDirectory(work.resolve("config"));
        Path data = Files.createDirectory(work.resolve("data"));
        if (WINDOWS) {
            String windows = System.getenv("SystemRoot");
            if (windows != null) {
                env.put("SystemRoot", windows);
                env.put("WINDIR", windows);
            }
        }
        if (miktex) {
            for (String scope : List.of("MIKTEX_COMMON", "MIKTEX_USER")) {
                env.put(scope + "CONFIG", config.toString());
                env.put(scope + "DATA", data.toString());
                env.put(scope + "INSTALL", tree.toString());
                env.put(scope + "ROOTS", tree.toString());
            }
            env.put("MIKTEX_CORE_ALLOWUNSAFEINPUTFILES", "false");
            env.put("MIKTEX_CORE_ALLOWUNSAFEOUTPUTFILES", "false");
            env.put("MIKTEX_CORE_SHELLCOMMANDMODE", "Forbidden");
            env.put("MIKTEX_MPM_AUTOINSTALL", "f");
            env.put("MIKTEX_TEXANDFRIENDS_RENEWFORMATSONUPDATE", "f");
            // Never let an empty temporary profile trigger format generation or package maintenance.
            env.put("TEXFORMATS", ".");
            env.put("TEXFONTMAPS", ".");
            Files.copy(format, work.resolve("pdflatex.fmt"), NOFOLLOW_LINKS);
            Files.createDirectories(data.resolve("miktex/data/le/pdftex"));
            Files.createDirectories(data.resolve("fonts/map/pdftex"));
            Files.copy(fontMap, work.resolve("pdftex.map"), NOFOLLOW_LINKS);
            Files.writeString(Files.createDirectories(config.resolve("miktex/config")).resolve("miktex.ini"), """
                    [TeXandFriends]
                    RenewFormatsOnUpdate=f
                    [Core]
                    AllowUnsafeInputFiles=false
                    AllowUnsafeOutputFiles=false
                    ShellCommandMode=Forbidden
                    [MPM]
                    AutoInstall=f
                    """);
            Files.setLastModifiedTime(work.resolve("pdflatex.fmt"),
                    java.nio.file.attribute.FileTime.from(java.time.Instant.now()));
        } else {
            env.put("LC_ALL", "C");
            for (String key : List.of("TEXMFHOME", "TEXMFCONFIG", "TEXMFLOCAL")) env.put(key, config.toString());
            env.put("TEXMFVAR", data.toString());
            env.put("openin_any", "p");
            env.put("openout_any", "p");
            env.put("shell_escape", "f");
            for (String key : List.of("MKTEXFMT", "MKTEXMF", "MKTEXTFM", "MKTEXPK")) env.put(key, "0");
        }
        return builder;
    }
}
