package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;

/** All disk operations for a switch. Never publish a partially loaded shelf to the room. */
final class StudioCollectionSwitch {
    private StudioCollectionSwitch() { }

    record Shelf(List<Paper> papers, List<Notebook.Kind> kinds, int unavailable) {
        static Shelf read(Notebook notebook) throws IOException {
            record Item(Paper paper, Notebook.Kind kind) {}
            var batch = notebook.readShelf((entry, kind, run, origin) -> new Item(entry.paper(), kind));
            return new Shelf(batch.readable().stream().map(Item::paper).toList(),
                    batch.readable().stream().map(Item::kind).toList(), batch.unavailable().size());
        }
    }

    record Result(Notebook notebook, Shelf shelf, TopicPool.Inventory pool, StudioQueue.Selection queue,
                  StudioCareer career, String message) {}

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    /** Read-only. A missing old drive must not prevent an explicit move to an existing shelf. */
    static Prepared prepare(Path home, Path profile, Notebook source, Path path,
                            CollectionMigration.Verified copy) throws IOException {
        checkCancelled();
        if (!path.isAbsolute() || !Files.isDirectory(path)) throw new IOException("请核对盘符和论文目录。");
        DesktopPaths.checkCollection(home, profile, path);
        Object targetKey = RecoveryFiles.fileKey(path);
        var replacement = new Notebook(home, profile, path);
        var shelf = Shelf.read(replacement);
        Collection<String> exclusions;
        try {
            exclusions = source.topicShelf().localExclusions();
        } catch (IOException unavailable) {
            exclusions = null;
        }
        checkCancelled();
        var pool = replacement.topics().inventory();
        var queue = StudioQueue.readSelection(profile, path);
        // Bind the requested paths now. The room may wait before committing the prepared switch.
        Object sourceKey = copy == null ? null : RecoveryFiles.fileKey(source.collection());
        if (copy != null && !copy.matches(source.collection(), path)) throw new IOException("副本目录已变化。");
        checkCancelled();
        return new Prepared(home, profile, source, replacement, sourceKey, targetKey, shelf, pool, queue, exclusions, copy);
    }

    record Prepared(Path home, Path profile, Notebook source, Notebook replacement, Object sourceKey, Object targetKey,
                    Shelf shelf, TopicPool.Inventory pool, StudioQueue.Selection queue, Collection<String> exclusions,
                    CollectionMigration.Verified verified) {
        /** Enter only after the room has rechecked the current selection and accepted the switch. */
        Result commit(boolean verifiedCopy) throws IOException {
            checkCancelled();
            Path path = replacement.collection();
            boolean indexed = exclusions != null;
            if (indexed) {
                try {
                    source.topics().rememberShelf(exclusions);
                } catch (IOException unavailable) {
                    indexed = false;
                }
            }
            // Rehash both shelves once, after the room and scheduler handoff, outside the profile lock.
            if (verified != null && !path.equals(verified.verifyForSwitch(source.collection()))) {
                throw new IOException("副本目录已变化。");
            }
            // Waiting for another window's profile lock can outlast a drive disconnect or a selection change.
            Preference.COLLECTION.saveChecked(profile, path.toString(), current -> {
                Path selected = current.map(Path::of).orElse(home.resolve("researches"));
                DesktopPaths.checkCollection(home, profile, path);
                if (!source.collection().equals(selected.toAbsolutePath().normalize())
                        || !targetKey.equals(RecoveryFiles.fileKey(path))
                        || sourceKey != null && !sourceKey.equals(RecoveryFiles.fileKey(source.collection()))) {
                    throw new IOException("论文集合已变化。");
                }
                checkCancelled();
            });

            // The preference is durable. Optional refreshes cannot send the room back to the old shelf.
            String message = "已切换论文集合，旧目录和思维池中的关联保持不变。";
            boolean transfer = verifiedCopy && verified != null;
            if (transfer) {
                try {
                    var mark = StudioLibraryMark.load(profile, source.collection()).orElse(null);
                    if (mark != null) {
                        var copy = replacement.store().open(mark.paperId());
                        if (mark.edition() > copy.versions().size()
                                || copy.versions().get(mark.edition() - 1).pdf().isEmpty()) throw new IOException();
                        StudioLibraryMark.save(profile, path, mark.paperId(), mark.edition(), mark.page());
                        message = "新库与原库核对一致。已切换到新库并保留阅读位置。";
                    }
                } catch (IOException | RuntimeException unavailable) {
                    message = "已切换至新库。阅读位置无法核对，请从书架重新打开。";
                }
            }
            if (!indexed) message = "已切换论文集合。未能补记原集合的查重信息，请核对原稿和本机档案。";
            // A manual switch, including an old caller passing true without a verified copy,
            // must never transfer drafts. This runs on the worker, outside the preference lock.
            if (transfer) {
                int copied = 0, failed = 0;
                for (int i = 0; i < shelf.papers.size(); i++) {
                    var paper = shelf.papers.get(i);
                    if (shelf.kinds.get(i) != Notebook.Kind.NOTES || paper.versions().isEmpty()) continue;
                    try {
                        checkCancelled();
                        if (!sourceKey.equals(RecoveryFiles.fileKey(source.collection()))
                                || !targetKey.equals(RecoveryFiles.fileKey(path))) throw new IOException();
                        if (ProofStage.copyPending(source, replacement, home, profile, paper.id())) copied++;
                    } catch (IOException | RuntimeException unavailable) {
                        failed++;
                    }
                }
                if (copied > 0) message += "已接续 " + copied + " 篇的待审清单。";
                if (failed > 0) message += "有 " + failed + " 篇的证明草稿未能核对，请保留原库。";
            }
            var career = new StudioCareer(profile);
            try {
                career.refresh(replacement);
            } catch (IOException | RuntimeException unavailable) {
                message += "请稍后刷新生涯档案。";
            }
            return new Result(replacement, shelf, pool, queue, career, message);
        }
    }
}
