package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/** https://support.datacite.org/docs/api-get-doi. Version links are leads, never inferred corrections. */
final class DataCite {
    private static final Set<String> VERSIONS = Set.of("IsVersionOf", "HasVersion", "IsNewVersionOf",
            "IsPreviousVersionOf", "Obsoletes", "IsObsoletedBy", "IsIdenticalTo", "IsVariantFormOf", "IsOriginalFormOf");

    private DataCite() { }

    static URI work(String doi) {
        return URI.create("https://api.datacite.org/dois/" + URLEncoder.encode(doi, UTF_8).replace("%2F", "/"));
    }

    static ObjectNode versions(String doi, JsonNode body) throws IOException {
        var data = body.path("data");
        var attributes = data.path("attributes");
        var titles = attributes.path("titles");
        var relations = attributes.path("relatedIdentifiers");
        if (body.has("errors") || !"dois".equals(data.path("type").textValue())
                || !doi.equalsIgnoreCase(data.path("id").textValue())
                || !doi.equalsIgnoreCase(attributes.path("doi").textValue())
                || !titles.isArray() || titles.isEmpty() || !relations.isArray()) throw new IOException();
        var result = JsonNodeFactory.instance.objectNode().put("DOI", doi);
        var names = result.putArray("title");
        for (var title : titles) {
            var name = title.path("title").textValue();
            if (name == null || name.isBlank() || name.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE))
                throw new IOException();
            OutboundMaterial.check(name, true);
            names.add(name);
        }
        var links = result.putArray("versions");
        for (var relation : relations) {
            String type = relation.path("relationType").asText("");
            if ("DOI".equals(relation.path("relatedIdentifierType").textValue()) && VERSIONS.contains(type)) {
                String related = WatchTarget.publicationDoi(relation.path("relatedIdentifier").textValue());
                links.addObject().put("DOI", related).put("relationType", type);
            }
        }
        return result.put("note", "仅取得 DataCite 作品级版本线索，未取得 Crossref 更正或撤稿记录。"
                + "请用 web_search 查出版页与公告，逐版核对。版本关系不能证明更正、撤稿或从未发生更新。");
    }
}
