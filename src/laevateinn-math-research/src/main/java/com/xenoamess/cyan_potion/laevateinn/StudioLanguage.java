package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.i18n.Catalog;
import com.xenoamess.cyan_potion.i18n.I18n;
import com.xenoamess.cyan_potion.i18n.JsonPacks;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** One selection per room. The native window and Java2D surface share the engine service. */
public final class StudioLanguage {
    private I18n texts;
    private String preference = "zh-CN"; // Standalone controls have no profile.

    void read(Path profile) {
        try {
            preference = Preference.LANGUAGE.read(profile)
                    .filter(tag -> "en".equals(tag) || "zh-CN".equals(tag)).orElse("");
        } catch (IOException damaged) {
            preference = "";
        }
    }

    void bind(I18n engine) {
        texts = engine;
        if (!preference.isEmpty()) texts.setLanguage(preference);
    }

    I18n texts() {
        if (texts == null) {
            bind(chinese());
        }
        return texts;
    }

    /** Standalone controls have no window or profile. Never share mutable language settings. */
    public static I18n chinese() {
        var standalone = new I18n(Pack.CATALOG);
        standalone.setLanguage("zh-CN");
        return standalone;
    }

    void useSystemLocale() {
        if (preference.isEmpty() && !texts().setLanguage(Locale.getDefault().toLanguageTag())) {
            texts().setLanguage(texts().catalog().defaultLanguage());
        }
    }

    boolean english() {
        return "en".equals(texts().language());
    }

    String researchInstructions(String instructions) {
        return com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt.prefer(instructions, english());
    }

    void switchLanguage(Path profile) throws IOException {
        String next = english() ? "zh-CN" : "en";
        if (!texts().catalog().languages().containsKey(next)) throw new IOException("Missing language " + next);
        Preference.LANGUAGE.save(profile, next);
        preference = next;
        texts.setLanguage(next);
    }

    // Only for built-in scripts and system labels that the game also uses as data.
    // Keep canonical values in the model. Never pass manuscript text or chat turns here.
    String caption(String original) {
        if (original == null || original.isEmpty()) return original;
        String key = Pack.CAPTIONS.get(original);
        return key == null ? original : texts().get(key);
    }

    String pdfWarning(String warning) {
        if (english() && warning != null) {
            var skipped = java.util.regex.Pattern.compile("已跳过 ([0-9]+) 项，请选择有效的 PDF 文件。").matcher(warning);
            if (skipped.matches()) return texts().format("native.file.skipped", "count", Integer.parseInt(skipped.group(1)));
        }
        return caption(warning);
    }

    String reportLabel(String original) {
        if (original == null || original.isEmpty()) return original;
        String key = Pack.REPORTS.get(original);
        return key == null ? caption(original) : texts().get(key);
    }

    private static final class Pack {
        static final Catalog CATALOG = read();
        static final Map<String, String> CAPTIONS = captions("caption.");
        static final Map<String, String> REPORTS = captions("report.");

        private static Catalog read() {
            Path root = Path.of("resources/i18n");
            // Surefire starts in the game module, two levels below the distribution root.
            if (!Files.exists(root) && Files.isRegularFile(Path.of("../../resources/i18n/languages.json"))) {
                root = Path.of("../..").resolve(root);
            }
            try {
                var builder = new Catalog.Builder();
                JsonPacks.read(builder, root, false, null);
                return builder.build();
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }

        private static Map<String, String> captions(String prefix) {
            var index = new HashMap<String, String>();
            CATALOG.entries("zh-CN").forEach((key, value) -> {
                if (key.startsWith(prefix)) index.put(value.text(), key);
            });
            return Map.copyOf(index);
        }
    }
}