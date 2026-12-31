package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Read-only discovery of a legacy author workspace and the files that belong to its paper. */
public final class ProjectWorkspace {
    private static final Set<String> LOCAL = Set.of(
            PaperDirectory.STATE, ".paper.lock", ".author-tmp",
            ".git", ".hg", ".svn", ".bzr", ".jj",
            ".cache", ".lake", ".venv", "node_modules", "__pycache__", ".pytest_cache", ".mypy_cache",
            ".laevateinn", ".codex", "codex-home", "accounts", "send-accounts.json",
            "chatgpt-registration.json", "renewal.bin", ".renewal.lock", "proxy.tsv",
            ".ssh", ".aws", ".git-credentials", ".netrc", ".npmrc", ".env", "auth.json", "credentials.json");

    private ProjectWorkspace() {}

    /**
     * Probe the old installation-relative tree without creating it or its local state.
     * The lock check is momentary. Callers must check the source while reading it.
     */
    public static Optional<Path> locate(Path home, Path collection, String id) throws IOException {
        return PaperDirectory.locateLegacy(home, collection, id);
    }

    /** Adopt an existing installation workspace once. Never create one just to read a paper. */
    public static void prepare(Path home, Path collection, String id) throws IOException {
        var root = new PaperStore(collection).open(id).directory();
        if (Files.notExists(root.resolve("private/workspace"), LinkOption.NOFOLLOW_LINKS)
                && locate(home, collection, id).isPresent()) {
            try (var migrated = PaperDirectory.acquire(home, collection, id)) {
                if (!id.equals(migrated.id())) throw new IOException("无法核对论文工作目录。");
            }
        }
    }

    public static void checkIdle(Path paperDirectory) throws IOException {
        PaperDirectory.checkIdle(paperDirectory);
    }

    /** Filter validated slash-separated paths, including local metadata nested in copied projects. */
    public static boolean include(String relative) {
        for (String part : relative.toLowerCase(Locale.ROOT).split("/")) {
            if (LOCAL.contains(part) || part.startsWith(".env.") || part.endsWith(".pid")
                    || part.endsWith(".pyc") || part.startsWith("writing-") && part.endsWith(".tmp")) {
                return false;
            }
        }
        return true;
    }
}
