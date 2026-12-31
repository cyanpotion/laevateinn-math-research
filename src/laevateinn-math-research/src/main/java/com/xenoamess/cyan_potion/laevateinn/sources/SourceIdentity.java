package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local checks for a candidate whose download address differs from the bibliography. */
final class SourceIdentity {
    private static final Pattern DOI = Pattern.compile("(?i)\\b10\\.[0-9]{4,9}/[-._;()/:a-z0-9]+");
    private static final Pattern BODY = Pattern.compile("(?im)^\\s*(?:abstract|introduction|references|bibliography)\\b");
    private static final Pattern YEAR = Pattern.compile("\\b(?:19|20)[0-9]{2}\\b");

    private SourceIdentity() {}

    static boolean sameWork(String origin, String row, String candidate, PublicPreprint file, byte[] bytes)
            throws IOException {
        try {
            // Preserve explicit revision pins. The alternate host's own digest is not an arXiv version.
            if ("arXiv".equals(PublicPreprint.provider(origin))) {
                PublicPreprint.verify(origin, bytes);
                return true;
            }
            if ("DMTCS".equals(PublicPreprint.provider(origin))) return false;
            var identifiers = BibliographySources.parse(row + " " + origin).dois();
            if (!identifiers.isEmpty()) {
                if (identifiers.stream().anyMatch(doi -> file.matches("https://doi.org/" + doi))) return true;
                if (candidate.toLowerCase(Locale.ROOT).startsWith("https://doi.org/")) return false;
            }
            var front = PaperPdf.readBook(bytes, document -> {
                var reader = new PDFTextStripper();
                reader.setEndPage(1);
                return new Front(BODY.split(reader.getText(document), 2)[0], document.getDocumentInformation().getTitle());
            });
            if (!identifiers.isEmpty()) {
                var match = DOI.matcher(front.header);
                boolean found = false;
                while (match.find()) {
                    String printed = match.group().replaceFirst("[.;]+$", "");
                    if (identifiers.stream().noneMatch(printed::equalsIgnoreCase)) return false;
                    found = true;
                }
                return found;
            }
            // Without an identifier require the complete metadata title in both the visible
            // heading and the bibliography, with author and year present on page one.
            String title = file.receipt() == null ? "" : file.receipt().title();
            if (title.isBlank()) title = front.title;
            if (title == null || title.isBlank()) return false;
            String heading = SourcePages.fold(front.header);
            String name = SourcePages.fold(title);
            String description = SourcePages.fold(row);
            var fullTitle = Pattern.compile("(?U)(?<!\\w)" + Pattern.quote(name) + "(?!\\w)");
            var location = fullTitle.matcher(description);
            if (!location.find() || !fullTitle.matcher(heading).find()) return false;
            var date = YEAR.matcher(description);
            if (!date.find() || !heading.contains(date.group())) return false;
            String authors = description.substring(0, location.start());
            String byline = heading.replace(name, "");
            return Pattern.compile("\\p{L}{3,}").matcher(authors).results().anyMatch(word ->
                    !word.group().equals("and") && !word.group().equals("the")
                    && Pattern.compile("(?U)\\b" + Pattern.quote(word.group()) + "\\b").matcher(byline).find());
        } catch (IOException | RuntimeException invalid) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            return false;
        }
    }

    private record Front(String header, String title) {}
}
