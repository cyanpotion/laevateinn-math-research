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
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Local, passive tool inventory for the research settings pane. Discovering a filename or reading
 * its metadata neither authorizes execution nor establishes a working installation.
 */
public final class ResearchTools {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final Pattern PYTHON_VERSION = Pattern.compile("python(3\\.\\d+(?:\\.\\d+)?)(?:\\.exe)?",
            WINDOWS ? Pattern.CASE_INSENSITIVE : 0);
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");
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
        COMPARATOR("Comparator", "comparator"),
        LEAN_EXPORT("leanexport", "leanexport");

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

    private static void checkCancellation() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("已取消本机工具检查。");
    }

    /** Scan known local installation directories and actual Elan installations. */
    public static List<Finding> discover() {
        return discover(null, null, Map.of(), Map.of());
    }

    /**
     * Exclude the research collection. An optional managed bin directory and explicitly chosen
     * executable files are trusted settings supplied by the player. Paper paths never extend the
     * search roots. Missing or invalid preferences leave other alternatives visible.
     * @throws CancellationException if interrupted before the complete inventory is available
     */
    public static List<Finding> discover(Path collection, Path managedBin,
                                         Map<Tool, Path> chosen, Map<Tool, Path> paper) {
        checkCancellation();
        var excluded = new ArrayList<Path>();
        Path working = Path.of("").toAbsolutePath().normalize();
        if (working.getParent() != null) {
            excluded.add(working);
        }
        if (collection != null) {
            excluded.add(collection.toAbsolutePath().normalize());
        }
        Path programs = null;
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
                programs = apps.resolve("Programs");
                for (String product : List.of("Python", "MiKTeX", "Git")) {
                    roots.add(programs.resolve(product));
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
            Path folder = searchDirectory(value);
            if (folder != null && roots.stream().anyMatch(folder::startsWith)) {
                bins.add(folder);
            }
        }
        var plan = new Search(List.copyOf(roots), List.copyOf(bins), excluded, managedBin);
        if (programs != null) plan = plan.withUserInstalls(programs);
        Path home = path(System.getProperty("user.home"));
        String override = System.getenv("ELAN_HOME");
        Path elan = override == null || override.isBlank() ? (home == null ? null : home.resolve(".elan")) : path(override);
        List<LeanToolchains.Selection> installed = List.of();
        if (elan != null && plan.safe(elan.resolve("toolchains")) && !Files.isSymbolicLink(elan.resolve("toolchains"))) {
            checkCancellation();
            installed = LeanToolchains.installed();
        }
        // TopicReview and ReviewTool both honor this explicit local interpreter. Include the same
        // choice in discovery without bypassing executable checks or the collection exclusion.
        Path interpreter = searchDirectory(System.getProperty("laevateinn.python"));
        if (interpreter != null && !chosen.containsKey(Tool.PYTHON)) {
            chosen = new LinkedHashMap<>(chosen);
            chosen.put(Tool.PYTHON, interpreter);
        }
        return plan.collect(chosen, paper, installed);
    }

    /**
     * Parse one local PATH entry or explicit executable path without expanding arguments or using the working directory.
     * Windows permits quotes around the entire path.
     *
     * @param value an explicit path or one entry after splitting PATH on the platform separator
     * @return the absolute local path, or null for a malformed or unsafe entry
     */
    public static Path searchDirectory(String value) {
        if (value == null || LINE_BREAK.matcher(value).find()) return null;
        if (WINDOWS) {
            value = value.strip();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
        }
        return path(value);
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
                && !path.toString().startsWith("\\\\") && !LINE_BREAK.matcher(path.toString()).find();
    }

    record Search(List<Path> systemRoots, List<Path> bins, List<Path> excluded, Path managedBin) {
        Search {
            // The collection itself may have been opened through a directory alias.
            var blocked = new LinkedHashSet<>(excluded);
            for (Path directory : excluded) {
                if (local(directory)) {
                    try {
                        blocked.add(directory.toRealPath());
                    } catch (IOException ignored) {
                        // Keep its lexical exclusion even when it does not yet exist.
                    }
                }
            }
            excluded = List.copyOf(blocked);
        }

        // A desktop client may have started before the user's PATH was updated. Keep all PATH
        // entries ahead of these default per-user installation locations. Never walk a project.
        Search withUserInstalls(Path programs) {
            var all = new LinkedHashSet<>(bins);
            all.add(programs.resolve("Git/cmd"));
            all.add(programs.resolve("MiKTeX/miktex/bin/x64"));
            Path python = programs.resolve("Python");
            if (system(python) && safe(python) && Files.isDirectory(python, NOFOLLOW_LINKS)) {
                try (var entries = Files.newDirectoryStream(python)) {
                    int examined = 0;
                    for (Path child : entries) {
                        checkCancellation();
                        if (++examined > 64) break;
                        if (child.getFileName().toString().matches("Python3[0-9]{1,2}(?:-32)?")) all.add(child);
                    }
                } catch (IOException | java.nio.file.DirectoryIteratorException ignored) {
                    // A missing interpreter must not hide Git or a LaTeX engine.
                }
            }
            return new Search(systemRoots, List.copyOf(all), excluded, managedBin);
        }

        List<Finding> collect(Map<Tool, Path> chosen, Map<Tool, Path> paper, List<LeanToolchains.Selection> elan) {
            var inventory = Arrays.stream(Tool.values()).map(tool -> {
                checkCancellation();
                var found = new LinkedHashMap<Path, Candidate>();
                // Keep the exact Elan tag when the same file also comes from a higher-priority setting.
                var installations = new LinkedHashMap<Path, LeanToolchains.Selection>();
                if (tool == Tool.LEAN || tool == Tool.LAKE || tool == Tool.LEAN_EXPORT) {
                    for (var selection : elan) {
                        for (String name : tool.names) {
                            Path exe = Path.of(selection.localRoot()).resolve("bin").resolve(name);
                            installations.putIfAbsent(exe, selection);
                        }
                    }
                }
                Path selected = chosen.get(tool);
                add(found, tool, selected, Origin.PLAYER, installations.get(selected));
                Path pinned = paper.get(tool);
                if (local(pinned) && (system(pinned) || local(managedBin) && pinned.startsWith(managedBin))) {
                    add(found, tool, pinned, Origin.PAPER, installations.get(pinned));
                }
                for (String name : tool.names) {
                    if (local(managedBin)) {
                        Path exe = managedBin.resolve(name);
                        add(found, tool, exe, Origin.MANAGED, installations.get(exe));
                    }
                }
                installations.forEach((exe, selection) ->
                        add(found, tool, exe, exe.equals(pinned) ? Origin.PAPER : Origin.ELAN, selection));
                for (Path bin : bins) {
                    if (system(bin)) {
                        for (String name : tool.names) {
                            add(found, tool, bin.resolve(name), Origin.SYSTEM, null);
                        }
                    }
                }
                return new Finding(tool, found.values().stream().sorted(Comparator.comparing(Candidate::origin)).toList());
            }).toList();
            // FileChannel may have treated the final interrupted read like an unreadable image.
            checkCancellation();
            return inventory;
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

        private void add(Map<Path, Candidate> found, Tool tool, Path file, Origin origin,
                         LeanToolchains.Selection elan) {
            checkCancellation();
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
                // Keep distinct installations, and distinct command names (e.g. TeX formats).
                // Prefer the first origin when the same command is linked into several bins.
                for (Path known : found.keySet()) {
                    if (file.getFileName().equals(known.getFileName())) {
                        try {
                            if (Files.isSameFile(known, real)) return;
                        } catch (IOException ignored) {
                            // A previously discovered installation may have disappeared.
                        }
                    }
                }
                BinaryInfo.inspect(real, WINDOWS).ifPresent(version -> found.put(file,
                        candidate(tool, file, real, origin, version, elan)));
            } catch (IOException ignored) {
                // A missing or inaccessible candidate does not block any unrelated research tool.
            }
        }
    }

    private static Candidate candidate(Tool tool, Path file, Path real, Origin origin, String version,
                                       LeanToolchains.Selection elan) {
        // A numeric Windows file version cannot express RC numbers or a nightly date.
        if (elan != null && elan.prerelease()) {
            return new Candidate(file, origin, elan.version(), "所属 Lean 工具链（预发布）");
        }
        if (!version.isEmpty()) {
            return new Candidate(file, origin, version, "文件版本");
        }
        if (elan != null) {
            return new Candidate(file, origin, elan.version(), "所属 Lean 工具链");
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
