package com.xenoamess.cyan_potion.laevateinn.inference;

/** Deterministic constrained-memory fixture. Never allocate in proportion to the test JVM heap. */
final class SmallBuffer {
    static final int REQUEST_BYTES = 8 << 20;
    static final int EVENT_CHARS = 4 << 20;
    static final int TEXT_CHARS = 1 << 20;
    static final ResponseBounds.Capacity BUDGET = new ResponseBounds.Capacity(
            REQUEST_BYTES, EVENT_CHARS, TEXT_CHARS, 64L << 20);

    private SmallBuffer() { }
}
