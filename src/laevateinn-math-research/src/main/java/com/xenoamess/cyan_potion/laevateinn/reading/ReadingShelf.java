package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** A local, offline view. Discovery and all mutations run in submission order on a single worker. */
public final class ReadingShelf implements AutoCloseable {
    public record Edition(Path file, String language, String format, int page, int pages, long lastRead) {
        String key(String book) {
            return book + "/" + language + "/" + format;
        }
    }

    public record Book(String id, String title, String author, long gameId, long uploadId, String channel,
                       String url, List<Edition> editions, boolean favorite, long lastRead) {
        public Book {
            editions = List.copyOf(editions);
        }

        public boolean studyNotes() {
            if (gameId == 0) return editions.stream().anyMatch(edition -> BookCatalog.notesFile(edition.file()));
            return gameId == ItchLibrary.NOTES_GAME && (ItchLibrary.notesUpload(uploadId)
                    || channel.startsWith("notes-") || title.startsWith("Notes from the Study "));
        }

        public boolean sample() {
            return studyNotes() && (uploadId == ItchLibrary.NOTES_SAMPLE || channel.equals("notes-sample")
                    || title.startsWith("Notes from the Study · Sample "));
        }

        private Book withMarks(ShelfStore.State state) {
            var updated = editions.stream().map(edition -> {
                var mark = state.progress().get(edition.key(id));
                return mark == null ? new Edition(edition.file, edition.language, edition.format, 0, 0, 0)
                        : new Edition(edition.file, edition.language, edition.format,
                        mark.page(), mark.pages(), mark.lastRead());
            }).sorted(Comparator.comparingLong(Edition::lastRead).reversed()
                    .thenComparing(Edition::language).thenComparing(Edition::format)).toList();
            return new Book(id, title, author, gameId, uploadId, channel, url, updated,
                    state.favorites().contains(id), updated.getFirst().lastRead);
        }
    }

    public record Snapshot(List<Book> books, List<Path> roots, int skipped) {
        public Snapshot {
            books = List.copyOf(books);
            roots = List.copyOf(roots);
        }

        Snapshot withMarks(ShelfStore.State state) {
            return new Snapshot(books.stream().map(book -> book.withMarks(state))
                    .sorted(Comparator.comparingLong(Book::lastRead).reversed()
                            .thenComparing(Book::title, String.CASE_INSENSITIVE_ORDER)
                            .thenComparing(Book::id)).toList(), roots, skipped);
        }

        private Book book(String id) throws IOException {
            return books.stream().filter(book -> book.id.equals(id)).findFirst()
                    .orElseThrow(() -> new IOException("Book is no longer on the shelf."));
        }
    }

    @FunctionalInterface
    private interface Operation {
        Snapshot run() throws IOException;
    }

    private final ShelfStore store;
    private final InstalledBooks.Locations locations;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("reading-shelf").factory());
    private volatile Snapshot current = new Snapshot(List.of(), List.of(), 0);

    public ReadingShelf(Path profile) {
        this(profile, Path.of(""));
    }

    public ReadingShelf(Path profile, Path installation) {
        this(profile, InstalledBooks.Locations.system(installation));
    }

    ReadingShelf(Path profile, InstalledBooks.Locations locations) {
        store = new ShelfStore(profile);
        this.locations = locations;
    }

    public static boolean supported(Path file) {
        return file != null && file.getFileName() != null && BookReader.supports(file.getFileName().toString());
    }

    public static Path checkedFile(Path file) throws IOException {
        Path path = file.toAbsolutePath();
        if (!supported(path) || !RecoveryFiles.inspect(path).attributes().isRegularFile() || !Files.isReadable(path)) {
            throw new IOException("Cannot read the selected book.");
        }
        return path;
    }

    public Snapshot snapshot() {
        return current;
    }

    public CompletableFuture<Snapshot> refresh() {
        return submit(() -> scan(store.read()));
    }

    public CompletableFuture<Snapshot> addRoot(Path directory) {
        return submit(() -> {
            Path path = directory.toAbsolutePath().normalize();
            if (!InstalledBooks.allowedRoot(path, store.profile()) || !ShelfStore.directory(path)) {
                throw new IOException("Choose a local book or itch installation folder.");
            }
            var state = store.update(data -> data.roots().add(path.toString()));
            return scan(state);
        });
    }

    public CompletableFuture<Snapshot> importFile(Path file) {
        return importFiles(List.of(file));
    }

    public CompletableFuture<Snapshot> importFiles(List<Path> files) {
        var selected = List.copyOf(files);
        return submit(() -> {
            var accepted = new ArrayList<String>();
            for (Path file : selected) {
                try {
                    accepted.add(checkedFile(file).toString());
                } catch (IOException unavailable) {
                    // Count rejected selections without discarding other, valid books.
                }
            }
            if (accepted.isEmpty()) throw new IOException("No supported book was selected.");
            var result = scan(store.update(data -> data.files().addAll(accepted)));
            return new Snapshot(result.books, result.roots, result.skipped + selected.size() - accepted.size());
        });
    }

    public CompletableFuture<Snapshot> downloaded(Path directory, long gameId, long uploadId, String title) {
        return downloaded(directory, gameId, uploadId, title, "");
    }

    public CompletableFuture<Snapshot> downloaded(Path directory, long gameId, long uploadId,
                                                  String title, String author) {
        return submit(() -> {
            Path path = directory.toAbsolutePath().normalize();
            if (gameId <= 0 || uploadId <= 0 || !store.downloadDirectory(path, gameId, uploadId)
                    || InstalledBooks.directFiles(path).isEmpty()) {
                throw new IOException("The downloaded book is unavailable.");
            }
            var download = new ShelfStore.Download(path.toString(), gameId, uploadId,
                    Objects.requireNonNullElse(title, ""), Objects.requireNonNullElse(author, ""));
            return scan(store.update(data -> data.downloads().put(gameId + "/" + uploadId, download)));
        });
    }

    public CompletableFuture<Snapshot> favorite(String bookId, boolean favorite) {
        return submit(() -> {
            current.book(bookId);
            return current.withMarks(store.update(data -> {
                if (favorite) data.favorites().add(bookId);
                else data.favorites().remove(bookId);
            }));
        });
    }

    /** The reader supplies zero-based page numbers. The edition last used sorts first. */
    public CompletableFuture<Snapshot> progress(String bookId, Path file, int page, int pages) {
        return submit(() -> {
            var book = current.book(bookId);
            var edition = book.editions.stream().filter(item -> item.file.equals(file)).findFirst()
                    .orElseThrow(() -> new IOException("The selected edition has changed."));
            if (page < 0 || page >= pages) throw new IOException("Invalid reading position.");
            return current.withMarks(store.update(data -> {
                long lastRead = data.progress().values().stream().mapToLong(ShelfStore.Mark::lastRead)
                        .max().orElse(0L);
                var mark = new ShelfStore.Mark(page, pages, Math.max(lastRead + 1, System.currentTimeMillis()));
                data.progress().put(edition.key(bookId), mark);
            }));
        });
    }

    private Snapshot scan(ShelfStore.State state) {
        return new InstalledBooks(store).scan(locations, state).withMarks(state);
    }

    private CompletableFuture<Snapshot> submit(Operation operation) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    current = operation.run();
                    return current;
                } catch (IOException failure) {
                    throw new CompletionException(failure);
                }
            }, worker);
        } catch (RejectedExecutionException closed) {
            return CompletableFuture.failedFuture(closed);
        }
    }

    @Override
    public void close() {
        worker.shutdown();
    }
}
