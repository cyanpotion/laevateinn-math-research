package com.xenoamess.cyan_potion.laevateinn.toolcheck;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Local, passive tool inventory for the research settings pane. Discovering a filename or reading
 * its metadata neither authorizes execution nor establishes a working installation.
 */
public final class ResearchTools {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final Pattern PYTHON_VERSION = Pattern.compile("python(3\\.\\d+(?:\\.\\d+)?)(?:\\.exe)?");
    private static final Pattern TEX_YEAR = Pattern.compile("(?i)/texlive/(20\\d\\d)/");

    private ResearchTools() {}

    /** Requirements are independent. C++ is optional and a paper may use either bibliography tool. */
    public enum Tool {
        GIT("Git", "git"),
        PYTHON("Python", "python3", "python"),
        CPP("C++", "g++", "clang++", "cl"),
        TEX("LaTeX", "xelatex", "lualatex", "pdflatex", "latex", "tectonic"),
        BIBTEX("BibTeX", "bibtex"),
        BIBER("Biber", "biber"),
        LEAN("Lean", "lean"),
        LAKE("Lake", "lake"),
        COMPARATOR("Comparator", "comparator");

        private final String label;
        private final List<String> names;

        Tool(String label, String... names) {
            this.label = label;
            this.names = Arrays.stream(names).map(name -> WINDOWS ? name + ".exe" : name).toList();
        }

        /** Label for the research settings pane. */
        public String label() {
            return label;
        }

        private boolean accepts(Path file) {
            String name = file.getFileName().toString();
            if (WINDOWS) {
                name = name.toLowerCase(Locale.ROOT);
            }
            return names.contains(name) || this == PYTHON && PYTHON_VERSION.matcher(name).matches()
                    && WINDOWS == name.endsWith(".exe");
        }
    }

    /** Discovery order, not a compatibility or trust verdict. */
    public enum Origin {
        PLAYER("玩家指定"), PAPER("本篇配置"), MANAGED("游戏管理"), ELAN("Elan 工具链"), SYSTEM("系统目录");

        private final String label;

        Origin(String label) {
            this.label = label;
        }

        /** Localized explanation of the candidate's origin. */
        public String label() {
            return label;
        }
    }

    /** Version evidence from file metadata or a directory name only. Empty version means unknown. */
    public record Candidate(Path path, Origin origin, String version, String versionSource) {
        /** Show metadata provenance, never imply that a process ran. */
        public String description() {
            return origin.label + " · " + path + " · " + (version.isEmpty() ? "版本未知" : versionSource + " " + version);
        }
    }

    /** Includes all discovered alternatives. No tool, proxy, checker or project script is invoked. */
    public record Finding(Tool tool, List<Candidate> candidates) {
        public Finding {
            candidates = List.copyOf(candidates);
        }

        /** A candidate still needs an independent compatibility check. */
        public boolean found() {
            return !candidates.isEmpty();
        }

        /** Concise first-candidate status for the UI. */
        public String description() {
            String detail = found() ? "已发现，未验证 · " + candidates.getFirst().description()
                    : "未发现，可指定本机路径后复检";
            if (tool == Tool.COMPARATOR) {
                detail += " · Lake 比较功能及隔离条件待自检，本机比较未执行";
            }
            return tool.label + " · " + detail;
        }
    }

    /** Scan known local installation directories and actual Elan installations. */
    public static List<Finding> discover() {
        return discover(null, null, Map.of(), Map.of());
    }

    /**
     * Exclude the research collection. An optional managed bin directory and explicitly chosen
     * executable files are trusted settings supplied by the player. Paper paths never extend the
     * search roots. Missing or invalid preferences leave other alternatives visible.
     */
    public static List<Finding> discover(Path collection, Path managedBin,
                                         Map<Tool, Path> chosen, Map<Tool, Path> paper) {
        var excluded = new ArrayList<Path>();
        Path working = Path.of("").toAbsolutePath().normalize();
        if (working.getParent() != null) {
            excluded.add(working);
        }
        if (collection != null) {
            excluded.add(collection.toAbsolutePath().normalize());
        }
        var roots = new LinkedHashSet<Path>();
        var bins = new LinkedHashSet<Path>();
        if (WINDOWS) {
            for (String key : List.of("ProgramFiles", "ProgramFiles(x86)", "ProgramW6432")) {
                Path folder = path(System.getenv(key));
                if (folder != null) {
                    roots.add(folder);
                    bins.add(folder.resolve("Git/cmd"));
                    bins.add(folder.resolve("MiKTeX/miktex/bin/x64"));
                }
            }
            Path apps = path(System.getenv("LOCALAPPDATA"));
            if (apps != null) {
                for (String product : List.of("Python", "MiKTeX", "Git")) {
                    roots.add(apps.resolve("Programs").resolve(product));
                }
            }
            Path windows = path(System.getenv("SystemRoot"));
            if (windows != null) {
                roots.add(windows.getRoot().resolve("texlive"));
            }
        } else {
            roots.addAll(List.of(Path.of("/usr/bin"), Path.of("/usr/local/bin"), Path.of("/usr/local/texlive")));
            bins.add(Path.of("/usr/local/bin"));
            bins.add(Path.of("/usr/bin"));
        }
        // Windows may expose the spelling Path in the environment map.
        String searchPath = System.getenv("PATH");
        for (String value : (searchPath == null ? "" : searchPath).split(File.pathSeparator)) {
            Path folder = path(value);
            if (folder != null && roots.stream().anyMatch(folder::startsWith)) {
                bins.add(folder);
            }
        }
        var plan = new Search(List.copyOf(roots), List.copyOf(bins), excluded, managedBin);
        Path home = path(System.getProperty("user.home"));
        String override = System.getenv("ELAN_HOME");
        Path elan = override == null || override.isBlank() ? (home == null ? null : home.resolve(".elan")) : path(override);
        List<LeanToolchains.Selection> installed = List.of();
        if (elan != null && plan.safe(elan.resolve("toolchains")) && !Files.isSymbolicLink(elan.resolve("toolchains"))) {
            installed = LeanToolchains.installed();
        }
        return plan.collect(chosen, paper, installed);
    }

    private static Path path(String raw) {
        if (raw == null || raw.isBlank() || raw.startsWith("\\\\") || raw.startsWith("//")) {
            return null;
        }
        try {
            Path path = Path.of(raw);
            return local(path) ? path : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }

    private static boolean local(Path path) {
        return path != null && path.isAbsolute() && path.getParent() != null && path.normalize().equals(path)
                && !path.toString().startsWith("\\\\");
    }

    record Search(List<Path> systemRoots, List<Path> bins, List<Path> excluded, Path managedBin) {
        List<Finding> collect(Map<Tool, Path> chosen, Map<Tool, Path> paper, List<LeanToolchains.Selection> elan) {
            return Arrays.stream(Tool.values()).map(tool -> {
                var found = new LinkedHashMap<Path, Candidate>();
                add(found, tool, chosen.get(tool), Origin.PLAYER, "");
                Path pinned = paper.get(tool);
                if (local(pinned) && (system(pinned) || local(managedBin) && pinned.startsWith(managedBin))) {
                    add(found, tool, pinned, Origin.PAPER, "");
                }
                for (String name : tool.names) {
                    if (local(managedBin)) {
                        add(found, tool, managedBin.resolve(name), Origin.MANAGED, "");
                    }
                    if (tool == Tool.LEAN || tool == Tool.LAKE) {
                        for (var selection : elan) {
                            Path exe = Path.of(selection.localRoot()).resolve("bin").resolve(name);
                            add(found, tool, exe, exe.equals(pinned) ? Origin.PAPER : Origin.ELAN, selection.version());
                        }
                    }
                }
                for (Path bin : bins) {
                    if (system(bin)) {
                        for (String name : tool.names) {
                            add(found, tool, bin.resolve(name), Origin.SYSTEM, "");
                        }
                    }
                }
                return new Finding(tool, found.values().stream().sorted(Comparator.comparing(Candidate::origin)).toList());
            }).toList();
        }

        private boolean system(Path path) {
            return local(path) && systemRoots.stream().anyMatch(path::startsWith);
        }

        private boolean safe(Path file) {
            if (!local(file) || excluded.stream().anyMatch(file::startsWith)) {
                return false;
            }
            if (WINDOWS) {
                // Avoid traversing junctions, other reparse points, and Windows Store launch aliases.
                try {
                    Path current = file.getRoot();
                    for (Path segment : file) {
                        if (segment.toString().equalsIgnoreCase("WindowsApps")) {
                            return false;
                        }
                        current = current.resolve(segment);
                        var info = Files.readAttributes(current, BasicFileAttributes.class, NOFOLLOW_LINKS);
                        if (info.isOther() || info.isSymbolicLink()) {
                            return false;
                        }
                    }
                } catch (IOException e) {
                    return false;
                }
            }
            return true;
        }

        private void add(Map<Path, Candidate> found, Tool tool, Path file, Origin origin, String elanVersion) {
            if (!local(file) || found.containsKey(file) || !tool.accepts(file) || !safe(file)) {
                return;
            }
            try {
                Path real = file.toRealPath();
                // Distro symlinks such as /usr/bin/python3 -> python3.13 stay inside approved roots.
                if (!file.equals(real) && (!system(file) || !system(real) || !safe(real))) {
                    return;
                }
                if (!Files.isRegularFile(real, NOFOLLOW_LINKS) || !Files.isExecutable(real)) {
                    return;
                }
                BinaryInfo.inspect(real, WINDOWS).ifPresent(version -> found.put(file,
                        candidate(tool, file, real, origin, version, elanVersion)));
            } catch (IOException ignored) {
                // A missing or inaccessible candidate does not block any unrelated research tool.
            }
        }
    }

    private static Candidate candidate(Tool tool, Path file, Path real, Origin origin, String version, String elan) {
        if (!version.isEmpty()) {
            return new Candidate(file, origin, version, "文件版本");
        }
        if (!elan.isEmpty()) {
            return new Candidate(file, origin, elan, "所属 Lean 工具链");
        }
        var python = PYTHON_VERSION.matcher(real.getFileName().toString());
        if (tool == Tool.PYTHON && python.matches()) {
            return new Candidate(file, origin, python.group(1), "文件名推测");
        }
        var tex = TEX_YEAR.matcher(file.toString().replace('\\', '/'));
        if ((tool == Tool.TEX || tool == Tool.BIBTEX || tool == Tool.BIBER) && tex.find()) {
            return new Candidate(file, origin, tex.group(1), "TeX Live 目录年份");
        }
        return new Candidate(file, origin, "", "");
    }
}
