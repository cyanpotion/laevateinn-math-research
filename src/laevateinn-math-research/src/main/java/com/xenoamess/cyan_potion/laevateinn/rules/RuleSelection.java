package com.xenoamess.cyan_potion.laevateinn.rules;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelectionStore.Entry;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelectionStore.State;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleManifest.require;

/** Local-only rule settings for a player. Neither the path nor the previews belong in a model request. */
public final class RuleSelection {
    private static final String CHANGED = "规范目录、文件或核准内容已变化，请重新预览。";
    private static final String DIRECTORY = "请选择独立、可读取且未重定向的本机规范目录。";
    private final Path home;
    private final Path profile;

    /** Bind a local settings panel to one game installation and player profile. */
    public RuleSelection(Path home, Path profile) {
        this.home = home.toAbsolutePath().normalize();
        this.profile = profile.toAbsolutePath().normalize();
    }

    /** Last saved ranges, including stale ranges which must be rechecked before use. */
    public record Status(Path root, Map<String, String> approvals) {
        /** Make local settings immutable. */
        public Status { approvals = Map.copyOf(approvals); }
        /** Whether this player selected a private directory. */
        public boolean isPrivate() { return root != null; }
        @Override public String toString() { return "Status[private=" + isPrivate() + "]"; }
    }

    /** Read the last choice without opening documents or running any tools. */
    public Status status() throws IOException {
        var state = RuleSelectionStore.read(profile);
        var approvals = new TreeMap<String, String>();
        state.approvals().forEach((file, entry) -> approvals.put(file, entry.ranges()));
        return new Status(state.root(), approvals);
    }

    /** Choose a directory without importing prior approvals, even if reselecting the same path. */
    public void choosePrivate(Path root) throws IOException {
        RuleSelectionStore.select(profile, root, identity(root));
    }

    /** Explicitly forget the private choice and approvals, including an unreadable settings record. */
    public void useBundled() throws IOException {
        try {
            if (RuleSelectionStore.read(profile).root() == null) return;
        } catch (IOException damaged) {
            // An explicit reset can repair an unreadable record.
        }
        RuleSelectionStore.select(profile, null, "");
    }

    /** Only a preview returned by this API can be confirmed. Never log the preview text. */
    public static final class Preview {
        private final State state;
        private final String file;
        private final String ranges;
        private final RuleLoader.Excerpts excerpts;

        private Preview(State state, String file, String ranges, RuleLoader.Excerpts excerpts) {
            this.state = state;
            this.file = file;
            this.ranges = ranges;
            this.excerpts = excerpts;
        }

        /** Relative source path for the local panel. */
        public String file() { return file; }
        /** Ordered one-based ranges for this document. */
        public String ranges() { return ranges; }
        /** SHA-256 of the entire file as read for this preview. */
        public String digest() { return excerpts.digest(); }
        /** Exact proposed excerpts, separated as in the private loader. */
        public String text() { return String.join("\n\n", excerpts.blocks()); }
        @Override public String toString() { return "Preview[redacted]"; }
    }

    /** Preview selected lines, for example "2,4-8". This does not grant permission. */
    public Preview preview(String file, String ranges) throws IOException {
        var before = state();
        require(before.root() != null, "请先选择私人规范目录。");
        var excerpts = RuleLoader.preview(before.root(), before.identity(), file, ranges);
        require(before.equals(state()), CHANGED);
        return new Preview(before, file, ranges, excerpts);
    }

    /** Replace a single file's approvals only if the preview, source and prior settings still agree. */
    public void approve(Preview preview) throws IOException {
        require(preview != null && preview.state.equals(state()), CHANGED);
        var current = preview(preview.file, preview.ranges);
        require(preview.state.equals(current.state) && preview.excerpts.equals(current.excerpts), CHANGED);
        var prior = preview.state.approvals().get(preview.file);
        if (prior != null && preview.excerpts.excerptDigest().equals(prior.excerptDigest())) return;
        var next = new HashMap<>(preview.state.approvals());
        next.put(preview.file, new Entry(preview.digest(), preview.ranges, preview.excerpts.excerptDigest()));
        RuleSelectionStore.save(profile, preview.state, next);
    }

    /** Withdraw permission without relying on the continued availability of a private file. */
    public void revoke(String file) throws IOException {
        var before = RuleSelectionStore.read(profile);
        var next = new HashMap<>(before.approvals());
        require(next.remove(file) != null, "请指定已核准的规范文件。");
        RuleSelectionStore.save(profile, before, next);
    }

    State state() throws IOException {
        var current = RuleSelectionStore.read(profile);
        if (current.root() != null) require(identity(current.root()).equals(current.identity()), CHANGED);
        return current;
    }

    private String identity(Path root) throws IOException {
        var bundled = home.resolve("math_research_public");
        require(root != null && root.isAbsolute() && root.getParent() != null && root.normalize().equals(root)
                && !root.startsWith(profile) && !profile.startsWith(root)
                && !root.startsWith(bundled) && !bundled.startsWith(root)
                && !root.startsWith(home.resolve("researches")), DIRECTORY);
        try {
            require(RecoveryFiles.attributes(root).isDirectory(), DIRECTORY);
            return RuleLoader.sha256(RecoveryFiles.fileKey(root).toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | SecurityException unavailable) {
            throw new IOException(DIRECTORY);
        }
    }
}
