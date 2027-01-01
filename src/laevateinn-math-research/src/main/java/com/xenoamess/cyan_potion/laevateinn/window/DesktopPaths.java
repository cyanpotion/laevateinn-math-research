package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Keeps player data outside build inputs and restricts automation to its own run directory. */
public final class DesktopPaths implements AutoCloseable {
    static final Path DEFAULT_HOME = Path.of("src/laevateinn-math-research");
    // A desktop can change collections on a different thread while an automation bridge is open.
    private static final ConcurrentHashMap<Path, Path> AUTOMATED = new ConcurrentHashMap<>();
    private final Path profile;
    private final Path run;

    private DesktopPaths(Path profile, Path run) {
        this.profile = profile;
        this.run = run;
    }

    static Path defaultProfile() {
        return Path.of(System.getProperty("user.home"), ".laevateinn");
    }

    static Path steamProfile() {
        return steamProfile(System.getenv("LOCALAPPDATA"), Path.of(System.getProperty("user.home")),
                java.io.File.separatorChar == '\\');
    }

    static Path steamProfile(String local, Path home, boolean windows) {
        Path base = windows && local != null && !local.isBlank() && Path.of(local).isAbsolute()
                ? Path.of(local) : home.resolve(windows ? "AppData/Local" : ".local/share");
        return base.resolve("CyanPotion/Laevateinn").toAbsolutePath().normalize();
    }

    static void checkOptions(Path home, Path profile, Path session) {
        Path descriptor = absolute(session);
        Path run = descriptor.getParent();
        Path game = absolute(home);
        Path player = absolute(profile);
        if (run == null || run.getParent() == null || !below(game, run) || !below(player, run)
                || game.startsWith(descriptor) || player.startsWith(descriptor)
                || game.startsWith(player) || player.startsWith(game)
                || usesDesktopDefaults(game) || usesDesktopDefaults(player)) {
            throw new IllegalArgumentException("Use separate game and profile folders inside the session directory");
        }
    }

    static DesktopPaths open(Path gameHome, Path profile, Path session) throws IOException {
        Path game = absolute(gameHome);
        Path player = absolute(profile);
        Path run = null;
        if (session != null) {
            checkOptions(game, player, session);
            run = absolute(session).getParent();
            unredirected(run);
            unredirected(game);
            unredirected(player);
        }
        Path setting = checkLocation(game, player);
        Path shelf = game.resolve("researches");
        if (Files.exists(setting, NOFOLLOW_LINKS)) {
            try {
                shelf = Path.of(Preference.COLLECTION.read(player).orElseThrow(IOException::new));
            } catch (InvalidPathException malformed) {
                throw new IOException("论文目录设置无效。");
            }
        }
        checkShelf(game, player, shelf, run);
        if (run != null && AUTOMATED.putIfAbsent(player, run) != null) {
            throw new IOException("该测试档案已有自动化会话。");
        }
        return new DesktopPaths(player, run);
    }

    /** Includes native automation windows as well as headless sessions. */
    public static boolean automated(Path profile) {
        return AUTOMATED.containsKey(absolute(profile));
    }

    /**
     * Check the saved or newly selected collection before scanning it or updating the preference.
     *
     * @param gameHome installation directory
     * @param profile player data directory
     * @param collection absolute path of the proposed paper library
     * @throws IOException on an unsafe path or an inaccessible existing ancestor
     */
    public static void checkCollection(Path gameHome, Path profile, Path collection) throws IOException {
        Path game = absolute(gameHome);
        Path player = absolute(profile);
        Path root = AUTOMATED.get(player);
        if (root != null) {
            unredirected(game);
            unredirected(player);
        }
        checkLocation(game, player);
        checkShelf(game, player, collection, root);
    }

    private static Path checkLocation(Path game, Path player) throws IOException {
        checkPackage(absolute(DEFAULT_HOME), game);
        checkPackage(absolute(DEFAULT_HOME), player);
        checkPackage(game, player);
        Path setting = player.resolve("collection.txt");
        if (!Files.notExists(setting, NOFOLLOW_LINKS) && !Files.isRegularFile(setting, NOFOLLOW_LINKS)) {
            throw new IOException("请核对论文目录设置文件。");
        }
        return setting;
    }

    private static void checkShelf(Path game, Path player, Path collection, Path run) throws IOException {
        if (!collection.isAbsolute()) throw new IOException("论文目录需要绝对路径。");
        Path shelf = absolute(collection);
        if (run != null) {
            if (!below(shelf, run) || shelf.startsWith(player) || player.startsWith(shelf)
                    || usesDesktopDefaults(shelf)) {
                throw new IOException("自动化会话只能使用独立测试目录中的论文库。");
            }
            unredirected(shelf);
        }
        checkPackage(absolute(DEFAULT_HOME), shelf);
        checkPackage(game, shelf);
    }

    private static void checkPackage(Path base, Path path) throws IOException {
        if (reserved(base, path) || reserved(real(base), real(path))) {
            throw new IOException("请将个人资料和论文放在源码、构建输出、公共规范包和主笔工作目录以外。");
        }
    }

    private static boolean reserved(Path base, Path path) {
        return path.startsWith(base.resolve("src")) || path.startsWith(base.resolve("target"))
                || path.startsWith(base.resolve("math_research_public"))
                || path.startsWith(base.resolve("research-workspaces"));
    }

    // A descriptor's parent can also contain the normal desktop installation or player profile.
    private static boolean usesDesktopDefaults(Path path) {
        return path.startsWith(absolute(DEFAULT_HOME)) || path.startsWith(absolute(defaultProfile()))
                || path.startsWith(steamProfile()) || path.startsWith(steamProfile().resolveSibling("LaevateinnPapers"));
    }

    private static boolean below(Path path, Path parent) {
        return path.startsWith(parent) && !path.equals(parent);
    }

    private static Path absolute(Path path) {
        return path.toAbsolutePath().normalize();
    }

    // A new shelf or profile may not yet exist. Resolve every existing ancestor before trusting its location.
    private static Path real(Path path) throws IOException {
        Path existing = path;
        while (existing != null && Files.notExists(existing, NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new IOException("目录不可访问。");
        return existing.toRealPath().resolve(existing.relativize(path));
    }

    private static void unredirected(Path path) throws IOException {
        Path cursor = path.getRoot();
        for (Path part : path) {
            cursor = cursor.resolve(part);
            if (Files.notExists(cursor, NOFOLLOW_LINKS)) break;
            var attrs = Files.readAttributes(cursor, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther()) {
                throw new IOException("自动化目录含链接、重定向或非目录项。");
            }
        }
        if (!real(path).equals(path)) throw new IOException("自动化目录发生重定向。");
    }

    @Override public void close() {
        if (run != null) AUTOMATED.remove(profile, run);
    }
}
