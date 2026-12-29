package com.xenoamess.cyan_potion.laevateinn.ideas;

import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.Evidence;
import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.Item;
import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.Page;
import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.Review;
import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.Source;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A fixed-size form binding for append-only evidence histories. No editor state is stored on disk. */
final class IdeaReviews {
    private IdeaReviews() {}

    @FunctionalInterface
    interface Edit {
        String save() throws IOException;
    }

    // Serialize the native form's read/check/append sequence across windows and game processes.
    // The book acquires its own write lock inside append.
    static String locked(Path profile, Edit edit) throws IOException {
        Path folder = profile.toAbsolutePath().normalize().resolve("conjectures");
        if (!RecoveryFiles.attributes(folder).isDirectory()) throw new IOException();
        try (var channel = FileChannel.open(folder.resolve("review.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock != null) return edit.save();
        } catch (OverlappingFileLockException busy) {
            // Another window is applying a decision.
        }
        return "未保存。其他窗口正在复核，请稍后重新打开猜想簿。";
    }

    // Only local findings and their decisions participate. Never include notes or another edition.
    private static List<Item> history(List<Page> pages, Source source) {
        var items = new ArrayList<Item>();
        var own = new HashSet<UUID>();
        // A book can record several items in the same millisecond. Keep append order
        // within each page and use a stable page order instead of display recency.
        for (var page : pages.stream().sorted(Comparator.comparing(Page::id)).toList()) {
            for (var item : page.history()) {
                if (item.change() instanceof Evidence e && source.equals(e.source())) {
                    own.add(item.id());
                    items.add(item);
                } else if (item.change() instanceof Review r && own.contains(r.evidenceId())) {
                    items.add(item);
                }
            }
        }
        items.sort(Comparator.comparingLong(Item::recordedAt));
        return items;
    }

    static String stamp(String ticket, List<Page> pages, Source source) {
        return stamp(ticket, history(pages, source));
    }

    private static String stamp(String ticket, List<Item> items) {
        var ids = new StringBuilder(ticket);
        for (var item : items) ids.append('/').append(item.id());
        return items.size() + "-" + UUID.nameUUIDFromBytes(ids.toString().getBytes(UTF_8));
    }

    static boolean allows(String stamp, String ticket, List<Page> pages, Source source, Review review) {
        if (!stamp.matches("[0-9]++-[0-9a-f-]{36}")) return false;
        var log = history(pages, source);
        int seen = 0;
        for (int i = 0; stamp.charAt(i) != '-'; i++) {
            long count = 10L * seen + stamp.charAt(i) - '0';
            if (count > log.size()) return false;
            seen = (int) count;
        }
        // A replacement archive or an ambiguous chronological prefix requires a fresh form.
        if (!stamp.equals(stamp(ticket, log.subList(0, seen)))) return false;
        boolean replay = false;
        for (var item : log.subList(seen, log.size())) {
            if (item.id().equals(review.evidenceId())) return false;
            if (item.change() instanceof Review r && r.evidenceId().equals(review.evidenceId())) {
                if (replay || !r.equals(review)) return false;
                replay = true;
            }
        }
        return true;
    }
}
