package com.xenoamess.cyan_potion.laevateinn.lesson;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook.digest;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * A local, edition-specific draft of the five lesson fields. No consent, manuscript, path,
 * workflow receipt or prompt is stored. Reopen after each edit to get a fresh snapshot.
 */
public final class LessonDraft {
    private static final String CATEGORY = "lesson-drafts";
    private static final int LIMIT = 40 * 1024;
    private static final String CONFLICT = "经验草稿或稿件已变化，请重新打开后核对。";
    private static final String INVALID = "无法核对本版经验草稿，请检查本机档案。";

    private final PaperStore papers;
    private final String paperId;
    private final int edition;
    private final Path gameHome;
    private final Path profile;
    private final String file;
    private final Snapshot state;

    private record Snapshot(String version, List<String> fields) {
        @Override public String toString() { return "Snapshot[local]"; }
    }

    private LessonDraft(Notebook notebook, String id, int edition, Path home, Path profile) throws IOException {
        this.papers = notebook.store();
        this.paperId = id;
        this.edition = edition;
        this.gameHome = home.toAbsolutePath().normalize();
        this.profile = profile.toAbsolutePath().normalize();
        this.file = filename();
        this.state = decode(ProfileFiles.read(this.profile, CATEGORY, file, LIMIT));
    }

    /** Read this copy's draft even if its shared lesson directory is unavailable. */
    public static LessonDraft open(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        return new LessonDraft(notebook, paperId, edition, gameHome, profile);
    }

    /** Opaque edit token, including when no draft exists. */
    public String version() { return state.version(); }

    /** No draft gives an empty list. Otherwise missing answers are represented by empty strings. */
    public List<String> fields() { return state.fields(); }

    /** Save a partially completed draft without contributing to the shared lesson library. */
    public void save(String expectedVersion, List<String> fields) throws IOException {
        update(expectedVersion, checked(fields));
    }

    /** Remove only the previewed draft. Retain a content-free revision to reject stale edits. */
    public void clear(String expectedVersion) throws IOException {
        if (!version().equals(expectedVersion)) throw new IOException(CONFLICT);
        if (!fields().isEmpty()) update(expectedVersion, List.of());
    }

    private String filename() throws IOException {
        String revision = LessonBook.archivedRevision(papers, paperId, edition);
        return digest(profile + "\0" + gameHome + "\0" + papers.open(paperId).directory()
                + "\0" + paperId + "\0" + revision) + ".txt";
    }

    private void update(String expected, List<String> answers) throws IOException {
        if (!version().equals(expected) || !filename().equals(file)
                || edition != papers.open(paperId).versions().size()) throw new IOException(CONFLICT);
        String body = UUID.randomUUID() + "\n" + String.join("\n", answers);
        byte[] data = (digest(file + "\n" + body) + "\n" + body).getBytes(UTF_8);
        ProfileFiles.update(profile, CATEGORY, file, current -> {
            if (!decode(current).version().equals(expected)) throw new IOException(CONFLICT);
            return data;
        });
    }

    private static List<String> checked(List<String> fields) throws IOException {
        if (fields == null || fields.size() != 5 || fields.stream().anyMatch(s -> s == null || s.length() > 2048)
                || fields.stream().allMatch(String::isBlank)) throw new IOException("请至少填写一项经验。");
        try {
            return fields.stream().map(value -> value.isBlank() ? "" : Lesson.checked(value)).toList();
        } catch (IllegalArgumentException invalid) {
            throw new IOException("请去除身份、路径和凭据，每项填写一行。");
        }
    }

    private Snapshot decode(Optional<byte[]> saved) throws IOException {
        if (saved.isEmpty()) return new Snapshot(digest(file + "\nabsent"), List.of());
        byte[] bytes = saved.get();
        if (bytes.length > LIMIT) throw new IOException(INVALID);
        String data = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        int header = data.indexOf('\n');
        int separator = data.indexOf('\n', header + 1);
        if (header != 64 || separator != 101) throw new IOException(INVALID);
        String version = data.substring(0, header);
        if (!digest(file + "\n" + data.substring(header + 1)).equals(version)) throw new IOException(INVALID);
        String text = data.substring(separator + 1);
        return new Snapshot(version, text.isEmpty() ? List.of() : checked(List.of(text.split("\n", -1))));
    }
}
