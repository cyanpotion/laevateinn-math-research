package com.xenoamess.cyan_potion.laevateinn.reading;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/** EPUB 2/3 text view. Only local XHTML spine documents are read. No browser or stylesheet engine. */
final class EpubText {
    private static final Set<String> HIDDEN = Set.of("script", "style", "iframe", "object", "template",
            "audio", "video", "svg", "canvas");
    private static final Set<String> BLOCK = Set.of("p", "li", "h1", "h2", "h3", "h4", "h5", "h6", "div",
            "blockquote", "br", "hr", "pre", "tr", "section", "article", "aside", "figcaption", "dt", "dd");

    private final ZipFile zip;
    private final XMLInputFactory xml = XMLInputFactory.newDefaultFactory();
    private final Map<String, String> manifest = new HashMap<>();
    private final List<String> spine = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();
    private int remaining = TextBook.byteBudget();
    private String opf;
    private boolean body;
    private int hidden;
    private boolean space;

    private EpubText(ZipFile zip) {
        this.zip = zip;
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        xml.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        xml.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        xml.setProperty("jdk.xml.maxElementDepth", "256");
        xml.setXMLResolver((publicId, systemId, base, ns) -> {
            throw new XMLStreamException("External resource.");
        });
    }

    static String read(ZipFile zip) throws IOException {
        return new EpubText(zip).chapters();
    }

    private String chapters() throws IOException {
        if (zip.getEntry("META-INF/encryption.xml") != null) throw new IOException("Protected EPUB.");
        parse("META-INF/container.xml", event -> {
            if (opf == null && event.isStartElement() && event.getLocalName().equals("rootfile")) {
                opf = resolve("", event.getAttributeValue(null, "full-path"));
            }
        });
        if (opf == null) throw new IOException("Missing EPUB package.");
        parse(opf, this::packageEntry);
        for (String id : spine) {
            String path = manifest.get(id);
            if (path == null) throw new IOException("Missing EPUB chapter.");
            parse(resolve(opf, path), this::content);
            newline();
            if (!text.isEmpty()) text.append('\n');
        }
        return text.toString();
    }

    private void packageEntry(XMLStreamReader event) throws IOException {
        if (!event.isStartElement()) return;
        switch (event.getLocalName()) {
            case "item" -> {
                String type = event.getAttributeValue(null, "media-type");
                if (!"application/xhtml+xml".equals(type) && !"text/html".equals(type)) return;
                String id = event.getAttributeValue(null, "id");
                String href = event.getAttributeValue(null, "href");
                if (id == null || href == null || manifest.size() >= 65536 || manifest.put(id, href) != null) {
                    throw new IOException("Invalid EPUB manifest.");
                }
            }
            case "itemref" -> {
                if (spine.size() >= 65536) throw new IOException("Invalid EPUB spine.");
                spine.add(event.getAttributeValue(null, "idref"));
            }
        }
    }

    /** Resolve relative member names inside the ZIP, including encoded spaces and non-ASCII names. */
    private static String resolve(String base, String href) throws IOException {
        if (href == null || href.isBlank()) throw new IOException("Missing EPUB reference.");
        URI uri = URI.create(href.replace(" ", "%20"));
        if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getPath().startsWith("/")) {
            throw new IOException("External EPUB reference.");
        }
        String member = base.substring(0, base.lastIndexOf('/') + 1) + uri.getPath();
        var parts = new ArrayList<String>();
        for (String part : member.split("/")) {
            if (part.equals("..")) {
                if (parts.isEmpty()) throw new IOException("Invalid EPUB reference.");
                parts.removeLast();
            } else if (!part.equals(".")) {
                parts.add(part);
            }
        }
        return String.join("/", parts);
    }

    private void content(XMLStreamReader event) throws IOException {
        if (event.isStartElement()) {
            String tag = event.getLocalName();
            if (hidden > 0 || HIDDEN.contains(tag) || event.getAttributeValue(null, "hidden") != null
                    || "true".equals(event.getAttributeValue(null, "aria-hidden"))) {
                hidden++;
            } else if (tag.equals("body")) {
                body = true;
            } else if (body && BLOCK.contains(tag)) {
                newline();
            } else if (body && tag.equals("img")) {
                String alt = event.getAttributeValue(null, "alt");
                if (alt != null) append(alt);
            }
        } else if (event.isEndElement()) {
            String tag = event.getLocalName();
            if (hidden > 0) hidden--;
            else if (tag.equals("body")) body = false;
            else if (body && BLOCK.contains(tag)) newline();
            else if (body && (tag.equals("td") || tag.equals("th"))) space = true;
        } else if (body && hidden == 0) {
            if (event.isCharacters()) append(event.getText());
            else if (event.getEventType() == XMLStreamReader.ENTITY_REFERENCE) {
                // Decode common XHTML typography locally. No DTD or document-defined entity is loaded.
                append(switch (event.getLocalName()) {
                    case "nbsp", "ensp", "emsp", "thinsp" -> " ";
                    case "lsquo" -> "‘";
                    case "rsquo" -> "’";
                    case "ldquo" -> "“";
                    case "rdquo" -> "”";
                    case "mdash" -> "—";
                    case "ndash" -> "–";
                    case "hellip" -> "…";
                    case "copy" -> "©";
                    case "reg" -> "®";
                    case "bull" -> "•";
                    case "middot" -> "·";
                    default -> throw new IOException("Unsupported EPUB entity.");
                });
            }
        }
    }

    private void append(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c)) {
                space = true;
            } else {
                if (space && !text.isEmpty() && text.charAt(text.length() - 1) != '\n') text.append(' ');
                text.append(c);
                space = false;
            }
        }
    }

    private void newline() {
        space = false;
        if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') text.append('\n');
    }

    @FunctionalInterface
    private interface Event {
        void accept(XMLStreamReader event) throws IOException;
    }

    private void parse(String name, Event handler) throws IOException {
        byte[] bytes = BookArchive.read(zip, name, remaining);
        remaining -= bytes.length;
        try {
            var reader = xml.createXMLStreamReader(new ByteArrayInputStream(bytes));
            try {
                while (reader.hasNext()) {
                    BookReader.checkInterrupted();
                    reader.next();
                    handler.accept(reader);
                }
            } finally {
                reader.close();
            }
        } catch (XMLStreamException | IllegalArgumentException error) {
            throw new IOException("Invalid EPUB document.");
        }
    }
}
