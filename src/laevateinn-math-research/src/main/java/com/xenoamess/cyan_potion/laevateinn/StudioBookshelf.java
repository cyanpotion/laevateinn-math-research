package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.reading.ItchLibrary;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Book;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Edition;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Snapshot;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Private books have a separate index, document, progress and controls from research papers. */
final class StudioBookshelf implements AutoCloseable {
    enum Tab { NOTES, ITCH, LOCAL, FAVORITES, RECENT }
    static final int ROWS = 6;
    private static final URI STORE = URI.create("https://xenoamess.itch.io/laevateinn-math-research");

    record Item(Book local, ItchLibrary.Book remote) {
        String id() { return local == null ? "upload/" + remote.uploadId() : local.id(); }
        String title() { return local == null ? remote.displayName() : local.title(); }
        String author() { return local == null ? remote.author() : local.author(); }
        boolean notes() { return local == null ? remote.bulletin() : local.studyNotes(); }
        boolean sample() { return local == null ? remote.sample() : local.sample(); }
        boolean favorite() { return local != null && local.favorite(); }
        List<Edition> versions() { return local == null ? List.of() : local.editions(); }

        int preferred(String language) {
            var versions = versions();
            if (local != null && local.lastRead() == 0) {
                for (int i = 0; i < versions.size(); i++) {
                    if (versions.get(i).language().equals(language)) return i;
                }
            }
            return 0;
        }

        boolean matches(String query) {
            return query.isEmpty() || title().toLowerCase(Locale.ROOT).contains(query)
                    || notes() && ("研究室手记 " + title()).toLowerCase(Locale.ROOT).contains(query)
                    || author().toLowerCase(Locale.ROOT).contains(query)
                    || remote != null && remote.title().toLowerCase(Locale.ROOT).contains(query)
                    || versions().stream().anyMatch(v -> v.file().getFileName().toString().toLowerCase(Locale.ROOT).contains(query));
        }
    }

    static List<Item> catalog(Tab tab, Snapshot snapshot, List<ItchLibrary.Book> remote, String search) {
        var uploads = new HashMap<Long, ItchLibrary.Book>();
        remote.forEach(book -> uploads.put(book.uploadId(), book));
        var listed = new HashSet<Long>();
        var result = new ArrayList<Item>();
        String query = search.strip().toLowerCase(Locale.ROOT);
        for (Book book : snapshot.books()) {
            var upload = uploads.get(book.uploadId());
            if (upload != null && upload.gameId() != book.gameId()) upload = null;
            if (upload != null) listed.add(book.uploadId());
            boolean include = switch (tab) {
                case NOTES -> book.studyNotes();
                case ITCH -> book.gameId() > 0;
                case LOCAL -> true;
                case FAVORITES -> book.favorite();
                case RECENT -> book.lastRead() > 0;
            };
            var item = new Item(book, upload);
            if (include && item.matches(query)) result.add(item);
        }
        for (var upload : remote) {
            if (tab != Tab.ITCH && !(tab == Tab.NOTES && upload.bulletin())) continue;
            var item = new Item(null, upload);
            if (listed.add(upload.uploadId()) && item.matches(query)) result.add(item);
        }
        return List.copyOf(result);
    }

    private boolean active, closed;
    private int saving;
    private Object visit;
    private ResearchSession room;
    private ReadingShelf shelf;
    private final Map<Path, Integer> positions = new HashMap<>();
    Function<ResearchSession, StudioBookshelfCloud.Services> services = StudioBookshelfCloud.Services::new;
    StudioBookshelfCloud cloud;
    private StudioBookReader reader;
    Tab tab = Tab.NOTES;
    List<Item> books = List.of();
    int selected, edition;
    String search = "", notice = "";
    private String saveWarning = "";
    private boolean scanning;

    boolean active() { return active; }
    boolean reading() { return reader != null; }
    boolean privateView() { return active && (reading() || !books.isEmpty() || !search.isEmpty() || cloud.connected()); }
    boolean scanning() { return scanning; }
    int listPage() { return selected / ROWS; }
    int listPages() { return (books.size() + ROWS - 1) / ROWS; }
    Item item() { return books.isEmpty() ? null : books.get(selected); }
    Edition version() { return item() == null || item().versions().isEmpty() ? null : item().versions().get(edition); }
    int preferred(Item item) { return item.preferred(room.language.texts().language()); }

    Map<String, Object> state() {
        if (!active) return Map.of("active", false);
        var result = new HashMap<String, Object>();
        result.put("active", true);
        result.put("tab", tab.name());
        result.put("busy", scanning || cloud.busy() || saving > 0 || reading() && reader.busy());
        result.put("count", books.size());
        result.put("listPage", books.isEmpty() ? 0 : listPage() + 1);
        result.put("listPages", listPages());
        result.put("editions", item() == null ? 0 : item().versions().size());
        result.put("edition", version() == null ? 0 : edition + 1);
        result.put("favorite", item() != null && item().favorite());
        result.put("reading", reading());
        result.put("page", !reading() || reader.pages == 0 ? 0 : reader.page + 1);
        result.put("pages", reading() ? reader.pages : 0);
        result.put("zoom", reading() ? reader.zoom : 0);
        result.put("offset", reading() ? reader.offset : 0);
        return result;
    }

    void paint(StudioCanvas c) {
        if (reading()) {
            reader.paint(c, StudioBookshelfView.title(c, item()), StudioBookshelfView.label(c, version()), saveWarning);
            StudioBookshelfView.editions(c, this, 1011, 811, 365);
        } else StudioBookshelfView.paint(c, this);
    }

    private String tr(String key) { return room.language.texts().get("bookshelf." + key); }

    private void open(ResearchSession session, boolean desktop) {
        if (shelf == null) {
            room = session;
            shelf = new ReadingShelf(room.profile, room.installation());
            cloud = new StudioBookshelfCloud(room, services.apply(room), value -> notice = value, this::refresh);
        }
        active = true;
        visit = new Object();
        refresh();
        if (!scanning) scan(shelf.refresh(), null, null);
        // Only a direct desktop visit may restore a player's explicitly remembered sign-in.
        if (desktop && cloud.remembered() && cloud.configured() && !cloud.busy() && !cloud.connected()) {
            cloud.sync(true);
        }
    }

    void leave() {
        if (reader != null) reader.close();
        reader = null;
        positions.clear();
        books = List.of();
        active = false;
        visit = null;
        search = "";
        notice = "";
    }

    @Override public void close() {
        closed = true;
        leave();
        if (cloud != null) cloud.close();
        if (shelf != null) shelf.close();
    }

    private void refresh() {
        // Hold edition order stable until the reader closes, even when a save moves the book to the top.
        if (!active || reading()) return;
        String keep = item() == null ? "" : item().id();
        Edition choice = version();
        books = catalog(tab, shelf.snapshot(), cloud.books(), search);
        int index = 0;
        for (int i = 0; i < books.size(); i++) {
            if (books.get(i).id().equals(keep)) { index = i; break; }
        }
        select(index);
        // A background sync or favorite toggle must not reset a manually chosen language.
        if (choice != null && item() != null && item().id().equals(keep)) {
            for (int i = 0; i < item().versions().size(); i++) {
                if (item().versions().get(i).file().equals(choice.file())) {
                    edition = i;
                    break;
                }
            }
        }
    }

    private void select(int index) {
        selected = index;
        edition = books.isEmpty() ? 0 : preferred(item());
    }

    private void browse(int index) {
        visit = new Object();
        select(index);
    }

    private void switchTo(Tab next) {
        visit = new Object();
        tab = next;
        search = "";
        books = List.of();
        notice = "";
        refresh();
    }

    private void scan(CompletableFuture<Snapshot> scan, ItchLibrary.Book download, Object openAfter) {
        scanning = true;
        notice = "";
        scan.whenComplete((snapshot, failed) -> room.accountUpdate(() -> {
            if (closed || room.quitting()) return;
            scanning = false;
            String previous = item() == null ? "" : item().id();
            refresh();
            if (failed != null) {
                notice = tr("scanFailed");
                return;
            }
            if (snapshot.skipped() > 0) notice = room.language.texts().format("bookshelf.skipped", "count", snapshot.skipped());
            if (download == null || visit != openAfter || reading()) return;
            search = "";
            refresh();
            // An archive can contain multiple volumes. Keep the selected issue when updating it.
            int first = -1;
            for (int i = 0; i < books.size(); i++) {
                Book book = books.get(i).local();
                if (book != null && book.gameId() == download.gameId() && book.uploadId() == download.uploadId()) {
                    if (first < 0) first = i;
                    if (book.id().equals(previous)) { first = i; break; }
                }
            }
            if (first >= 0) {
                select(first);
                read();
            }
        }));
    }

    private void choose(boolean directory) {
        Object origin = visit;
        var kind = directory ? StudioPathPicker.Kind.DIRECTORY : StudioPathPicker.Kind.DATA_FILES;
        StudioPathPicker.open(room, kind, (paths, warning) -> {
            if (visit != origin || room.quitting() || reading() || scanning) return;
            if (paths == null || warning != null && !warning.isBlank()) {
                notice = tr("scanFailed");
            } else if (!paths.isEmpty()) {
                switchTo(Tab.LOCAL);
                scan(directory ? shelf.addRoot(paths.getFirst()) : shelf.importFiles(paths), null, null);
            }
        });
    }

    private void download(ItchLibrary.Book book) {
        Object origin = visit;
        cloud.download(book, path -> scan(shelf.downloaded(path, book.gameId(), book.uploadId(),
                book.title(), book.author()), book, origin));
    }

    private void read() {
        visit = new Object();
        if (reader != null) reader.close();
        String id = item().id();
        Edition current = version();
        saveWarning = "";
        // Saving may reorder editions in the index. Keep their visible order and newest positions for this visit.
        int initial = positions.getOrDefault(current.file(), current.page());
        reader = new StudioBookReader(room, current, initial, (page, total) -> {
            positions.put(current.file(), page);
            saving++;
            shelf.progress(id, current.file(), page, total).whenComplete((snapshot, failed) -> room.accountUpdate(() -> {
                saving--;
                if (failed != null) saveWarning = notice = tr("saveFailed");
                refresh();
            }));
        });
    }

    private void back() {
        reader.close();
        reader = null;
        refresh();
    }

    private void favorite() {
        var book = item().local();
        saving++;
        shelf.favorite(book.id(), !book.favorite()).whenComplete((result, failed) -> room.accountUpdate(() -> {
            saving--;
            if (failed != null) notice = tr("saveFailed");
            refresh();
        }));
    }

    private void store() {
        Object origin = visit;
        Thread.startVirtualThread(() -> {
            try {
                Desktop.getDesktop().browse(STORE);
            } catch (IOException | RuntimeException | java.awt.AWTError unavailable) {
                room.accountUpdate(() -> { if (visit == origin) notice = tr("browserFailed"); });
            }
        });
    }

    boolean press(ResearchSession session, String id, boolean local) {
        if (!id.startsWith("bookshelf_")) return false;
        if (id.equals("bookshelf_open")) {
            open(session, local);
            return true;
        }
        if (!active) return false;
        if (reading() && reader.action(id)) return true;
        switch (id) {
            case "bookshelf_papers" -> leave();
            case "bookshelf_notes", "bookshelf_itch", "bookshelf_local", "bookshelf_favorites", "bookshelf_recent" ->
                    switchTo(Tab.valueOf(id.substring("bookshelf_".length()).toUpperCase(Locale.ROOT)));
            case "bookshelf_prev" -> browse((listPage() - 1) * ROWS);
            case "bookshelf_next" -> browse((listPage() + 1) * ROWS);
            case "bookshelf_edition_prev", "bookshelf_edition_next" -> {
                edition = Math.floorMod(edition + (id.endsWith("_next") ? 1 : -1), item().versions().size());
                if (reading()) read();
            }
            case "bookshelf_connect", "bookshelf_sync", "bookshelf_remember" ->
                    cloud.sync(id.equals("bookshelf_remember"));
            case "bookshelf_disconnect" -> cloud.disconnect();
            case "bookshelf_cancel" -> cloud.cancel();
            case "bookshelf_download" -> download(item().remote());
            case "bookshelf_import", "bookshelf_folder" -> choose(id.equals("bookshelf_folder"));
            case "bookshelf_refresh" -> scan(shelf.refresh(), null, null);
            case "bookshelf_store" -> store();
            case "bookshelf_search" -> room.editor.request(tr("findPrompt"), search, value -> {
                visit = new Object();
                search = value.strip().replaceAll("\\s+", " ");
                refresh();
            });
            case "bookshelf_clear" -> { search = ""; refresh(); }
            case "bookshelf_read" -> read();
            case "bookshelf_close" -> back();
            case "bookshelf_favorite" -> favorite();
            default -> {
                if (!id.startsWith("bookshelf_row_") && !id.startsWith("bookshelf_open_")) return false;
                int index = listPage() * ROWS + Integer.parseInt(id.substring(id.lastIndexOf('_') + 1));
                if (index != selected) browse(index);
                if (id.startsWith("bookshelf_open_")) {
                    if (item().local() == null) download(item().remote());
                    else read();
                }
            }
        }
        return true;
    }

    boolean key(ResearchSession session, String key) {
        if (!active || session != room) return false;
        if (reading()) {
            if (key.equals("ESCAPE")) { back(); return true; }
            return reader.action(switch (key) {
                case "LEFT", "PAGE_UP" -> "bookshelf_page_prev";
                case "RIGHT", "PAGE_DOWN", "SPACE", "ENTER" -> "bookshelf_page_next";
                case "UP" -> "bookshelf_up";
                case "DOWN" -> "bookshelf_down";
                case "ZOOM_IN" -> "bookshelf_zoom_in";
                case "ZOOM_OUT" -> "bookshelf_zoom_out";
                default -> key;
            });
        }
        switch (key) {
            case "ESCAPE" -> leave();
            case "TAB" -> switchTo(Tab.values()[(tab.ordinal() + 1) % Tab.values().length]);
            case "LEFT", "PAGE_UP" -> { if (listPage() > 0) browse((listPage() - 1) * ROWS); }
            case "RIGHT", "PAGE_DOWN" -> { if (listPage() + 1 < listPages()) browse((listPage() + 1) * ROWS); }
            case "UP" -> { if (selected > 0) browse(selected - 1); }
            case "DOWN" -> { if (selected + 1 < books.size()) browse(selected + 1); }
            case "ENTER", "SPACE" -> { if (version() != null) read(); }
            case "HOME" -> browse(0);
            case "END" -> browse(Math.max(0, books.size() - 1));
            default -> { return false; }
        }
        return true;
    }
}
