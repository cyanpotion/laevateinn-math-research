package com.xenoamess.cyan_potion.laevateinn.sources;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Pattern;

/** The journal's public record identifies a HAL revision. Metadata URLs are evidence only. */
final class DmtcsArticle {
    private static final String HOST = "dmtcs.episciences.org";
    private static final String DOI = "10.46298/dmtcs.";
    private static final Pattern ORIGIN = Pattern.compile(
            "(?i:https://" + Pattern.quote(HOST) + ")/(?:(?:(?:en|fr)/)?articles/([1-9][0-9]*)(?:/download)?"
            + "|([1-9][0-9]*)(?:/pdf)?)"
            + "|(?i:(?:https://doi\\.org/)?" + Pattern.quote(DOI) + ")([1-9][0-9]*)");
    private static final String HAL = "hal-(?!00000000)[0-9]{8}";
    private static final Pattern VERSION = Pattern.compile("dmtcs\\.([1-9][0-9]*)/" + HAL + "v[1-9][0-9]*");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final String INVALID = "无法确认 DMTCS 文章、发表状态及其 HAL 版本。";

    record Metadata(String version, String title) {}

    private final String id;

    private DmtcsArticle(String id) { this.id = id; }

    static Optional<DmtcsArticle> parse(String origin) {
        if (origin == null) return Optional.empty();
        var match = ORIGIN.matcher(origin);
        if (!match.matches()) return Optional.empty();
        // The publisher still advertises /<id> and /<id>/pdf in its metadata.
        // Accept their identifiers, but never follow a redirect or fetch the supplied URL.
        String id = match.group(1);
        if (id == null) id = match.group(2);
        if (id == null) id = match.group(3);
        return Optional.of(new DmtcsArticle(id));
    }

    String id() { return id; }
    URI pdfUri() { return URI.create("https://" + HOST + "/en/articles/" + id + "/download"); }
    URI metadataUri() { return URI.create("https://" + HOST + "/en/articles/" + id + "/json"); }

    /** Local shape and article check. The caller also checks the saved receipt and PDF digest. */
    boolean acceptsVersion(String version) {
        if (version == null) return false;
        var match = VERSION.matcher(version);
        return match.matches() && id.equals(match.group(1));
    }

    Metadata read(byte[] metadata) throws IOException {
        if (metadata == null) throw new IOException(INVALID);
        JsonNode root;
        try {
            root = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(metadata)).toString());
        } catch (IOException | RuntimeException malformed) {
            // Parser diagnostics may quote remote content.
            throw new IOException(INVALID);
        }
        var current = root.at("/database/current");
        var article = root.at("/journal/journal_article");
        checkPublication(root.at("/journal/journal_metadata"), current, article);
        String title = article.at("/titles/title").textValue();
        if (title == null || title.isBlank() || title.codePoints().anyMatch(Character::isISOControl))
            throw new IOException(INVALID);
        var translations = article.path("title_translations");
        if (translations.isObject()) {
            var primary = translations.path(article.path("@language").asText(""));
            if (!primary.isMissingNode() && (!primary.isArray() || primary.size() != 1
                    || !title.equals(primary.path(0).textValue()))) throw new IOException(INVALID);
        }
        return new Metadata("dmtcs." + id + "/" + halRevision(current, article), title.strip());
    }

    private void checkPublication(JsonNode info, JsonNode current, JsonNode article) throws IOException {
        var journal = current.path("journal");
        if (!"1365-8050".equals(info.at("/issn/value").textValue())
                || !"dmtcs".equals(journal.path("code").textValue())
                || !journalUrl(journal.path("url"), "")
                || !"article".equals(current.at("/type/title").textValue())
                || !"full_text".equals(article.path("@publication_type").textValue())
                || !current.path("isTmp").isBoolean() || current.path("isTmp").booleanValue()
                || !integer(current.at("/status/id"), "16")
                || !"published".equals(current.at("/status/label/en").textValue())) throw new IOException(INVALID);

        var identifiers = current.path("identifiers");
        var doi = article.path("doi_data");
        var number = article.at("/publisher_item/item_number");
        if (!journalUrl(current.path("url"), "/" + id)
                || !journalUrl(current.at("/files/link"), "/" + id + "/pdf")
                || !journalUrl(doi.path("resource"), "/" + id)
                || !(DOI + id).equals(doi.path("doi").textValue())
                || !"article_number".equals(number.path("@item_number_type").textValue())
                || !id.equals(number.path("value").textValue())
                || !integer(identifiers.path("document_item_number"), id)
                || !integer(identifiers.path("permanent_item_number"), id))
            throw new IOException(INVALID);
    }

    // The public JSON still records legacy HTTP permalinks. Neither spelling is a fetch destination.
    private static boolean journalUrl(JsonNode field, String path) {
        return ("http://" + HOST + path).equals(field.textValue())
                || ("https://" + HOST + path).equals(field.textValue());
    }

    private static boolean integer(JsonNode field, String value) {
        return field.isIntegralNumber() && value.equals(field.asText());
    }

    private static String halRevision(JsonNode current, JsonNode article) throws IOException {
        String hal = current.at("/identifiers/repository_identifier").textValue();
        var version = current.path("version");
        if (hal == null || !hal.matches(HAL) || !version.isIntegralNumber()
                || !version.asText().matches("[1-9][0-9]*")) throw new IOException(INVALID);
        String revision = hal + "v" + version.asText();
        String page = "https://hal.science/" + revision;
        String pdf = page + "/document";
        var repository = current.path("repository");
        if (!"HAL".equals(repository.path("name").textValue())
                || !("oai:HAL:" + revision).equals(repository.path("identifier").textValue())
                || !page.equals(repository.path("doc_url").textValue())
                || !pdf.equals(repository.path("paper_url").textValue())
                || !pdf.equals(current.path("mainPdfUrl").textValue())) throw new IOException(INVALID);

        // Check the deposit's own relationships, never unrelated identifiers in cited_by.
        var program = article.path("program");
        var collection = article.at("/doi_data/collection");
        if (!program.isArray() || !collection.isArray() || collection.isEmpty()) throw new IOException(INVALID);
        boolean sameAs = false;
        for (var entry : program) {
            if (!entry.has("related_item")) continue;
            var relation = entry.at("/related_item/intra_work_relation");
            if (sameAs || !"isSameAs".equals(relation.path("@relationship-type").textValue())
                    || !page.equals(relation.path("value").textValue())) throw new IOException(INVALID);
            sameAs = true;
        }
        if (!sameAs) throw new IOException(INVALID);
        for (var entry : collection) {
            var resource = entry.at("/item/resource");
            if (!pdf.equals(resource.isObject() ? resource.path("value").textValue() : resource.textValue()))
                throw new IOException(INVALID);
        }
        return revision;
    }
}
