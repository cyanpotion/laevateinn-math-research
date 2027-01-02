package com.xenoamess.cyan_potion.laevateinn;

/**
 * A report can also be used for a saved record, comparison or model excerpt. Only the display
 * path binds a language. The binding belongs to the current call, including nested report builders,
 * and is discarded on return or failure. Concurrent sessions never set a process-wide locale.
 */
public final class ReportText {
    private static final ScopedValue<StudioLanguage> LANGUAGE = ScopedValue.newInstance();

    private ReportText() { }

    static <X extends Throwable> String display(StudioLanguage language, ScopedValue.CallableOp<String, X> build)
            throws X {
        return project(language, build);
    }

    static <T, X extends Throwable> T project(StudioLanguage language, ScopedValue.CallableOp<T, X> build)
            throws X {
        return ScopedValue.where(LANGUAGE, language).call(build);
    }

    /** The assistant inventory validates the same canonical excerpts sent by the editor. */
    static <X extends Throwable> String canonical(ScopedValue.CallableOp<String, X> build) throws X {
        return ScopedValue.where(LANGUAGE, null).call(build);
    }

    static boolean english() {
        StudioLanguage language = LANGUAGE.isBound() ? LANGUAGE.get() : null;
        return language != null && language.english();
    }

    /** Named parameters keep the order of counts and labels specific to each language. */
    static String format(String key, String canonical, Object... pairs) {
        StudioLanguage language = LANGUAGE.isBound() ? LANGUAGE.get() : null;
        return language == null || !language.english() ? canonical : language.texts().format(key, pairs);
    }

    /** Use only on built-in labels, never on a finished report, a quote or a user-supplied value. */
    public static String reportText(String label) {
        StudioLanguage language = LANGUAGE.isBound() ? LANGUAGE.get() : null;
        return language == null ? label : language.reportLabel(label);
    }
}
