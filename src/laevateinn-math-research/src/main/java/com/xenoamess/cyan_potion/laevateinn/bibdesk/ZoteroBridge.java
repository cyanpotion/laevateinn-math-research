package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * One native, user-initiated lookup against the running Zotero desktop client.
 * No credentials, disk access, retained permissions, attachment requests or export to a model.
 * @see <a href="https://www.zotero.org/support/dev/web_api/v3/local_api">Zotero Local API</a>
 * @see <a href="https://www.zotero.org/support/dev/web_api/v3/basics">Collection items and quick search</a>
 */
public final class ZoteroBridge {
    private static final int PORT = 23119;
    private static final int PAGE_SIZE = 10;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final String CHANGED = "Zotero 库或服务已切换，请重新核对库和分类再检索。";
    private static final String UNAVAILABLE =
            "无法读取本机 Zotero。请启动桌面端，在高级设置允许本机应用通信，或改用 BibTeX、RIS 粘贴导入。";

    private ZoteroBridge() {}

    /** A message safe to display without reproducing any query, local metadata or transport details. */
    public static final class Notice extends IOException {
        private static final long serialVersionUID = 1L;

        Notice(String message) {
            super(message);
        }
    }

    /** Private editor only. Opening this form does not contact Zotero. */
    public static String template() {
        return """
                # 请先启动 Zotero，在高级设置中允许本机应用通信。请勿填写密钥或私人笔记。
                # 确认后只在本机检索一次，最多十条。下一屏核对书目，取消不会导入。
                # 库填 个人 或 群组加数字编号（如 群组12345）。指定分类，不能检索全库。
                # 分类键取自该分类链接中 collections/ 后的八位大写字母和数字。
                # 检索填题名、作者或年份。只查书目，不读取附件、全文或批注。
                库=
                分类键=
                检索=
                页码=1
                """;
    }

    /**
     * Read only the selected collection page, returning editable BibTeX for a second confirmation.
     * Pass the player's retained entries to {@link BibDesk#save} only after that confirmation.
     * @param form completed native search form
     * @return local preview containing only allowed bibliographic fields and BibTeX comment lines
     * @throws Notice for invalid input, disabled service or no usable results
     * @throws InterruptedException if the local request is cancelled
     */
    public static String preview(String form) throws Notice, InterruptedException {
        return preview(form, PORT);
    }

    // Only tests vary the port. Neither the form nor a server response can supply a host or URL.
    static String preview(String form, int port) throws Notice, InterruptedException {
        Query query = Query.parse(form);
        String root = "http://127.0.0.1:" + port + "/api/";
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2)).build()) {
            var info = get(client, root, "");
            String server = serverId(info);
            var page = get(client, root + query.path(), server);
            if (!server.equals(serverId(page))) throw new Notice(CHANGED);
            var items = JSON.readTree(page.body());
            if (!items.isArray() || items.size() > PAGE_SIZE)
                throw new Notice("本机 Zotero 未返回指定的书目页，请核对版本和分类。");
            if (items.isEmpty()) throw new Notice("本页没有匹配的书目。请核对分类、关键词和页码。");
            return ZoteroMetadata.render(items, query.group, query.collection, server, query.page);
        } catch (Notice known) {
            throw known;
        } catch (IOException | RuntimeException failure) {
            // Exceptions from HTTP, JSON or local field parsing may contain private source data.
            throw new Notice(UNAVAILABLE);
        }
    }

    private static String serverId(HttpResponse<?> response) throws Notice {
        var values = response.headers().allValues("Zotero-Server-ID");
        if (values.isEmpty()) return ""; // Older versions have no instance header.
        if (values.size() != 1 || !values.getFirst().matches("[A-Za-z0-9_-]{1,128}")) throw new Notice(CHANGED);
        return values.getFirst();
    }

    private static HttpResponse<byte[]> get(HttpClient client, String url, String server)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6))
                .header("Zotero-API-Version", "3").header("Cache-Control", "no-store").GET();
        if (!server.isEmpty()) request.header("Zotero-Server-ID", server);
        var result = client.send(request.build(),
                HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 1024 * 1024));
        switch (result.statusCode()) {
            case 200 -> { }
            case 403 -> throw new Notice("请在 Zotero 的高级设置中允许本机其他应用与 Zotero 通信。");
            case 404 -> throw new Notice("未找到 Zotero 本机接口、库或分类。请核对应用版本和分类键。");
            case 412 -> throw new Notice(CHANGED);
            default -> throw new Notice(UNAVAILABLE);
        }
        if (!result.headers().allValues("Zotero-API-Version").equals(java.util.List.of("3")))
            throw new Notice("无法确认 Zotero 本机接口版本。请检查桌面端，或使用 BibTeX、RIS 导入。");
        return result;
    }

    private record Query(String group, String collection, String term, int page) {
        private static Query parse(String form) throws Notice {
            var invalid = new Notice("请按表单逐行填写库、分类键、检索词和正整数页码。不要输入网址或密钥。");
            if (form == null || form.length() > 2048) throw invalid;
            var fields = new HashMap<String, String>();
            for (String line : form.lines().map(String::strip).toList()) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] pair = line.split("=", 2);
                if (pair.length != 2 || fields.putIfAbsent(pair[0].strip(), pair[1].strip()) != null) throw invalid;
            }
            if (!fields.keySet().equals(Set.of("库", "分类键", "检索", "页码"))) throw invalid;
            String library = fields.get("库");
            if (!library.equals("个人") && !library.matches("群组[1-9][0-9]{0,14}")) throw invalid;
            String key = fields.get("分类键");
            String text = fields.get("检索");
            if (!key.matches("[A-Z0-9]{8}") || !fields.get("页码").matches("[1-9][0-9]{0,3}")
                    || text.length() > 120 || text.codePoints().noneMatch(Character::isLetterOrDigit)
                    || text.matches(".*[\\\\/@=].*") || text.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE)) {
                throw invalid;
            }
            try {
                BibText.checked("title", text);
            } catch (BibText.Invalid unsafe) {
                throw invalid;
            }
            return new Query(library.equals("个人") ? "" : library.substring(2), key, text, Integer.parseInt(fields.get("页码")));
        }

        String path() {
            String library = group.isEmpty() ? "users/0" : "groups/" + group;
            return library + "/collections/" + collection + "/items/top?format=json&include=data"
                    + "&itemType=" + encode(ZoteroMetadata.TYPES)
                    + "&qmode=titleCreatorYear&q=" + encode(term) + "&limit=" + PAGE_SIZE + "&start=" + (page - 1) * PAGE_SIZE;
        }

        private static String encode(String text) {
            return URLEncoder.encode(text, UTF_8).replace("+", "%20");
        }

        @Override public String toString() { return "Private Zotero query"; }
    }
}
