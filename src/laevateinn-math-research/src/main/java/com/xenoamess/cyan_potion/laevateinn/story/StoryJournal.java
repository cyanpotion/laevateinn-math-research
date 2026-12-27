package com.xenoamess.cyan_potion.laevateinn.story;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Chapter;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Choice;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Page;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * Profile-local bookmark and first completions. No manuscript, player text, account, or research
 * operation is needed to read a chapter. Replays use a separate, ephemeral cursor.
 */
public final class StoryJournal {
    private static final String CATEGORY = "story";
    private static final String FILE = "notebook.json";
    private static final int LIMIT = 8192;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .build();

    private record Stamp(String chapter, String day, boolean skipped) {}
    private record Cursor(int page, int choice) {
        static final Cursor START = new Cursor(0, -1);
    }
    private record Progress(int schema, List<Stamp> read, Cursor bookmark, String offeredOn, List<String> kept) {
        static final Progress EMPTY = new Progress(1, List.of(), Cursor.START, "", List.of());
    }

    private final Path profile;
    private final Clock clock;
    private final RandomGenerator random;
    private Progress record = Progress.EMPTY;
    private Cursor cursor = Cursor.START;
    private double affection;
    private int papers;
    private Chapter scene, invitation;
    private boolean checkedThisSession;

    public StoryJournal(Path profile) {
        this(profile, Clock.systemDefaultZone(), RandomGenerator.getDefault());
    }

    StoryJournal(Path profile, Clock clock, RandomGenerator random) {
        this.profile = profile.toAbsolutePath().normalize();
        this.clock = clock;
        this.random = random;
    }

    /** Supply both readings from the same career snapshot. A fractional point never rounds up. */
    public void open(double affection, int papers, boolean spontaneous) throws IOException {
        if (!Double.isFinite(affection) || affection < 0 || papers < 0) throw new IllegalArgumentException();
        close();
        this.affection = affection;
        this.papers = papers;
        invitation = null;
        record = Progress.EMPTY;
        record = decode(ProfileFiles.read(profile, CATEGORY, FILE, LIMIT));
        if (checkedThisSession || !spontaneous) return;
        checkedThisSession = true;
        var today = LocalDate.now(clock);
        if (!record.offeredOn.isEmpty()
                && ChronoUnit.DAYS.between(LocalDate.parse(record.offeredOn), today) < 7) return;
        if (random.nextInt(4) != 0) return;
        var candidates = StoryBook.moments().stream()
                .filter(c -> c.threshold() <= affection && !kept(c)).toList();
        if (candidates.isEmpty()) return;
        // Reserve the offer first. Closing the room does not queue it for the next session.
        save(new Progress(1, record.read, record.bookmark, today.toString(), record.kept));
        invitation = candidates.get(random.nextInt(candidates.size()));
    }

    public double affection() { return affection; }
    public int papers() { return papers; }
    public Chapter scene() { return scene; }
    public boolean moment() { return scene != null && StoryBook.moments().contains(scene); }
    public Chapter invitation() { return invitation; }
    public boolean kept(Chapter chapter) { return record.kept.contains(chapter.id()); }
    public int page() { return cursor.page; }
    public boolean replying() { return cursor.choice >= 0; }
    public boolean read(int index) { return index >= 0 && index < record.read.size(); }
    public boolean ended() { return record.read.size() == StoryBook.chapters().size(); }

    /** The two bookmarks celebrate distinct papers. Affection alone cannot unlock them. */
    public boolean available(int index) {
        if (index < 0 || index >= StoryBook.chapters().size() || index > record.read.size()) return false;
        // A restored notebook can outlive the career snapshot that unlocked a first reading.
        if (read(index)) return true;
        var chapter = StoryBook.chapters().get(index);
        return switch (chapter.id()) {
            case "bookmarks", "ending" -> papers >= chapter.threshold();
            default -> affection >= chapter.threshold();
        };
    }

    public boolean bookmarked(int index) {
        return index == record.read.size() && !record.bookmark.equals(Cursor.START);
    }

    public void begin(int index) {
        if (scene != null || !available(index)) throw new IllegalStateException();
        scene = StoryBook.chapters().get(index);
        cursor = read(index) ? Cursor.START : record.bookmark;
    }

    public void beginMoment(Chapter chapter) {
        if (scene != null || !StoryBook.moments().contains(chapter)
                || !(chapter.equals(invitation) || kept(chapter))) throw new IllegalStateException();
        if (chapter.equals(invitation)) invitation = null;
        scene = chapter;
        cursor = Cursor.START;
    }

    /** The room checks birthday eligibility. This insert never consumes a random invitation or bookmark. */
    public void beginBirthday(Chapter chapter) {
        if (scene != null || !"birthday".equals(chapter.id())) throw new IllegalStateException();
        scene = chapter;
        cursor = Cursor.START;
    }

    public Page line() {
        var page = scene.pages().get(cursor.page);
        return replying() ? new Page("莱雯婷", page.choices().get(cursor.choice).reply(), List.of()) : page;
    }

    public boolean last() {
        return cursor.page == scene.pages().size() - 1;
    }

    public void choose(int index) throws IOException {
        List<Choice> choices = line().choices();
        if (index < 0 || index >= choices.size()) throw new IllegalStateException();
        move(new Cursor(cursor.page, index));
    }

    public void next() throws IOException {
        if (!line().choices().isEmpty() || last()) throw new IllegalStateException();
        move(new Cursor(cursor.page + 1, -1));
    }

    private boolean firstReading() {
        return scene != null && !ended() && StoryBook.chapters().get(record.read.size()).equals(scene);
    }

    private void move(Cursor next) throws IOException {
        if (firstReading()) save(new Progress(1, record.read, next, record.offeredOn, record.kept));
        cursor = next;
    }

    /** Only explicit completion or skipping advances the main story. */
    public void finish(boolean skip) throws IOException {
        if (scene == null || !skip && !last()) throw new IllegalStateException();
        if (firstReading()) {
            var history = new ArrayList<>(record.read);
            history.add(new Stamp(scene.id(), LocalDate.now(clock).toString(), skip));
            save(new Progress(1, history, Cursor.START, record.offeredOn, record.kept));
        }
        close();
    }

    public void keep() throws IOException {
        if (!moment() || !last() || kept(scene)) throw new IllegalStateException();
        var kept = new ArrayList<>(record.kept);
        kept.add(scene.id());
        save(new Progress(1, record.read, record.bookmark, record.offeredOn, kept));
        close();
    }

    /** Defer without marking a chapter read. Its first-reading bookmark is already on disk. */
    public void close() {
        scene = null;
        cursor = Cursor.START;
    }

    private void save(Progress next) throws IOException {
        ProfileFiles.update(profile, CATEGORY, FILE, bytes -> {
            if (!decode(bytes).equals(record)) throw new IOException("笔记本已在别处翻动，请重新打开。");
            return JSON.writeValueAsBytes(next);
        });
        record = next;
    }

    private static Progress decode(Optional<byte[]> saved) throws IOException {
        if (saved.isEmpty()) return Progress.EMPTY;
        try {
            if (saved.get().length > LIMIT) throw new IOException();
            Progress data = JSON.readValue(saved.get(), Progress.class);
            var chapters = StoryBook.chapters();
            if (data.schema != 1 || data.read.size() > chapters.size()
                    || new HashSet<>(data.kept).size() != data.kept.size()) throw new IOException();
            for (int i = 0; i < data.read.size(); i++) {
                Stamp stamp = data.read.get(i);
                if (!chapters.get(i).id().equals(stamp.chapter)) throw new IOException();
                LocalDate.parse(stamp.day);
            }
            if (!data.offeredOn.isEmpty()) LocalDate.parse(data.offeredOn);
            for (String id : data.kept) {
                if (StoryBook.moments().stream().noneMatch(c -> c.id().equals(id))) throw new IOException();
            }
            if (!data.bookmark.equals(Cursor.START)) {
                var page = chapters.get(data.read.size()).pages().get(data.bookmark.page);
                if (data.bookmark.choice < -1 || data.bookmark.choice >= page.choices().size()) throw new IOException();
            }
            return data;
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("绿色笔记本的记录不完整。请核对本机故事备份。");
        }
    }
}
