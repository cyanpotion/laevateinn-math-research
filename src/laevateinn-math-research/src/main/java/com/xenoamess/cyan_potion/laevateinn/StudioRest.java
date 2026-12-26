package com.xenoamess.cyan_potion.laevateinn;

import java.time.Duration;
import java.util.function.LongSupplier;

/** Game-thread quiet period for greetings and touches. Research and urgent notices are unaffected. */
final class StudioRest {
    private static final long INTERVAL = Duration.ofMinutes(20).toNanos();
    private final LongSupplier clock;
    private long started;
    private boolean active;

    StudioRest() {
        this(System::nanoTime);
    }

    StudioRest(LongSupplier clock) {
        this.clock = clock;
    }

    // Reading the button or checking a greeting never consumes the one-shot expiry event.
    boolean resting() {
        return active && clock.getAsLong() - started < INTERVAL;
    }

    String label() {
        return resting() ? "结束休息" : "休息20分钟";
    }

    String toggle() {
        if (resting()) {
            active = false;
            return "休息结束啦。问候和轻触按原设置恢复，研究维持原状态。";
        }
        started = clock.getAsLong();
        active = true;
        return "休息 20 分钟，暂停问候和轻触，保留重要提醒。后台任务继续，已暂停的仍暂停。";
    }

    /** Consume at most one reminder, even after a long spell in the tray. */
    boolean expire() {
        if (!active || resting()) return false;
        active = false;
        return true;
    }
}
