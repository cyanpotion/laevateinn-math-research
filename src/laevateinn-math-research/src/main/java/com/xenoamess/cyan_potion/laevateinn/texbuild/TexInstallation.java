package com.xenoamess.cyan_potion.laevateinn.texbuild;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Fixed installation paths only. Never search PATH, the paper or the current directory. */
record TexInstallation(Path executable, Path tree, Path format, Path fontMap, boolean miktex) {
    private static final List<String> PACKAGES = List.of("base/article.cls", "base/size11.clo",
            "amsmath/amsmath.sty", "amsfonts/amsfonts.sty", "amsfonts/amssymb.sty", "l3backend/l3backend-pdftex.def");

    static TexInstallation find() throws IOException {
        if (java.io.File.separatorChar == '\\') {
            String local = System.getenv("LOCALAPPDATA");
            if (local != null && Path.of(local).isAbsolute()) {
                Path data = Path.of(local, "MiKTeX");
                for (String base : List.of(Path.of(local, "Programs").toString(),
                        System.getenv().getOrDefault("ProgramFiles", "C:\\Program Files"))) {
                    Path tree = Path.of(base, "MiKTeX");
                    var tex = new TexInstallation(tree.resolve("miktex/bin/x64/pdflatex.exe"), tree,
                            data.resolve("miktex/data/le/pdftex/pdflatex.fmt"),
                            data.resolve("fonts/map/pdftex/pdftex.map"), true);
                    if (tex.ready()) return tex;
                }
            }
        } else {
            var system = live(Path.of("/usr/bin"), Path.of("/usr/share/texlive/texmf-dist"), Path.of("/var/lib/texmf"));
            if (system.ready()) return system;
            Path installs = Path.of("/usr/local/texlive");
            if (Files.isDirectory(installs, NOFOLLOW_LINKS)) {
                try (var dirs = Files.list(installs)) {
                    for (Path dir : dirs.filter(p -> p.getFileName().toString().matches("[0-9]{4}"))
                            .sorted(Comparator.reverseOrder()).toList()) {
                        String arch = System.getProperty("os.arch").equals("aarch64") ? "aarch64-linux" : "x86_64-linux";
                        var tex = live(dir.resolve("bin/" + arch), dir.resolve("texmf-dist"), dir.resolve("texmf-var"));
                        if (tex.ready()) return tex;
                    }
                }
            }
        }
        throw new IOException("请在本机配置 pdfLaTeX、article、amsmath 和 amssymb，准备格式与字体映射。");
    }

    private static TexInstallation live(Path bin, Path tree, Path data) {
        return new TexInstallation(bin.resolve("pdflatex"), tree, data.resolve("web2c/pdftex/pdflatex.fmt"),
                data.resolve("fonts/map/pdftex/updmap/pdftex.map"), false);
    }

    boolean ready() throws IOException {
        if (!executable.isAbsolute() || executable.toString().startsWith("\\\\")
                || !Files.isExecutable(executable) || !Files.isRegularFile(executable)
                || Files.size(executable) == 0) return false;
        // TeX Live dispatches on argv[0] via a pdflatex -> pdftex symlink.
        Path real = executable.toRealPath();
        if (miktex ? !real.equals(executable) : !real.getParent().equals(executable.getParent())
                || !real.getFileName().toString().matches("pdf(?:la)?tex")) return false;
        for (String name : PACKAGES) {
            Path file = tree.resolve("tex/latex/" + name);
            if (!Files.isRegularFile(file) || !Files.isReadable(file) || Files.size(file) == 0) return false;
        }
        return localFile(format, 128L << 20) && localFile(fontMap, 16L << 20);
    }

    private boolean localFile(Path file, long limit) throws IOException {
        if (!Files.isRegularFile(file)) return false;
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
        if (miktex) {
            String windows = System.getenv("SystemRoot");
            if (windows != null) {
                env.put("SystemRoot", windows);
                env.put("WINDIR", windows);
            }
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
