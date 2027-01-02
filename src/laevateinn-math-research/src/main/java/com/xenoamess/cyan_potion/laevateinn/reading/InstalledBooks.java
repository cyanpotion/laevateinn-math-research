package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** One scan. Only user-selected folders allow loose files. Automatic locations require receipts. */
final class InstalledBooks {
    record Locations(Path installation, Path client, boolean windowsDrives) {
        static Locations system(Path installation) {
            String override = System.getProperty("laevateinn.reading.apps", "");
            if (!override.isBlank()) return new Locations(Path.of(override).toAbsolutePath().normalize(), null, false);
            String home = System.getProperty("user.home");
            String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
            Path client;
            if (os.startsWith("windows")) {
                client = Path.of(System.getenv().getOrDefault("APPDATA", home + "/AppData/Roaming"), "itch");
            } else if (os.contains("mac")) {
                client = Path.of(home, "Library/Application Support/itch");
            } else {
                client = Path.of(System.getenv().getOrDefault("XDG_CONFIG_HOME", home + "/.config"), "itch");
            }
            return new Locations(installation.toAbsolutePath().normalize(), client, os.startsWith("windows"));
        }
    }

    private final ShelfStore store;
    private final BookCatalog catalog = new BookCatalog();
    private final Set<Path> roots = new LinkedHashSet<>();
    private final Set<Path> packages = new LinkedHashSet<>();
    private int skipped;

    InstalledBooks(ShelfStore store) {
        this.store = store;
    }

    Snapshot scan(Locations locations, ShelfStore.State state) {
        automatic(locations);
        for (var value : state.roots()) {
            try {
                root(Path.of(value), true);
            } catch (InvalidPathException invalid) {
                skipped++;
            }
        }
        for (var download : state.downloads().values()) {
            try {
                Path folder = Path.of(download.path());
                if (!store.downloadDirectory(folder, download.gameId(), download.uploadId())) {
                    skipped++;
                    continue;
                }
                var files = directFiles(folder);
                if (files.isEmpty()) skipped++;
                catalog.downloaded(new ItchReceipt(download.gameId(), download.uploadId(), download.title(),
                        download.author(), "", "", files, 0));
            } catch (IOException | InvalidPathException unavailable) {
                skipped++;
            }
        }
        for (var file : state.files()) {
            try {
                Path path = Path.of(file);
                if (!path.isAbsolute()) throw new IOException("Missing location.");
                catalog.local(List.of(ReadingShelf.checkedFile(path)));
            } catch (IOException | InvalidPathException unavailable) {
                skipped++;
            }
        }
        return new Snapshot(catalog.books(), List.copyOf(roots), skipped);
    }

    private void automatic(Locations locations) {
        if (locations.client() == null) {
            root(locations.installation(), false);
            return;
        }
        Path install = locations.installation();
        // A packaged launcher can live below the directory tracked by itch.
        for (Path path = install; path != null && path.getNameCount() > 1; path = path.getParent()) {
            if (receiptExists(path)) {
                root(path.getParent(), false);
                break;
            }
        }
        Path client = locations.client();
        root(client.resolve("apps"), false);
        try {
            for (var path : ItchReceipt.preferences(client.resolve("preferences.json"))) root(path, false);
        } catch (NoSuchFileException absent) {
            // The itch client and its preferences are both optional.
        } catch (IOException invalid) {
            skipped++;
        }
        // Recent clients may keep custom locations outside preferences.json. Probe only
        // this exact conventional path. Never enumerate drive contents or open butler.db.
        if (locations.windowsDrives()) {
            for (Path drive : fixedDrives()) root(drive.resolve("itch/apps"), false);
        }
    }

    // Do not touch mapped network shares, optical drives or removable media during a background refresh.
    @SuppressWarnings("restricted")
    private static List<Path> fixedDrives() {
        final int fixedDrive = 3;
        var drives = new ArrayList<Path>();
        try (var arena = Arena.ofConfined()) {
            var kernel = SymbolLookup.libraryLookup("Kernel32.dll", arena);
            var type = Linker.nativeLinker().downcallHandle(kernel.find("GetDriveTypeW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            for (Path drive : FileSystems.getDefault().getRootDirectories()) {
                var name = arena.allocateFrom(drive.toString(), StandardCharsets.UTF_16LE);
                if ((int) type.invokeExact(name) == fixedDrive) drives.add(drive);
            }
        } catch (Throwable unavailable) {
            if (unavailable instanceof VirtualMachineError fatal) throw fatal;
            // The current installation, preferences, and explicit selections remain available.
        }
        return drives;
    }

    static boolean allowedRoot(Path path, Path profile) {
        Path home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        return path.isAbsolute() && path.getNameCount() > 0 && !path.startsWith(profile)
                && !home.startsWith(path) && !path.getFileName().toString().startsWith(".");
    }

    private void root(Path path, boolean manual) {
        if (!allowedRoot(path, store.profile()) || !ShelfStore.directory(path)) {
            if (manual) skipped++;
            return;
        }
        if (!roots.add(path) && !manual) return;
        if (receiptExists(path)) {
            install(path);
            return;
        }
        try {
            Path apps = path.resolve("apps");
            if (!path.getFileName().toString().equalsIgnoreCase("apps") && ShelfStore.directory(apps)) {
                root(apps, false);
            }
            List<Path> children = children(path);
            for (Path child : children) {
                if (allowedRoot(child, store.profile()) && receiptExists(child)) install(child);
            }
            if (manual) catalog.local(booksIn(children));
        } catch (IOException unavailable) {
            skipped++;
        }
    }

    private static boolean receiptExists(Path path) {
        try {
            return RecoveryFiles.attributes(ItchReceipt.file(path)).isRegularFile();
        } catch (IOException unavailable) {
            return false;
        }
    }

    private void install(Path path) {
        if (!packages.add(path)) return;
        try {
            var receipt = ItchReceipt.read(path);
            skipped += receipt.skipped();
            catalog.installed(receipt);
        } catch (IOException corrupt) {
            skipped++;
        }
    }

    private static List<Path> children(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.sorted().toList();
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    static List<Path> directFiles(Path directory) throws IOException {
        return booksIn(children(directory));
    }

    private static List<Path> booksIn(List<Path> entries) {
        List<Path> files = new ArrayList<>();
        for (Path path : entries) {
            if (!ReadingShelf.supported(path) || path.getFileName().toString().startsWith(".")) continue;
            try {
                files.add(ReadingShelf.checkedFile(path));
            } catch (IOException unavailable) {
                // Ignore links, directories and files removed while listing the folder.
            }
        }
        return files;
    }
}
