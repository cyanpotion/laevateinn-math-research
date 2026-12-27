package com.xenoamess.cyan_potion.laevateinn;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Optional;

/** Per-window reactions. A request for a break affects only the spot she mentions. */
final class StudioTouches {
    private static final long WINDOW = Duration.ofSeconds(3).toNanos();
    private static final long BREAK = Duration.ofSeconds(8).toNanos();
    private static final int LIMIT = 4;

    record Reply(String line, StudioTouch.Expression expression) { }

    private final Spot cheek = new Spot("先让我扶稳眼镜，好吗？等脸颊旁的星星亮了再叫我吧。");
    private final Spot clip = new Spot("发夹先别碰啦。我把这绺头发别好，等星星亮了再看吧。");
    private final Map<String, Spot> spots = Map.of("face", cheek, "clip", clip,
            "greenbook", new Spot(""), "bookmark", new Spot(""));
    private String focus = "";

    String focus() { return focus; }

    void clearFocus() { focus = ""; }

    /** Return null for a normal room shortcut, empty for focus only, or a visible action to press. */
    String shortcut(String key, StudioCanvas canvas) {
        if (key.equals("LEFT") || key.equals("RIGHT")) {
            focus = StudioTouchHints.cycle(canvas, focus, key.equals("RIGHT") ? 1 : -1);
            return "";
        }
        if (focus.isEmpty()) return null;
        // A rapid fifth tap on a cooling spot must not accidentally open the pool.
        if (key.equals("ENTER")) return canvas.find(focus) == null ? "" : focus;
        if (key.equals("UP") || key.equals("DOWN")) return null; // also sent by the mouse wheel
        clearFocus();
        return key.equals("ESCAPE") ? "" : null;
    }

    private static final class Spot {
        final String request;
        final ArrayDeque<Long> taps = new ArrayDeque<>(LIMIT);
        int count;

        Spot(String request) {
            this.request = request;
        }

        boolean paused() {
            return taps.size() == LIMIT;
        }

        boolean expire(long now) {
            if (!paused() || now - taps.getLast() < BREAK) return false;
            taps.clear();
            return true;
        }
    }

    boolean available(String id) {
        return id != null && spots.containsKey(id) && !spots.get(id).paused();
    }

    Optional<Reply> press(String id, double affection, long now) {
        if (!available(id)) return Optional.empty();
        Spot spot = spots.get(id);
        if (!spot.request.isEmpty()) {
            while (!spot.taps.isEmpty() && now - spot.taps.getFirst() > WINDOW) spot.taps.removeFirst();
            spot.taps.addLast(now);
            if (spot.paused()) return Optional.of(new Reply(spot.request, StudioTouch.Expression.PUZZLED));
        }
        int index = spot.count++;
        return Optional.of(new Reply(StudioTouch.line(id, affection, index), StudioTouch.reaction(id, affection, index)));
    }

    /** Only the frame clock restores controls, so a redisplay and hit tests see the same set. */
    boolean expire(long now) {
        return cheek.expire(now) | clip.expire(now);
    }
}
