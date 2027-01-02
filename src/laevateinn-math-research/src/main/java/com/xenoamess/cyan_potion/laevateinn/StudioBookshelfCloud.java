package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.reading.ItchAccountService;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchLibrary;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchLibrary.Book;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Only desktop controls may start a network request. Callbacks publish sanitized status on the game thread. */
final class StudioBookshelfCloud implements AutoCloseable {
    @FunctionalInterface
    interface Transfer {
        Path download(long account, Book book, ItchBookDownloads.DownloadUrl url, LongConsumer progress)
                throws IOException, InterruptedException;
    }

    record Services(ItchAccountService account, ItchLibrary library, Transfer transfer) {
        Services(ResearchSession room) {
            this(new ItchAccountService(room.profile, room.network), new ItchLibrary(room.network),
                    new ItchBookDownloads(room.profile, room.network)::download);
        }
    }

    private final ResearchSession room;
    private final ItchAccountService account;
    private final ItchLibrary library;
    private final Transfer transfer;
    private final Consumer<String> notice;
    private final Runnable changed;
    private Thread task;
    private boolean cancelling, disconnecting;
    private String progress = "";
    private int skipped;
    private List<Book> books = List.of();

    StudioBookshelfCloud(ResearchSession room, Services services, Consumer<String> notice, Runnable changed) {
        this.room = room;
        account = services.account();
        library = services.library();
        transfer = services.transfer();
        this.notice = notice;
        this.changed = changed;
    }

    List<Book> books() { return books; }
    boolean connected() { return account.connected(); }
    String username() { return account.username(); }
    boolean configured() { return account.configured(); }
    boolean remembered() { return account.remembered(); }
    boolean busy() { return task != null; }
    boolean cancellable() { return busy() && !disconnecting && !cancelling; }
    String progress() { return progress; }

    private String text(String key, Object... args) {
        return room.language.texts().format("bookshelf." + key, args);
    }

    @FunctionalInterface
    private interface Work {
        Runnable run() throws IOException, InterruptedException;
    }

    private void start(String label, Work work) {
        if (busy()) throw new IllegalStateException();
        cancelling = false;
        progress = text(label);
        notice.accept("");
        task = Thread.ofVirtual().name("bookshelf-itch").unstarted(() -> {
            Thread source = Thread.currentThread();
            try {
                Runnable result = work.run();
                finish(source, result);
            } catch (InterruptedException interrupted) {
                finish(source, () -> notice.accept(text("cancelled")));
            } catch (IOException | RuntimeException failed) {
                String key = failure(failed);
                finish(source, () -> notice.accept(text(key)));
            }
        });
        task.start();
    }

    private static String failure(Exception error) {
        if (error instanceof ItchAccountService.Failure auth) return switch (auth.reason()) {
            case UNCONFIGURED -> "offlineOnly";
            case BROWSER -> "browserFailed";
            case DENIED -> "denied";
            case TIMEOUT -> "timeout";
            case REVOKE -> "revokeFailed";
            case STORAGE -> "vaultFailed";
            default -> "loginFailed";
        };
        if (error instanceof ItchLibrary.AuthorizationRequired) return "expired";
        if (error instanceof ItchBookDownloads.Failure transfer) return switch (transfer.reason()) {
            case UNREADABLE -> "unreadable";
            case TOO_LARGE -> "tooLarge";
            case STORAGE -> "storageFailed";
            case INVALID -> "invalid";
            default -> "downloadFailed";
        };
        return "networkFailed";
    }

    private void finish(Thread source, Runnable result) {
        room.accountUpdate(() -> {
            if (task != source || room.quitting()) return;
            task = null;
            disconnecting = false;
            progress = "";
            if (cancelling) notice.accept(text("cancelled"));
            else result.run();
        });
    }

    private void update(Runnable paint) {
        Thread source = Thread.currentThread();
        room.accountUpdate(() -> {
            if (task == source && !cancelling && !room.quitting()) paint.run();
        });
    }

    void sync(boolean remember) {
        skipped = 0;
        start(connected() ? "syncing" : "connecting", () -> {
            if (!connected()) account.connect(remember);
            if (Thread.interrupted()) throw new InterruptedException();
            var result = library.sync(account.accessToken(), current -> update(() -> {
                skipped = current.unavailable();
                progress = text("checked", "count", current.checked(), "found", current.found(),
                        "skipped", current.unavailable());
                if (current.found() > books.size()) {
                    books = current.books();
                    changed.run();
                }
            }));
            return () -> {
                books = List.copyOf(result);
                changed.run();
                notice.accept(remember && !remembered() ? text("notSaved")
                        : text("synced", "count", books.size(), "skipped", skipped));
            };
        });
    }

    void disconnect() {
        disconnecting = true;
        books = List.of();
        changed.run();
        start("disconnecting", () -> {
            account.disconnect();
            return () -> notice.accept(text("disconnected"));
        });
    }

    void download(Book entry, Consumer<Path> complete) {
        start("downloading", () -> {
            long[] previous = {-1};
            Path directory = transfer.download(account.accountId(), entry,
                    () -> library.downloadUrl(account.accessToken(), entry), bytes -> {
                        // The HTTP client can report each buffer. Redraw only on a visible change.
                        long unit = entry.size() <= 0 ? bytes / 1_048_576 : (long) (100.0 * bytes / entry.size());
                        if (unit != previous[0]) {
                            previous[0] = unit;
                            update(() -> progress = text("downloading") + "  " +
                                    (entry.size() <= 0 ? unit + " MiB" : Math.min(100, unit) + "%"));
                        }
                    });
            return () -> complete.accept(directory);
        });
    }

    void cancel() {
        if (!cancellable()) return;
        cancelling = true;
        progress = text("cancelling");
        account.cancel();
        task.interrupt();
    }

    @Override public void close() {
        if (task != null) task.interrupt();
        task = null;
        account.close();
        books = List.of();
    }
}
