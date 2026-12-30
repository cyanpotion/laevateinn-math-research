package com.xenoamess.cyan_potion.laevateinn;

import java.util.Objects;

/** Chooses a layout once per transcript. The conversation retains the original text. */
@FunctionalInterface
interface StudioMarkdownRenderer {
    StudioMarkdownRenderer LEGACY = StudioChatMarkdown::layout;

    StudioChatMarkdown layout(StudioCanvas canvas, String text, int width);

    static StudioMarkdownRenderer configured() {
        if (!"commonmark".equals(System.getProperty("laevateinn.markdown", "commonmark"))) return LEGACY;
        // Resolving the method reference can itself fail before the first message is laid out.
        try {
            return StudioCommonMark::layout;
        } catch (LinkageError unavailable) {
            return LEGACY;
        }
    }

    default StudioMarkdownRenderer withFallback() {
        if (this == LEGACY) return this;
        return (canvas, text, width) -> {
            try {
                return Objects.requireNonNull(layout(canvas, text, width));
            } catch (RuntimeException | LinkageError | StackOverflowError unavailable) {
                // A parser diagnostic can contain private text. Retry only this layout, silently.
                return LEGACY.layout(canvas, text, width);
            }
        };
    }
}
