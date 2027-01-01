package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Local first-visit scene. Only the parent session can leave the room or open the topic pool. */
public final class StudioPrologue {
    private record Line(String speaker, String text) {}
    private record Question(String title, String question) {}
    private record Script(List<Line> lines, Question question) {}
    private enum Trace { NONE, AT_JUNCTION, COMPLETE }

    private static final Color GOLD = new Color(0xffdd95);
    private static final Color PAPER = new Color(0xfff7e2);
    private static final Color MINT = new Color(0xa1e8d3);
    private static final Color INK = new Color(0x10322e);
    private static final int TREE_APPEARS = 6, PATHS_APPEAR = 8;
    private static final Pattern DESKTOP_SIGNAL = Pattern.compile(
            "\\.desktop-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(?:lock|wake)");

    private final Script script;
    private final List<Line> lesson;
    private boolean explaining;
    private int page;

    /** Open an interactive desktop, showing the local introduction once for an empty player and shelf. */
    public static ResearchSession openDesktop(Path home, Path profile) throws IOException {
        return openDesktop(home, profile, null);
    }

    /** Optionally keep a new platform installation's manuscripts outside its update directory. */
    public static ResearchSession openDesktop(Path home, Path profile, Path initialShelf) throws IOException {
        // Opening the room itself creates local records. Check for pre-existing saves before that happens.
        boolean first = empty(profile, true) && empty(initialShelf == null ? home.resolve("researches") : initialShelf, false);
        if (initialShelf != null && ProfileFiles.Preference.COLLECTION.read(profile).isEmpty()) {
            DesktopPaths.checkCollection(home, profile, initialShelf);
            ProfileFiles.Preference.COLLECTION.saveChecked(profile, initialShelf.toString(), current -> {
                if (current.isPresent()) throw new IOException("Paper collection changed during startup");
            });
        }
        var room = new ResearchSession(home, profile, true);
        if (first && room.papers.isEmpty() && room.cards.isEmpty() && claimOpening(room.profile)) {
            room.screen = ResearchSession.Screen.PROLOGUE;
            room.message = "";
        }
        return room;
    }

    private static boolean empty(Path directory, boolean player) {
        try {
            if (Files.notExists(directory, NOFOLLOW_LINKS)) return true;
            if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return false;
            try (var entries = Files.newDirectoryStream(directory)) {
                for (Path entry : entries) {
                    // The single-instance launcher can create these empty files before the first window opens.
                    if (!player || !DESKTOP_SIGNAL.matcher(entry.getFileName().toString()).matches()
                            || !Files.isRegularFile(entry, NOFOLLOW_LINKS) || Files.size(entry) != 0) return false;
                }
            }
            return true;
        } catch (IOException | DirectoryIteratorException | SecurityException uncertain) {
            return false;
        }
    }

    private static boolean claimOpening(Path profile) {
        try {
            ProfileFiles.update(profile, "studio", "prologue-opened.txt", current -> {
                if (current.isPresent()) throw new IOException("序章已播放");
                return new byte[]{'1'};
            });
            return true;
        } catch (IOException | SecurityException unavailable) {
            // A concurrent launch or an unavailable marker must never keep a reader out of the room.
            return false;
        }
    }

    StudioPrologue() throws IOException {
        try (var input = StudioPrologue.class.getResourceAsStream("/story/prologue.json")) {
            if (input == null) throw new IOException("缺少序章剧本");
            script = new ObjectMapper().readValue(input, Script.class);
        }
        lesson = List.of(
                new Line("莱雯婷", script.question().question()),
                new Line("莱雯婷", "我把中间这个路口叫作 O。你从 A 走到 B，我从 C 走到 D。"),
                new Line("莱雯婷", "咱们都走了两条边。想多走一步，就得折回 O，第二次经过它了。"),
                new Line("莱雯婷", "所以两条路都已经最长了。你看，咱们共用了一个点，一条边也没共用。"));
    }

    void restart() {
        explaining = false;
        page = 0;
    }

    void explain() {
        if (explaining || !last()) return;
        explaining = true;
        page = 0;
    }

    void next() {
        if (!last()) page++;
    }

    private List<Line> lines() {
        return explaining ? lesson : script.lines();
    }

    private boolean last() {
        return page == lines().size() - 1;
    }

    void paint(StudioCanvas c) {
        paint(c, false);
    }

    void paint(StudioCanvas c, boolean invite) {
        // Advance the light with the first two captions.
        if (!explaining && page < 2) {
            c.g.setColor(new Color(4, 22, 26, page == 0 ? 132 : 58));
            c.g.fillRect(0, 0, 1440, 900);
        }
        c.g.setPaint(new GradientPaint(320, 0, new Color(5, 28, 28, 144), 730, 0, new Color(5, 28, 28, 0)));
        c.g.fillRect(0, 0, 730, 900);
        // Keep even the right edge clear of the room's season dial on a second click.
        c.button("prologue_skip", explaining || last() ? c.tr("ui.prologue.studyEsc") : c.tr("ui.prologue.skipEsc"), 1213, 152, 146, 48, false, false);
        c.languageButton(1213, 86, 146, 48);
        chapter(c);
        if (invite && !explaining && page == 0) {
            c.title(c.tr("ui.prologue.whatShouldICallYou"), 85, 355, 30, GOLD);
            c.text(c.tr("ui.prologue.aNicknameIsEnoughFor"), 86, 397, 22, PAPER);
            c.button("identity", c.tr("ui.room.setUpProfile"), 86, 427, 222, 54, true, true);
        }
        dialogue(c);
    }

    private void chapter(StudioCanvas c) {
        var g = c.g;
        g.setColor(GOLD);
        g.drawOval(85, 75, 25, 25);
        g.drawOval(101, 75, 25, 25);
        c.text(explaining ? c.tr("ui.prologue.solution") : c.tr("ui.prologue.prologue"), 145, 96, 22, GOLD);
        g.drawLine(254, 88, 540, 88);
        g.fillPolygon(new int[]{545, 551, 557, 551}, new int[]{88, 82, 88, 94}, 4);

        if (explaining || page >= TREE_APPEARS && !last()) {
            c.title(explaining ? c.caption(script.question().title()) : c.tr("ui.prologue.aLittleTree"), 82, 163, 37, PAPER);
            tree(c, trace());
            if (explaining && page >= 2) c.text(c.tr("ui.prologue.2EdgesEach"), 382, 399, 22, PAPER);
            if (explaining && last()) {
                c.text(c.tr("ui.prologue.sharedVertexO"), 382, 438, 22, PAPER);
                c.text(c.tr("ui.prologue.0SharedEdges"), 382, 477, 22, PAPER);
                c.text(c.tr("ui.prologue.yoursAoOb"), 342, 539, 22, GOLD);
                c.text(c.tr("ui.prologue.mineCoOd"), 342, 577, 22, MINT);
            }
        } else {
            c.title(c.tr("ui.prologue.paperAndPencil"), 81, 214, 62, PAPER);
            g.setFont(new Font("Serif", Font.ITALIC, 26));
            g.setColor(GOLD);
            g.drawString("Mathematical Days with Dr. Lævateinn", 85, 267);
        }
    }

    private Trace trace() {
        if (explaining) return page == 0 ? Trace.NONE : Trace.COMPLETE;
        if (page < PATHS_APPEAR) return Trace.NONE;
        return page == PATHS_APPEAR ? Trace.AT_JUNCTION : Trace.COMPLETE;
    }

    /** The two paths also differ by line style. Their only common vertex is O. */
    private static void tree(StudioCanvas c, Trace trace) {
        Graphics2D g = (Graphics2D) c.g.create();
        try {
            g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            boolean arrived = trace == Trace.COMPLETE;
            g.setColor(arrived ? GOLD : PAPER);
            branch(g, 113, 336);
            if (!arrived) branch(g, 211, 434);
            if (trace != Trace.NONE) g.setColor(GOLD);
            branch(g, 211, 238);
            if (trace != Trace.NONE) {
                g.drawLine(384, 263, 423, 263);
                c.text(arrived ? "A — O — B" : "A — O", 439, 271, 22, GOLD);
                g.setColor(MINT);
                g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                        1, new float[]{7, 9}, 0));
                g.drawLine(384, 313, 423, 313);
                c.text(arrived ? "C — O — D" : "C — O", 439, 321, 22, MINT);
            }
            branch(g, 309, 336);
            if (arrived) branch(g, 211, 434);
            g.setColor(PAPER);
            g.fillOval(193, 318, 36, 36);
            c.text("O", 202, 344, 22, INK);
            c.text("A", 203, 219, 23, PAPER);
            c.text("B", 78, 344, 23, PAPER);
            c.text("C", 328, 344, 23, PAPER);
            c.text("D", 202, 472, 23, PAPER);
        } finally {
            g.dispose();
        }
    }

    private static void branch(Graphics2D g, int x, int y) {
        g.drawLine(211, 336, x, y);
        g.fillOval(x - 7, y - 7, 14, 14);
    }

    private void dialogue(StudioCanvas c) {
        var g = c.g;
        var line = lines().get(page);
        g.setPaint(new GradientPaint(0, 615, new Color(3, 22, 21, 0), 0, 754, new Color(3, 22, 21, 235)));
        g.fillRect(0, 615, 1440, 285);
        c.title(c.caption(line.speaker()), 84, 759, 31, GOLD);
        g.drawLine(258, 750, last() ? explaining ? 909 : 679 : 1151, 750);
        c.text("%02d  /  %02d".formatted(page + 1, lines().size()), 1202, 756, 19, GOLD);
        c.lines(c.caption(line.text()), 85, 812, 1070, c.language.english() ? 23 : 27, 2, PAPER);
        if (!last()) {
            c.button("prologue_next", c.tr("ui.prologue.next"), 1198, 785, 161, 56, true, false);
            c.text(c.tr("ui.prologue.spaceEnter"), 1216, 872, 18, PAPER);
        } else {
            // Both exits sit below the pool controls. A second click must not open the player's
            // existing topic card, and the old next-caption target must not choose a branch.
            if (!explaining) c.button("prologue_explain", c.tr("ui.prologue.hearTheSolution"), 699, 724, 222, 50, false, false);
            c.button("prologue_pool", explaining ? c.tr("ui.prologue.chooseATopic") : c.tr("ui.prologue.pickMyOwnTopic"), 941, 724, 210, 50, true, false);
            c.text(c.tr("ui.prologue.escStudy"), 1216, 872, 18, PAPER);
        }
    }
}
