package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Book;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Edition;

import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Separate volumes within an upload, group translations and alternative formats of each volume. */
final class BookCatalog {
    private static final String LANGUAGES = "(zh[-_](?:cn|tw|hans|hant)|en[-_](?:us|gb)|zh|en|ja|fr|de|es|it|ko|"
            + "pt(?:[-_]br)?|ru|english|chinese|简体中文|繁體中文|中文|英文)";
    private static final Pattern SUFFIX = Pattern.compile("(?i)[\\s_.(\\[\\-]+" + LANGUAGES + "[)\\]]?$");
    private static final Pattern FOLDER = Pattern.compile("(?i)" + LANGUAGES);
    private static final Pattern ISSUE = Pattern.compile("(?i)(Notes-from-the-Study|Sample)-(\\d+)");
    private static final Pattern MANUAL_NOTES = Pattern.compile("(?i)Notes-from-the-Study-\\d+-(en|zh-CN)\\.pdf");

    static boolean notesFile(Path file) {
        return MANUAL_NOTES.matcher(file.getFileName().toString()).matches();
    }

    private static boolean languageFolder(Path file) {
        var folder = file.getParent().getFileName();
        return folder != null && FOLDER.matcher(folder.toString()).matches();
    }

    private record Name(String stem, String language, String format) {
        static Name of(Path file) {
            String name = file.getFileName().toString();
            String stem = Normalizer.normalize(name.substring(0, name.lastIndexOf('.')), Normalizer.Form.NFC);
            var match = SUFFIX.matcher(stem);
            String tag = "";
            if (match.find() && match.start() > 0) {
                tag = match.group(1);
                stem = stem.substring(0, match.start());
            } else if (languageFolder(file)) {
                tag = file.getParent().getFileName().toString();
            }
            String language = switch (tag.toLowerCase(Locale.ROOT).replace('_', '-')) {
                case "" -> "";
                case "zh-cn", "zh-hans", "zh", "chinese", "简体中文", "中文" -> "zh-CN";
                case "zh-tw", "zh-hant", "繁體中文" -> "zh-TW";
                case "en-us", "en-gb", "english", "英文" -> "en";
                default -> Locale.forLanguageTag(tag.replace('_', '-')).toLanguageTag();
            };
            return new Name(stem, language, BookReader.extension(name));
        }

        String title(ItchReceipt source, boolean single) {
            var issue = ISSUE.matcher(stem);
            if (issue.matches()) {
                if (!issue.group(1).equalsIgnoreCase("Sample")) return "Notes from the Study " + issue.group(2);
                if (source.gameId() == ItchLibrary.NOTES_GAME) return "Notes from the Study · Sample " + issue.group(2);
            }
            return single && !source.title().isBlank() ? source.title() : stem.replace('-', ' ').replace('_', ' ');
        }
    }

    private static final class Volume {
        private final ItchReceipt source;
        private final String title;
        private final Map<String, Edition> editions = new LinkedHashMap<>();

        private Volume(ItchReceipt source, String title) {
            this.source = source;
            this.title = title;
        }

        private Book book(String id) {
            return new Book(id, title, source.author(), source.gameId(), source.uploadId(), source.channel(),
                    source.url(), List.copyOf(editions.values()), false, 0);
        }
    }

    private final Set<Path> seen = new HashSet<>();
    private final Map<String, Volume> volumes = new LinkedHashMap<>();

    void local(List<Path> files) {
        add(new ItchReceipt(0, 0, "", "", "", "", files, 0), false);
    }

    void installed(ItchReceipt receipt) {
        add(receipt, false);
    }

    void downloaded(ItchReceipt download) {
        add(download, true);
    }

    private void add(ItchReceipt source, boolean download) {
        var occurrences = new HashMap<Name, Integer>();
        boolean single = source.files().stream().map(Name::of).map(Name::stem).distinct().limit(2).count() == 1;
        for (var file : source.files()) {
            if (!seen.add(file)) continue;
            Name original = Name.of(file);
            // A bundle can contain two unrelated files with identical names under different
            // folders. Match the download service's numbering instead of dropping a volume.
            int number = source.gameId() > 0 ? occurrences.merge(original, 1, Integer::sum) : 1;
            Name name = number == 1 ? original : new Name(number + "-" + original.stem, original.language, original.format);
            // An itch installation and its cached download share their identity after a move.
            // Unrelated local files with the same title in different folders remain distinct.
            Path parent = languageFolder(file) ? file.getParent().getParent() : file.getParent();
            String group = source.gameId() > 0 ? source.gameId() + "/" + source.uploadId() : parent.toString();
            String id = UUID.nameUUIDFromBytes((group + "/" + name.stem.toLowerCase(Locale.ROOT)).getBytes(UTF_8)).toString();
            var volume = volumes.computeIfAbsent(id, ignored -> new Volume(source, name.title(source, single && number == 1)));
            var edition = new Edition(file, name.language, name.format, 0, 0, 0);
            // An explicit "check and update" must open the newly downloaded edition even
            // when an older copy is still listed in a local itch installation.
            if (download) volume.editions.put(edition.key(id), edition);
            else volume.editions.putIfAbsent(edition.key(id), edition);
        }
    }

    List<Book> books() {
        var result = new ArrayList<Book>();
        volumes.forEach((id, volume) -> result.add(volume.book(id)));
        return result;
    }
}
