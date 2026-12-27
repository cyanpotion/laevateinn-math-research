package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.preferences.TopicPreferences;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Native consent binds one draw group to the exact selected registration and live authorization. */
final class StudioDraw {
    /** Merge public text deltas between game ticks, even while the window is minimized. */
    static final class Output implements ResponseActivity {
        private Phase phase;
        private long lastEvent, lastPhase;
        private boolean stalled;

        @Override public synchronized void activity(Phase event) {
            long now = System.nanoTime();
            if (event != Phase.STALLED) lastEvent = now;
            if (event != Phase.HEARTBEAT) {
                phase = event;
                lastPhase = now;
            }
            if (event == Phase.STALLED) stalled = true;
        }

        synchronized boolean stalled() { return stalled; }

        synchronized void drainActivity(StudioDrawWait panel) {
            if (phase != null) panel.activity(phase, lastPhase);
            if (lastEvent != 0 && lastEvent != lastPhase) panel.activity(Phase.HEARTBEAT, lastEvent);
            phase = null;
            lastEvent = lastPhase = 0;
        }

        private static final int LIMIT = 65_536;
        private final StringBuilder buffer = new StringBuilder();
        private String header;
        private boolean clipped;

        synchronized void next(String progress) {
            header = progress;
            phase = null;
            lastPhase = lastEvent = 0;
        }

        @Override public synchronized void accept(String text) {
            if (text.isEmpty()) return;
            if (header != null) {
                buffer.append("\n── ").append(header).append(" ──\n");
                header = null;
            }
            buffer.append(text, Math.max(0, text.length() - LIMIT), text.length());
            if (buffer.length() > LIMIT || text.length() > LIMIT) {
                clipped = true;
                int start = buffer.length() - LIMIT;
                if (Character.isLowSurrogate(buffer.charAt(start))) start++;
                buffer.delete(0, start);
            }
        }

        synchronized String drain() {
            if (buffer.isEmpty()) return "";
            String result = clipped ? "\n… 已省略较早的输出 …\n" + buffer : buffer.toString();
            buffer.setLength(0);
            clipped = false;
            return result;
        }
    }

    private final TopicDraw draw;
    private final Advisor.Choice model;

    private StudioDraw(TopicDraw draw, Advisor.Choice model) {
        this.draw = draw;
        this.model = model;
    }

    static StudioDraw prepare(ResearchSession room, Path profile, int n, String focus, int attempts) throws IOException {
        return prepare(room, profile, n, focus, attempts, ignored -> {});
    }

    static StudioDraw prepare(ResearchSession room, Path profile, int n, String focus, int attempts,
                              Consumer<String> output) throws IOException {
        Notebook notebook = room.notebook;
        Advisor advisor = room.advisor;
        Path collection = room.collection;
        if (advisor.refreshUsagePause()) throw new IOException(advisor.usageHint());
        Profile selected = StudioConsent.previewAccount(advisor.profiles());
        var models = room.models.snapshot(room, "", 0);
        var choice = models.choice(0);
        var identity = selected.identity().orElseThrow();
        var owner = selected.id();
        var weights = new TopicPreferences(profile).weights();
        return new StudioDraw(new TopicDraw(notebook.topics(), owner, collection, n, focus, weights,
                notebook.topicShelf(),
                () -> models.valid(room) && usageAvailable(advisor)
                        && advisor.profiles().stream().anyMatch(account -> account.selected() && !account.usageLimited()
                        && owner.equals(account.id()) && account.identity().orElse(null) == identity),
                (request, digest) -> advisor.draw(owner, request, output, choice, digest), attempts), choice);
    }

    // Another window can pause this account after the preview or between deficit searches.
    private static boolean usageAvailable(Advisor advisor) {
        try {
            return !advisor.refreshUsagePause();
        } catch (Advisor.Notice unavailable) {
            return false;
        }
    }

    String description() {
        return model.slug() + " · " + model.effort() + (draw.usesPrivateRules() ? " · 私人规范已核准摘录" : " · 内置公共规范");
    }

    String preview() { return draw.preview(); }

    TopicDraw.Result run(String approved, Consumer<String> progress) throws IOException {
        return draw.run(approved, progress);
    }
}
