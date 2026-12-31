package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** Project records supersede the exact local profile record on the first successful edit. */
final class ProjectDeskRecords {
    enum Kind {
        TIMES("desk-times"), ACTIVITY("desk-activity");

        final String category;

        Kind(String category) { this.category = category; }
    }

    record Target(Path directory, String scope, boolean project) {
        String header(String body) {
            return (project ? "v2\t" : "v1\t") + StudioReadTools.hash((scope + "\n" + body).getBytes(US_ASCII)) + "\n";
        }
    }

    record Current(Target source, byte[] bytes) {}

    @FunctionalInterface
    interface Edit {
        byte[] apply(Target destination, Current current) throws IOException;
    }

    private final Kind kind;
    private final PaperStore papers;
    private final String paperId;
    private final Target legacy;
    private Object paperKey;

    ProjectDeskRecords(Path profile, Path collection, String paperId, Kind kind) throws IOException {
        Path player = StudioDeskTimes.absolute(profile);
        legacy = new Target(player, StudioDeskTimes.scope(player, collection, paperId, kind.category), false);
        this.kind = kind;
        this.paperId = paperId;
        papers = new PaperStore(collection);
    }

    private Target target() throws IOException {
        if (!papers.exists(paperId)) {
            if (paperKey != null) throw new IOException("本篇论文已移出原集合，请重新打开。");
            return legacy;
        }
        // The permanent ID survives directory renames. Ambiguous or damaged projects must not
        // divert writes to a profile, nor may an open writer follow a replacement directory.
        Path paper = papers.open(paperId).directory();
        Object key = RecoveryFiles.fileKey(paper);
        if (paperKey != null && !paperKey.equals(key)) throw new IOException("论文目录已变化，请重新打开。");
        RecoveryFiles.fileKey(paper.resolve("paper.json"));
        paperKey = key;
        return project(paper);
    }

    private Target project(Path paper) {
        String scope = StudioReadTools.hash(("project-desk-v2\0" + kind.category + "\0" + paperId).getBytes(US_ASCII));
        return new Target(paper.resolve("private/desk"), scope, true);
    }

    private Current load(Target target) throws IOException {
        var bytes = switch (kind) {
            case TIMES -> ProfileFiles.readDeskTimes(target.directory, target.scope);
            case ACTIVITY -> ProfileFiles.readDeskActivity(target.directory, target.scope);
        };
        return new Current(target, bytes.orElse(null));
    }

    Current read() throws IOException {
        var current = load(target());
        return current.source.project && current.bytes == null ? load(legacy) : current;
    }

    /** Check a paper from the caller's shelf scan without opening every paper again. */
    static boolean pendingAdoption(Path profile, Path collection, PaperStore.Paper paper) throws IOException {
        if (!StudioDeskTimes.absolute(collection).equals(paper.directory().getParent())) {
            throw new IOException("请核对论文所在的集合。");
        }
        RecoveryFiles.fileKey(paper.directory().resolve("paper.json"));
        for (Kind kind : Kind.values()) {
            var records = new ProjectDeskRecords(profile, collection, paper.id(), kind);
            if (!records.present(records.project(paper.directory())) && records.present(records.legacy)) return true;
        }
        return false;
    }

    /** On opening or exporting an older paper, validate both old records before creating either file. */
    static void adopt(Path profile, Path collection, String paperId) throws IOException {
        record Adoption(ProjectDeskRecords records, Target target, Current seed, byte[] value) {}
        var pending = new ArrayList<Adoption>();
        for (Kind kind : Kind.values()) {
            var records = new ProjectDeskRecords(profile, collection, paperId, kind);
            var target = records.target();
            if (!target.project) return;
            var seed = records.seed(target);
            if (seed == null || seed.bytes == null) continue;
            byte[] rebound = switch (kind) {
                case TIMES -> StudioDeskTimes.rebind(target, seed);
                case ACTIVITY -> StudioDeskActivity.rebind(target, seed);
            };
            pending.add(new Adoption(records, target, seed, rebound));
        }
        for (var item : pending) {
            try {
                item.records().update(item.target(), item.seed(), (target, current) -> {
                    if (current.source.project) throw new AlreadyAdopted();
                    return item.value();
                });
            } catch (AlreadyAdopted ignored) {
                // Another window populated the record while the old bytes were being validated.
            }
        }
    }

    private static final class AlreadyAdopted extends IOException {}

    private boolean present(Target target) throws IOException {
        try {
            var file = target.directory.resolve(kind.category).resolve(target.scope + ".tsv");
            if (!RecoveryFiles.inspect(file).attributes().isRegularFile()) throw new IOException("请核对研究记录文件。");
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    // Read the legacy snapshot outside the edit lock and only when the project file is absent.
    // A concurrent first writer wins under the project lock, so the snapshot is never appended twice.
    private Current seed(Target target) throws IOException {
        return target.project && !present(target) ? load(legacy) : null;
    }

    void update(Edit edit) throws IOException {
        var destination = target();
        update(destination, seed(destination), edit);
    }

    private void update(Target destination, Current seed, Edit edit) throws IOException {
        // ProfileFiles may create missing parents. Only private/desk and its children may
        // need creation, never the project that was inspected before preparing an adoption.
        if (destination.project) requirePaper(destination);
        ProfileFiles.Edit merge = bytes -> {
            if (destination.project) {
                requirePaper(destination);
                if (bytes.isEmpty()) {
                    if (seed == null) throw new IOException("本篇研究记录已变化，请重新打开。");
                    return edit.apply(destination, seed);
                }
            }
            return edit.apply(destination, new Current(destination, bytes.orElse(null)));
        };
        switch (kind) {
            case TIMES -> ProfileFiles.updateDeskTimes(destination.directory, destination.scope, merge);
            case ACTIVITY -> ProfileFiles.updateDeskActivity(destination.directory, destination.scope, merge);
        }
    }

    private void requirePaper(Target target) throws IOException {
        Path paper = target.directory.getParent().getParent();
        if (!paperKey.equals(RecoveryFiles.fileKey(paper))) throw new IOException("论文目录已变化，请重新打开。");
        RecoveryFiles.fileKey(paper.resolve("paper.json"));
    }
}
