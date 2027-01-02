package com.xenoamess.cyan_potion.laevateinn.reading;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Only explicitly added locations, download metadata and reading marks go into the profile. */
final class ShelfStore {
    record Mark(int page, int pages, long lastRead) { }
    record Download(String path, long gameId, long uploadId, String title, String author) { }
    record State(int version, Set<String> roots, Set<String> files, Map<String, Download> downloads,
                 Set<String> favorites, Map<String, Mark> progress) {
        State {
            roots = new LinkedHashSet<>(roots);
            files = new LinkedHashSet<>(files);
            downloads = new LinkedHashMap<>(downloads);
            favorites = new LinkedHashSet<>(favorites);
            progress = new LinkedHashMap<>(progress);
        }

        State() {
            this(1, Set.of(), Set.of(), Map.of(), Set.of(), Map.of());
        }
    }

    private static final Object WRITER = new Object();
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Path folder;
    private final Path file;

    ShelfStore(Path profile) {
        folder = profile.toAbsolutePath().normalize().resolve("reading");
        file = folder.resolve("shelf.json");
    }

    Path profile() {
        return folder.getParent();
    }

    boolean downloadDirectory(Path path, long gameId, long uploadId) {
        Path cache = folder.resolve("downloads");
        if (!path.startsWith(cache) || !path.equals(path.normalize())) return false;
        Path relative = cache.relativize(path);
        return relative.getNameCount() == 4 && relative.getName(0).toString().matches("[1-9][0-9]*")
                && relative.getName(1).toString().equals(Long.toString(gameId))
                && relative.getName(2).toString().equals(Long.toString(uploadId))
                && !relative.getName(3).toString().startsWith(".") && directory(path);
    }

    static boolean directory(Path path) {
        try {
            return RecoveryFiles.attributes(path).isDirectory();
        } catch (IOException failure) {
            return false;
        }
    }

    static void ensureDirectory(Path path) throws IOException {
        try {
            if (!RecoveryFiles.attributes(path).isDirectory()) throw new IOException("Reading profile unavailable.");
        } catch (NoSuchFileException missing) {
            if (path.getNameCount() > 1) ensureDirectory(path.getParent());
            try {
                Files.createDirectory(path);
            } catch (FileAlreadyExistsException concurrent) {
                // A download, the shelf, or another window may have created the same profile folder.
            }
            if (!RecoveryFiles.attributes(path).isDirectory()) throw new IOException("Reading profile unavailable.");
        }
    }

    State read() throws IOException {
        try {
            var state = JSON.readValue(RecoveryFiles.read(file), State.class);
            if (state == null || state.version() != 1
                    || state.roots().contains(null) || state.files().contains(null)
                    || state.downloads().values().stream().anyMatch(item -> item == null || item.path() == null
                            || item.title() == null || item.author() == null || item.gameId() <= 0 || item.uploadId() <= 0)
                    || state.progress().values().stream().anyMatch(mark -> mark == null || mark.page() < 0
                            || mark.page() >= mark.pages() || mark.lastRead() <= 0)) {
                throw new IOException("Invalid reading profile.");
            }
            return state;
        } catch (NoSuchFileException missing) {
            return new State();
        }
    }

    State update(Consumer<State> change) throws IOException {
        synchronized (WRITER) {
            ensureDirectory(folder);
            Path guard = folder.resolve("shelf.lock");
            try (var channel = FileChannel.open(guard, WRITE, CREATE, NOFOLLOW_LINKS);
                 var lock = RecoveryFiles.awaitLock(channel)) {
                if (!lock.isValid() || !RecoveryFiles.inspect(guard).attributes().isRegularFile()) {
                    throw new IOException("Cannot lock the reading profile.");
                }
                State state = read();
                change.accept(state);
                Path next = Files.createTempFile(folder, ".shelf-", ".json");
                try {
                    try (var stream = Files.newOutputStream(next, WRITE, NOFOLLOW_LINKS)) {
                        JSON.writeValue(stream, state);
                    }
                    Files.move(next, file, ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(next);
                }
                return state;
            }
        }
    }
}
